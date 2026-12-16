package ru.ivanivorontsov.tropa.extract

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.CRC32

internal data class Digests(val crc: Long, val sha256: ByteArray, val size: Long)

internal fun digestFile(file: File, check: () -> Unit, onBytes: (Long) -> Unit): Digests {
    val crc = CRC32()
    val sha = MessageDigest.getInstance("SHA-256")
    var done = 0L
    FileInputStream(file).use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            check()
            val read = input.read(buffer)
            if (read < 0) break
            crc.update(buffer, 0, read)
            sha.update(buffer, 0, read)
            done += read
            onBytes(done)
        }
    }
    if (done != file.length()) {
        throw BrokenApkException(Fail.MISMATCH, "Исходный файл прочитался не целиком. Запись остановлена.")
    }
    return Digests(crc.value, sha.digest(), done)
}

internal fun sha256(file: File): ByteArray = sha256(FileInputStream(file))

internal fun sha256(input: InputStream): ByteArray {
    input.use { source ->
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            sha.update(buffer, 0, read)
        }
        return sha.digest()
    }
}

internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

internal fun containsToken(haystack: ByteArray, needle: String): Boolean {
    return containsBytes(haystack, needle.toByteArray(Charsets.UTF_8)) ||
        containsBytes(haystack, needle.toByteArray(Charsets.UTF_16LE))
}

private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
    if (needle.isEmpty() || haystack.size < needle.size) return false
    outer@ for (start in 0..haystack.size - needle.size) {
        for (index in needle.indices) {
            if (haystack[start + index] != needle[index]) continue@outer
        }
        return true
    }
    return false
}

internal fun copyFile(source: File, dest: File, check: () -> Unit, onBytes: (Long) -> Unit): ByteArray {
    val sha = MessageDigest.getInstance("SHA-256")
    var done = 0L
    FileInputStream(source).use { input ->
        FileOutputStream(dest).use { output ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                check()
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                sha.update(buffer, 0, read)
                done += read
                onBytes(done)
            }
            output.fd.sync()
        }
    }
    if (done != source.length() || dest.length() != source.length()) {
        throw BrokenApkException(
            Fail.MISMATCH,
            "Копия оборвалась. Файл удалён, чтобы не оставлять сломанный APK.",
        )
    }
    return sha.digest()
}

internal fun jsonString(value: String): String = buildString {
    append('"')
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
        }
    }
    append('"')
}
