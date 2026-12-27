package ru.ivanivorontsov.tropa.extract

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ArchiveTest {
    @Rule
    @JvmField
    val folder = TemporaryFolder()

    @Test
    fun stemKeepsCyrillicAndStripsSlashes() {
        assertEquals("Телеграм 10.2", stem("Телеграм", "10.2"))
        assertEquals("App Name 1", stem("App/Name", "1"))
        assertEquals("app", stem("..", ""))
        assertEquals("app", stem("   ", ""))
    }

    @Test
    fun planIsSingleOnlyWhenNothingElseExists() {
        val base = Piece("base.apk", File("base.apk"), Role.BASE)
        val split = Piece("split_config.arm64_v8a.apk", File("split.apk"), Role.SPLIT)
        assertTrue(savePlan(listOf(base)) is SavePlan.Single)
        assertTrue(savePlan(listOf(base, split)) is SavePlan.Bundle)
        val obb = Piece("main.obb", File("main.obb"), Role.OBB)
        assertTrue(savePlan(listOf(base, obb)) is SavePlan.Bundle)
        try {
            savePlan(emptyList())
            error("expected NO_BASE")
        } catch (error: BrokenApkException) {
            assertEquals(Fail.NO_BASE, error.fail)
        }
    }

    @Test
    fun declaredSplitIsKeptAndForeignCertificateIsLeftOut() {
        val base = signedApk("base.apk", keyA, mapOf("AndroidManifest.xml" to plainManifest(), "classes.dex" to byteArrayOf(1)))
        val split = signedApk("split_config.arm64_v8a.apk", keyA, mapOf("AndroidManifest.xml" to plainManifest(), "classes.dex" to byteArrayOf(2)))
        val sibling = signedApk("extra.apk", keyA, mapOf("AndroidManifest.xml" to plainManifest(), "classes.dex" to byteArrayOf(3)))
        val foreign = signedApk("foreign.apk", keyB, mapOf("AndroidManifest.xml" to plainManifest(), "classes.dex" to byteArrayOf(4)))
        val set = authoritativeSet(base, listOf(split), listOf(base, split, sibling, foreign))
        val names = set.map { it.name }.toSet()
        assertEquals(setOf("base.apk", "split_config.arm64_v8a.apk", "extra.apk"), names)
    }

    @Test
    fun byteCopyKeepsSignatureThatRezipBreaks() {
        val source = signedApk(
            "whole.apk",
            keyA,
            mapOf(
                "AndroidManifest.xml" to plainManifest(),
                "classes.dex" to byteArrayOf(0x64, 0x65, 0x78, 0x0a),
            ),
        )
        assertTrue("fixture must verify before the copy test", ApkVerifier.Builder(source).build().verify().isVerified)
        val written = ArchiveWriter.write(
            pieces = listOf(Piece("base.apk", source, Role.BASE)),
            meta = meta("Целый"),
            destDir = outDir(),
        )
        assertFalse(written.bundle)
        assertTrue(written.baseVerified)
        assertTrue(sha256(source).contentEquals(sha256(written.file)))
        assertTrue(ApkVerifier.Builder(written.file).build().verify().isVerified)

        val repacked = File(outDir(), "repacked.apk")
        rezip(source, repacked)
        val repackedVerified = try {
            ApkVerifier.Builder(repacked).build().verify().isVerified
        } catch (_: Exception) {
            false
        }
        assertFalse("repacking must break the v2 signature", repackedVerified)
        assertEquals(Verdict.SIGNATURE_BROKEN, inspectApk(repacked).verdict)
        assertEquals(Verdict.WHOLE, inspectApk(written.file).verdict)
    }

    @Test
    fun doesNotSaveBaseWhenManifestRequiresSplits() {
        val source = signedApk(
            "base.apk",
            keyA,
            mapOf(
                "AndroidManifest.xml" to splitManifest(),
                "classes.dex" to byteArrayOf(1, 2, 3),
            ),
        )
        assertEquals(Verdict.NEEDS_SPLITS, inspectApk(source).verdict)
        try {
            ArchiveWriter.write(
                pieces = listOf(Piece("base.apk", source, Role.BASE)),
                meta = meta("Дырявый"),
                destDir = outDir(),
            )
            error("expected INCOMPLETE")
        } catch (error: BrokenApkException) {
            assertEquals(Fail.INCOMPLETE, error.fail)
        }
        assertTrue(outDir().listFiles().orEmpty().none { it.name.endsWith(".apk") || it.name.endsWith(".part") })
    }

    @Test
    fun bundleStoresOriginalBytesUncompressed() {
        val base = signedApk("base.apk", keyA, mapOf("AndroidManifest.xml" to plainManifest(), "classes.dex" to byteArrayOf(9)))
        val split = signedApk(
            "split_config.arm64_v8a.apk",
            keyA,
            mapOf("AndroidManifest.xml" to plainManifest(), "lib/arm64-v8a/libx.so" to byteArrayOf(7, 7)),
        )
        val pieces = preparePieces(base, listOf(split), listOf(base, split), emptyList())
        val written = ArchiveWriter.write(pieces, meta("Сплит", "2.0"), outDir())
        assertFalse(written.resigned)
        assertTrue(written.files.size >= 2)
        for (saved in written.files) {
            val source = pieces.first { it.name == saved.name }.file
            assertTrue(sha256(saved).contentEquals(sha256(source)))
            val savedCerts = ApkVerifier.Builder(saved).build().verify().signerCertificates
            val sourceCerts = ApkVerifier.Builder(source).build().verify().signerCertificates
            assertEquals(sourceCerts, savedCerts)
        }
    }

    @Test
    fun catalogSeparatesPackagesVersionsAndCertificates() {
        val oneBase = signedApk("one-base.apk", keyA, mapOf("AndroidManifest.xml" to resource("manifest-app-one.bin"), "classes.dex" to byteArrayOf(1)))
        val oneSplit = signedApk("split_config.arm64_v8a.apk", keyA, mapOf("AndroidManifest.xml" to resource("manifest-app-one-split.bin"), "resources.arsc" to byteArrayOf(2)))
        val oneNext = signedApk("one-next.apk", keyA, mapOf("AndroidManifest.xml" to resource("manifest-app-one-v2.bin"), "classes.dex" to byteArrayOf(3)))
        val two = signedApk("two-base.apk", keyB, mapOf("AndroidManifest.xml" to resource("manifest-app-two.bin"), "classes.dex" to byteArrayOf(4)))
        val samePackageOtherCert = signedApk("foreign-one.apk", keyB, mapOf("AndroidManifest.xml" to resource("manifest-app-one.bin"), "classes.dex" to byteArrayOf(5)))
        val found = catalog(listOf(oneBase, oneSplit, oneNext, two, samePackageOtherCert).map { readApkPart(it) })
        assertTrue(found.loose.isEmpty())
        assertEquals(4, found.apps.size)
        val one = found.apps.single { it.packageName == "app.one" && it.versionCode == 10L && it.parts.size == 2 }
        assertEquals("One", one.label)
        assertEquals("1.0", one.versionName)
        assertEquals("base__abi,base__density", one.requiredSplitTypes)
        assertEquals(null, one.parts.single { it.file.name == "one-base.apk" }.splitName)
        assertEquals("config.arm64_v8a", one.parts.single { it.file.name.startsWith("split_") }.splitName)
        assertTrue(found.apps.any { it.packageName == "app.two" && it.versionCode == 3L })
        assertTrue(found.apps.any { it.packageName == "app.one" && it.versionCode == 11L })
        assertEquals(setOf(one.certs), setOf(readApkPart(oneBase).certs))
        assertTrue(found.apps.any { it.packageName == "app.one" && it.versionCode == 10L && it.certs != one.certs && it.parts.size == 1 })
    }

    @Test
    fun folderAndArchiveDoNotMixDifferentApps() {
        val one = signedApk("one-base.apk", keyA, mapOf("AndroidManifest.xml" to resource("manifest-app-one.bin"), "classes.dex" to byteArrayOf(1)))
        val split = signedApk("split_config.arm64_v8a.apk", keyA, mapOf("AndroidManifest.xml" to resource("manifest-app-one-split.bin"), "resources.arsc" to byteArrayOf(2)))
        val two = signedApk("two-base.apk", keyB, mapOf("AndroidManifest.xml" to resource("manifest-app-two.bin"), "classes.dex" to byteArrayOf(4)))
        val dir = File(folder.root, "dump").apply { mkdirs() }
        val inner = File(dir, "inner").apply { mkdirs() }
        one.copyTo(File(dir, one.name))
        split.copyTo(File(dir, split.name))
        two.copyTo(File(inner, two.name))
        val fromFolder = catalog(collectParts(listOf(dir), File(folder.root, "scratch-folder")).files.map { readApkPart(it) })
        assertEquals(setOf("app.one", "app.two"), fromFolder.apps.map { it.packageName }.toSet())
        assertEquals(2, fromFolder.apps.single { it.packageName == "app.one" }.parts.size)

        val zip = File(folder.root, "mixed.apks")
        ZipOutputStream(FileOutputStream(zip)).use { output ->
            for (apk in listOf(one, two)) {
                output.putNextEntry(ZipEntry(apk.name))
                apk.inputStream().use { it.copyTo(output) }
                output.closeEntry()
            }
        }
        val fromArchive = catalog(collectParts(listOf(zip), File(folder.root, "scratch-zip")).files.map { readApkPart(it) })
        assertEquals(setOf("app.one", "app.two"), fromArchive.apps.map { it.packageName }.toSet())
        assertEquals(listOf("a.apk", "a-2.apk"), sessionEntryNames(listOf(File("a.apk"), File("a.apk"))))
    }

    @Test
    fun splitPieceWithoutDexIsNotReportedAsWhole() {
        val piece = signedApk(
            "split_config.xxhdpi.apk",
            keyA,
            mapOf("AndroidManifest.xml" to plainManifest(), "resources.arsc" to byteArrayOf(1, 2, 3, 4)),
        )
        assertEquals(Verdict.SPLIT_PIECE, inspectApk(piece).verdict)
    }

    private fun plainManifest(): ByteArray = resource("manifest-plain.bin")

    private fun splitManifest(): ByteArray = resource("manifest-splits.bin")

    private fun resource(name: String): ByteArray {
        return javaClass.classLoader.getResourceAsStream(name)?.use { it.readBytes() } ?: error(name)
    }

    private fun srcDir(): File = File(folder.root, "src").apply { mkdirs() }

    private fun outDir(): File = File(folder.root, "out").apply { mkdirs() }

    private fun meta(label: String, version: String = "1.0") = BundleMeta(
        packageName = "app.test",
        label = label,
        versionName = version,
        versionCode = 1,
    )

    private fun signedApk(name: String, key: KeyBox, entries: Map<String, ByteArray>): File {
        val unsigned = File(srcDir(), "unsigned-$name")
        ZipOutputStream(FileOutputStream(unsigned)).use { zip ->
            for ((entryName, bytes) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val signed = File(srcDir(), name)
        val config = ApkSigner.SignerConfig.Builder("test", key.privateKey, listOf(key.certificate)).build()
        ApkSigner.Builder(listOf(config))
            .setInputApk(unsigned)
            .setOutputApk(signed)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
        unsigned.delete()
        return signed
    }

    private fun rezip(source: File, dest: File) {
        ZipFile(source).use { zip ->
            ZipOutputStream(FileOutputStream(dest)).use { output ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    output.putNextEntry(ZipEntry(entry.name))
                    zip.getInputStream(entry).copyTo(output)
                    output.closeEntry()
                }
            }
        }
    }

    companion object {
        private lateinit var keyA: KeyBox
        private lateinit var keyB: KeyBox

        @JvmStatic
        @BeforeClass
        fun keys() {
            if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
                Security.addProvider(BouncyCastleProvider())
            }
            keyA = keyBox("A")
            keyB = keyBox("B")
        }

        private fun keyBox(name: String): KeyBox {
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(2048)
            val pair = generator.generateKeyPair()
            val now = Date()
            val later = Date(now.time + 86_400_000L)
            val holder = X500Name("CN=Tropa Test $name")
            val builder = JcaX509v3CertificateBuilder(holder, BigInteger.valueOf(name.hashCode().toLong() + 10), now, later, holder, pair.public)
            val signer = JcaContentSignerBuilder("SHA256withRSA").build(pair.private)
            val certificate = JcaX509CertificateConverter().getCertificate(builder.build(signer))
            return KeyBox(pair, certificate)
        }
    }
}

private data class KeyBox(val pair: KeyPair, val certificate: X509Certificate) {
    val privateKey get() = pair.private
}
