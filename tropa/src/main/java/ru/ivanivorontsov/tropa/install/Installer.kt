package ru.ivanivorontsov.tropa.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import ru.ivanivorontsov.tropa.extract.BrokenApkException
import ru.ivanivorontsov.tropa.extract.extractApks
import ru.ivanivorontsov.tropa.extract.inspectBundle
import ru.ivanivorontsov.tropa.extract.isSafeEntry
import ru.ivanivorontsov.tropa.extract.packageNameIn
import ru.ivanivorontsov.tropa.extract.safeEntryName
import ru.ivanivorontsov.tropa.ui.UiBus
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

object Installer {
    fun install(context: Context, file: File, force: Boolean = false) {
        if (!ensurePermission(context)) return
        val group = originalSplitSet(file)
        if (group.size > 1) {
            sessionInstall(context, group)
            return
        }
        when (file.extension.lowercase()) {
            "apks", "xapk" -> installBundle(context, file, force)
            "apk" -> viewInstall(context, file)
            else -> UiBus.messages.tryEmit("Это не установочный файл")
        }
    }

    fun installAll(context: Context, files: List<File>) {
        if (!ensurePermission(context)) return
        val apks = files.filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
        when {
            apks.size > 1 -> sessionInstall(context, apks)
            apks.size == 1 -> viewInstall(context, apks.first())
            else -> UiBus.messages.tryEmit("Нет APK для установки")
        }
    }

    private fun originalSplitSet(file: File): List<File> {
        val parent = file.parentFile ?: return listOf(file)
        val apks = parent.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".apk", ignoreCase = true) && it.length() > 0 }
            ?.sortedBy { it.name }
            .orEmpty()
        if (apks.none { it.name == "base.apk" } || apks.none { it.name.startsWith("split_") }) return listOf(file)
        return apks
    }

    fun viewInstall(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newRawUri("", uri)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            UiBus.messages.tryEmit("Системный установщик не открылся")
        }
    }

    private fun installBundle(context: Context, file: File, force: Boolean) {
        val health = inspectBundle(file)
        if (!health.ok && !force) {
            UiBus.messages.tryEmit(health.message)
            return
        }
        val cache = File(context.cacheDir, "install-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val obbNote = restoreObbs(context, file)
            val apks = extractApks(file, cache)
            if (apks.isEmpty()) {
                UiBus.messages.tryEmit("В комплекте нет APK")
                return
            }
            sessionInstall(context, apks)
            if (obbNote != null) UiBus.messages.tryEmit(obbNote)
        } catch (error: BrokenApkException) {
            UiBus.messages.tryEmit(error.message ?: "Комплект повреждён")
        } catch (error: Exception) {
            UiBus.messages.tryEmit(error.message ?: "Не удалось поставить комплект")
        } finally {
            cache.deleteRecursively()
        }
    }

    private fun sessionInstall(context: Context, apks: List<File>) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apks.sumOf { it.length() })
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            try {
                for (apk in apks) {
                    session.openWrite(apk.name, 0, apk.length()).use { output ->
                        apk.inputStream().use { input -> input.copyTo(output) }
                        session.fsync(output)
                    }
                }
                val callback = Intent(context, InstallResultReceiver::class.java).apply {
                    action = ACTION
                    putExtra(EXTRA_ID, id)
                }
                val flags = if (Build.VERSION.SDK_INT >= 31) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val pending = PendingIntent.getBroadcast(context, id, callback, flags)
                session.commit(pending.intentSender)
            } catch (error: Exception) {
                session.abandon()
                throw error
            }
        }
    }

    private fun restoreObbs(context: Context, archive: File): String? {
        val packageName = packageNameIn(archive) ?: return null
        val destDir = File(android.os.Environment.getExternalStorageDirectory(), "Android/obb/$packageName")
        var failed = false
        var found = false
        ZipFile(archive).use { zip ->
            val entries = zip.entries().asSequence().filter { entry ->
                !entry.isDirectory &&
                    entry.name.startsWith("obb/") &&
                    entry.name.endsWith(".obb", ignoreCase = true) &&
                    isSafeEntry(entry.name)
            }.toList()
            if (entries.isEmpty()) return null
            found = true
            if (!destDir.exists() && !destDir.mkdirs()) {
                return "Данные OBB остались внутри архива: нет доступа к Android/obb"
            }
            for (entry in entries) {
                val dest = File(destDir, safeEntryName(entry.name.substringAfterLast('/')))
                try {
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(dest).use { output -> input.copyTo(output) }
                    }
                    if (entry.size >= 0 && dest.length() != entry.size) {
                        dest.delete()
                        failed = true
                    }
                } catch (_: Exception) {
                    failed = true
                }
            }
        }
        return if (found && failed) "Часть данных OBB не записалась" else null
    }

    private fun ensurePermission(context: Context): Boolean {
        if (context.packageManager.canRequestPackageInstalls()) return true
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        UiBus.messages.tryEmit("Разрешите установку из этого источника и повторите")
        return false
    }

    const val ACTION = "ru.ivanivorontsov.tropa.INSTALL_RESULT"
    const val EXTRA_ID = "id"
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirm)
            }
            return
        }
        val message = when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Установлено"
            else -> failureText(intent)
        }
        UiBus.messages.tryEmit(message)
        Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
    }

    private fun failureText(intent: Intent): String {
        val raw = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        return when {
            raw.contains("MISSING_SPLIT", ignoreCase = true) ->
                "Не хватает частей приложения"
            raw.contains("VERSION_DOWNGRADE", ignoreCase = true) ->
                "На телефоне уже более новая версия"
            raw.contains("UPDATE_INCOMPATIBLE", ignoreCase = true) ->
                "Подпись не совпала с установленной версией. Удалите её и поставьте ещё раз"
            raw.contains("INSUFFICIENT_STORAGE", ignoreCase = true) ->
                "Не хватает места"
            raw.isBlank() -> "Не удалось установить"
            else -> "Не удалось установить: $raw"
        }
    }
}
