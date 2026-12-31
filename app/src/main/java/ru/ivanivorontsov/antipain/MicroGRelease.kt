package ru.ivanivorontsov.antipain

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class ReleaseAsset(val name: String, val url: String, val sha256: String?, val size: Long)

data class MicroGBundle(val version: String, val services: ReleaseAsset, val companion: ReleaseAsset)

object MicroGRelease {
    const val GMS_PACKAGE = "com.google.android.gms"
    const val COMPANION_PACKAGE = "com.android.vending"
    const val FAKE_SIGNATURE_PERMISSION = "android.permission.FAKE_PACKAGE_SIGNATURE"
    const val SETTINGS_ACTIVITY = "org.microg.gms.ui.MainSettingsActivity"
    const val SETTINGS_ALIAS = "org.microg.gms.ui.SettingsActivity"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/microg/GmsCore/releases/latest"

    private val servicesPattern = Regex("^com\\.google\\.android\\.gms-(\\d+)\\.apk$")
    private val companionPattern = Regex("^com\\.android\\.vending-(\\d+)\\.apk$")
    private val hexPattern = Regex("^[0-9a-f]{64}$")

    fun parseDigest(digest: String?): String? {
        val value = digest?.trim()?.lowercase() ?: return null
        val hex = value.removePrefix("sha256:")
        return if (hexPattern.matches(hex)) hex else null
    }

    fun select(tag: String, assets: List<ReleaseAsset>): MicroGBundle? {
        fun pick(pattern: Regex): ReleaseAsset? = assets
            .filter { pattern.matches(it.name) && it.sha256 != null && it.url.startsWith("https://") }
            .maxByOrNull { pattern.find(it.name)!!.groupValues[1].toLong() }
        val services = pick(servicesPattern) ?: return null
        val companion = pick(companionPattern) ?: return null
        return MicroGBundle(tag, services, companion)
    }

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun sha256(file: File): String = file.inputStream().use { sha256(it) }

    fun matches(file: File, expected: String): Boolean =
        file.isFile && file.length() > 0 && sha256(file).equals(expected, ignoreCase = true)
}
