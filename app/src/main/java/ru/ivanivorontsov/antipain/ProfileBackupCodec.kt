package ru.ivanivorontsov.antipain

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal data class VirtualProfileBackup(
    val sourceProfileId: Int,
    val name: String,
    val packages: List<String>,
    val googleServicesInstalled: Boolean,
)

/** Password-protected export of virtual-profile configuration, not app-private data. */
internal object ProfileBackupCodec {
    const val MAX_FILE_SIZE_BYTES = 1_048_576
    const val MIN_PASSWORD_LENGTH = 10
    const val MAX_PASSWORD_LENGTH = 128

    private const val FORMAT_VERSION = 1
    private const val PAYLOAD_VERSION = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256
    private const val PBKDF2_ITERATIONS = 600_000
    private const val MAX_PROFILES = 99
    private const val MAX_PACKAGES_PER_PROFILE = 2_000
    private const val MAX_TOTAL_PACKAGES = 10_000
    private const val MAX_NAME_BYTES = 120
    private const val MAX_PACKAGE_BYTES = 255
    private val MAGIC = "APROFILE".toByteArray(StandardCharsets.US_ASCII)
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val random = SecureRandom()

    fun encode(profiles: List<VirtualProfileBackup>, password: CharArray): ByteArray {
        validatePassword(password)
        validateProfiles(profiles)

        val plain = ByteArrayOutputStream().use { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeInt(PAYLOAD_VERSION)
                out.writeInt(profiles.size)
                profiles.sortedBy { it.sourceProfileId }.forEach { profile ->
                    out.writeInt(profile.sourceProfileId)
                    writeString(out, profile.name, MAX_NAME_BYTES)
                    out.writeBoolean(profile.googleServicesInstalled)
                    out.writeInt(profile.packages.size)
                    profile.packages.forEach { pkg -> writeString(out, pkg, MAX_PACKAGE_BYTES) }
                }
            }
            buffer.toByteArray()
        }
        try {
            require(plain.size <= MAX_FILE_SIZE_BYTES) { "BACKUP_TOO_LARGE" }
            val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
            val iv = ByteArray(IV_BYTES).also(random::nextBytes)
            val header = MAGIC + byteArrayOf(FORMAT_VERSION.toByte())
            val keyBytes = deriveKey(password, salt)
            val encrypted = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(header)
                cipher.doFinal(plain)
            } finally {
                keyBytes.fill(0)
            }
            val result = ByteArrayOutputStream(header.size + salt.size + iv.size + encrypted.size).use { out ->
                out.write(header)
                out.write(salt)
                out.write(iv)
                out.write(encrypted)
                out.toByteArray()
            }
            require(result.size <= MAX_FILE_SIZE_BYTES) { "BACKUP_TOO_LARGE" }
            return result
        } finally {
            plain.fill(0)
        }
    }

    fun decode(file: ByteArray, password: CharArray): List<VirtualProfileBackup> {
        validatePassword(password)
        require(file.size in (MAGIC.size + 1 + SALT_BYTES + IV_BYTES + 16)..MAX_FILE_SIZE_BYTES) {
            "INVALID_BACKUP_SIZE"
        }
        val headerSize = MAGIC.size + 1
        val header = file.copyOfRange(0, headerSize)
        require(header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "INVALID_BACKUP_MAGIC" }
        require((header[MAGIC.size].toInt() and 0xff) == FORMAT_VERSION) { "UNSUPPORTED_BACKUP_VERSION" }

        val saltStart = headerSize
        val ivStart = saltStart + SALT_BYTES
        val encryptedStart = ivStart + IV_BYTES
        val salt = file.copyOfRange(saltStart, ivStart)
        val iv = file.copyOfRange(ivStart, encryptedStart)
        val encrypted = file.copyOfRange(encryptedStart, file.size)
        val keyBytes = deriveKey(password, salt)
        val plain = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(header)
            cipher.doFinal(encrypted)
        } catch (error: AEADBadTagException) {
            throw IllegalArgumentException("WRONG_PASSWORD_OR_CORRUPT_BACKUP", error)
        } finally {
            keyBytes.fill(0)
        }
        return try {
            decodePayload(plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun decodePayload(plain: ByteArray): List<VirtualProfileBackup> {
        val profiles = DataInputStream(ByteArrayInputStream(plain)).use { input ->
            require(input.readInt() == PAYLOAD_VERSION) { "UNSUPPORTED_PAYLOAD_VERSION" }
            val count = input.readInt()
            require(count in 1..MAX_PROFILES) { "INVALID_PROFILE_COUNT" }
            val result = ArrayList<VirtualProfileBackup>(count)
            var totalPackages = 0
            repeat(count) {
                val id = input.readInt()
                val name = readString(input, MAX_NAME_BYTES)
                val gms = input.readBoolean()
                val packageCount = input.readInt()
                require(packageCount in 0..MAX_PACKAGES_PER_PROFILE) { "INVALID_PACKAGE_COUNT" }
                totalPackages += packageCount
                require(totalPackages <= MAX_TOTAL_PACKAGES) { "TOO_MANY_PACKAGES" }
                val packages = ArrayList<String>(packageCount)
                repeat(packageCount) { packages += readString(input, MAX_PACKAGE_BYTES) }
                result += VirtualProfileBackup(id, name, packages, gms)
            }
            require(input.available() == 0) { "TRAILING_BACKUP_DATA" }
            result
        }
        validateProfiles(profiles)
        return profiles
    }

    private fun validateProfiles(profiles: List<VirtualProfileBackup>) {
        require(profiles.size in 1..MAX_PROFILES) { "INVALID_PROFILE_COUNT" }
        require(profiles.map { it.sourceProfileId }.distinct().size == profiles.size) {
            "DUPLICATE_PROFILE_ID"
        }
        var total = 0
        profiles.forEach { profile ->
            require(profile.sourceProfileId >= 0) { "INVALID_PROFILE_ID" }
            require(profile.name.isNotBlank() && profile.name.length <= 40) { "INVALID_PROFILE_NAME" }
            require(profile.name.none { it.code < 0x20 || it.code == 0x7f }) { "INVALID_PROFILE_NAME" }
            require(profile.packages.size <= MAX_PACKAGES_PER_PROFILE) { "INVALID_PACKAGE_COUNT" }
            require(profile.packages.distinct().size == profile.packages.size) { "DUPLICATE_PACKAGE" }
            profile.packages.forEach { pkg ->
                require(pkg.length <= 255 && PACKAGE_NAME.matches(pkg)) { "INVALID_PACKAGE_NAME" }
            }
            total += profile.packages.size
        }
        require(total <= MAX_TOTAL_PACKAGES) { "TOO_MANY_PACKAGES" }
    }

    private fun validatePassword(password: CharArray) {
        require(password.size >= MIN_PASSWORD_LENGTH) { "PASSWORD_TOO_SHORT" }
        require(password.size <= MAX_PASSWORD_LENGTH) { "PASSWORD_TOO_LONG" }
    }

    private fun writeString(out: DataOutputStream, value: String, maxBytes: Int) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        try {
            require(bytes.isNotEmpty() && bytes.size <= maxBytes) { "INVALID_STRING_LENGTH" }
            out.writeInt(bytes.size)
            out.write(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    private fun readString(input: DataInputStream, maxBytes: Int): String {
        val length = input.readInt()
        require(length in 1..maxBytes) { "INVALID_STRING_LENGTH" }
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } finally {
            bytes.fill(0)
        }
    }

    private fun deriveKey(password: CharArray, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password, salt, PBKDF2_ITERATIONS, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
