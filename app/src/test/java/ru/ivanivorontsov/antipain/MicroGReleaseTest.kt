package ru.ivanivorontsov.antipain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream

class MicroGReleaseTest {
    private val digest = "sha256:" + "a".repeat(64)

    private fun asset(name: String, sha: String? = digest) =
        ReleaseAsset(name, "https://github.com/microg/GmsCore/releases/download/v/$name", MicroGRelease.parseDigest(sha), 1)

    @Test
    fun selectsOfficialServicesAndCompanionApks() {
        val bundle = MicroGRelease.select(
            "v0.3.18.252432",
            listOf(
                asset("com.android.vending-84022636-hw.apk"),
                asset("com.android.vending-84022636.apk"),
                asset("com.android.vending-84022636.apk.asc"),
                asset("com.google.android.gms-252432036-hw.apk"),
                asset("com.google.android.gms-252432036.apk"),
                asset("org.microg.gms-252432036-user.apk"),
            ),
        )!!
        assertEquals("com.google.android.gms-252432036.apk", bundle.services.name)
        assertEquals("com.android.vending-84022636.apk", bundle.companion.name)
    }

    @Test
    fun refusesAssetsWithoutDigest() {
        assertNull(
            MicroGRelease.select(
                "v",
                listOf(
                    asset("com.google.android.gms-1.apk", null),
                    asset("com.android.vending-1.apk"),
                ),
            ),
        )
    }

    @Test
    fun parsesGithubDigestAndHashesStreams() {
        assertEquals("a".repeat(64), MicroGRelease.parseDigest("sha256:" + "A".repeat(64)))
        assertNull(MicroGRelease.parseDigest("md5:abc"))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            MicroGRelease.sha256(ByteArrayInputStream("abc".toByteArray())),
        )
    }
}
