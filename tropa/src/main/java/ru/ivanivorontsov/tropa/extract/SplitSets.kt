package ru.ivanivorontsov.tropa.extract

import java.io.File
import java.util.zip.ZipFile

/** One APK that may be the base or a split of an installed app. */
data class ApkPart(
    val file: File,
    val packageName: String?,
    val versionCode: Long?,
    val versionName: String?,
    val splitName: String?,
    val requiredSplitTypes: String?,
    val label: String?,
    val certs: List<String>,
    val verified: Boolean,
)

/** Parts that share a package, version and certificate. */
data class AppSet(
    val packageName: String,
    val versionCode: Long,
    val versionName: String,
    val label: String?,
    val certs: List<String>,
    val requiredSplitTypes: String?,
    val parts: List<ApkPart>,
) {
    fun duplicateSplitNames(): Boolean {
        val names = parts.map { it.splitName.orEmpty() }
        return names.size != names.toSet().size
    }
}

data class SplitCatalog(val apps: List<AppSet>, val loose: List<ApkPart>)

data class CollectedParts(val files: List<File>, val truncated: Boolean)

private const val MAX_PARTS = 200

fun isSplitArchive(file: File): Boolean {
    return when (file.extension.lowercase()) {
        "apks", "xapk", "zip" -> true
        else -> false
    }
}

fun readApkPart(file: File): ApkPart {
    val signature = Signatures.verify(file)
    val facts = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return loose(file, signature)
            readManifestFacts(zip.getInputStream(entry).use { it.readBytes() })
        }
    } catch (_: Exception) {
        null
    }
    if (facts == null) return loose(file, signature)
    return ApkPart(
        file = file,
        packageName = facts.packageName,
        versionCode = facts.versionCode,
        versionName = facts.versionName,
        splitName = facts.splitName?.ifBlank { null },
        requiredSplitTypes = facts.requiredSplitTypes?.ifBlank { null },
        label = facts.label?.ifBlank { null },
        certs = signature.certs,
        verified = signature.verified,
    )
}

fun catalog(parts: List<ApkPart>): SplitCatalog {
    val loose = mutableListOf<ApkPart>()
    val grouped = linkedMapOf<String, MutableList<ApkPart>>()
    for (part in parts) {
        val packageName = part.packageName
        if (!part.verified || packageName.isNullOrBlank()) {
            loose += part
            continue
        }
        val key = packageName + "\u0000" + (part.versionCode ?: -1L) + "\u0000" + part.certs.sorted().joinToString(",")
        grouped.getOrPut(key) { mutableListOf() }.add(part)
    }
    val apps = grouped.values.map { list ->
        val base = list.firstOrNull { it.splitName.isNullOrBlank() } ?: list.first()
        AppSet(
            packageName = base.packageName.orEmpty(),
            versionCode = base.versionCode ?: -1L,
            versionName = list.firstNotNullOfOrNull { it.versionName }.orEmpty(),
            label = list.firstNotNullOfOrNull { it.label },
            certs = base.certs,
            requiredSplitTypes = list.firstNotNullOfOrNull { it.requiredSplitTypes },
            parts = list.sortedWith(compareBy<ApkPart>({ !it.splitName.isNullOrBlank() }, { it.file.name.lowercase() })),
        )
    }.sortedBy { (it.label ?: it.packageName).lowercase() }
    return SplitCatalog(apps, loose)
}

/**
 * APKs from a folder (and the folders directly inside it) or from an
 * `.apks` / `.xapk` / `.zip`. Archives are unpacked into [scratch].
 */
fun collectParts(sources: List<File>, scratch: File): CollectedParts {
    if (!scratch.isDirectory && !scratch.mkdirs()) {
        return CollectedParts(emptyList(), false)
    }
    val out = mutableListOf<File>()
    var archives = 0
    var truncated = false
    fun room(): Boolean {
        if (out.size < MAX_PARTS) return true
        truncated = true
        return false
    }
    fun takeApk(file: File) {
        if (!room()) return
        if (file.isFile && file.extension.equals("apk", ignoreCase = true) && file.length() > 0) out += file
    }
    fun takeArchive(file: File) {
        if (!room()) return
        if (!file.isFile || !isSplitArchive(file)) return
        val dest = File(scratch, "archive-${archives++}")
        try {
            val extracted = extractApks(file, dest)
            for (apk in extracted) {
                if (!room()) break
                out += apk
            }
        } catch (_: BrokenApkException) {
            dest.deleteRecursively()
        }
    }
    fun takeDir(dir: File, nested: Boolean) {
        val children = dir.listFiles()?.filter { !it.name.startsWith(".") }.orEmpty()
        for (child in children) {
            takeApk(child)
            takeArchive(child)
        }
        if (!nested) {
            for (child in children) {
                if (child.isDirectory) takeDir(child, nested = true)
            }
        }
    }
    for (source in sources) {
        when {
            source.isDirectory -> takeDir(source, nested = false)
            isSplitArchive(source) -> takeArchive(source)
            else -> takeApk(source)
        }
        if (truncated) break
    }
    val distinct = out.distinctBy { pathOf(it) }
    return CollectedParts(distinct.take(MAX_PARTS), truncated || distinct.size > MAX_PARTS)
}

fun sessionEntryNames(files: List<File>): List<String> {
    val used = mutableSetOf<String>()
    return files.map { file ->
        val raw = file.name.substringAfterLast('/').ifBlank { "part.apk" }
        var name = raw
        var index = 2
        while (!used.add(name)) {
            val dot = raw.lastIndexOf('.')
            name = if (dot > 0) raw.substring(0, dot) + "-$index" + raw.substring(dot) else "$raw-$index"
            index++
        }
        name
    }
}

private fun loose(file: File, signature: SignatureStatus) = ApkPart(
    file = file,
    packageName = null,
    versionCode = null,
    versionName = null,
    splitName = null,
    requiredSplitTypes = null,
    label = null,
    certs = signature.certs,
    verified = signature.verified,
)

private fun pathOf(file: File): String {
    return runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
}
