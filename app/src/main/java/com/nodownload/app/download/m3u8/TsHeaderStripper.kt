package com.nodownload.app.download.m3u8

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object TsSegmentUtils {
    private const val TS_SYNC_BYTE: Byte = 0x47
    private const val TS_PACKET_SIZE = 188

    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_IEND = byteArrayOf(0x49, 0x45, 0x4E, 0x44) // "IEND"
    private val GIF_MAGIC = byteArrayOf(0x47, 0x49, 0x46, 0x38) // "GIF8"

    /**
     * Strips fake PNG/JPEG/GIF wrappers prepended OUTSIDE an AES-128 ciphertext block.
     * Supports:
     * - Full PNG image prefix (locates IEND + 4-byte CRC)
     * - Truncated fake PNG header when remaining payload is 16-byte AES block aligned
     * - Full JPEG image prefix (locates EOI 0xFF 0xD9)
     * - GIF8 header prefix
     */
    fun stripOuterImageWrapperForAes(bytes: ByteArray): ByteArray {
        if (bytes.size <= 16) return bytes

        // 1. PNG signature: 89 50 4E 47 0D 0A 1A 0A
        if (startsWith(bytes, PNG_MAGIC)) {
            val iendIdx = indexOfSequence(bytes, PNG_IEND, start = 8, limit = minOf(bytes.size, 65536))
            if (iendIdx >= 0) {
                val payloadStart = iendIdx + 4 + 4 // "IEND" + 4-byte CRC
                if (payloadStart < bytes.size && (bytes.size - payloadStart) % 16 == 0) {
                    return bytes.copyOfRange(payloadStart, bytes.size)
                }
            }
            // Fallback: truncated PNG header (common 8..256 byte prefix)
            val remainder = bytes.size % 16
            if (remainder != 0 && bytes.size > remainder + 16) {
                // Only strip if exact 8-byte signature makes it block-aligned
                if ((bytes.size - 8) % 16 == 0) {
                    return bytes.copyOfRange(8, bytes.size)
                }
            }
        }

        // 2. JPEG signature: FF D8 FF ... FF D9
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            val scanLimit = minOf(bytes.size - 2, 65536)
            for (i in 3..scanLimit) {
                if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                    val payloadStart = i + 2
                    if (payloadStart < bytes.size && (bytes.size - payloadStart) % 16 == 0) {
                        return bytes.copyOfRange(payloadStart, bytes.size)
                    }
                }
            }
        }

        // 3. GIF signature: GIF8... (if trailer 0x3B makes remaining payload 16-byte aligned)
        if (startsWith(bytes, GIF_MAGIC)) {
            val scanLimit = minOf(bytes.size - 16, 65536)
            for (i in 6..scanLimit) {
                if (bytes[i] == 0x3B.toByte() && (bytes.size - (i + 1)) % 16 == 0) {
                    return bytes.copyOfRange(i + 1, bytes.size)
                }
            }
        }

        return bytes
    }

    /**
     * Strips fake PNG/JPG/GIF image headers prepended by anti-leech CDNs to MPEG-TS segments.
     * Scans up to 32 KB for 3 consecutive 188-byte MPEG-TS sync markers (0x47).
     */
    fun stripDisguisedHeader(bytes: ByteArray, maxScanBytes: Int = 32768): ByteArray {
        if (bytes.size < TS_PACKET_SIZE * 3) return bytes
        if (bytes[0] == TS_SYNC_BYTE &&
            bytes[TS_PACKET_SIZE] == TS_SYNC_BYTE &&
            bytes[TS_PACKET_SIZE * 2] == TS_SYNC_BYTE
        ) {
            return bytes
        }
        val scanLimit = minOf(bytes.size - TS_PACKET_SIZE * 2 - 1, maxScanBytes)
        for (i in 1..scanLimit) {
            if (bytes[i] == TS_SYNC_BYTE &&
                bytes[i + TS_PACKET_SIZE] == TS_SYNC_BYTE &&
                bytes[i + TS_PACKET_SIZE * 2] == TS_SYNC_BYTE
            ) {
                return bytes.copyOfRange(i, bytes.size)
            }
        }
        return bytes
    }

    /**
     * Resolves 16-byte IV for HLS AES-128-CBC:
     * Uses explicit IV hex if present, otherwise 16-byte big-endian MEDIA-SEQUENCE per RFC 8216.
     */
    fun resolveAesIv(ivHex: String?, sequence: Long): ByteArray {
        if (!ivHex.isNullOrBlank()) {
            val clean = ivHex.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
            return ByteArray(16) { idx ->
                clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
            }
        }
        return ByteBuffer.allocate(16).putLong(0L).putLong(sequence).array()
    }

    fun decryptAes128Cbc(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        require(key.size == 16) { "AES-128 密钥长度异常：期望 16 字节，实际 ${key.size} 字节" }
        val cleanCiphertext = stripOuterImageWrapperForAes(data)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(cleanCiphertext)
    }

    private fun startsWith(bytes: ByteArray, prefix: ByteArray): Boolean {
        if (bytes.size < prefix.size) return false
        for (i in prefix.indices) {
            if (bytes[i] != prefix[i]) return false
        }
        return true
    }

    private fun indexOfSequence(bytes: ByteArray, needle: ByteArray, start: Int, limit: Int): Int {
        val end = minOf(limit, bytes.size) - needle.size
        for (i in start..end) {
            var matched = true
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return i
        }
        return -1
    }
}
