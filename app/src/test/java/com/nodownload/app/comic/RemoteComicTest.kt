package com.nodownload.app.comic

import com.nodownload.app.remote.RemoteWorkerClient
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.vault.VaultCipher
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RemoteComicTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeFakeJpeg(seed: Int, size: Int = 64 * 1024): ByteArray {
        val out = ByteArray(size)
        java.util.Random(seed.toLong() * 31337L + 7L).nextBytes(out)
        out[0] = 0xFF.toByte()
        out[1] = 0xD8.toByte()
        out[2] = 0xFF.toByte()
        out[3] = 0xE0.toByte()
        out[size - 2] = 0xFF.toByte()
        out[size - 1] = 0xD9.toByte()
        return out
    }

    private fun makeZipWithMethod(pages: List<Pair<String, ByteArray>>, method: Int): File {
        val outFile = tempFolder.newFile("test_${method}_${System.nanoTime()}.cbz")
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            for ((name, bytes) in pages) {
                val entry = ZipEntry(name).apply {
                    this.method = method
                    if (method == ZipEntry.STORED) {
                        size = bytes.size.toLong()
                        compressedSize = bytes.size.toLong()
                        crc = CRC32().apply { update(bytes) }.value
                    }
                }
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return outFile
    }

    @Test
    fun remotePublicCbzPageSourceFetchesIndexAndPagesWithAuthHeader() {
        val page0 = makeFakeJpeg(1, 2048)
        val page1 = makeFakeJpeg(2, 3072)
        val seenAuthHeaders = mutableListOf<String?>()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                seenAuthHeaders.add(req.header("Authorization"))
                val path = req.url.encodedPath
                when (path) {
                    "/api/v1/files/f-cbz-1/pages" -> {
                        val json = JSONObject().apply {
                            put("pageCount", 2)
                            put("pages", JSONArray(listOf("0001.jpg", "0002.jpg")))
                        }.toString()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(json.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    "/api/v1/files/f-cbz-1/pages/0" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(page0.toResponseBody("image/jpeg".toMediaType())).build()
                    "/api/v1/files/f-cbz-1/pages/1" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(page1.toResponseBody("image/jpeg".toMediaType())).build()
                    else -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body(ByteArray(0).toResponseBody(null)).build()
                }
            }
            .build()

        val source = RemotePublicCbzPageSource(
            okHttpClient = client,
            baseUrl = "http://127.0.0.1:18080/",
            fileId = "f-cbz-1",
            headers = mapOf("Authorization" to "Bearer secret-tok")
        )
        assertEquals(2, source.pageCount)
        assertEquals(listOf("0001.jpg", "0002.jpg"), source.pageNames)
        assertArrayEquals(page0, source.readPageBytes(0))
        assertArrayEquals(page1, source.readPageBytes(1))
        assertTrue(seenAuthHeaders.all { it == "Bearer secret-tok" })
        source.close()
    }

    @Test
    fun remoteEncryptedCbzPageSourceReadsStoredAndDeflatedViaHttpRangeWithoutFullDownload() {
        for (zipMethod in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            val pages = (1..5).map { idx ->
                "%04d.jpg".format(idx) to makeFakeJpeg(idx * 10, 80 * 1024)
            }
            val plainCbz = makeZipWithMethod(pages, zipMethod)
            val key = VaultCipher.generateRandomKeyBytes()
            val encFile = tempFolder.newFile("remote_enc_${zipMethod}_${System.nanoTime()}.enc")
            plainCbz.inputStream().use { input ->
                encFile.outputStream().use { output ->
                    VaultCipher.encryptStreamToFile(input, plainCbz.length(), output, key)
                }
            }
            val encBytes = encFile.readBytes()
            val bytesTransferred = AtomicLong(0L)
            val rangeRequests = mutableListOf<String>()

            val rangeInterceptor = Interceptor { chain ->
                val req = chain.request()
                val rangeHdr = req.header("Range")
                requireNotNull(rangeHdr) { "Expected HTTP Range header" }
                rangeRequests.add(rangeHdr)
                val match = Regex("""bytes=(\d+)-(\d+)""").find(rangeHdr)!!
                val start = match.groupValues[1].toInt()
                val end = match.groupValues[2].toInt().coerceAtMost(encBytes.size - 1)
                val slice = encBytes.copyOfRange(start, end + 1)
                bytesTransferred.addAndGet(slice.size.toLong())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${encBytes.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }

            val client = OkHttpClient.Builder().addInterceptor(rangeInterceptor).build()
            val src = RemoteEncryptedCbzPageSource(
                okHttpClient = client,
                streamUrl = "http://router.local:8080/api/v1/vault/files/vf-1/stream",
                headers = mapOf("Authorization" to "Bearer tok"),
                keyBytes = key
            )

            assertEquals(5, src.pageCount)
            assertEquals(pages.map { it.first }, src.pageNames)

            // Random access page 4 first — verify bytes transferred is far below full archive size
            val p4 = src.readPageBytes(4)
            assertArrayEquals("Method=$zipMethod page 4 mismatch", pages[4].second, p4)
            assertTrue(
                "Expected ranged partial read (<60% of full ${encBytes.size}), got ${bytesTransferred.get()}",
                bytesTransferred.get() < (encBytes.size * 0.65).toLong()
            )

            // Also verify random access back to page 0 and page 2
            assertArrayEquals("Method=$zipMethod page 0 mismatch", pages[0].second, src.readPageBytes(0))
            assertArrayEquals("Method=$zipMethod page 2 mismatch", pages[2].second, src.readPageBytes(2))
            assertTrue(rangeRequests.size >= 4)
            src.close()
        }
    }

    @Test
    fun remoteWorkerClientSubmitsComicTaskUploadsCbzAndParsesComicFileList() = runBlocking {
        var capturedSubmitJson: JSONObject? = null
        var capturedUploadTitle: String? = null
        var capturedUploadPrivate: String? = null
        var capturedUploadVaultKey: String? = null
        var capturedUploadBytes: ByteArray? = null

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "POST" && path == "/api/v1/tasks" -> {
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        capturedSubmitJson = JSONObject(buf.readUtf8())
                        val respJson = JSONObject().apply {
                            put("alreadyActive", false)
                            put(
                                "task",
                                JSONObject().apply {
                                    put("id", "rt-comic-1")
                                    put("title", capturedSubmitJson!!.getString("title"))
                                    put("url", capturedSubmitJson!!.getString("url"))
                                    put("type", "COMIC")
                                    put("comicSpecJson", capturedSubmitJson!!.getString("comicSpecJson"))
                                    put("status", "QUEUED")
                                    put("isPrivate", true)
                                }
                            )
                        }.toString()
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(202).message("Accepted")
                            .body(respJson.toResponseBody("application/json".toMediaType())).build()
                    }
                    req.method == "POST" && path == "/api/v1/comics/upload" -> {
                        capturedUploadTitle = req.header("X-Comic-Title")
                        capturedUploadPrivate = req.header("X-Comic-Private")
                        capturedUploadVaultKey = req.header("X-Vault-Key-B64")
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        capturedUploadBytes = buf.readByteArray()
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(201).message("Created")
                            .body("""{"ok":true,"isPrivate":true}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    req.method == "GET" && path == "/api/v1/files" -> {
                        val body = """
                            {
                              "files": [
                                {
                                  "id": "rf-comic-1",
                                  "title": "远端画廊漫画",
                                  "fileName": "远端画廊漫画.cbz",
                                  "sizeBytes": 123456,
                                  "mediaKind": "comic",
                                  "pageCount": 18,
                                  "addedAt": 1710000000000
                                }
                              ]
                            }
                        """.trimIndent()
                        Response.Builder()
                            .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(body.toResponseBody("application/json".toMediaType())).build()
                    }
                    else -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body(ByteArray(0).toResponseBody(null)).build()
                }
            }
            .build()

        val workerClient = RemoteWorkerClient(client)
        val spec = ComicDownloadSpec(
            mode = ComicExtractionMode.GALLERY_INDEX,
            pageUrl = "https://e-hentai.org/g/2152147/b7fb87c505/",
            viewerUrls = listOf("https://e-hentai.org/s/aaa/2152147-1"),
            maxPages = 5,
            requestDelayMs = 1500L
        )
        val submitRes = workerClient.submitComicTask(
            baseUrl = "http://127.0.0.1:18080",
            token = "tok-1",
            title = "测试画廊",
            spec = spec,
            headers = mapOf("Cookie" to "nw=1"),
            isPrivate = true,
            vaultKeyB64 = "BASE64KEY=="
        )
        assertNull(submitRes.errorMessage)
        assertNotNull(submitRes.task)
        assertEquals(MediaType.COMIC, submitRes.task!!.type)
        assertEquals("COMIC", capturedSubmitJson!!.getString("type"))
        assertEquals(true, capturedSubmitJson!!.getBoolean("isPrivate"))
        assertEquals("BASE64KEY==", capturedSubmitJson!!.getString("vaultKeyB64"))
        assertEquals(spec.mode, ComicDownloadSpec.fromJson(submitRes.task!!.comicSpecJson!!).mode)

        // Upload CBZ
        val sampleCbz = makeZipWithMethod(listOf("0001.jpg" to makeFakeJpeg(9, 1024)), ZipEntry.STORED)
        val uploadRes = workerClient.uploadComicCbz(
            baseUrl = "http://127.0.0.1:18080",
            token = "tok-1",
            cbzFile = sampleCbz,
            title = "禁漫 第1话",
            isPrivate = true,
            vaultKeyB64 = "BASE64KEY=="
        )
        assertTrue(uploadRes.isSuccess)
        assertEquals("禁漫 第1话", URLDecoder.decode(capturedUploadTitle!!, "UTF-8"))
        assertEquals("true", capturedUploadPrivate)
        assertEquals("BASE64KEY==", capturedUploadVaultKey)
        assertArrayEquals(sampleCbz.readBytes(), capturedUploadBytes)

        // Parse remote comic file list
        val files = workerClient.listFiles("http://127.0.0.1:18080", "tok-1").getOrThrow()
        assertEquals(1, files.size)
        assertTrue(files[0].isComic)
        assertEquals("comic", files[0].mediaKind)
        assertEquals(18, files[0].pageCount)
    }

    @Test
    fun comicDownloadSpecRoundTripsUploadToRemoteFlag() {
        val original = ComicDownloadSpec(
            mode = ComicExtractionMode.CANVAS,
            pageUrl = "https://18comic.vip/photo/1487581",
            canvasQuality = 0.9,
            canvasSelectedIndices = listOf(0, 1),
            sourceTabId = "tab-9",
            uploadToRemoteAfterPack = true
        )
        val decoded = ComicDownloadSpec.fromJson(original.toJson())
        assertEquals(true, decoded.uploadToRemoteAfterPack)
        assertEquals(listOf(0, 1), decoded.canvasSelectedIndices)
        assertEquals(ComicExtractionMode.CANVAS, decoded.mode)
    }

    @Test
    fun uploadComicCbzUsesExtendedWriteTimeoutAndFriendlyTimeoutError() = runBlocking {
        var observedWriteTimeoutMs = -1
        val timeoutClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                observedWriteTimeoutMs = chain.writeTimeoutMillis()
                throw java.net.SocketTimeoutException("timeout")
            }
            .build()

        val workerClient = RemoteWorkerClient(timeoutClient)
        val sampleCbz = makeZipWithMethod(listOf("0001.jpg" to makeFakeJpeg(3, 1024)), ZipEntry.STORED)
        val res = workerClient.uploadComicCbz(
            baseUrl = "http://127.0.0.1:18080",
            token = "tok-1",
            cbzFile = sampleCbz,
            title = "超时测试"
        )
        assertTrue(res.isFailure)
        assertTrue(
            "Expected extended writeTimeout (>= 5min) for CBZ uploads, got ${observedWriteTimeoutMs}ms",
            observedWriteTimeoutMs >= 5 * 60 * 1000
        )
        assertTrue(
            "Expected friendly timeout message, got: ${res.exceptionOrNull()?.message}",
            res.exceptionOrNull()?.message.orEmpty().contains("超时")
        )
    }

    @Test
    fun remoteEncryptedCbzParallelOpenCoalescedPrefetchAndL0L2CachesMinimizeRequests() {
        RemoteComicMemoryCache.clearAll()
        val pages = (1..6).map { idx ->
            "%04d.jpg".format(idx) to makeFakeJpeg(idx * 23, 60 * 1024)
        }
        val plainCbz = makeZipWithMethod(pages, ZipEntry.STORED)
        val key = VaultCipher.generateRandomKeyBytes()
        val encFile = tempFolder.newFile("coalesced_enc_${System.nanoTime()}.enc")
        plainCbz.inputStream().use { input ->
            encFile.outputStream().use { output ->
                VaultCipher.encryptStreamToFile(input, plainCbz.length(), output, key)
            }
        }
        val encBytes = encFile.readBytes()
        val httpRequestCount = java.util.concurrent.atomic.AtomicInteger(0)

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                httpRequestCount.incrementAndGet()
                val rangeHdr = req.header("Range")!!
                val match = Regex("""bytes=(\d+)-(\d+)""").find(rangeHdr)!!
                val start = match.groupValues[1].toInt()
                val end = match.groupValues[2].toInt().coerceAtMost(encBytes.size - 1)
                val slice = encBytes.copyOfRange(start, end + 1)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("Content-Range", "bytes $start-$end/${encBytes.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val url = "http://router.local:8080/api/v1/vault/files/vf-fast/stream"
        val src = RemoteEncryptedCbzPageSource(
            okHttpClient = client,
            streamUrl = url,
            headers = mapOf("Authorization" to "Bearer tok"),
            keyBytes = key,
            knownTotalCipherBytes = encBytes.size.toLong()
        )
        assertEquals(6, src.pageCount)
        val openReqs = httpRequestCount.get()
        assertEquals("Parallel open should issue exactly 2 Range calls (header + tail)", 2, openReqs)

        // Coalesced batch prefetch for contiguous pages 1, 2, 3 -> ONE single HTTP Range request!
        src.prefetchPages(listOf(1, 2, 3))
        assertEquals(
            "Expected 3 contiguous pages coalesced into 1 Range request",
            openReqs + 1,
            httpRequestCount.get()
        )

        // Reading pages 1, 2, 3 now hits L2 RAM cache with ZERO additional network calls
        val beforeRead = httpRequestCount.get()
        assertArrayEquals(pages[1].second, src.readPageBytes(1))
        assertArrayEquals(pages[2].second, src.readPageBytes(2))
        assertArrayEquals(pages[3].second, src.readPageBytes(3))
        assertEquals("Expected 0 extra HTTP calls for prefetched L2 cached pages", beforeRead, httpRequestCount.get())
        src.close()

        // Reopening same remote encrypted comic hits L0 RAM index cache with ZERO HTTP calls
        val beforeReopen = httpRequestCount.get()
        val reopened = RemoteEncryptedCbzPageSource(
            okHttpClient = client,
            streamUrl = url,
            headers = mapOf("Authorization" to "Bearer tok"),
            keyBytes = key,
            knownTotalCipherBytes = encBytes.size.toLong()
        )
        assertEquals(6, reopened.pageCount)
        assertEquals("Expected 0 HTTP calls on L0 cached reopen", beforeReopen, httpRequestCount.get())
        reopened.close()

        // Clearing vault caches forces fresh index fetch on next open
        RemoteComicMemoryCache.clearVaultCaches()
        val afterClear = RemoteEncryptedCbzPageSource(
            okHttpClient = client,
            streamUrl = url,
            headers = mapOf("Authorization" to "Bearer tok"),
            keyBytes = key,
            knownTotalCipherBytes = encBytes.size.toLong()
        )
        assertTrue(httpRequestCount.get() > beforeReopen)
        afterClear.close()
    }

    @Test
    fun remotePublicCbzUsesDiskCacheSmoothModeQueryAndL0IndexCache() {
        RemoteComicMemoryCache.clearAll()
        val page0 = makeFakeJpeg(55, 2048)
        val page1 = makeFakeJpeg(56, 2048)
        val networkCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val seenUrls = mutableListOf<String>()

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                networkCalls.incrementAndGet()
                seenUrls.add(req.url.toString())
                when (req.url.encodedPath) {
                    "/api/v1/files/f-cache-1/pages" -> {
                        val json = JSONObject().apply {
                            put("pageCount", 2)
                            put("pages", JSONArray(listOf("0001.jpg", "0002.jpg")))
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(json.toResponseBody("application/json".toMediaType())).build()
                    }
                    "/api/v1/files/f-cache-1/pages/0" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(page0.toResponseBody("image/jpeg".toMediaType())).build()
                    "/api/v1/files/f-cache-1/pages/1" -> Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(page1.toResponseBody("image/jpeg".toMediaType())).build()
                    else -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body(ByteArray(0).toResponseBody(null)).build()
                }
            }
            .build()

        val diskCache = tempFolder.newFolder("comic_disk_cache")
        val first = RemotePublicCbzPageSource(
            okHttpClient = client,
            baseUrl = "http://127.0.0.1:18080",
            fileId = "f-cache-1",
            headers = emptyMap(),
            smoothMaxWidth = 1440,
            diskCacheDir = diskCache
        )
        assertArrayEquals(page0, first.readPageBytes(0))
        assertArrayEquals(page1, first.readPageBytes(1))
        assertTrue(seenUrls.any { it.contains("maxWidth=1440") })
        first.close()

        // Reopen with same disk cache -> 0 network requests for both index (L0) and pages (disk L2)!
        val callsBeforeReopen = networkCalls.get()
        val second = RemotePublicCbzPageSource(
            okHttpClient = client,
            baseUrl = "http://127.0.0.1:18080",
            fileId = "f-cache-1",
            headers = emptyMap(),
            smoothMaxWidth = 1440,
            diskCacheDir = diskCache
        )
        assertArrayEquals(page0, second.readPageBytes(0))
        assertArrayEquals(page1, second.readPageBytes(1))
        assertEquals("Expected 0 network calls on disk+L0 cached reopen", callsBeforeReopen, networkCalls.get())
        second.close()
    }
}
