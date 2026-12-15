package ru.ivanivorontsov.tropa.ui

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes Б"
    val units = arrayOf("КБ", "МБ", "ГБ", "ТБ")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    val text = if (value >= 10) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
    return "$text ${units[unit]}"
}

fun formatTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0L)) / 1000
    val seconds = total % 60
    val minutes = (total / 60) % 60
    val hours = total / 3600
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

fun formatWhen(ms: Long): String {
    val formatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale("ru"))
    return formatter.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
}
