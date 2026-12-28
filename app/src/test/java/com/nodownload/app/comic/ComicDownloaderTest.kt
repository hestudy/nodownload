package com.nodownload.app.comic

import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ComicDownloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun fakeJpeg(tag: Int): ByteArray {
        val header = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val payload = ByteArray(256) { ((it + tag * 17) and 0xFF).toByte() }
        return header + payload
    }

    private fun fakePng(tag: Int): ByteArray {
        val header = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val payload = ByteArray(256) { ((it + tag * 31) and 0xFF).toByte() }
        return header + payload
    }

    private fun mockClient(handler: (Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain.request()) })
            .build()
    }

    private fun resp(req: Request, code: Int, contentType: String, body: ByteArray): Response {
        return Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .header("Content-Type", contentType)
            .body(body.toResponseBody(contentType.toMediaType()))
            .build()
    }

    @Test
    fun webtoonDownloadEnforcesHeadersSupportsCheckpointsAndPacksCbz() = runTest {
        val page0Hits = AtomicInteger(0)
        val pages = listOf(fakeJpeg(0), fakePng(1), fakeJpeg(2), fakePng(3))
        val base = "https://comic.local"

        val client = mockClient { req ->
            val cookie = req.header("Cookie").orEmpty()
            val referer = req.header("Referer").orEmpty()
            if (!cookie.contains("auth=valid") || !referer.contains("/chapter/1")) {
                return@mockClient resp(req, 403, "text/plain", "Forbidden".toByteArray())
            }
            val idx = req.url.encodedPath.substringAfterLast('/').substringBefore('.').toInt()
            if (idx == 0) page0Hits.incrementAndGet()
            val ct = if (idx % 2 == 1) "image/png" else "image/jpeg"
            resp(req, 200, ct, pages[idx])
        }

        val workDir = tempFolder.newFolder("webtoon_work")
        // Pre-populate page 0 checkpoint to verify resume skips already-downloaded pages
        val pagesDir = File(workDir, "pages").apply { mkdirs() }
        File(pagesDir, "00000.jpg").writeBytes(pages[0])

        val spec = ComicDownloadSpec(
            mode = ComicExtractionMode.WEBTOON,
            pageUrl = "$base/chapter/1",
            imageUrls = (0..3).map { "$base/img/$it.bin" }
        )
        val headers = mapOf(
            "Cookie" to "auth=valid",
            "Referer" to "$base/chapter/1",
            "User-Agent" to "TestAgent/1.0"
        )

        val downloader = ComicDownloader(client, webtoonConcurrency = 3)
        val result = downloader.download(
            title = "条漫测试章节",
            spec = spec,
            headers = headers,
            workDir = workDir,
            onProgress = {}
        )

        assertEquals(0, page0Hits.get()) // Resumed from checkpoint!
        assertEquals(4, result.pageCount)
        assertTrue(result.cbzFile.exists())

        CbzArchive.openPlain(result.cbzFile).use { src ->
            assertEquals(4, src.pageCount)
            assertEquals(listOf("0001.jpg", "0002.png", "0003.jpg", "0004.png"), src.pageNames)
            pages.forEachIndexed { idx, expected ->
                assertArrayEquals(expected, src.readPageBytes(idx))
            }
        }
    }

    @Test
    fun galleryIndexCrawlsPaginationAndHandlesNlReloadFallback() = runTest {
        val base = "https://eh.local"
        val imgs = (1..4).map { fakeJpeg(it) }
        val reloadTriggered = AtomicInteger(0)

        val client = mockClient { req ->
            val path = req.url.encodedPath
            val query = req.url.query.orEmpty()
            when {
                path == "/g/100/tok/" -> {
                    val html = if (query.contains("p=1")) {
                        """
                        <div id="gdt">
                          <a href="$base/s/h3/100-3"><img src="t3.jpg"></a>
                          <a href="$base/s/h4/100-4"><img src="t4.jpg"></a>
                        </div>
                        """.trimIndent()
                    } else {
                        """
                        <table class="ptt"><tr><td><a href="$base/g/100/tok/?p=1">2</a></td></tr></table>
                        <div id="gdt">
                          <a href="$base/s/h1/100-1"><img src="t1.jpg"></a>
                          <a href="$base/s/h2/100-2"><img src="t2.jpg"></a>
                        </div>
                        """.trimIndent()
                    }
                    resp(req, 200, "text/html", html.toByteArray())
                }

                path.startsWith("/s/") -> {
                    val num = path.substringAfterLast('-').toInt()
                    val isReload = query.contains("nl=node2")
                    if (isReload) reloadTriggered.incrementAndGet()
                    val imgHref = if (num == 2 && !isReload) {
                        "$base/bad-node/2.jpg"
                    } else {
                        "$base/good-node/$num.jpg"
                    }
                    val html = """
                        <html><body>
                          <a id="next" href="$base/s/h${num + 1}/100-${num + 1}">
                            <img id="img" src="$imgHref" />
                          </a>
                          <a onclick="return nl('node2')">Reload</a>
                        </body></html>
                    """.trimIndent()
                    resp(req, 200, "text/html", html.toByteArray())
                }

                path.startsWith("/bad-node/") -> resp(req, 500, "text/plain", "Node Error".toByteArray())

                path.startsWith("/good-node/") -> {
                    val num = path.substringAfterLast('/').substringBefore('.').toInt()
                    resp(req, 200, "image/jpeg", imgs[num - 1])
                }

                else -> resp(req, 404, "text/plain", "Not Found".toByteArray())
            }
        }

        val spec = ComicDownloadSpec(
            mode = ComicExtractionMode.GALLERY_INDEX,
            pageUrl = "$base/g/100/tok/",
            viewerUrls = listOf("$base/s/h1/100-1", "$base/s/h2/100-2"),
            paginationUrls = listOf("$base/g/100/tok/?p=1"),
            maxPages = 10,
            requestDelayMs = 10L
        )
        val workDir = tempFolder.newFolder("gallery_idx_work")
        val result = ComicDownloader(client).download(
            title = "画廊目录测试",
            spec = spec,
            headers = mapOf("Cookie" to "ipb_member_id=1"),
            workDir = workDir,
            onProgress = {}
        )

        assertEquals(1, reloadTriggered.get())
        assertEquals(4, result.pageCount)
        CbzArchive.openPlain(result.cbzFile).use { src ->
            assertEquals(4, src.pageCount)
            imgs.forEachIndexed { i, expected ->
                assertArrayEquals(expected, src.readPageBytes(i))
            }
        }
    }

    @Test
    fun gallerySingleModeFollowsNextChainAndStopsOnLoop() = runTest {
        val base = "https://single.local"
        val imgs = (1..3).map { fakeJpeg(10 + it) }

        val client = mockClient { req ->
            val path = req.url.encodedPath
            when {
                path.startsWith("/page/") -> {
                    val num = path.substringAfterLast('/').toInt()
                    val nextNum = if (num < 3) num + 1 else 1 // Page 3 loops back to page 1
                    val html = """
                        <html><body>
                          <a rel="next" href="$base/page/$nextNum">Next</a>
                          <img id="img" src="$base/pic/$num.jpg" />
                        </body></html>
                    """.trimIndent()
                    resp(req, 200, "text/html", html.toByteArray())
                }

                path.startsWith("/pic/") -> {
                    val num = path.substringAfterLast('/').substringBefore('.').toInt()
                    resp(req, 200, "image/jpeg", imgs[num - 1])
                }

                else -> resp(req, 404, "text/plain", "Not Found".toByteArray())
            }
        }

        val spec = ComicDownloadSpec(
            mode = ComicExtractionMode.GALLERY_SINGLE,
            pageUrl = "$base/page/1",
            singleStartPageUrl = "$base/page/1",
            singleFirstImageUrl = "$base/pic/1.jpg",
            singleNextPageUrl = "$base/page/2",
            maxPages = 20,
            requestDelayMs = 10L
        )
        val workDir = tempFolder.newFolder("gallery_single_work")
        val result = ComicDownloader(client).download(
            title = "单页跟随测试",
            spec = spec,
            headers = emptyMap(),
            workDir = workDir,
            onProgress = {}
        )

        assertEquals(3, result.pageCount)
        CbzArchive.openPlain(result.cbzFile).use { src ->
            assertEquals(3, src.pageCount)
            imgs.forEachIndexed { i, expected ->
                assertArrayEquals(expected, src.readPageBytes(i))
            }
        }
    }

    @Test
    fun comicSpecAndScanResultRoundTripJsonCleanly() {
        val original = ComicDownloadSpec(
            mode = ComicExtractionMode.GALLERY_INDEX,
            pageUrl = "https://e-hentai.org/g/1/abc/",
            viewerUrls = listOf("https://e-hentai.org/s/1/1-1"),
            paginationUrls = listOf("https://e-hentai.org/g/1/abc/?p=1"),
            maxPages = 80,
            requestDelayMs = 2500L,
            preferOriginalImage = true,
            canvasQuality = 1.0,
            canvasFormat = "png",
            canvasSelectedIndices = listOf(0, 1, 2),
            sourceTabId = "tab-42"
        )
        val restored = ComicDownloadSpec.fromJson(original.toJson())
        assertEquals(original, restored)

        val scanJson = JSONObject(
            """
            {
              "title": "禁漫测试章节",
              "pageUrl": "https://jm.example/photo/12345",
              "headers": {"Cookie": "sid=xyz"},
              "recommendedMode": "CANVAS",
              "webtoonImages": [{"index": 0, "url": "https://cdn/1.webp", "width": 800, "height": 1200}],
              "canvasCount": 12,
              "mixedPanelCount": 12,
              "galleryIndex": null,
              "gallerySingle": null
            }
            """.trimIndent()
        )
        val scan = ComicScanResult.fromJson(scanJson)
        assertEquals(ComicExtractionMode.CANVAS, scan.recommendedMode)
        assertEquals(12, scan.canvasCount)
        assertEquals("sid=xyz", scan.headers["Cookie"])
    }

    @Test
    fun galleryPreferOriginalDownloadsOriginalPngAndFallsBackWhenQuotaBlocked() = runTest {
        val base = "https://eh.local"
        val origP1 = fakePng(88)
        val stdP2 = fakeJpeg(99)

        val client = mockClient { req ->
            val path = req.url.encodedPath
            when {
                path == "/s/h1/200-1" -> {
                    val html = """
                        <html><body>
                          <img id="img" src="$base/std/1.jpg" />
                          <div id="i7"><a href="$base/fullimg.php?p=1">Download original</a></div>
                        </body></html>
                    """.trimIndent()
                    resp(req, 200, "text/html", html.toByteArray())
                }
                path == "/s/h2/200-2" -> {
                    val html = """
                        <html><body>
                          <img id="img" src="$base/std/2.jpg" />
                          <div id="i7"><a href="$base/fullimg.php?p=2">Download original</a></div>
                        </body></html>
                    """.trimIndent()
                    resp(req, 200, "text/html", html.toByteArray())
                }
                path == "/fullimg.php" && req.url.queryParameter("p") == "1" ->
                    resp(req, 200, "image/png", origP1)
                path == "/fullimg.php" && req.url.queryParameter("p") == "2" ->
                    resp(req, 403, "text/html", "<html>quota exceeded</html>".toByteArray())
                path == "/std/2.jpg" ->
                    resp(req, 200, "image/jpeg", stdP2)
                else -> resp(req, 404, "text/plain", "Not Found".toByteArray())
            }
        }

        val spec = ComicDownloadSpec(
            mode = ComicExtractionMode.GALLERY_INDEX,
            pageUrl = "$base/g/200/tok/",
            viewerUrls = listOf("$base/s/h1/200-1", "$base/s/h2/200-2"),
            maxPages = 10,
            requestDelayMs = 5L,
            preferOriginalImage = true
        )
        val result = ComicDownloader(client).download(
            title = "原图优先测试",
            spec = spec,
            headers = emptyMap(),
            workDir = tempFolder.newFolder("orig_pref_work"),
            onProgress = {}
        )

        assertEquals(2, result.pageCount)
        CbzArchive.openPlain(result.cbzFile).use { src ->
            assertEquals(listOf("0001.png", "0002.jpg"), src.pageNames)
            assertArrayEquals(origP1, src.readPageBytes(0))
            assertArrayEquals(stdP2, src.readPageBytes(1))
        }
    }
}
