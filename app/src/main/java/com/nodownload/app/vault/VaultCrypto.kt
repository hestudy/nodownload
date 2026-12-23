package com.nodownload.app.vault

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure cryptographic primitives for the Private Vault:
 * - Full-file AES-256-CTR streaming encryption supporting arbitrary byte-offset random seeking.
 * - AES-256-GCM authenticated encryption for vault metadata index & thumbnails.
 * - PBKDF2-HMAC-SHA256 salted PIN hashing for Real & Decoy PINs.
 */
object VaultCipher {
    val MAGIC: ByteArray = "NDVLT001".toByteArray(Charsets.US_ASCII) // 8 bytes
    const val HEADER_SIZE: Int = 8 + 16 + 8 // magic(8) + baseIv(16) + plaintextLength(8) = 32 bytes
    private const val GCM_IV_SIZE = 12
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 100_000
    private const val STREAM_BUFFER_SIZE = 256 * 1024
    private const val PROGRESS_INTERVAL_MS = 80L
    private val random = SecureRandom()

    data class EncryptedFileHeader(
        val baseIv: ByteArray,
        val plaintextLength: Long
    )

    fun generateRandomKeyBytes(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    fun generateSalt(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    fun hashPin(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    fun verifyPinHash(pin: String, salt: ByteArray, expectedHash: ByteArray): Boolean {
        val actual = hashPin(pin, salt)
        return MessageDigest.isEqual(actual, expectedHash)
    }

    /**
     * Computes 128-bit big-endian CTR counter = baseIv + blockIndex.
     */
    fun computeCtrIv(baseIv: ByteArray, blockIndex: Long): ByteArray {
        require(baseIv.size == 16) { "CTR IV must be 16 bytes" }
        require(blockIndex >= 0L) { "CTR blockIndex must be non-negative" }
        val out = baseIv.copyOf()
        var carry = blockIndex
        var idx = 15
        while (idx >= 0 && carry != 0L) {
            val sum = (out[idx].toInt() and 0xFF) + (carry and 0xFFL)
            out[idx] = (sum and 0xFFL).toByte()
            carry = (carry ushr 8) + (sum ushr 8)
            idx--
        }
        return out
    }

    /**
     * Creates an AES-256-CTR Cipher aligned to an exact arbitrary byte position in the plaintext stream.
     */
    fun createCtrCipherAtOffset(keyBytes: ByteArray, baseIv: ByteArray, byteOffset: Long): Cipher {
        require(byteOffset >= 0L) { "byteOffset must be non-negative" }
        val blockIndex = byteOffset / 16L
        val intraBlockOffset = (byteOffset % 16L).toInt()
        val counterIv = computeCtrIv(baseIv, blockIndex)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(counterIv))
        if (intraBlockOffset > 0) {
            // Advance keystream inside the 16-byte block to align to exact byteOffset
            cipher.update(ByteArray(intraBlockOffset))
        }
        return cipher
    }

    fun encryptStreamToFile(
        input: InputStream,
        plaintextLength: Long,
        output: OutputStream,
        keyBytes: ByteArray,
        onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null
    ) {
        val baseIv = ByteArray(16).also { random.nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC)
            .put(baseIv)
            .putLong(plaintextLength)
            .array()
        output.write(header)

        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(baseIv))

        val inBuf = ByteArray(STREAM_BUFFER_SIZE)
        val outBuf = ByteArray(STREAM_BUFFER_SIZE + 32)
        var processed = 0L
        var lastReportMs = 0L
        onProgress?.invoke(0L, plaintextLength)
        while (true) {
            val read = input.read(inBuf)
            if (read <= 0) break
            val encLen = cipher.update(inBuf, 0, read, outBuf, 0)
            if (encLen > 0) {
                output.write(outBuf, 0, encLen)
            }
            processed += read
            if (onProgress != null) {
                val now = System.currentTimeMillis()
                if (now - lastReportMs >= PROGRESS_INTERVAL_MS || (plaintextLength > 0L && processed >= plaintextLength)) {
                    lastReportMs = now
                    onProgress(processed, plaintextLength)
                }
            }
        }
        val tail = cipher.doFinal()
        if (tail != null && tail.isNotEmpty()) {
            output.write(tail)
        }
        if (processed != plaintextLength) {
            throw EOFException("Truncated plaintext stream: expected $plaintextLength bytes, got $processed")
        }
        if (onProgress != null && plaintextLength == 0L) {
            onProgress(0L, 0L)
        }
    }

    fun parseHeader(headerBytes: ByteArray): EncryptedFileHeader {
        require(headerBytes.size >= HEADER_SIZE) { "Encrypted vault file header truncated" }
        for (i in MAGIC.indices) {
            require(headerBytes[i] == MAGIC[i]) { "Invalid vault file magic" }
        }
        val baseIv = headerBytes.copyOfRange(8, 24)
        val length = ByteBuffer.wrap(headerBytes, 24, 8).long
        require(length >= 0L) { "Invalid plaintext length in vault header" }
        return EncryptedFileHeader(baseIv = baseIv, plaintextLength = length)
    }

    fun decryptFileToStream(
        input: InputStream,
        output: OutputStream,
        keyBytes: ByteArray,
        onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null
    ) {
        val headerBuf = ByteArray(HEADER_SIZE)
        var filled = 0
        while (filled < HEADER_SIZE) {
            val r = input.read(headerBuf, filled, HEADER_SIZE - filled)
            require(r > 0) { "Unexpected EOF reading vault header" }
            filled += r
        }
        val header = parseHeader(headerBuf)
        val total = header.plaintextLength
        val cipher = createCtrCipherAtOffset(keyBytes, header.baseIv, 0L)

        val inBuf = ByteArray(STREAM_BUFFER_SIZE)
        val outBuf = ByteArray(STREAM_BUFFER_SIZE + 32)
        var remaining = total
        var processed = 0L
        var lastReportMs = 0L
        onProgress?.invoke(0L, total)
        while (remaining > 0L) {
            val toRead = minOf(inBuf.size.toLong(), remaining).toInt()
            val read = input.read(inBuf, 0, toRead)
            if (read <= 0) {
                throw EOFException("Truncated encrypted vault stream: $remaining bytes missing")
            }
            val decLen = cipher.update(inBuf, 0, read, outBuf, 0)
            if (decLen > 0) {
                output.write(outBuf, 0, decLen)
            }
            remaining -= read
            processed += read
            if (onProgress != null) {
                val now = System.currentTimeMillis()
                if (now - lastReportMs >= PROGRESS_INTERVAL_MS || remaining == 0L) {
                    lastReportMs = now
                    onProgress(processed, total)
                }
            }
        }
    }

    fun encryptGcm(plaintext: ByteArray, keyBytes: ByteArray): ByteArray {
        val iv = ByteArray(GCM_IV_SIZE).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        return iv + ciphertext
    }

    fun decryptGcm(blob: ByteArray, keyBytes: ByteArray): ByteArray {
        require(blob.size >= GCM_IV_SIZE + 16) { "Corrupt GCM blob" }
        val iv = blob.copyOfRange(0, GCM_IV_SIZE)
        val ciphertext = blob.copyOfRange(GCM_IV_SIZE, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }
}

/**
 * Wraps the random 256-bit vault data key using an Android Keystore hardware-backed master key.
 */
class AndroidVaultKeyManager(context: Context) {
    private val keyFile = File(File(context.filesDir, "vault").apply { mkdirs() }, "vault_master.key")
    @Volatile
    private var cachedDataKey: ByteArray? = null

    fun getOrCreateDataKey(): ByteArray {
        cachedDataKey?.let { return it }
        return synchronized(this) {
            cachedDataKey?.let { return@synchronized it }
            val masterKey = getOrCreateKeystoreMasterKey()
            val dataKey = if (keyFile.exists() && keyFile.length() > 28L) {
                unwrapWithMaster(keyFile.readBytes(), masterKey)
            } else {
                val fresh = VaultCipher.generateRandomKeyBytes()
                keyFile.writeBytes(wrapWithMaster(fresh, masterKey))
                fresh
            }
            cachedDataKey = dataKey
            dataKey
        }
    }

    private fun getOrCreateKeystoreMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    private fun wrapWithMaster(dataKey: ByteArray, masterKey: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val iv = cipher.iv
        val enc = cipher.doFinal(dataKey)
        return byteArrayOf(iv.size.toByte()) + iv + enc
    }

    private fun unwrapWithMaster(blob: ByteArray, masterKey: SecretKey): ByteArray {
        val ivLen = blob[0].toInt() and 0xFF
        val iv = blob.copyOfRange(1, 1 + ivLen)
        val enc = blob.copyOfRange(1 + ivLen, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(enc)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "nodownload_vault_master_v1"
    }
}
