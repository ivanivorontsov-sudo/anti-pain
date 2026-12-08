package ru.ivanivorontsov.antipain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileBackupCodecTest {
    private val password = "strong-backup-pass".toCharArray()
    private val profiles = listOf(
        VirtualProfileBackup(0, "Основное", listOf("com.example.calendar", "org.example.notes"), true),
        VirtualProfileBackup(4, "Пространство 5", listOf("com.example.mail"), false),
    )

    @Test
    fun `encrypted backup round trips profile names packages and Google services state`() {
        val encoded = ProfileBackupCodec.encode(profiles, password.copyOf())
        val decoded = ProfileBackupCodec.decode(encoded, password.copyOf())
        assertEquals(profiles, decoded)
        assertTrue(encoded.size < ProfileBackupCodec.MAX_FILE_SIZE_BYTES)
    }

    @Test
    fun `each export uses a fresh salt and nonce`() {
        val first = ProfileBackupCodec.encode(profiles, password.copyOf())
        val second = ProfileBackupCodec.encode(profiles, password.copyOf())
        assertNotEquals(first.toList(), second.toList())
    }

    @Test
    fun `wrong password is rejected`() {
        val encoded = ProfileBackupCodec.encode(profiles, password.copyOf())
        expectFailure("WRONG_PASSWORD_OR_CORRUPT_BACKUP") {
            ProfileBackupCodec.decode(encoded, "another-password".toCharArray())
        }
    }

    @Test
    fun `modified ciphertext is rejected`() {
        val encoded = ProfileBackupCodec.encode(profiles, password.copyOf())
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
        val encoded = ProfileBackupCodec.encode(profiles, password.copyOf())
        encoded[0] = 0
        expectFailure("INVALID_BACKUP_MAGIC") {
            ProfileBackupCodec.decode(encoded, password.copyOf())
        }
    }

    @Test
    fun `invalid package names and short passwords are rejected`() {
        expectFailure("PASSWORD_TOO_SHORT") {
            ProfileBackupCodec.encode(profiles, "short".toCharArray())
        }
        expectFailure("INVALID_PACKAGE_NAME") {
            ProfileBackupCodec.encode(
                listOf(VirtualProfileBackup(0, "Основное", listOf("not-a-package"), false)),
                password.copyOf(),
            )
        }
    }

    @Test
    fun `passwords longer than supported limit are rejected`() {
        expectFailure("PASSWORD_TOO_LONG") {
            ProfileBackupCodec.encode(
                profiles,
                CharArray(ProfileBackupCodec.MAX_PASSWORD_LENGTH + 1) { 'x' },
            )
        }
    }

    @Test
    fun `duplicate package and profile identifiers are rejected`() {
        expectFailure("DUPLICATE_PACKAGE") {
            ProfileBackupCodec.encode(
                listOf(VirtualProfileBackup(0, "Основное", listOf("com.example.app", "com.example.app"), false)),
                password.copyOf(),
            )
        }
        expectFailure("DUPLICATE_PROFILE_ID") {
            ProfileBackupCodec.encode(
                listOf(
                    VirtualProfileBackup(0, "Основное", emptyList(), false),
                    VirtualProfileBackup(0, "Копия", emptyList(), false),
                ),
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
