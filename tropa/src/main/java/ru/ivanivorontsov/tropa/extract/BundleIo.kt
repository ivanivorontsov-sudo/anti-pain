package ru.ivanivorontsov.tropa.extract

import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipFile

fun extractApks(archive: File, destDir: File, check: () -> Unit = {}): List<File> {
    if (!destDir.isDirectory && !destDir.mkdirs()) {
        throw BrokenApkException(Fail.EMPTY, "Нет места для временных файлов установки")
    }
    val written = mutableListOf<File>()
    try {
        ZipFile(archive).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) && isSafeEntry(it.name) }
                .toList()
            if (entries.isEmpty()) {
                throw BrokenApkException(Fail.NO_BASE, "В архиве нет APK")
            }
            for (entry in entries) {
                check()
                val name = safeEntryName(entry.name.substringAfterLast('/'))
                val dest = uniqueFile(destDir, name)
                zip.getInputStream(entry).use { input ->
                    FileOutputStream(dest).use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        var total = 0L
                        while (true) {
                            check()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            total += read
                        }
                        output.fd.sync()
                        if (entry.size >= 0 && total != entry.size) {
                            throw BrokenApkException(
                                Fail.MISMATCH,
                                "Часть ${entry.name} прочиталась не целиком.",
                            )
                        }
                    }
                }
                written += dest
            }
        }
        return written
    } catch (error: Throwable) {
        written.forEach { it.delete() }
        throw error
    }
}

fun packageNameIn(archive: File): String? {
    return try {
        ZipFile(archive).use { zip ->
            val entry = zip.getEntry("tropa.json") ?: return null
            val text = zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8)
            val match = Regex(""""packageName"\s*:\s*"((?:\\.|[^"])*)"""").find(text) ?: return null
            unescapeJson(match.groupValues[1])
        }
    } catch (_: Exception) {
        null
    }
}

private fun unescapeJson(value: String): String = buildString {
    var index = 0
    while (index < value.length) {
        val ch = value[index]
        if (ch == '\\' && index + 1 < value.length) {
            when (val next = value[index + 1]) {
                '\\', '"' -> {
                    append(next)
                    index += 2
                }
                'n' -> {
                    append('\n')
                    index += 2
                }
                else -> {
                    append(next)
                    index += 2
                }
            }
        } else {
            append(ch)
            index++
        }
    }
}
