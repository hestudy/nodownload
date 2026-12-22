package com.nodownload.app.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.random.Random

class VaultCryptoTest {

    @Test
    fun aesCtrRandomSeek_matchesExactPlaintextAtArbitraryUnalignedOffsets() {
        val key = VaultCipher.generateRandomKeyBytes()
        val plaintext = Random(42).nextBytes(100_000)

        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            input = ByteArrayInputStream(plaintext),
            plaintextLength = plaintext.size.toLong(),
            output = encOut,
            keyBytes = key
        )
        val encryptedBlob = encOut.toByteArray()
        assertEquals(VaultCipher.HEADER_SIZE + plaintext.size, encryptedBlob.size)

        val header = VaultCipher.parseHeader(encryptedBlob)
        assertEquals(plaintext.size.toLong(), header.plaintextLength)

        // Test random-access seeks across block boundaries, non-16-byte offsets, and near EOF
        val testOffsets = listOf(0, 1, 7, 15, 16, 17, 31, 32, 1023, 65537, 99900)
        for (offset in testOffsets) {
            val len = minOf(257, plaintext.size - offset)
            val cipher = VaultCipher.createCtrCipherAtOffset(key, header.baseIv, offset.toLong())
            val slice = encryptedBlob.copyOfRange(
                VaultCipher.HEADER_SIZE + offset,
                VaultCipher.HEADER_SIZE + offset + len
            )
            val decrypted = cipher.update(slice)
            val expected = plaintext.copyOfRange(offset, offset + len)
            assertArrayEquals("Mismatch at seek offset $offset", expected, decrypted)
        }
    }

    @Test
    fun aesGcm_andFullDecryptStream_roundTripCleanly() {
        val key = VaultCipher.generateRandomKeyBytes()
        val payload = "secret-vault-index-json-内容".toByteArray(Charsets.UTF_8)
        val gcm = VaultCipher.encryptGcm(payload, key)
        assertArrayEquals(payload, VaultCipher.decryptGcm(gcm, key))

        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(ByteArrayInputStream(payload), payload.size.toLong(), encOut, key)
        val decOut = ByteArrayOutputStream()
        VaultCipher.decryptFileToStream(ByteArrayInputStream(encOut.toByteArray()), decOut, key)
        assertArrayEquals(payload, decOut.toByteArray())
    }

    @Test
    fun pbkdf2PinHashing_distinguishesRealDecoyAndInvalidPins() {
        val realSalt = VaultCipher.generateSalt()
        val realHash = VaultCipher.hashPin("123456", realSalt)
        val decoySalt = VaultCipher.generateSalt()
        val decoyHash = VaultCipher.hashPin("000000", decoySalt)

        assertTrue(VaultCipher.verifyPinHash("123456", realSalt, realHash))
        assertFalse(VaultCipher.verifyPinHash("000000", realSalt, realHash))
        assertTrue(VaultCipher.verifyPinHash("000000", decoySalt, decoyHash))
        assertFalse(VaultCipher.verifyPinHash("999999", realSalt, realHash))
    }
}
