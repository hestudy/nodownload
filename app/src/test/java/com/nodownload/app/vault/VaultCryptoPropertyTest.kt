package com.nodownload.app.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import javax.crypto.AEADBadTagException
import kotlin.random.Random

class VaultCryptoPropertyTest {

    @Test
    fun ctrCounterMatchesExact128BitBigIntegerArithmeticAcross500RandomCases() {
        val rng = Random(20261222L)
        val twoPow128 = BigInteger.ONE.shiftLeft(128)

        val edgeIvs = listOf(
            ByteArray(16) { 0x00 },
            ByteArray(16) { 0xFF.toByte() },
            ByteArray(16) { idx -> if (idx >= 12) 0xFF.toByte() else 0x00 },
            ByteArray(16) { idx -> if (idx == 15) 0xFE.toByte() else 0xFF.toByte() }
        )
        val edgeOffsets = listOf(0L, 1L, 2L, 255L, 256L, 65535L, 65536L, Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong() + 99L)

        // Edge cases
        for (iv in edgeIvs) {
            for (blockIdx in edgeOffsets) {
                verifyCtrCounter(iv, blockIdx, twoPow128)
            }
        }

        // 500 random IV + blockIndex pairs
        repeat(500) {
            val iv = rng.nextBytes(16)
            val blockIdx = rng.nextLong(0L, 1L shl 40)
            verifyCtrCounter(iv, blockIdx, twoPow128)
        }
    }

    private fun verifyCtrCounter(baseIv: ByteArray, blockIdx: Long, mod2Pow128: BigInteger) {
        val actual = VaultCipher.computeCtrIv(baseIv, blockIdx)
        val expectedInt = BigInteger(1, baseIv)
            .add(BigInteger.valueOf(blockIdx))
            .mod(mod2Pow128)
        val raw = expectedInt.toByteArray()
        val expected = ByteArray(16)
        val copyLen = minOf(raw.size, 16)
        System.arraycopy(raw, raw.size - copyLen, expected, 16 - copyLen, copyLen)
        assertArrayEquals("CTR IV mismatch for blockIdx=$blockIdx", expected, actual)
    }

    @Test
    fun randomSeekCtrDecryptEqualsPlaintextSliceAcross600SlicesAndBoundarySizes() {
        val rng = Random(424242L)
        val key = VaultCipher.generateRandomKeyBytes()
        val sizes = listOf(0, 1, 15, 16, 17, 31, 32, 33, 255, 4097, 65537)

        for (size in sizes) {
            val plaintext = rng.nextBytes(size)
            val encOut = ByteArrayOutputStream()
            VaultCipher.encryptStreamToFile(
                input = ByteArrayInputStream(plaintext),
                plaintextLength = size.toLong(),
                output = encOut,
                keyBytes = key
            )
            val encryptedBlob = encOut.toByteArray()
            val header = VaultCipher.parseHeader(encryptedBlob)
            assertEquals(size.toLong(), header.plaintextLength)
            assertEquals(VaultCipher.HEADER_SIZE + size, encryptedBlob.size)

            // Full sequential decrypt check
            val decOut = ByteArrayOutputStream()
            VaultCipher.decryptFileToStream(ByteArrayInputStream(encryptedBlob), decOut, key)
            assertArrayEquals("Full decrypt failed for size=$size", plaintext, decOut.toByteArray())

            if (size == 0) continue

            // Random unaligned offset & chunk-size reads
            val trials = if (size >= 4096) 150 else 35
            repeat(trials) {
                val offset = rng.nextInt(0, size)
                val maxLen = size - offset
                val len = rng.nextInt(1, maxLen + 1)

                val cipher = VaultCipher.createCtrCipherAtOffset(key, header.baseIv, offset.toLong())
                val ctSlice = encryptedBlob.copyOfRange(
                    VaultCipher.HEADER_SIZE + offset,
                    VaultCipher.HEADER_SIZE + offset + len
                )
                val decrypted = cipher.update(ctSlice) ?: ByteArray(0)
                val expected = plaintext.copyOfRange(offset, offset + len)
                assertArrayEquals("Random seek mismatch size=$size offset=$offset len=$len", expected, decrypted)
            }
        }
    }

    @Test
    fun gcmRoundtripAndSingleBitTamperRejectionAcross200RandomPayloads() {
        val rng = Random(987654L)
        val key = VaultCipher.generateRandomKeyBytes()

        // Explicitly include empty (0-byte) payload
        val emptyBlob = VaultCipher.encryptGcm(ByteArray(0), key)
        assertArrayEquals(ByteArray(0), VaultCipher.decryptGcm(emptyBlob, key))

        repeat(200) {
            val len = rng.nextInt(0, 4096)
            val plain = rng.nextBytes(len)
            val blob1 = VaultCipher.encryptGcm(plain, key)
            val blob2 = VaultCipher.encryptGcm(plain, key)

            // Fresh random IV guarantees non-deterministic ciphertext
            assertFalse("GCM blobs should not repeat IV", blob1.contentEquals(blob2))
            assertArrayEquals(plain, VaultCipher.decryptGcm(blob1, key))

            // Flip 1 random bit anywhere in IV, ciphertext, or authentication tag -> MUST fail
            val tampered = blob1.copyOf()
            val bytePos = rng.nextInt(0, tampered.size)
            val bitMask = 1 shl rng.nextInt(0, 8)
            tampered[bytePos] = (tampered[bytePos].toInt() xor bitMask).toByte()
            try {
                VaultCipher.decryptGcm(tampered, key)
                fail("Expected AEADBadTagException on tampered byte=$bytePos")
            } catch (_: AEADBadTagException) {
                // Expected
            }
        }
    }

    @Test
    fun rejectsNegativeOffsetsAndCorruptHeaders() {
        val key = VaultCipher.generateRandomKeyBytes()
        val iv = ByteArray(16)
        assertThrowsIllegalArgument { VaultCipher.computeCtrIv(iv, -1L) }
        assertThrowsIllegalArgument { VaultCipher.createCtrCipherAtOffset(key, iv, -5L) }
        assertThrowsIllegalArgument { VaultCipher.parseHeader(ByteArray(10)) }
        assertThrowsIllegalArgument { VaultCipher.parseHeader(ByteArray(32) { 0x41 }) }
        assertThrowsIllegalArgument { VaultCipher.decryptGcm(ByteArray(27), key) }
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected
        }
    }
}
