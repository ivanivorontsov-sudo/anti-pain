package ru.ivanivorontsov.antipain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBackupCodecTest {

    private val password = "strong-backup-pass".toCharArray()
    private val sample = listOf(
        ProfileBackupProfile("Личные", listOf("org.example.notes", "com.example.calendar")),
        ProfileBackupProfile("Работа", listOf("com.example.mail")),
    )

    @Test
    fun `encrypted backup round trips profile names and package lists`() {
        val encoded = ProfileBackupCodec.encode(sample, password.copyOf())
        val decoded = ProfileBackupCodec.decode(encoded, password.copyOf())

        assertEquals(sample, decoded)
        assertTrue(encoded.size < ProfileBackupCodec.MAX_FILE_SIZE_BYTES)
    }

    @Test
    fun `each export uses a fresh nonce and salt`() {
        val first = ProfileBackupCodec.encode(sample, password.copyOf())
        val second = ProfileBackupCodec.encode(sample, password.copyOf())

        assertNotEquals(first.toList(), second.toList())
    }

    @Test
    fun `wrong password is rejected`() {
        val encoded = ProfileBackupCodec.encode(sample, password.copyOf())
        expectFailure("WRONG_PASSWORD_OR_CORRUPT_BACKUP") {
            ProfileBackupCodec.decode(encoded, "another-password".toCharArray())
        }
    }

    @Test
    fun `modified ciphertext is rejected`() {
        val encoded = ProfileBackupCodec.encode(sample, password.copyOf())
        encoded[encoded.lastIndex] = (encoded.last().toInt() xor 0x40).toByte()

        expectFailure("WRONG_PASSWORD_OR_CORRUPT_BACKUP") {
            ProfileBackupCodec.decode(encoded, password.copyOf())
        }
    }

    @Test
    fun `truncated and unknown format files are rejected`() {
        expectFailure("INVALID_BACKUP_SIZE") {
            ProfileBackupCodec.decode(byteArrayOf(1, 2, 3), password.copyOf())
        }
        val encoded = ProfileBackupCodec.encode(sample, password.copyOf())
        encoded[0] = 0
        expectFailure("INVALID_BACKUP_MAGIC") {
            ProfileBackupCodec.decode(encoded, password.copyOf())
        }
    }

    @Test
    fun `passwords longer than the supported limit are rejected`() {
        expectFailure("PASSWORD_TOO_LONG") {
            ProfileBackupCodec.encode(
                sample,
                CharArray(ProfileBackupCodec.MAX_PASSWORD_LENGTH + 1) { 'x' },
            )
        }
    }

    @Test
    fun `short passwords and malformed package names are rejected`() {
        expectFailure("PASSWORD_TOO_SHORT") {
            ProfileBackupCodec.encode(sample, "short".toCharArray())
        }
        expectFailure("INVALID_PACKAGE_NAME") {
            ProfileBackupCodec.encode(
                listOf(ProfileBackupProfile("Тест", listOf("not-a-package"))),
                password.copyOf(),
            )
        }
    }

    @Test
    fun `duplicate package entries are rejected`() {
        expectFailure("DUPLICATE_PACKAGE") {
            ProfileBackupCodec.encode(
                listOf(ProfileBackupProfile("Тест", listOf("com.example.app", "com.example.app"))),
                password.copyOf(),
            )
        }
    }

    private fun expectFailure(message: String, block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected failure: $message")
        } catch (error: IllegalArgumentException) {
            assertEquals(message, error.message)
        }
    }
}
