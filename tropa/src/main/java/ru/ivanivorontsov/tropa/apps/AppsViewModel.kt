package ru.ivanivorontsov.tropa.apps

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.ivanivorontsov.tropa.extract.ArchiveWriter
import ru.ivanivorontsov.tropa.extract.BrokenApkException
import ru.ivanivorontsov.tropa.extract.BundleMeta
import ru.ivanivorontsov.tropa.extract.Stage
import ru.ivanivorontsov.tropa.extract.Written
import ru.ivanivorontsov.tropa.extract.preparePieces
import ru.ivanivorontsov.tropa.player.PlayerRuntime
import java.io.File
import java.io.FileInputStream

enum class AppFilter { USER, SYSTEM, ALL }

data class AppRow(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val system: Boolean,
    val split: Boolean,
    val obb: Boolean,
    val size: Long,
)

sealed interface ExportState {
    data object Idle : ExportState
    data class Running(val title: String, val detail: String, val fraction: Float) : ExportState
    data class Done(
        val summary: String,
        val path: String,
        val hash: String,
        val file: File,
        val files: List<File>,
        val deleteOnClose: Boolean,
    ) : ExportState
    data class Failed(val message: String) : ExportState
}

class AppsViewModel(app: Application) : AndroidViewModel(app) {
    val apps = MutableStateFlow<List<AppRow>>(emptyList())
    val loading = MutableStateFlow(true)
    val export = MutableStateFlow<ExportState>(ExportState.Idle)
    val banner = MutableStateFlow(prefs().getBoolean("banner", true))
    private var job: Job? = null

    init {
        reload()
    }

    fun reload() {
        viewModelScope.launch {
            loading.value = true
            apps.value = withContext(Dispatchers.IO) { loadApps() }
            loading.value = false
        }
    }

    fun dismissBanner() {
        banner.value = false
        prefs().edit().putBoolean("banner", false).apply()
    }

    fun exportToDirectory(row: AppRow, directory: File) {
        start(row, directory, tree = null)
    }

    fun exportToTree(row: AppRow, tree: Uri) {
        val cache = File(getApplication<Application>().cacheDir, "save").apply {
            deleteRecursively()
            mkdirs()
        }
        start(row, cache, tree)
    }

    fun cancelExport() {
        job?.cancel()
    }

    fun closeExport() {
        val done = export.value as? ExportState.Done
        if (done?.deleteOnClose == true) done.file.parentFile?.deleteRecursively()
        export.value = ExportState.Idle
    }

    private fun start(row: AppRow, directory: File, tree: Uri?) {
        job?.cancel()
        job = viewModelScope.launch {
            export.value = ExportState.Running("Собираю части", row.label, 0f)
            try {
                val written = withContext(Dispatchers.IO) {
                    val current = coroutineContext[Job]!!
                    write(row, directory) { stage, done, total ->
                        current.ensureActive()
                        publish(stage, done, total, row.label)
                    }
                }
                val path = if (tree == null) {
                    if (written.files.size > 1) written.file.parentFile?.absolutePath ?: written.file.absolutePath
                    else written.file.absolutePath
                } else {
                    withContext(Dispatchers.IO) { copySaved(tree, written) }
                }
                export.value = ExportState.Done(
                    summary = summary(written),
                    path = path,
                    hash = written.hashes.firstOrNull()?.sha256.orEmpty(),
                    file = written.file,
                    files = written.files.ifEmpty { listOf(written.file) },
                    deleteOnClose = tree != null,
                )
            } catch (error: CancellationException) {
                export.value = ExportState.Idle
                throw error
            } catch (error: BrokenApkException) {
                export.value = ExportState.Failed(error.message ?: "Не сохранилось")
            } catch (error: Exception) {
                export.value = ExportState.Failed(error.message ?: "Не сохранилось")
            }
        }
    }

    private fun write(row: AppRow, directory: File, onProgress: (Stage, Long, Long) -> Unit): Written {
        val pm = getApplication<Application>().packageManager
        val info = pm.getApplicationInfo(row.packageName, 0)
        val base = File(info.sourceDir)
        val declared = info.splitSourceDirs?.map { File(it) }.orEmpty()
        val children = base.parentFile?.listFiles()?.toList().orEmpty()
        val obbDir = File(Environment.getExternalStorageDirectory(), "Android/obb/${row.packageName}")
        val obbs = if (obbDir.isDirectory) {
            obbDir.walk().maxDepth(2).filter { it.isFile && it.extension.equals("obb", ignoreCase = true) }.toList()
        } else {
            emptyList()
        }
        val pieces = preparePieces(base, declared, children, obbs)
        val meta = BundleMeta(row.packageName, row.label, row.versionName, row.versionCode)
        return ArchiveWriter.write(pieces, meta, directory, onProgress)
    }

    private var lastPublish = 0L

    private fun publish(stage: Stage, done: Long, total: Long, label: String) {
        val now = SystemClock.elapsedRealtime()
        if (done != total && now - lastPublish < 200) return
        lastPublish = now
        val fraction = if (total <= 0L) 0f else (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        val title = when (stage) {
            Stage.PREPARE -> "Читаю части"
            Stage.HASH -> "Считаю контрольную сумму"
            Stage.WRITE -> "Записываю"
            Stage.CHECK -> "Проверяю подпись"
        }
        export.value = ExportState.Running(title, label, fraction)
    }

    @Suppress("DEPRECATION")
    private fun copySaved(tree: Uri, written: Written): String {
        if (written.files.size <= 1) return copyToTree(tree, written.file)
        val context = getApplication<Application>()
        val root = DocumentFile.fromTreeUri(context, tree)
            ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Папка недоступна")
        val folder = root.createDirectory(written.file.parentFile?.name ?: written.file.name)
            ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Не удалось создать папку")
        for (file in written.files) {
            folder.findFile(file.name)?.delete()
            val doc = folder.createFile("application/octet-stream", file.name)
                ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Не удалось записать ${file.name}")
            context.contentResolver.openOutputStream(doc.uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Папка не приняла ${file.name}")
            val length = context.contentResolver.openAssetFileDescriptor(doc.uri, "r")?.use { it.length } ?: -1L
            if (length >= 0 && length != file.length()) {
                doc.delete()
                throw BrokenApkException(
                    ru.ivanivorontsov.tropa.extract.Fail.MISMATCH,
                    "Папка оборвала запись ${file.name}. Файл удалён.",
                )
            }
        }
        return folder.name ?: written.file.parentFile?.name ?: written.file.name
    }

    private fun copyToTree(tree: Uri, file: File): String {
        val context = getApplication<Application>()
        val root = DocumentFile.fromTreeUri(context, tree)
            ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Папка недоступна")
        root.findFile(file.name)?.delete()
        val doc = root.createFile("application/octet-stream", file.name)
            ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Не удалось создать файл в выбранной папке")
        context.contentResolver.openOutputStream(doc.uri)?.use { output ->
            FileInputStream(file).use { input -> input.copyTo(output) }
        } ?: throw BrokenApkException(ru.ivanivorontsov.tropa.extract.Fail.EMPTY, "Папка не приняла файл")
        val length = context.contentResolver.openAssetFileDescriptor(doc.uri, "r")?.use { it.length } ?: -1L
        if (length >= 0 && length != file.length()) {
            doc.delete()
            throw BrokenApkException(
                ru.ivanivorontsov.tropa.extract.Fail.MISMATCH,
                "Папка оборвала запись. Файл удалён, чтобы не оставлять сломанный APK.",
            )
        }
        return doc.name ?: file.name
    }

    private fun summary(written: Written): String {
        val signature = if (written.baseVerified) {
            "Подпись исходная, копия совпала байт в байт."
        } else {
            "Копия совпала байт в байт, но проверка подписи исходного файла не прошла."
        }
        return if (written.files.size > 1) {
            "Сохранены ${written.files.size} APK с исходной подписью. Установка из Тропы ставит их вместе, поэтому конфликта с уже установленным приложением нет."
        } else if (!written.bundle) {
            "Сохранён цельный APK. $signature"
        } else {
            "Сохранён APK и данные рядом с ним. $signature"
        }
    }

    @Suppress("DEPRECATION")
    private fun loadApps(): List<AppRow> {
        val pm = getApplication<Application>().packageManager
        val installed = pm.getInstalledApplications(0)
        return installed.mapNotNull { app ->
            try {
                row(pm, app)
            } catch (_: Exception) {
                null
            }
        }.sortedBy { it.label.lowercase() }
    }

    @Suppress("DEPRECATION")
    private fun row(pm: PackageManager, app: ApplicationInfo): AppRow {
        val info = pm.getPackageInfo(app.packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val base = File(app.sourceDir)
        val splits = app.splitSourceDirs?.toList().orEmpty()
        val extra = base.parentFile?.listFiles()?.any { file ->
            file.isFile && file.extension.equals("apk", ignoreCase = true) && file.absolutePath != base.absolutePath &&
                file.absolutePath !in splits
        } == true
        val obbDir = File(Environment.getExternalStorageDirectory(), "Android/obb/${app.packageName}")
        val obb = obbDir.isDirectory && obbDir.listFiles()?.any { it.isFile } == true
        var size = base.length()
        splits.forEach { size += File(it).length() }
        return AppRow(
            packageName = app.packageName,
            label = app.loadLabel(pm)?.toString().orEmpty().ifBlank { app.packageName },
            versionName = info.versionName ?: "",
            versionCode = versionCode,
            system = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
            split = splits.isNotEmpty() || extra,
            obb = obb,
            size = size,
        )
    }

    private fun prefs() = getApplication<Application>().getSharedPreferences(PlayerRuntime.PREFS, Application.MODE_PRIVATE)
}
