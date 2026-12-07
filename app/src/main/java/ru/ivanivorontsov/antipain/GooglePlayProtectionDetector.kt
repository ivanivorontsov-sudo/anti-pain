package ru.ivanivorontsov.antipain

import java.io.File
import java.util.zip.ZipFile

/**
 * Detects a known Google Play automatic-protection runtime. We do not modify
 * or disable it; protected apps must be installed unchanged in a native profile.
 */
internal object GooglePlayProtectionDetector {
    private val protectedLibraries = setOf("libpairipcore.so", "libpairpcore.so")

    fun findMarker(apkPaths: Iterable<String>): String? {
        for (path in apkPaths) {
            val file = File(path)
            if (!file.isFile) continue
            try {
                ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement().name
                        if (entry.substringAfterLast('/').lowercase() in protectedLibraries) {
                            return entry
                        }
                    }
                }
            } catch (_: Exception) {
                // Let the normal APK parser report unreadable files.
            }
        }
        return null
    }
}

internal class GooglePlayProtectedAppException(
    val marker: String,
) : IllegalStateException("Google Play protection detected: $marker")
