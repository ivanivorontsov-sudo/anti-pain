package ru.ivanivorontsov.tropa.extract

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Copies installer bytes. It does not unzip an APK and zip it again: the v2/v3
 * signature lives outside the zip entries, and a repack makes a file that looks
 * like an APK but will not install. Split apps are stored as an uncompressed
 * `.apks` so each inner APK stays byte-identical to the installed one.
 */
object ArchiveWriter {
    fun write(
        pieces: List<Piece>,
        meta: BundleMeta,
        destDir: File,
        onProgress: (Stage, Long, Long) -> Unit = { _, _, _ -> },
        check: () -> Unit = {},
    ): Written {
        if (!destDir.isDirectory) {
            throw BrokenApkException(Fail.EMPTY, "Папка для сохранения недоступна")
        }
        val plan = savePlan(pieces)
        val base = pieces.single { it.role == Role.BASE }
        for (piece in pieces) {
            check()
            if (!piece.file.isFile || !piece.file.canRead() || piece.file.length() <= 0L) {
                throw BrokenApkException(
                    Fail.UNREADABLE,
                    "Не читается часть ${piece.file.name}. Комплект не сохранён, чтобы не получился сломанный APK.",
                )
            }
        }
        val splits = pieces.filter { it.role == Role.SPLIT }
        if (manifestNeedsSplits(base.file) && splits.isEmpty()) {
            throw BrokenApkException(
                Fail.INCOMPLETE,
                "У приложения есть отдельные части, а прочитан только base.apk. Такой файл не устанавливается, поэтому он не сохранён.",
            )
        }
        if (splits.isNotEmpty()) {
            return copyOriginalSet(pieces, meta, destDir, onProgress, check)
        }
        onProgress(Stage.PREPARE, 0, 1)
        val written = writeSingle(base, meta, destDir, onProgress, check)
        val obbs = pieces.filter { it.role == Role.OBB }
        if (obbs.isNotEmpty()) {
            for (obb in obbs) {
                check()
                copyFile(obb.file, uniqueFile(destDir, obb.file.name), check) {}
            }
        }
        return if (plan is SavePlan.Single) written else written.copy(bundle = obbs.isNotEmpty(), partCount = 1 + obbs.size)
    }

    private fun copyOriginalSet(
        pieces: List<Piece>,
        meta: BundleMeta,
        destDir: File,
        onProgress: (Stage, Long, Long) -> Unit,
        check: () -> Unit,
    ): Written {
        val folder = uniqueDirectory(destDir, stem(meta.label, meta.versionName))
        folder.mkdirs()
        try {
            val total = pieces.sumOf { it.file.length() }
            var writtenBytes = 0L
            val saved = mutableListOf<File>()
            val hashes = mutableListOf<NamedHash>()
            val certs = mutableListOf<Set<String>>()
            for (piece in pieces) {
                check()
                val dest = File(folder, if (piece.role == Role.OBB) piece.file.name else piece.name.substringAfterLast('/'))
                val sourceSignature = if (piece.role == Role.OBB) null else Signatures.verify(piece.file)
                val copied = copyFile(piece.file, dest, check) { done ->
                    onProgress(Stage.WRITE, writtenBytes + done, total)
                }
                writtenBytes += piece.file.length()
                val onDisk = sha256(dest)
                if (!copied.contentEquals(onDisk)) {
                    throw BrokenApkException(
                        Fail.MISMATCH,
                        "Копия ${piece.name} не совпала с установленным файлом. Папка удалена.",
                    )
                }
                if (sourceSignature != null) {
                    if (!sourceSignature.verified) {
                        throw BrokenApkException(
                            Fail.SIGNATURE,
                            "Подпись установленной части ${piece.name} не читается. Файл не сохранён.",
                        )
                    }
                    val copySignature = Signatures.verify(dest)
                    if (!copySignature.verified || copySignature.certs.toSet() != sourceSignature.certs.toSet()) {
                        throw BrokenApkException(
                            Fail.SIGNATURE,
                            "Подпись копии ${piece.name} разошлась с установленным приложением. Папка удалена.",
                        )
                    }
                    certs += copySignature.certs.toSet()
                    saved += dest
                }
                hashes += NamedHash(dest.name, hex(onDisk))
            }
            if (certs.distinct().size > 1) {
                throw BrokenApkException(
                    Fail.CERTS_DIFFER,
                    "Части подписаны разными сертификатами. Это не одно приложение, папка удалена.",
                )
            }
            val baseFile = saved.firstOrNull { it.name == "base.apk" } ?: saved.first()
            return Written(
                file = baseFile,
                bundle = true,
                partCount = saved.size,
                baseVerified = true,
                hashes = hashes,
                resigned = false,
                files = saved,
            )
        } catch (error: Throwable) {
            folder.deleteRecursively()
            throw error
        }
    }

    private fun writeSingle(
        piece: Piece,
        meta: BundleMeta,
        destDir: File,
        onProgress: (Stage, Long, Long) -> Unit,
        check: () -> Unit,
    ): Written {
        val sourceSignature = Signatures.verify(piece.file)
        val dest = uniqueFile(destDir, outputName(meta.label, meta.versionName, bundle = false))
        val part = File(dest.parentFile, dest.name + ".part")
        part.delete()
        try {
            onProgress(Stage.WRITE, 0, piece.file.length())
            val copied = copyFile(piece.file, part, check) { done ->
                onProgress(Stage.WRITE, done, piece.file.length())
            }
            onProgress(Stage.CHECK, 0, 1)
            val onDisk = sha256(part)
            if (!copied.contentEquals(onDisk)) {
                throw BrokenApkException(
                    Fail.MISMATCH,
                    "Копия не совпала с исходным файлом. Запись удалена, чтобы не оставлять сломанный APK.",
                )
            }
            if (sourceSignature.verified) {
                val copySignature = Signatures.verify(part)
                if (!copySignature.verified || copySignature.certs.toSet() != sourceSignature.certs.toSet()) {
                    throw BrokenApkException(
                        Fail.SIGNATURE,
                        "Подпись копии не сошлась. Запись удалена.",
                    )
                }
            }
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            return Written(
                file = dest,
                bundle = false,
                partCount = 1,
                baseVerified = sourceSignature.verified,
            hashes = listOf(NamedHash(dest.name, hex(onDisk))),
            files = listOf(dest),
        )
        } catch (error: Throwable) {
            part.delete()
            if (error is BrokenApkException) dest.delete()
            throw error
        }
    }

    private fun writeBundle(
        pieces: List<Piece>,
        meta: BundleMeta,
        destDir: File,
        onProgress: (Stage, Long, Long) -> Unit,
        check: () -> Unit,
    ): Written {
        val apkPieces = pieces.filter { it.role != Role.OBB }
        val sourceSignatures = apkPieces.associate { piece ->
            piece.name to Signatures.verify(piece.file)
        }
        val verifiedCerts = sourceSignatures.values.filter { it.verified }.map { it.certs.toSet() }
        if (verifiedCerts.distinct().size > 1) {
            throw BrokenApkException(
                Fail.CERTS_DIFFER,
                "Части подписаны разными сертификатами. Это не один комплект, запись не создана.",
            )
        }
        val total = pieces.sumOf { it.file.length() }
        onProgress(Stage.HASH, 0, total)
        var hashed = 0L
        val digests = pieces.associate { piece ->
            val digest = digestFile(piece.file, check) { done ->
                onProgress(Stage.HASH, hashed + done, total)
            }
            hashed += piece.file.length()
            piece.name to digest
        }
        val dest = uniqueFile(destDir, outputName(meta.label, meta.versionName, bundle = true))
        val part = File(dest.parentFile, dest.name + ".part")
        part.delete()
        try {
            onProgress(Stage.WRITE, 0, total)
            var written = 0L
            ZipOutputStream(FileOutputStream(part)).use { zip ->
                zip.setLevel(Deflater.NO_COMPRESSION)
                zip.setMethod(ZipEntry.STORED)
                for (piece in pieces) {
                    check()
                    val digest = digests.getValue(piece.name)
                    val entry = ZipEntry(piece.name)
                    entry.method = ZipEntry.STORED
                    entry.size = digest.size
                    entry.compressedSize = digest.size
                    entry.crc = digest.crc
                    entry.time = piece.file.lastModified()
                    zip.putNextEntry(entry)
                    FileInputStream(piece.file).use { input ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            check()
                            val read = input.read(buffer)
                            if (read < 0) break
                            zip.write(buffer, 0, read)
                            written += read
                            onProgress(Stage.WRITE, written, total)
                        }
                    }
                    zip.closeEntry()
                }
                val json = metaJson(meta, pieces, digests)
                val jsonBytes = json.toByteArray(Charsets.UTF_8)
                val crc = java.util.zip.CRC32()
                crc.update(jsonBytes)
                val entry = ZipEntry("tropa.json")
                entry.method = ZipEntry.STORED
                entry.size = jsonBytes.size.toLong()
                entry.compressedSize = jsonBytes.size.toLong()
                entry.crc = crc.value
                zip.putNextEntry(entry)
                zip.write(jsonBytes)
                zip.closeEntry()
            }
            onProgress(Stage.CHECK, 0, pieces.size.toLong())
            verifyBundle(part, pieces, digests, sourceSignatures)
            if (!part.renameTo(dest)) {
                part.copyTo(dest, overwrite = true)
                part.delete()
            }
            val baseVerified = sourceSignatures.getValue(pieces.single { it.role == Role.BASE }.name).verified
            return Written(
                file = dest,
                bundle = true,
                partCount = pieces.size,
                baseVerified = baseVerified,
                hashes = pieces.map { NamedHash(it.name, hex(digests.getValue(it.name).sha256)) },
            )
        } catch (error: Throwable) {
            part.delete()
            if (error is BrokenApkException) dest.delete()
            throw error
        }
    }

    private fun verifyBundle(
        archive: File,
        pieces: List<Piece>,
        digests: Map<String, Digests>,
        sourceSignatures: Map<String, SignatureStatus>,
    ) {
        ZipFile(archive).use { zip ->
            for (piece in pieces) {
                val entry = zip.getEntry(piece.name)
                    ?: throw BrokenApkException(Fail.MISMATCH, "В архиве пропала часть ${piece.name}. Запись удалена.")
                if (entry.method != ZipEntry.STORED || entry.size != piece.file.length()) {
                    throw BrokenApkException(
                        Fail.MISMATCH,
                        "Часть ${piece.name} была перепакована. Запись удалена.",
                    )
                }
                val actual = zip.getInputStream(entry).use { sha256(it) }
                if (!actual.contentEquals(digests.getValue(piece.name).sha256)) {
                    throw BrokenApkException(
                        Fail.MISMATCH,
                        "Копия части ${piece.name} не совпала с исходным файлом. Запись удалена.",
                    )
                }
                if (piece.role != Role.OBB && sourceSignatures.getValue(piece.name).verified) {
                    val temp = File.createTempFile("tropa-check", ".apk")
                    try {
                        zip.getInputStream(zip.getEntry(piece.name)).use { input ->
                            temp.outputStream().use { output -> input.copyTo(output) }
                        }
                        val copySignature = Signatures.verify(temp)
                        val source = sourceSignatures.getValue(piece.name)
                        if (!copySignature.verified || copySignature.certs.toSet() != source.certs.toSet()) {
                            throw BrokenApkException(Fail.SIGNATURE, "Подпись части ${piece.name} не сошлась. Запись удалена.")
                        }
                    } finally {
                        temp.delete()
                    }
                }
            }
        }
    }

    private fun metaJson(meta: BundleMeta, pieces: List<Piece>, digests: Map<String, Digests>): String {
        val parts = pieces.joinToString(",\n") { piece ->
            val role = when (piece.role) {
                Role.BASE -> "base"
                Role.SPLIT -> "split"
                Role.OBB -> "obb"
            }
            """    {"name": ${jsonString(piece.name)}, "role": "$role", "sha256": "${hex(digests.getValue(piece.name).sha256)}"}"""
        }
        return """
            {
              "packageName": ${jsonString(meta.packageName)},
              "label": ${jsonString(meta.label)},
              "versionName": ${jsonString(meta.versionName)},
              "versionCode": ${meta.versionCode},
              "parts": [
            $parts
              ]
            }
        """.trimIndent() + "\n"
    }
}
