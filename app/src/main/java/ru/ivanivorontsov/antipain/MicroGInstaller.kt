package ru.ivanivorontsov.antipain

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import org.json.JSONObject
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.fake.frameworks.BActivityManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class MicroGInstaller(private val context: Context) {
    private val cacheDir = File(context.filesDir, "microg").apply { mkdirs() }

    fun fetchLatest(): MicroGBundle {
        val json = JSONObject(httpGet(MicroGRelease.LATEST_RELEASE_API))
        val tag = json.optString("tag_name")
        val array = json.optJSONArray("assets") ?: error("microG release has no assets")
        val assets = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            ReleaseAsset(
                name = item.optString("name"),
                url = item.optString("browser_download_url"),
                sha256 = MicroGRelease.parseDigest(item.optString("digest", "")),
                size = item.optLong("size"),
            )
        }
        return MicroGRelease.select(tag, assets)
            ?: error("microG release $tag does not contain verified Services and Companion APK files")
    }

    fun download(asset: ReleaseAsset, progress: (String) -> Unit): File {
        val expected = asset.sha256 ?: error("No SHA-256 for ${asset.name}")
        val target = File(cacheDir, asset.name)
        if (MicroGRelease.matches(target, expected)) return target
        val partial = File(cacheDir, asset.name + ".part")
        partial.delete()
        progress(asset.name)
        val connection = open(asset.url)
        try {
            connection.inputStream.use { input ->
                partial.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
        } finally {
            connection.disconnect()
        }
        check(MicroGRelease.matches(partial, expected)) {
            partial.delete()
            "SHA-256 mismatch for ${asset.name}"
        }
        target.delete()
        check(partial.renameTo(target)) { "Could not store ${asset.name}" }
        return target
    }

    fun verifyPackage(file: File, expectedPackage: String) {
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        check(info?.packageName == expectedPackage) {
            "${file.name} is not a valid $expectedPackage APK"
        }
    }

    fun install(profile: Int, progress: (String) -> Unit): MicroGBundle {
        val bundle = fetchLatest()
        val services = download(bundle.services, progress)
        val companion = download(bundle.companion, progress)
        verifyPackage(services, MicroGRelease.GMS_PACKAGE)
        verifyPackage(companion, MicroGRelease.COMPANION_PACKAGE)
        val core = BlackBoxCore.get()
        runCatching { if (core.isInstallGms(profile)) core.uninstallGms(profile) }
        for (pkg in listOf(MicroGRelease.GMS_PACKAGE, MicroGRelease.COMPANION_PACKAGE, "com.google.android.gsf")) {
            if (core.isInstalled(pkg, profile)) core.uninstallPackageAsUser(pkg, profile)
        }
        for ((file, pkg) in listOf(services to MicroGRelease.GMS_PACKAGE, companion to MicroGRelease.COMPANION_PACKAGE)) {
            progress(pkg)
            val result = core.installPackageAsUser(file, profile)
            check(result.success && core.isInstalled(pkg, profile)) {
                result.msg?.takeIf { it.isNotBlank() } ?: "Could not install $pkg"
            }
        }
        return bundle
    }

    private fun open(url: String): HttpURLConnection {
        var current = URL(url)
        repeat(5) {
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "CloneStudio")
            connection.setRequestProperty("Accept", "application/octet-stream, application/vnd.github+json")
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location") ?: error("Redirect without location")
                connection.disconnect()
                current = URL(current, location)
                check(current.protocol == "https") { "Insecure redirect" }
            } else {
                check(code == 200) { "HTTP $code for $current" }
                return connection
            }
        }
        error("Too many redirects for $url")
    }

    private fun httpGet(url: String): String {
        val connection = open(url)
        return try {
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        fun isInstalled(profile: Int): Boolean = runCatching {
            val info = BlackBoxCore.getBPackageManager().getPackageInfo(
                MicroGRelease.GMS_PACKAGE,
                android.content.pm.PackageManager.GET_PERMISSIONS,
                profile,
            )
            info?.requestedPermissions?.contains(MicroGRelease.FAKE_SIGNATURE_PERMISSION) == true
        }.getOrDefault(false)

        /**
         * Opens microG Settings inside the virtual space. Returns false if no
         * settings screen could be resolved, so the UI can tell the user.
         */
        fun openSettings(profile: Int): Boolean {
            val core = BlackBoxCore.get()
            val pm = BlackBoxCore.getBPackageManager()
            val candidates = listOf(
                Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName(MicroGRelease.GMS_PACKAGE, MicroGRelease.SETTINGS_ACTIVITY)),
                Intent(Intent.ACTION_MAIN)
                    .setComponent(ComponentName(MicroGRelease.GMS_PACKAGE, MicroGRelease.SETTINGS_ALIAS)),
                Intent("org.microg.gms.settings.GCM_SETTINGS").setPackage(MicroGRelease.GMS_PACKAGE),
                Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(MicroGRelease.GMS_PACKAGE),
            )
            for (candidate in candidates) {
                val intent = Intent(candidate).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val resolved = runCatching { pm.resolveActivity(intent, 0, null, profile) }.getOrNull()
                if (resolved?.activityInfo == null) continue
                val started = runCatching {
                    core.startActivity(intent, profile)
                    true
                }.getOrDefault(false)
                if (started) return true
            }
            val launch = runCatching { pm.getLaunchIntentForPackage(MicroGRelease.GMS_PACKAGE, profile) }.getOrNull()
            if (launch != null) {
                return runCatching {
                    core.startActivity(launch, profile)
                    true
                }.getOrDefault(false)
            }
            return false
        }

        /** Starts microG push connection (McsService) so guest apps can receive FCM messages. */
        fun startPushService(profile: Int) {
            if (!isInstalled(profile)) return
            runCatching {
                val intent = Intent().setComponent(
                    ComponentName(MicroGRelease.GMS_PACKAGE, "org.microg.gms.gcm.McsService"),
                )
                BActivityManager.get().startService(intent, null, false, profile)
            }
        }
    }
}
