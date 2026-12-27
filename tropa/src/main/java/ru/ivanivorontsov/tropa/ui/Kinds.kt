package ru.ivanivorontsov.tropa.ui

import java.io.File

enum class Kind { DIR, AUDIO, VIDEO, IMAGE, TEXT, APK, OTHER }

fun kindOf(file: File): Kind {
    if (file.isDirectory) return Kind.DIR
    return when (file.extension.lowercase()) {
        "mp3", "flac", "wav", "m4a", "aac", "ogg", "opus", "wma" -> Kind.AUDIO
        "mp4", "mkv", "webm", "avi", "mov", "m4v", "3gp" -> Kind.VIDEO
        "jpg", "jpeg", "png", "webp", "gif", "heic", "bmp" -> Kind.IMAGE
        "txt", "log", "md", "json", "xml", "csv", "srt", "vtt" -> Kind.TEXT
        "apk", "apks", "xapk" -> Kind.APK
        else -> Kind.OTHER
    }
}

fun mimeOf(file: File): String = when (file.extension.lowercase()) {
    "apk" -> "application/vnd.android.package-archive"
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "mp3" -> "audio/mpeg"
    "flac" -> "audio/flac"
    "wav" -> "audio/wav"
    "m4a", "aac" -> "audio/mp4"
    "ogg", "opus" -> "audio/ogg"
    "mp4", "m4v" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "txt", "log", "md", "json", "xml", "csv" -> "text/plain"
    else -> "application/octet-stream"
}

fun playableSiblings(file: File, hidden: Boolean): List<File> {
    val kind = kindOf(file)
    if (kind != Kind.AUDIO && kind != Kind.VIDEO) return listOf(file)
    val parent = file.parentFile ?: return listOf(file)
    val group = parent.listFiles()
        ?.filter { child ->
            child.isFile && kindOf(child) == kind && (hidden || !child.name.startsWith("."))
        }
        ?.sortedBy { it.name.lowercase() }
        .orEmpty()
    return group.ifEmpty { listOf(file) }
}
