package com.nodownload.app.vault

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EncryptedRemoteHttpDataSourceTest {

    @Before
    fun setUp() {
        RemotePrefixCache.clear()
    }

    @After
    fun tearDown() {
        RemotePrefixCache.clear()
    }

    @Test
    fun streamsAndDecryptsArbitraryRangeOffsetsOverHttp() {
        val salt = "0123456789abcdef".toByteArray(Charsets.UTF_8)
        val key = VaultCipher.hashPin("246810", salt)

        val plaintext = ByteArray(150_000 + 17)
        Random(42).nextBytes(plaintext)

        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            ByteArrayInputStream(plaintext),
            plaintext.size.toLong(),
            encOut,
            key
        )
        val encryptedBlob = encOut.toByteArray()
        assertEquals(VaultCipher.HEADER_SIZE + plaintext.size, encryptedBlob.size)

        val expectedAuth = "Bearer secret-token"
        val httpRequestCount = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                httpRequestCount.incrementAndGet()
                val req = chain.request()
                assertEquals(expectedAuth, req.header("Authorization"))
                assertEquals("identity", req.header("Accept-Encoding"))
                val range = req.header("Range").orEmpty()
                val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range)
                val start = match?.groupValues?.get(1)?.toInt() ?: 0
                val endRaw = match?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt()
                val end = (endRaw ?: (encryptedBlob.size - 1)).coerceAtMost(encryptedBlob.size - 1)
                val slice = encryptedBlob.copyOfRange(start, end + 1)

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${encryptedBlob.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val transferredBytes = AtomicLong(0L)
        val listener = object : TransferListener {
            override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                transferredBytes.addAndGet(bytesTransferred.toLong())
            }
            override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        }

        val factory = EncryptedRemoteHttpDataSource.Factory(
            okHttpClient = mockClient,
            authHeaders = mapOf("Authorization" to expectedAuth),
            keyBytes = key,
            transferListener = listener
        )
        val uri = Uri.parse("http://100.127.244.12:9830/api/v1/vault/files/abcdef012345/stream")

        val testRanges = listOf(
            0L to plaintext.size.toLong(),
            7L to 2048L,
            16L to 4096L,
            65537L to 12345L,
            (plaintext.size - 53).toLong() to 53L
        )

        var expectedTransferredTotal = 0L
        for ((pos, len) in testRanges) {
            val ds = factory.createDataSource()
            try {
                val openedLen = ds.open(DataSpec(uri, pos, len))
                assertEquals(len, openedLen)

                val out = ByteArrayOutputStream()
                val buf = ByteArray(1024)
                while (true) {
                    val n = ds.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    out.write(buf, 0, n)
                }
                val expected = plaintext.copyOfRange(pos.toInt(), (pos + len).toInt())
                assertArrayEquals("Mismatch at pos=$pos len=$len", expected, out.toByteArray())
                expectedTransferredTotal += len
            } finally {
                ds.close()
            }
        }
        // Single-RTT inline header fetch on initial pos=0 + 1 request per subsequent range (5 total, never 6)
        assertEquals(testRanges.size, httpRequestCount.get())
        assertEquals(expectedTransferredTotal, transferredBytes.get())
    }

    @Test
    fun boundedChunkStreamingRecoversFromPrematureEofAndTransientIoError() {
        val salt = "fedcba9876543210".toByteArray(Charsets.UTF_8)
        val key = VaultCipher.hashPin("135790", salt)
        val plaintext = ByteArray(90_000 + 13)
        Random(42).nextBytes(plaintext)
        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            ByteArrayInputStream(plaintext),
            plaintext.size.toLong(),
            encOut,
            key
        )
        val encryptedBlob = encOut.toByteArray()

        val reqCounter = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val callNum = reqCounter.incrementAndGet()
                val req = chain.request()
                val range = req.header("Range").orEmpty()
                val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range)
                val start = match?.groupValues?.get(1)?.toInt() ?: 0
                val endRaw = match?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt()
                val end = (endRaw ?: (encryptedBlob.size - 1)).coerceAtMost(encryptedBlob.size - 1)

                // Inject a transient IOException on request #3
                if (callNum == 3) {
                    throw IOException("Simulated Mesh socket reset")
                }

                // Inject a premature EOF (truncate body in half) on request #2
                val sliceEnd = if (callNum == 2 && end - start > 1000) {
                    start + (end - start) / 2
                } else {
                    end
                }
                val slice = encryptedBlob.copyOfRange(start, sliceEnd + 1)

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${encryptedBlob.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val url = "http://100.127.244.12:9830/api/v1/vault/files/test-eof/stream"
        val ds = EncryptedRemoteHttpDataSource(
            okHttpClient = client,
            authHeaders = mapOf("Authorization" to "Bearer tok"),
            keyBytes = key,
            chunkSizeBytes = 20 * 1024L
        )
        try {
            val totalLen = ds.open(DataSpec(Uri.parse(url)))
            assertEquals(plaintext.size.toLong(), totalLen)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(7919)
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                assertTrue("Expected positive read count, got $n", n > 0)
                out.write(buf, 0, n)
            }
            assertArrayEquals(plaintext, out.toByteArray())
            assertTrue("Expected >= 6 HTTP Range requests, got ${reqCounter.get()}", reqCounter.get() >= 6)
        } finally {
            ds.close()
        }
    }

    @Test
    fun initialPlaybackPopulatesRemotePrefixCacheForZeroRttLiveFrameReads() {
        val salt = "fedcba9876543210".toByteArray(Charsets.UTF_8)
        val key = VaultCipher.hashPin("135790", salt)
        val plaintext = ByteArray(90_000 + 13)
        Random(42).nextBytes(plaintext)
        val encOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(
            ByteArrayInputStream(plaintext),
            plaintext.size.toLong(),
            encOut,
            key
        )
        val encryptedBlob = encOut.toByteArray()

        val playbackReqs = AtomicInteger(0)
        val previewReqs = AtomicInteger(0)

        fun buildClient(counter: AtomicInteger): OkHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                counter.incrementAndGet()
                val req = chain.request()
                val range = req.header("Range").orEmpty()
                val match = Regex("""bytes=(\d+)-(\d*)""").matchEntire(range)
                val start = match?.groupValues?.get(1)?.toInt() ?: 0
                val endRaw = match?.groupValues?.get(2)?.takeIf { it.isNotEmpty() }?.toInt()
                val end = (endRaw ?: (encryptedBlob.size - 1)).coerceAtMost(encryptedBlob.size - 1)
                val slice = encryptedBlob.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${encryptedBlob.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val url = "http://100.127.244.12:9830/api/v1/vault/files/shared-prefix/stream"
        val playDs = EncryptedRemoteHttpDataSource(
            okHttpClient = buildClient(playbackReqs),
            authHeaders = emptyMap(),
            keyBytes = key,
            chunkSizeBytes = 64 * 1024L
        )
        try {
            playDs.open(DataSpec(Uri.parse(url)))
            val head = ByteArray(40_000)
            var got = 0
            while (got < head.size) {
                val n = playDs.read(head, got, head.size - got)
                assertTrue(n > 0)
                got += n
            }
            assertArrayEquals(plaintext.copyOfRange(0, head.size), head)
        } finally {
            playDs.close()
        }

        // RemoteHttpMediaDataSource serves header + first 32 KB with ZERO HTTP requests
        val previewDs = RemoteHttpMediaDataSource(
            url = url,
            baseClient = buildClient(previewReqs),
            vaultKeyBytes = key,
            blockSize = 16 * 1024,
            maxCachedBlocks = 8
        )
        try {
            assertEquals(plaintext.size.toLong(), previewDs.size)
            val probe = ByteArray(20_000)
            assertEquals(probe.size, previewDs.readAt(0L, probe, 0, probe.size))
            assertArrayEquals(plaintext.copyOfRange(0, probe.size), probe)
            assertEquals("Expected 0 network calls when reading cached prefix", 0, previewReqs.get())
        } finally {
            previewDs.close()
        }
    }
}
