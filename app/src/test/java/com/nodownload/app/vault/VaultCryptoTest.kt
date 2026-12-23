package com.nodownload.app.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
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

    @Test
    fun encryptAndDecryptProgressCallbacks_reportMonotonicCompletion() {
        val key = VaultCipher.generateRandomKeyBytes()
        val plaintext = Random(123).nextBytes(600_000)

        val encSamples = mutableListOf<Pair<Long, Long>>()
        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            input = ByteArrayInputStream(plaintext),
            plaintextLength = plaintext.size.toLong(),
            output = encOut,
            keyBytes = key
        ) { done, total ->
            encSamples += done to total
        }
        assertTrue(encSamples.isNotEmpty())
        assertEquals(0L, encSamples.first().first)
        assertEquals(plaintext.size.toLong(), encSamples.last().first)
        assertEquals(plaintext.size.toLong(), encSamples.last().second)
        assertTrue(encSamples.zipWithNext().all { (a, b) -> b.first >= a.first })

        val decSamples = mutableListOf<Pair<Long, Long>>()
        val decOut = ByteArrayOutputStream()
        VaultCipher.decryptFileToStream(
            input = ByteArrayInputStream(encOut.toByteArray()),
            output = decOut,
            keyBytes = key
        ) { done, total ->
            decSamples += done to total
        }
        assertArrayEquals(plaintext, decOut.toByteArray())
        assertTrue(decSamples.isNotEmpty())
        assertEquals(0L, decSamples.first().first)
        assertEquals(plaintext.size.toLong(), decSamples.last().first)
        assertEquals(plaintext.size.toLong(), decSamples.last().second)
        assertTrue(decSamples.zipWithNext().all { (a, b) -> b.first >= a.first })
    }

    @Test
    fun crossLanguageGoldenVectors_matchGoAndOpenSslAcross128BitWraparound() {
        val key = VaultCipher.hashPin("246810", "0123456789abcdef".toByteArray(Charsets.UTF_8))
        val keyHex = key.joinToString("") { "%02x".format(it) }
        assertEquals("b89f43c55077a79d5eb107eff2b11e2db522ccd42e1c018dd8cd1d4c4942b1bd", keyHex)

        val baseIv = hexToBytes("fffffffffffffffffffffffffffffffe")
        val ct = hexToBytes("a73e8fc4ad935da80f1959c5ffe3789c281ee51a07af8f7300dddfe916804b27afb07cf2835cd335948d688bede0099123")
        val wantPlain = "NoDownload-CrossLang-CTR-Vector-0123456789ABCDEF!".toByteArray(Charsets.UTF_8)

        for (off in listOf(0, 1, 15, 16, 31, 32, 33, 48)) {
            val cipher = VaultCipher.createCtrCipherAtOffset(key, baseIv, off.toLong())
            val slice = ct.copyOfRange(off, ct.size)
            val dec = cipher.update(slice) ?: ByteArray(0)
            assertArrayEquals("Golden CTR mismatch at offset=$off", wantPlain.copyOfRange(off, wantPlain.size), dec)
        }
    }

    @Test
    fun truncatedStreamsThrowEofExceptionInsteadOfSilentDataLoss() {
        val key = VaultCipher.generateRandomKeyBytes()
        val plaintext = Random(77).nextBytes(4096)

        // 1. Encrypt with declared length > actual stream bytes MUST throw EOFException
        try {
            VaultCipher.encryptStreamToFile(
                input = ByteArrayInputStream(plaintext),
                plaintextLength = (plaintext.size + 100).toLong(),
                output = ByteArrayOutputStream(),
                keyBytes = key
            )
            fail("Expected EOFException on truncated plaintext input")
        } catch (_: EOFException) {
            // Expected
        }

        // 2. Decrypt truncated ciphertext MUST throw EOFException (never silently export corrupt file)
        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(ByteArrayInputStream(plaintext), plaintext.size.toLong(), encOut, key)
        val truncatedEnc = encOut.toByteArray().copyOf(VaultCipher.HEADER_SIZE + 1000)
        try {
            VaultCipher.decryptFileToStream(
                input = ByteArrayInputStream(truncatedEnc),
                output = ByteArrayOutputStream(),
                keyBytes = key
            )
            fail("Expected EOFException on truncated ciphertext stream")
        } catch (_: EOFException) {
            // Expected
        }
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
