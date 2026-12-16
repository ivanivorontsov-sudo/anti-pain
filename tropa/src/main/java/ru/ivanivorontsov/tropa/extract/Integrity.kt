package ru.ivanivorontsov.tropa.extract

import com.android.apksig.ApkVerifier
import java.io.File
import java.util.zip.ZipFile

data class SignatureStatus(val verified: Boolean, val certs: List<String>, val error: String?)

object Signatures {
    fun verify(file: File): SignatureStatus {
        return try {
            val result = ApkVerifier.Builder(file).build().verify()
            if (!result.isVerified) {
                SignatureStatus(
                    verified = false,
                    certs = emptyList(),
                    error = result.errors.joinToString("; ") { it.toString() }.ifBlank { "подпись не сошлась" },
                )
            } else {
                SignatureStatus(
                    verified = true,
                    certs = result.signerCertificates.map { hex(sha256(it.encoded.inputStream())) },
                    error = null,
                )
            }
        } catch (error: Exception) {
            SignatureStatus(verified = false, certs = emptyList(), error = error.message ?: "подпись не читается")
        }
    }
}

enum class Verdict { WHOLE, NEEDS_SPLITS, SPLIT_PIECE, SIGNATURE_BROKEN, UNREADABLE }

data class ApkHealth(val verdict: Verdict, val detail: String, val certs: List<String>)

fun manifestNeedsSplits(file: File): Boolean {
    return try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("AndroidManifest.xml") ?: return false
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            containsToken(bytes, "requiredSplitTypes")
        }
    } catch (_: Exception) {
        false
    }
}

fun inspectApk(file: File): ApkHealth {
    val entries = try {
        ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.toList() }
    } catch (_: Exception) {
        return ApkHealth(Verdict.UNREADABLE, "Файл не открывается как APK.", emptyList())
    }
    if (entries.none { it == "AndroidManifest.xml" }) {
        return ApkHealth(Verdict.UNREADABLE, "В архиве нет манифеста Android.", emptyList())
    }
    val signature = Signatures.verify(file)
    if (!signature.verified) {
        return ApkHealth(
            Verdict.SIGNATURE_BROKEN,
            "Подпись повреждена. Так бывает, если APK перепаковали или оборвали при копировании.",
            emptyList(),
        )
    }
    if (manifestNeedsSplits(file)) {
        return ApkHealth(
            Verdict.NEEDS_SPLITS,
            "Подпись цела, но это только основа split-приложения. Без остальных частей он не установится.",
            signature.certs,
        )
    }
    val hasDex = entries.any { it.matches(Regex("""classes\d*\.dex""")) }
    val hasLib = entries.any { it.startsWith("lib/") && it.endsWith(".so") }
    if (!hasDex && !hasLib) {
        return ApkHealth(
            Verdict.SPLIT_PIECE,
            "Подпись цела, но это похоже на отдельный кусок, а не на полный APK.",
            signature.certs,
        )
    }
    return ApkHealth(Verdict.WHOLE, "Подпись цела. Файл похож на цельный APK.", signature.certs)
}

data class BundleHealth(val ok: Boolean, val message: String, val apkNames: List<String>)

fun inspectBundle(file: File): BundleHealth {
    return try {
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence()
                .map { it.name }
                .filter { isSafeEntry(it) && it.endsWith(".apk", ignoreCase = true) }
                .toList()
            if (names.isEmpty()) return BundleHealth(false, "В архиве нет APK.", emptyList())
            val certs = mutableListOf<Set<String>>()
            var broken = false
            for (name in names) {
                val temp = File.createTempFile("tropa-part", ".apk")
                try {
                    zip.getInputStream(zip.getEntry(name)).use { input ->
                        temp.outputStream().use { output -> input.copyTo(output) }
                    }
                    val signature = Signatures.verify(temp)
                    if (!signature.verified) broken = true else certs += signature.certs.toSet()
                } finally {
                    temp.delete()
                }
            }
            when {
                broken -> BundleHealth(false, "Подпись одной из частей повреждена.", names)
                certs.distinct().size > 1 -> BundleHealth(false, "Части подписаны разными сертификатами.", names)
                names.none { it.substringAfterLast('/') == "base.apk" } && names.size != 1 ->
                    BundleHealth(false, "В комплекте нет base.apk.", names)
                else -> BundleHealth(true, "Комплект целый: ${names.size} шт., подпись совпадает.", names)
            }
        }
    } catch (_: Exception) {
        BundleHealth(false, "Архив не читается.", emptyList())
    }
}
