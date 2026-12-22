package com.nodownload.app.download

import com.nodownload.app.download.m3u8.M3u8Downloader
import com.nodownload.app.download.mp4.Mp4Downloader
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DownloaderResumeTest {

    @Test
    fun m3u8CachesPlaylistAndSkipsAlreadyDownloadedSegmentsOnRetry() = runBlocking {
        val tempDir = Files.createTempDirectory("m3u8_resume_test").toFile()
        val playlistHits = AtomicInteger(0)
        val seg0Hits = AtomicInteger(0)
        val seg1ShouldFail = AtomicInteger(1)
        val seg0Finished = CountDownLatch(1)

        // Valid 188-byte MPEG-TS packets starting with sync byte 0x47
        val ts0 = ByteArray(188 * 2) { idx -> if (idx % 188 == 0) 0x47 else 0x11 }
        val ts1 = ByteArray(188 * 2) { idx -> if (idx % 188 == 0) 0x47 else 0x22 }

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    path.endsWith("/sub/index.m3u8") -> {
                        val hit = playlistHits.incrementAndGet()
                        if (hit > 1) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(403)
                                .message("Token Expired")
                                .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                                .build()
                        } else {
                            val body = """
                                #EXTM3U
                                #EXT-X-VERSION:3
                                #EXT-X-TARGETDURATION:4
                                #EXTINF:4.0,
                                seg0.ts
                                #EXTINF:4.0,
                                seg1.ts
                                #EXT-X-ENDLIST
                            """.trimIndent()
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(body.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                                .build()
                        }
                    }
                    path.endsWith("/sub/seg0.ts") -> {
                        seg0Hits.incrementAndGet()
                        seg0Finished.countDown()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(ts0.toResponseBody("video/mp2t".toMediaType()))
                            .build()
                    }
                    path.endsWith("/sub/seg1.ts") -> {
                        if (seg1ShouldFail.get() > 0) {
                            // Wait deterministically for seg0 to complete before failing seg1
                            seg0Finished.await(5, TimeUnit.SECONDS)
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(500)
                                .message("Transient Error")
                                .body(ByteArray(0).toResponseBody("text/plain".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(ts1.toResponseBody("video/mp2t".toMediaType()))
                                .build()
                        }
                    }
                    else -> error("Unexpected path: $path")
                }
            }
            .build()

        try {
            val downloader = M3u8Downloader(client, concurrency = 2)
            val cacheFile = File(tempDir, "playlist.m3u8")
            val playlistUrl = "https://cdn.example.com/sub/index.m3u8"

            // First attempt: caches playlist, downloads seg0, fails on seg1
            val pl1 = downloader.resolveMediaPlaylist(playlistUrl, null, emptyMap(), cacheFile)
            assertTrue(cacheFile.exists())
            val failed = runCatching {
                downloader.download(pl1, emptyMap(), tempDir) {}
            }.isFailure
            assertTrue("First attempt should fail on seg1", failed)
            assertEquals(1, seg0Hits.get())
            assertTrue(File(tempDir, "000000.ts").exists())

            // Second attempt: playlist URL would return 403, but local cached playlist.m3u8 + seg0.ts are reused!
            seg1ShouldFail.set(0)
            val pl2 = downloader.resolveMediaPlaylist(playlistUrl, null, emptyMap(), cacheFile)
            val result = downloader.download(pl2, emptyMap(), tempDir) {}

            assertEquals("Playlist URL must NOT be re-fetched when cached", 1, playlistHits.get())
            assertEquals("Already-downloaded seg0.ts must NOT be re-downloaded", 1, seg0Hits.get())
            assertEquals(2, result.files.size)
            assertArrayEquals(ts0, result.files[0].readBytes())
            assertArrayEquals(ts1, result.files[1].readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mp4SingleStreamResumesViaHttpRangeFromPartialFile() = runBlocking {
        val tempDir = Files.createTempDirectory("mp4_resume_test").toFile()
        val payload = ByteArray(128 * 1024) { idx -> (idx * 31 and 0xFF).toByte() }
        val rangeResumeSeen = AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val range = req.header("Range")
                if (range == "bytes=0-0") {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes 0-0/${payload.size}")
                        .body(payload.copyOfRange(0, 1).toResponseBody("video/mp4".toMediaType()))
                        .build()
                } else if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore("-").toInt()
                    if (start > 0) rangeResumeSeen.incrementAndGet()
                    val slice = payload.copyOfRange(start, payload.size)
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
                        .body(slice.toResponseBody("video/mp4".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(payload.toResponseBody("video/mp4".toMediaType()))
                        .build()
                }
            }
            .build()

        try {
            val outputFile = File(tempDir, "raw.mp4")
            val partialLen = 64 * 1024
            File(tempDir, "raw.mp4.tmp").writeBytes(payload.copyOfRange(0, partialLen))

            val downloader = Mp4Downloader(client, chunkCount = 4)
            downloader.download("https://cdn.example.com/clip.mp4", emptyMap(), outputFile, tempDir) {}

            assertTrue("Single-stream MP4 must send Range resume header", rangeResumeSeen.get() >= 1)
            assertArrayEquals(payload, outputFile.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
