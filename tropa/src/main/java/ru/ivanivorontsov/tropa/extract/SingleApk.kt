package ru.ivanivorontsov.tropa.extract

import com.android.apksig.ApkSigner
import com.reandroid.apk.ApkBundle
import com.reandroid.apk.ApkModule
import com.reandroid.app.AndroidManifest
import com.reandroid.archive.ZipEntryMap
import java.io.File

/**
 * Split APKs are not a normal install file. Android's package installer only
 * opens one `.apk`. Config splits (cpu, screen, language) have to be merged
 * into that one file, the split flags removed from the manifest, native
 * libraries left uncompressed and 16 KB aligned, then the result signed again.
 * The original signature cannot survive a merge, so the new file is signed
 * with this app's own key.
 */
internal fun assembleSingleApk(
    pieces: List<Piece>,
    meta: BundleMeta,
    destDir: File,
    signingKey: ApkSigningKey,
    onProgress: (Stage, Long, Long) -> Unit,
    check: () -> Unit,
): Written {
    val apks = pieces.filter { it.role != Role.OBB }
    val obbs = pieces.filter { it.role == Role.OBB }
    val work = File(destDir, ".tropa-merge").apply {
        deleteRecursively()
        mkdirs()
    }
    val unsigned = File(work, "unsigned.apk")
    val signedPart = File(work, "signed.apk")
    try {
        check()
        onProgress(Stage.PREPARE, 0, 1)
        for (piece in apks) {
            val copy = File(work, piece.name)
            copyFile(piece.file, copy, check) {}
        }
        onProgress(Stage.WRITE, 0, 1)
        val bundle = ApkBundle()
        val merged = try {
            bundle.loadApkDirectory(work)
            openedMerge(bundle)
        } catch (error: BrokenApkException) {
            bundle.close()
            throw error
        } catch (error: Exception) {
            bundle.close()
            throw BrokenApkException(
                Fail.INCOMPLETE,
                "Не удалось собрать один APK из частей: ${error.message ?: "ошибка сборки"}",
            )
        }
        try {
            merged.writeApk(unsigned)
        } finally {
            merged.close()
            bundle.close()
        }
        check()
        onProgress(Stage.CHECK, 0, 1)
        signStandalone(unsigned, signedPart, signingKey)
        if (!Signatures.verify(signedPart).verified) {
            throw BrokenApkException(Fail.SIGNATURE, "Собранный APK не проходит проверку подписи. Файл не сохранён.")
        }
        if (manifestStillRequiresSplits(signedPart)) {
            throw BrokenApkException(
                Fail.INCOMPLETE,
                "После сборки в манифесте остались обязательные части. Такой APK не устанавливается, поэтому он не сохранён.",
            )
        }
        val dest = uniqueFile(destDir, outputName(meta.label, meta.versionName, bundle = false))
        if (!signedPart.renameTo(dest)) {
            signedPart.copyTo(dest, overwrite = true)
        }
        copyExpansionFiles(obbs, dest.parentFile ?: destDir, check)
        return Written(
            file = dest,
            bundle = true,
            partCount = apks.size,
            baseVerified = true,
            hashes = listOf(NamedHash(dest.name, hex(sha256(dest)))),
            resigned = true,
        )
    } catch (error: BrokenApkException) {
        throw error
    } finally {
        work.deleteRecursively()
    }
}

internal fun manifestStillRequiresSplits(file: File): Boolean {
    val module = ApkModule.loadApkFile(file)
    try {
        val element = module.androidManifest?.manifestElement ?: return false
        return element.searchAttributeByResourceId(AndroidManifest.ID_requiredSplitTypes) != null ||
            element.searchAttributeByResourceId(AndroidManifest.ID_isSplitRequired) != null ||
            element.searchAttributeByName("requiredSplitTypes") != null ||
            element.searchAttributeByName("isSplitRequired") != null
    } finally {
        module.close()
    }
}

private fun openedMerge(bundle: ApkBundle): ApkModule {
    val modules = bundle.apkModuleList
    if (modules.isEmpty()) {
        throw BrokenApkException(Fail.NO_BASE, "В папке сборки нет APK")
    }
    val base = modules.firstOrNull { it.moduleName == "base" }
        ?: modules.firstOrNull { runCatching { it.isBaseModule }.getOrDefault(false) }
        ?: modules.first()
    val result = ApkModule("merged", ZipEntryMap())
    result.setLoadDefaultFramework(false)
    result.merge(base)
    val manifest = result.androidManifest
        ?: throw BrokenApkException(Fail.INCOMPLETE, "У основного APK нет манифеста, собрать один файл нельзя.")
    val merger = bundle.manifestMerger
    merger.reset()
    merger.initializeBase(manifest)
    for (module in modules) {
        if (module.moduleName == base.moduleName) continue
        result.merge(module)
        module.androidManifest?.let { merger.merge(it) }
    }
    merger.sanitize(result)
    result.setApkSignatureBlock(null)
    stripOldSignatures(result)
    return result
}

private fun stripOldSignatures(module: ApkModule) {
    module.zipEntryMap.removeIf { source ->
        val name = source.name
        name.startsWith("META-INF/") && (
            name.endsWith(".SF", ignoreCase = true) ||
                name.endsWith(".RSA", ignoreCase = true) ||
                name.endsWith(".DSA", ignoreCase = true) ||
                name.endsWith(".EC", ignoreCase = true) ||
                name.equals("META-INF/MANIFEST.MF", ignoreCase = true)
            )
    }
}

private fun signStandalone(input: File, output: File, key: ApkSigningKey) {
    val config = ApkSigner.SignerConfig.Builder("tropa", key.privateKey, key.certificates).build()
    ApkSigner.Builder(listOf(config))
        .setInputApk(input)
        .setOutputApk(output)
        .setV1SigningEnabled(true)
        .setV2SigningEnabled(true)
        .setV3SigningEnabled(true)
        .setOtherSignersSignaturesPreserved(false)
        .setAlignmentPreserved(false)
        .setLibraryPageAlignmentBytes(16 * 1024)
        .setDebuggableApkPermitted(true)
        .build()
        .sign()
}

private fun copyExpansionFiles(obbs: List<Piece>, directory: File, check: () -> Unit) {
    for (obb in obbs) {
        check()
        val dest = uniqueFile(directory, obb.file.name)
        copyFile(obb.file, dest, check) {}
    }
}
