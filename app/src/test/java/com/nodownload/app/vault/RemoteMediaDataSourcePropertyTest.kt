package com.nodownload.app.vault

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Deterministic stateful property & fuzz verification for [RemoteHttpMediaDataSource] across:
 * - Plaintext AND AES-256-CTR encrypted remote streams
 * - Heavy LRU block cache eviction (maxCachedBlocks = 2)
 * - HTTP 206 Partial Content AND HTTP 200 OK fallback (proxy stripping Range header)
 * - Corrupt headers, HTTP 500/404 failures, and post-close invariants
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteMediaDataSourcePropertyTest {

    private fun testSeed(): Long =
        (System.getProperty("test.seed") ?: System.getenv("SEED"))?.trim()?.toLongOrNull() ?: 20261223L

    private fun buildClient(
        blob: ByteArray,
        ignoreRangeHeader: Boolean,
        requestCount: AtomicInteger = AtomicInteger(0)
    ): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestCount.incrementAndGet()
                val req = chain.request()
                if (ignoreRangeHeader) {
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Length", blob.size.toString())
                        .body(blob.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }
                val range = req.header("Range").orEmpty()
                val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range)
                val start = match?.groupValues?.get(1)?.toInt() ?: 0
                if (start >= blob.size) {
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(416)
                        .message("Range Not Satisfiable")
                        .header("Content-Range", "bytes */${blob.size}")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }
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
    fun randomSeekReadsMatchReferencePlaintextUnderEvictionAndHttp200Fallback() {
        val seed = testSeed()
        val rng = Random(seed)
        val salt = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val key = VaultCipher.hashPin("246810", salt)

        val plaintext = rng.nextBytes(65_537 + 19)
        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            ByteArrayInputStream(plaintext),
            plaintext.size.toLong(),
            encOut,
            key
        )
        val encryptedBlob = encOut.toByteArray()

        val configs = listOf(
            Triple(false, false, 4096), // Plaintext + HTTP 206 + small 4KB blocks
            Triple(true, false, 4096),  // Encrypted + HTTP 206 + small 4KB blocks (forces heavy LRU eviction)
            Triple(false, true, 8192),  // Plaintext + HTTP 200 fallback (Range ignored)
            Triple(true, true, 8192)    // Encrypted + HTTP 200 fallback (Range ignored)
        )

        for ((encrypted, ignoreRange, blockSize) in configs) {
            val wireBlob = if (encrypted) encryptedBlob else plaintext
            val reqCounter = AtomicInteger(0)
            val ds = RemoteHttpMediaDataSource(
                url = "http://127.0.0.1:9830/api/v1/stream",
                baseClient = buildClient(wireBlob, ignoreRangeHeader = ignoreRange, requestCount = reqCounter),
                headers = emptyMap(),
                vaultKeyBytes = if (encrypted) key else null,
                blockSize = blockSize,
                maxCachedBlocks = 2 // force frequent cache evictions
            )
            try {
                assertEquals(
                    "SEED=$seed size mismatch enc=$encrypted ignoreRange=$ignoreRange",
                    plaintext.size.toLong(),
                    ds.size
                )

                // 80 randomized reads per configuration (320 total) with sentinel boundary checking
                val sentinel: Byte = 0x5A
                repeat(80) { trial ->
                    when (rng.nextInt(12)) {
                        0 -> assertEquals(-1, ds.readAt(-1L - rng.nextInt(100), ByteArray(16), 0, 16))
                        1 -> assertEquals(-1, ds.readAt(plaintext.size.toLong() + rng.nextInt(100), ByteArray(16), 0, 16))
                        2 -> assertEquals(0, ds.readAt(0L, ByteArray(16), 0, 0))
                        else -> {
                            val pos = rng.nextInt(0, plaintext.size)
                            val reqLen = 1 + rng.nextInt(0, minOf(12_000, plaintext.size - pos + 50))
                            val bufOffset = rng.nextInt(1, 7)
                            val buf = ByteArray(bufOffset + reqLen + 5) { sentinel }
                            val actual = ds.readAt(pos.toLong(), buf, bufOffset, reqLen)
                            val expectedLen = minOf(reqLen, plaintext.size - pos)
                            assertEquals(
                                "SEED=$seed trial=$trial enc=$encrypted ignoreRange=$ignoreRange pos=$pos reqLen=$reqLen",
                                expectedLen,
                                actual
                            )
                            assertArrayEquals(
                                "SEED=$seed trial=$trial enc=$encrypted ignoreRange=$ignoreRange pos=$pos len=$expectedLen",
                                plaintext.copyOfRange(pos, pos + expectedLen),
                                buf.copyOfRange(bufOffset, bufOffset + actual)
                            )
                            // Sentinel bytes before and after written slice must NEVER be overwritten
                            for (i in 0 until bufOffset) {
                                assertEquals("Buffer underflow write at $i", sentinel, buf[i])
                            }
                            for (i in (bufOffset + actual) until buf.size) {
                                assertEquals("Buffer overflow write at $i", sentinel, buf[i])
                            }
                        }
                    }
                }
                assertTrue("Expected multiple block fetches with LRU eviction", reqCounter.get() > 2)
            } finally {
                ds.close()
            }

            // Post-close invariant: every read and getSize MUST return -1 immediately
            assertEquals(-1L, ds.size)
            assertEquals(-1, ds.readAt(0L, ByteArray(16), 0, 16))
        }
    }

    @Test
    fun corruptEncryptedHeaderAndHttpFailuresFailCleanlyWithoutReturningGarbage() {
        val key = VaultCipher.generateRandomKeyBytes()

        // 1. Corrupt magic header -> strictly IllegalArgumentException (never returning garbage)
        val corruptBlob = ByteArray(1024) { 0x42 }
        val corruptDs = RemoteHttpMediaDataSource(
            url = "http://127.0.0.1:9830/api/v1/vault/files/bad/stream",
            baseClient = buildClient(corruptBlob, ignoreRangeHeader = false),
            vaultKeyBytes = key
        )
        assertEquals(-1L, corruptDs.size)
        var threwIllegalArg = false
        try {
            corruptDs.readAt(0L, ByteArray(32), 0, 32)
        } catch (_: IllegalArgumentException) {
            threwIllegalArg = true
        } finally {
            corruptDs.close()
        }
        assertTrue("Expected IllegalArgumentException on corrupt NDVLT001 header", threwIllegalArg)

        // 2. Non-200/206 HTTP status codes (500, 404, 204 No Content, 416) MUST all fail cleanly on both getSize & readAt
        for (badCode in listOf(500, 404, 204, 416)) {
            val errClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(badCode)
                        .message("Err $badCode")
                        .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                        .build()
                }
                .build()
            val errDs = RemoteHttpMediaDataSource(
                url = "http://127.0.0.1:9830/api/v1/files/err/stream",
                baseClient = errClient,
                vaultKeyBytes = null
            )
            assertEquals("Expected -1 size for HTTP $badCode", -1L, errDs.size)
            var threwIo = false
            try {
                errDs.readAt(0L, ByteArray(16), 0, 16)
            } catch (_: IOException) {
                threwIo = true
            } finally {
                errDs.close()
            }
            assertTrue("Expected IOException from readAt on HTTP $badCode", threwIo)
        }
    }
}
