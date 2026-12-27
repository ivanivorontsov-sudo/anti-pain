package ru.ivanivorontsov.tropa.extract

import java.io.File

enum class Fail {
    NO_BASE,
    INCOMPLETE,
    UNREADABLE,
    MISMATCH,
    SIGNATURE,
    CERTS_DIFFER,
    EMPTY,
}

class BrokenApkException(val fail: Fail, message: String) : Exception(message)

enum class Role { BASE, SPLIT, OBB }

data class Piece(
    val name: String,
    val file: File,
    val role: Role,
)

data class BundleMeta(
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
)

sealed interface SavePlan {
    data class Single(val piece: Piece) : SavePlan
    data class Bundle(val pieces: List<Piece>) : SavePlan
}

enum class Stage { PREPARE, HASH, WRITE, CHECK }

data class NamedHash(val name: String, val sha256: String)

data class Written(
    val file: File,
    val bundle: Boolean,
    val partCount: Int,
    val baseVerified: Boolean,
    val hashes: List<NamedHash>,
    val resigned: Boolean = false,
    val files: List<File> = emptyList(),
)

data class ApkSigningKey(
    val privateKey: java.security.PrivateKey,
    val certificates: List<java.security.cert.X509Certificate>,
)

fun sameFile(a: File, b: File): Boolean {
    return runCatching { a.canonicalPath == b.canonicalPath }.getOrDefault(a.absolutePath == b.absolutePath)
}

fun safeEntryName(name: String): String {
    val base = name.substringAfterLast('/').substringAfterLast('\\')
    if (base.isBlank() || base == "." || base == ".." || base.contains("..")) {
        throw BrokenApkException(Fail.EMPTY, "Некорректное имя части приложения")
    }
    return base
}

fun isSafeEntry(name: String): Boolean {
    if (name.isBlank() || name.startsWith("/") || name.contains('\\') || name.contains("..")) return false
    return true
}

/**
 * PackageManager is the source of truth. Extra APKs that sit next to the
 * install are kept only when they carry the same certificate: a foreign file
 * in that directory must not get mixed into the set, and a declared split
 * must not be dropped just because a directory listing missed it.
 */
fun authoritativeSet(base: File, declared: List<File>, directoryApks: List<File>): List<File> {
    val required = (listOf(base) + declared).distinctBy { pathOf(it) }
    val requiredPaths = required.map { pathOf(it) }.toSet()
    val baseCerts = Signatures.verify(base).certs.toSet()
    val extras = directoryApks
        .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
        .filter { pathOf(it) !in requiredPaths }
        .filter { file ->
            baseCerts.isNotEmpty() && Signatures.verify(file).certs.toSet() == baseCerts
        }
    return required + extras
}

fun preparePieces(
    base: File,
    declaredSplits: List<File>,
    directoryChildren: List<File>,
    obbFiles: List<File>,
): List<Piece> {
    val apks = authoritativeSet(base, declaredSplits, directoryChildren)
    val raw = apks.map { file ->
        val role = if (sameFile(file, base)) Role.BASE else Role.SPLIT
        Piece(name = file.name, file = file, role = role)
    } + obbFiles.filter { it.isFile }.map { file ->
        Piece(name = file.name, file = file, role = Role.OBB)
    }
    return entryNames(raw)
}

fun entryNames(pieces: List<Piece>): List<Piece> {
    val used = mutableSetOf<String>()
    return pieces.map { piece ->
        val raw = when (piece.role) {
            Role.BASE -> "base.apk"
            Role.SPLIT -> {
                val name = safeEntryName(piece.file.name)
                if (name.equals("base.apk", ignoreCase = true)) "split.apk" else name
            }
            Role.OBB -> "obb/" + safeEntryName(piece.file.name)
        }
        var name = raw
        var index = 2
        while (!used.add(name)) {
            val dot = raw.lastIndexOf('.')
            name = if (dot > 0) {
                raw.substring(0, dot) + "-$index" + raw.substring(dot)
            } else {
                "$raw-$index"
            }
            index++
        }
        piece.copy(name = name)
    }
}

fun savePlan(pieces: List<Piece>): SavePlan {
    val bases = pieces.filter { it.role == Role.BASE }
    if (bases.size != 1) {
        throw BrokenApkException(Fail.NO_BASE, "В комплекте нет основного APK")
    }
    val bundled = pieces.any { it.role != Role.BASE }
    return if (bundled) SavePlan.Bundle(pieces) else SavePlan.Single(bases.single())
}

fun stem(label: String, versionName: String): String {
    val raw = buildString {
        append(label.trim())
        if (versionName.isNotBlank()) {
            if (isNotEmpty()) append(' ')
            append(versionName.trim())
        }
    }
    val cleaned = buildString {
        for (ch in raw) {
            when {
                ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-' ||
                    ch == '(' || ch == ')' || ch == ' ' -> append(ch)
                else -> append(' ')
            }
        }
    }.replace(Regex(" +"), " ").trim().trim('.', ' ')
    return cleaned.ifBlank { "app" }.take(80).trim()
}

fun outputName(label: String, versionName: String, bundle: Boolean): String {
    return stem(label, versionName) + if (bundle) ".apks" else ".apk"
}

fun uniqueDirectory(parent: File, name: String): File {
    var directory = File(parent, name)
    var index = 1
    while (directory.exists()) {
        index++
        directory = File(parent, "$name ($index)")
    }
    return directory
}

fun uniqueFile(dir: File, name: String): File {
    val dot = name.lastIndexOf('.')
    val fileStem = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var file = File(dir, name)
    var index = 1
    while (file.exists()) {
        index++
        file = File(dir, "$fileStem ($index)$ext")
    }
    return file
}

private fun pathOf(file: File): String {
    return runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}
