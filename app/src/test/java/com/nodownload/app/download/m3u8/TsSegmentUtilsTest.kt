package com.nodownload.app.download.m3u8

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class TsSegmentUtilsTest {

    @Test
    fun stripDisguisedHeader_removesPrependedFakePngHeader() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x11, 0x22)
        val validTs = ByteArray(188 * 4) { 0x1A }
        validTs[0] = 0x47
        validTs[188] = 0x47
        validTs[376] = 0x47
        validTs[564] = 0x47

        val disguised = fakePng + validTs
        val stripped = TsSegmentUtils.stripDisguisedHeader(disguised)

        assertEquals(validTs.size, stripped.size)
        assertArrayEquals(validTs, stripped)
    }

    @Test
    fun stripDisguisedHeader_keepsAlreadyValidTsUnchanged() {
        val validTs = ByteArray(188 * 3) { 0x22 }
        validTs[0] = 0x47
        validTs[188] = 0x47
        validTs[376] = 0x47

        val result = TsSegmentUtils.stripDisguisedHeader(validTs)
        assertArrayEquals(validTs, result)
    }

    @Test
    fun resolveAesIv_andDecryptRoundTrip() {
        val key = ByteArray(16) { (it + 1).toByte() }
        val iv = TsSegmentUtils.resolveAesIv(null, 42L)
        assertEquals(16, iv.size)
        assertEquals(42.toByte(), iv[15])

        val plain = "hello-hls-segment-payload".toByteArray()
        val encCipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        encCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val encrypted = encCipher.doFinal(plain)

        val decrypted = TsSegmentUtils.decryptAes128Cbc(encrypted, key, iv)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun decryptAes128Cbc_stripsOuterFullPngWrapperBeforeDecryption() {
        val key = ByteArray(16) { (it + 7).toByte() }
        val iv = TsSegmentUtils.resolveAesIv(null, 5L)
        val plain = ByteArray(188 * 3) { 0x33 }.apply {
            this[0] = 0x47
            this[188] = 0x47
            this[376] = 0x47
        }

        val encCipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        encCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val ciphertext = encCipher.doFinal(plain)

        // Build realistic fake PNG wrapper ending in IEND + 4-byte CRC
        val fakePng = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x01, 0x12, 0x34, 0x56,
            0x49, 0x45, 0x4E, 0x44, // IEND
            0xAE.toByte(), 0x42, 0x60, 0x82.toByte() // CRC
        )
        val wrapped = fakePng + ciphertext

        val decrypted = TsSegmentUtils.decryptAes128Cbc(wrapped, key, iv)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun decryptAes128Cbc_stripsOuterJpegWrapperBeforeDecryption() {
        val key = ByteArray(16) { (it + 3).toByte() }
        val iv = TsSegmentUtils.resolveAesIv("0x00112233445566778899aabbccddeeff", 0L)
        val plain = "jpeg-disguised-aes-segment".toByteArray()

        val encCipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        encCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val ciphertext = encCipher.doFinal(plain)

        val fakeJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46,
            0xFF.toByte(), 0xD9.toByte() // EOI
        )

        val decrypted = TsSegmentUtils.decryptAes128Cbc(fakeJpeg + ciphertext, key, iv)
        assertArrayEquals(plain, decrypted)
    }
}
