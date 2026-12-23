package com.nodownload.app.vault

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteHttpMediaDataSourceTest {

    private fun buildRangeMockClient(
        blob: ByteArray,
        expectedAuth: String,
        requestCounter: AtomicInteger
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            requestCounter.incrementAndGet()
            val req = chain.request()
            assertEquals(expectedAuth, req.header("Authorization"))
            assertEquals("identity", req.header("Accept-Encoding"))
            val range = req.header("Range").orEmpty()
            val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range)
            val start = match?.groupValues?.get(1)?.toInt() ?: 0
            val endRaw = match?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt()
            val end = (endRaw ?: (blob.size - 1)).coerceAtMost(blob.size - 1)
            val slice = blob.copyOfRange(start, end + 1)

            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(206)
                .message("Partial Content")
                .header("Content-Range", "bytes $start-$end/${blob.size}")
                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                .build()
        }
        .build()

    @Test
    fun plaintextRangeReadsUseBlockCacheAndServeCrossBlockOffsets() {
        val raw = ByteArray(140_000)
        Random(7).nextBytes(raw)

        val requests = AtomicInteger(0)
        val client = buildRangeMockClient(raw, "Bearer tok-1", requests)

        val ds = RemoteHttpMediaDataSource(
            url = "http://100.127.244.12:9830/api/v1/files/f1/stream",
            baseClient = client,
            headers = mapOf("Authorization" to "Bearer tok-1"),
            vaultKeyBytes = null,
            blockSize = 32 * 1024,
            maxCachedBlocks = 8
        )
        try {
            assertEquals(raw.size.toLong(), ds.size)
            assertEquals(1, requests.get()) // single RTT initializes size + block 0

            // Repeated reads inside block 0 hit memory cache with zero additional HTTP calls
            val buf1 = ByteArray(4096)
            assertEquals(4096, ds.readAt(0L, buf1, 0, buf1.size))
            assertArrayEquals(raw.copyOfRange(0, 4096), buf1)

            val buf2 = ByteArray(1024)
            assertEquals(1024, ds.readAt(12_345L, buf2, 0, buf2.size))
            assertArrayEquals(raw.copyOfRange(12_345, 12_345 + 1024), buf2)
            assertEquals(1, requests.get())

            // Cross-block read spanning block 0 -> block 1 -> block 2
            val crossOffset = 30_000
            val crossLen = 40_000
            val crossBuf = ByteArray(crossLen)
            assertEquals(crossLen, ds.readAt(crossOffset.toLong(), crossBuf, 0, crossLen))
            assertArrayEquals(raw.copyOfRange(crossOffset, crossOffset + crossLen), crossBuf)
            assertEquals(3, requests.get())

            // Out-of-bounds read returns -1
            assertEquals(-1, ds.readAt(raw.size.toLong(), buf2, 0, 16))
        } finally {
            ds.close()
        }
    }

    @Test
    fun encryptedRemoteMediaDataSourceDecryptsArbitraryOffsetsWithSingleRttHeader() {
        val salt = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val key = VaultCipher.hashPin("246810", salt)
        val plaintext = ByteArray(110_000 + 23)
        Random(99).nextBytes(plaintext)

        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            ByteArrayInputStream(plaintext),
            plaintext.size.toLong(),
            encOut,
            key
        )
        val encryptedBlob = encOut.toByteArray()

        val requests = AtomicInteger(0)
        val client = buildRangeMockClient(encryptedBlob, "Bearer vault-tok", requests)

        val ds = RemoteHttpMediaDataSource(
            url = "http://100.127.244.12:9830/api/v1/vault/files/v1/stream",
            baseClient = client,
            headers = mapOf("Authorization" to "Bearer vault-tok"),
            vaultKeyBytes = key,
            blockSize = 32 * 1024,
            maxCachedBlocks = 8
        )
        try {
            assertEquals(plaintext.size.toLong(), ds.size)
            assertEquals(1, requests.get()) // header + block 0 fetched in 1 RTT

            val testReads = listOf(
                0 to 512,
                7 to 2048,
                32_750 to 4096, // crosses 32KB block boundary + unaligned AES-CTR offset
                95_000 to 10_000,
                (plaintext.size - 41) to 100 // clamps cleanly at EOF
            )
            for ((pos, reqLen) in testReads) {
                val buf = ByteArray(reqLen)
                val expectedLen = minOf(reqLen, plaintext.size - pos)
                val actual = ds.readAt(pos.toLong(), buf, 0, reqLen)
                assertEquals("Read length mismatch at pos=$pos", expectedLen, actual)
                assertArrayEquals(
                    "Plaintext mismatch at pos=$pos",
                    plaintext.copyOfRange(pos, pos + expectedLen),
                    buf.copyOf(actual)
                )
            }
        } finally {
            ds.close()
        }
    }

    @Test
    fun truncatedRangeBlockIsNotCachedAndRetriesCleanly() {
        RemotePrefixCache.clear()
        val raw = ByteArray(40_000)
        Random(123).nextBytes(raw)
        val attempts = AtomicInteger(0)

        val flakyClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val n = attempts.incrementAndGet()
                val req = chain.request()
                val range = req.header("Range").orEmpty()
                val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range)
                val start = match?.groupValues?.get(1)?.toInt() ?: 0
                val endRaw = match?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt()
                val end = (endRaw ?: (raw.size - 1)).coerceAtMost(raw.size - 1)
                // First request for block 1 returns truncated partial body; retry returns full block
                val slice = if (start > 0 && n == 2) {
                    raw.copyOfRange(start, start + 100)
                } else {
                    raw.copyOfRange(start, end + 1)
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${raw.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val ds = RemoteHttpMediaDataSource(
            url = "http://100.127.244.12:9830/api/v1/files/flaky/stream",
            baseClient = flakyClient,
            blockSize = 16 * 1024,
            maxCachedBlocks = 4
        )
        try {
            assertEquals(raw.size.toLong(), ds.size)
            val buf = ByteArray(10_000)
            assertEquals(10_000, ds.readAt(16_384L, buf, 0, 10_000))
            assertArrayEquals(raw.copyOfRange(16_384, 26_384), buf)
            assertEquals(3, attempts.get()) // block 0 + truncated block 1 + retried block 1
        } finally {
            ds.close()
        }
    }

    @Test
    fun parseTotalLengthFromContentRange_handlesValidAndInvalidHeaders() {
        assertEquals(1024L, RemoteHttpMediaDataSource.parseTotalLengthFromContentRange("bytes 0-511/1024"))
        assertEquals(9876543210L, RemoteHttpMediaDataSource.parseTotalLengthFromContentRange("bytes 0-262143/9876543210"))
        assertNull(RemoteHttpMediaDataSource.parseTotalLengthFromContentRange("bytes 0-511/*"))
        assertNull(RemoteHttpMediaDataSource.parseTotalLengthFromContentRange(null))
        assertNull(RemoteHttpMediaDataSource.parseTotalLengthFromContentRange("invalid"))
    }
}
