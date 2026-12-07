package ru.ivanivorontsov.antipain

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

private const val ANDROID_PER_USER_RANGE = 100_000

internal data class NativeCloneSpace(
    val userId: Int,
    val number: Int,
    val name: String,
    val packages: List<String>,
    val serialNumber: Long = -1L,
) {
    val user: UserHandle
        get() = UserHandle.getUserHandleForUid(userId * ANDROID_PER_USER_RANGE)
}

internal data class NativeCloneApp(
    val packageName: String,
    val label: String,
    val activity: ComponentName,
    val launcherInfo: LauncherActivityInfo,
)

internal object ContainerManager {
    private const val PREFS = "native_clone_spaces"
    private const val KEY_SPACES = "list"
    const val PERMISSION_REQUEST_CODE = 7216

    @Volatile private var shellService: IContainerShell? = null

    fun shizukuRunning(): Boolean =
        runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean = shizukuRunning() && runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestShizukuPermission() {
        if (shizukuRunning() && !Shizuku.isPreV11()) {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
        }
    }

    fun all(context: Context): List<NativeCloneSpace> {
        val manager = context.getSystemService(UserManager::class.java)
        val saved = load(context)
        val valid = saved.mapNotNull { space ->
            val currentSerial = runCatching {
                manager.getSerialNumberForUser(space.user)
            }.getOrDefault(-1L)
            when {
                // A transient permission/API failure is not proof that the profile
                // was deleted. Keep the record so a temporary lookup failure cannot
                // erase the user's saved spaces.
                currentSerial < 0L -> space
                // A known, changed serial means Android reused this user ID.
                space.serialNumber >= 0L && space.serialNumber != currentSerial -> null
                else -> space.copy(serialNumber = currentSerial)
            }
        }
        if (valid != saved) save(context, valid)
        return valid
    }

    fun find(context: Context, userId: Int): NativeCloneSpace? =
        all(context).firstOrNull { it.userId == userId }

    fun apps(context: Context, space: NativeCloneSpace): List<NativeCloneApp> {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val wanted = space.packages.toSet()
        return launcher.getActivityList(null, space.user)
            .filter { it.componentName.packageName in wanted }
            .distinctBy { it.componentName.packageName }
            .map {
                NativeCloneApp(
                    packageName = it.componentName.packageName,
                    label = it.label.toString(),
                    activity = it.componentName,
                    launcherInfo = it,
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    fun launch(context: Context, userId: Int, packageName: String) {
        val space = find(context, userId) ?: error("Профиль Android больше не найден.")
        require(packageName in space.packages) { "Приложение не зарегистрировано в этом профиле." }
        val app = apps(context, space).firstOrNull { it.packageName == packageName }
            ?: error("У приложения нет доступной иконки запуска в этом профиле.")
        context.getSystemService(LauncherApps::class.java)
            .startMainActivity(app.activity, space.user, null, null)
    }

    suspend fun create(context: Context, requestedName: String): NativeCloneSpace =
        withContext(Dispatchers.IO) {
            requirePermission()
            val number = nextNumber(context)
            val name = requestedName.trim().take(30).ifBlank { "Профиль " + number }
            val result = shell(context).createProfile(Process.myUid() / ANDROID_PER_USER_RANGE, number)
            val id = result.removePrefix("Success:").trim().toIntOrNull()
                ?: throw IllegalStateException(result.removePrefix("Failure:").ifBlank { "Android не создал профиль." })
            val userHandle = UserHandle.getUserHandleForUid(id * ANDROID_PER_USER_RANGE)
            val serial = context.getSystemService(UserManager::class.java).getSerialNumberForUser(userHandle)
            if (serial < 0L) {
                shell(context).removeProfile(id)
                throw IllegalStateException("Android создал профиль, но не вернул его serial number.")
            }
            NativeCloneSpace(id, number, name, emptyList(), serial).also { remember(context, it) }
        }

    suspend fun add(context: Context, space: NativeCloneSpace, packageName: String) =
        withContext(Dispatchers.IO) {
            requirePermission()
            require(isValidPackageName(packageName) && packageName != context.packageName) {
                "Недопустимое имя пакета."
            }
            val result = shell(context).installExisting(packageName, space.userId)
            if (result.startsWith("Failure:", ignoreCase = true)) {
                throw IllegalStateException(result.removePrefix("Failure:").trim())
            }
            updatePackages(context, space.userId) { (it + packageName).distinct() }
        }

    suspend fun remove(context: Context, space: NativeCloneSpace, packageName: String) =
        withContext(Dispatchers.IO) {
            requirePermission()
            val result = shell(context).removeFromProfile(packageName, space.userId)
            if (result.startsWith("Failure:", ignoreCase = true)) {
                throw IllegalStateException(result.removePrefix("Failure:").trim())
            }
            updatePackages(context, space.userId) { it - packageName }
        }

    suspend fun delete(context: Context, space: NativeCloneSpace) =
        withContext(Dispatchers.IO) {
            requirePermission()
            val result = shell(context).removeProfile(space.userId)
            if (result.startsWith("Failure:", ignoreCase = true)) {
                throw IllegalStateException(result.removePrefix("Failure:").trim())
            }
            save(context, load(context).filterNot { it.userId == space.userId })
        }

    private fun requirePermission() {
        check(shizukuRunning()) { "Сначала запусти Shizuku через беспроводную отладку." }
        check(hasShizukuPermission()) { "Разреши Anti-Pain доступ в Shizuku." }
    }

    private fun nextNumber(context: Context): Int {
        val used = load(context).map { it.number }.toSet()
        return (1..99).firstOrNull { it !in used }
            ?: throw IllegalStateException("Достигнут внутренний предел нумерации профилей.")
    }

    private fun load(context: Context): List<NativeCloneSpace> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SPACES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val item = array.getJSONObject(i)
                val packages = item.optJSONArray("packages") ?: JSONArray()
                NativeCloneSpace(
                    userId = item.getInt("id"),
                    number = item.getInt("number"),
                    name = item.optString("name", "Профиль " + item.getInt("number")),
                    packages = (0 until packages.length()).map { packages.getString(it) },
                    serialNumber = item.optLong("serial", -1L),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun save(context: Context, spaces: List<NativeCloneSpace>) {
        val json = JSONArray().apply {
            spaces.forEach { space ->
                put(
                    JSONObject()
                        .put("id", space.userId)
                        .put("number", space.number)
                        .put("name", space.name)
                        .put("packages", JSONArray(space.packages))
                        .put("serial", space.serialNumber),
                )
            }
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_SPACES, json.toString())
        }
    }

    private fun remember(context: Context, space: NativeCloneSpace) =
        save(context, load(context).filterNot { it.userId == space.userId } + space)

    private fun updatePackages(
        context: Context,
        userId: Int,
        change: (List<String>) -> List<String>,
    ) {
        save(context, load(context).map {
            if (it.userId == userId) it.copy(packages = change(it.packages)) else it
        })
    }

    private suspend fun shell(context: Context): IContainerShell =
        shellService?.takeIf { runCatching { it.asBinder().pingBinder() }.getOrDefault(false) }
            ?: bind(context.applicationContext)

    private suspend fun bind(context: Context): IContainerShell = withTimeout(20_000L) {
        suspendCancellableCoroutine { continuation ->
            val args = Shizuku.UserServiceArgs(
                ComponentName(context, ContainerShellService::class.java),
            )
                .daemon(false)
                .processNameSuffix("anti-pain-container")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)

            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    if (binder == null || !binder.pingBinder()) {
                        if (continuation.isActive) {
                            continuation.resumeWith(Result.failure(IllegalStateException("Shizuku не подключил службу.")))
                        }
                        return
                    }
                    val service = IContainerShell.Stub.asInterface(binder)
                    shellService = service
                    if (continuation.isActive) continuation.resume(service)
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    shellService = null
                }
            }

            Shizuku.bindUserService(args, connection)
            continuation.invokeOnCancellation {
                runCatching { Shizuku.unbindUserService(args, connection, true) }
            }
        }
    }
}
