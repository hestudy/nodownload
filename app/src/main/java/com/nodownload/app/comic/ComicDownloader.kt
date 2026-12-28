package com.nodownload.app.comic

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeBase64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class ComicDownloadProgress(
    val completedPages: Int,
    val totalPages: Int,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val stageDetail: String
)

data class ComicDownloadResult(
    val cbzFile: File,
    val pageCount: Int,
    val sizeBytes: Long
)

/**
 * Multi-mode comic downloader supporting:
 * 1. WEBTOON: concurrent direct image fetch with full anti-hotlink headers & per-page checkpoints.
 * 2. CANVAS: live GeckoView `<canvas>` auto-scroll capture for scrambled comic sites (e.g. JM).
 * 3. GALLERY_INDEX / GALLERY_SINGLE: sequential rate-limited HTML+image crawler with Cookie reuse
 *    and E-Hentai `nl` reload-token fallback.
 *
 * All modes checkpoint pages to disk for seamless pause/resume and pack into standard `.cbz`.
 */
class ComicDownloader(
    private val okHttpClient: OkHttpClient,
    private val comicBridge: ComicBridge? = null,
    private val webtoonConcurrency: Int = 4
) {
    suspend fun download(
        title: String,
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        workDir: File,
        onProgress: (ComicDownloadProgress) -> Unit,
        onEnterPacking: () -> Unit = {}
    ): ComicDownloadResult = withContext(Dispatchers.IO) {
        val pagesDir = File(workDir, "pages").apply { mkdirs() }

        when (spec.mode) {
            ComicExtractionMode.WEBTOON -> {
                downloadWebtoon(spec, headers, pagesDir, onProgress)
            }
            ComicExtractionMode.GALLERY_INDEX -> {
                downloadGalleryIndex(spec, headers, workDir, pagesDir, onProgress)
            }
            ComicExtractionMode.GALLERY_SINGLE -> {
                downloadGallerySingle(spec, headers, workDir, pagesDir, onProgress)
            }
            ComicExtractionMode.CANVAS -> {
                downloadCanvas(spec, headers, pagesDir, onProgress)
            }
        }

        val orderedPages = collectOrderedPageFiles(pagesDir)
        if (orderedPages.isEmpty()) {
            throw IOException("未成功获取到任何漫画图片页面")
        }

        onEnterPacking()
        val outputCbz = File(workDir, "comic.cbz")
        val totalPages = orderedPages.size
        val downloadedBytes = orderedPages.sumOf { it.length() }
        CbzArchive.packToCbz(
            imageFiles = orderedPages,
            outputCbz = outputCbz,
            title = title
        ) { packed, total ->
            onProgress(
                ComicDownloadProgress(
                    completedPages = packed,
                    totalPages = total,
                    downloadedBytes = downloadedBytes,
                    speedBytesPerSec = 0L,
                    stageDetail = "打包 CBZ ($packed / $total 页)..."
                )
            )
        }

        ComicDownloadResult(
            cbzFile = outputCbz,
            pageCount = totalPages,
            sizeBytes = outputCbz.length()
        )
    }

    private suspend fun downloadWebtoon(
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        pagesDir: File,
        onProgress: (ComicDownloadProgress) -> Unit
    ) = coroutineScope {
        val urls = spec.imageUrls
        require(urls.isNotEmpty()) { "条漫图片列表为空" }
        val total = urls.size
        val semaphore = Semaphore(webtoonConcurrency.coerceIn(1, 6))
        val completed = AtomicInteger(0)
        val totalBytes = AtomicLong(0L)
        val startMs = System.currentTimeMillis()

        // Pre-count resumed checkpoint pages
        urls.indices.forEach { idx ->
            val existing = findExistingPageFile(pagesDir, idx)
            if (existing != null) {
                completed.incrementAndGet()
                totalBytes.addAndGet(existing.length())
            }
        }
        if (completed.get() > 0) {
            onProgress(
                ComicDownloadProgress(
                    completedPages = completed.get(),
                    totalPages = total,
                    downloadedBytes = totalBytes.get(),
                    speedBytesPerSec = 0L,
                    stageDetail = "条漫直采 ${completed.get()} / $total 页（断点续传）"
                )
            )
        }

        val failures = AtomicInteger(0)
        val jobs = urls.mapIndexed { idx, imgUrl ->
            async(Dispatchers.IO) {
                if (findExistingPageFile(pagesDir, idx) != null) return@async
                semaphore.withPermit {
                    try {
                        val bytes = fetchImageBytesWithRetry(imgUrl, headers)
                        writePageAtomically(pagesDir, idx, bytes, extensionHintFromUrl(imgUrl))
                        val done = completed.incrementAndGet()
                        val accBytes = totalBytes.addAndGet(bytes.size.toLong())
                        val speed = computeSpeed(accBytes, startMs)
                        onProgress(
                            ComicDownloadProgress(
                                completedPages = done,
                                totalPages = total,
                                downloadedBytes = accBytes,
                                speedBytesPerSec = speed,
                                stageDetail = "条漫直采 $done / $total 页"
                            )
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        failures.incrementAndGet()
                    }
                }
            }
        }
        jobs.awaitAll()

        if (completed.get() == 0) {
            throw IOException("条漫图片下载全部失败（共 ${failures.get()} 张失败），请检查防盗链或网络")
        }
    }

    private suspend fun downloadGalleryIndex(
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        workDir: File,
        pagesDir: File,
        onProgress: (ComicDownloadProgress) -> Unit
    ) {
        val indexCacheFile = File(workDir, "gallery_index.json")
        val viewerUrls = if (indexCacheFile.exists()) {
            loadStringList(indexCacheFile)
        } else {
            val discovered = LinkedHashSet<String>(spec.viewerUrls)
            val visitedPagination = LinkedHashSet<String>().apply { add(spec.pageUrl) }
            val paginationQueue = ArrayDeque<String>()
            spec.paginationUrls.forEach { if (visitedPagination.add(it)) paginationQueue.addLast(it) }

            var crawledIndexPages = 1
            while (paginationQueue.isNotEmpty() && discovered.size < spec.maxPages && crawledIndexPages < 50) {
                val nextIndexUrl = paginationQueue.removeFirst()
                onProgress(
                    ComicDownloadProgress(
                        completedPages = 0,
                        totalPages = discovered.size.coerceAtLeast(1),
                        downloadedBytes = 0L,
                        speedBytesPerSec = 0L,
                        stageDetail = "收集画廊目录第 ${crawledIndexPages + 1} 页（已发现 ${discovered.size} 页）..."
                    )
                )
                if (spec.requestDelayMs > 0L) {
                    delay(spec.requestDelayMs)
                }
                val html = runCatching { fetchTextWithRetry(nextIndexUrl, headers) }.getOrNull() ?: continue
                crawledIndexPages++
                val parsed = GalleryHtmlParser.parseGalleryIndexPage(html, nextIndexUrl)
                parsed.viewerUrls.forEach { if (discovered.size < spec.maxPages) discovered.add(it) }
                parsed.paginationUrls.forEach { if (visitedPagination.add(it)) paginationQueue.addLast(it) }
            }
            val finalList = discovered.take(spec.maxPages)
            saveStringList(indexCacheFile, finalList)
            finalList
        }

        if (viewerUrls.isEmpty()) {
            throw IOException("画廊目录未解析到任何单页链接")
        }

        val total = viewerUrls.size
        var accBytes = 0L
        var doneCount = 0
        val startMs = System.currentTimeMillis()
        var lastFetched = false

        for ((idx, viewerUrl) in viewerUrls.withIndex()) {
            val existing = findExistingPageFile(pagesDir, idx)
            if (existing != null) {
                doneCount++
                accBytes += existing.length()
                continue
            }

            if (lastFetched && spec.requestDelayMs > 0L) {
                delay(spec.requestDelayMs)
            }
            lastFetched = true

            onProgress(
                ComicDownloadProgress(
                    completedPages = doneCount,
                    totalPages = total,
                    downloadedBytes = accBytes,
                    speedBytesPerSec = computeSpeed(accBytes, startMs),
                    stageDetail = "画廊限速抓取 ${doneCount + 1} / $total 页..."
                )
            )

            val viewerHeaders = headersWithReferer(headers, spec.pageUrl)
            val html = fetchTextWithRetry(viewerUrl, viewerHeaders)
            val parsed = GalleryHtmlParser.parseViewerPage(html, viewerUrl)
            val imgUrl = parsed.imageUrl
                ?: throw IOException("第 ${idx + 1} 页未找到图片地址 ($viewerUrl)")

            val imgHeaders = headersWithReferer(headers, viewerUrl)
            var chosenUrl = imgUrl
            val origBytes = if (spec.preferOriginalImage && !parsed.originalImageUrl.isNullOrBlank()) {
                runCatching { fetchImageBytesOnce(parsed.originalImageUrl, imgHeaders) }.getOrNull()?.also {
                    chosenUrl = parsed.originalImageUrl
                }
            } else null

            val bytes = origBytes ?: try {
                fetchImageBytesWithRetry(imgUrl, imgHeaders)
            } catch (ce: CancellationException) {
                throw ce
            } catch (firstErr: Throwable) {
                val reloadToken = parsed.reloadToken
                if (reloadToken != null) {
                    val reloadUrl = GalleryHtmlParser.appendQueryParam(viewerUrl, "nl", reloadToken)
                    if (spec.requestDelayMs > 0L) delay(minOf(spec.requestDelayMs, 1000L))
                    val retryHtml = fetchTextWithRetry(reloadUrl, viewerHeaders)
                    val retryParsed = GalleryHtmlParser.parseViewerPage(retryHtml, reloadUrl)
                    val retryImgUrl = retryParsed.imageUrl ?: throw firstErr
                    chosenUrl = retryImgUrl
                    fetchImageBytesWithRetry(retryImgUrl, headersWithReferer(headers, reloadUrl))
                } else {
                    throw firstErr
                }
            }

            writePageAtomically(pagesDir, idx, bytes, extensionHintFromUrl(chosenUrl))
            doneCount++
            accBytes += bytes.size
            onProgress(
                ComicDownloadProgress(
                    completedPages = doneCount,
                    totalPages = total,
                    downloadedBytes = accBytes,
                    speedBytesPerSec = computeSpeed(accBytes, startMs),
                    stageDetail = "画廊限速抓取 $doneCount / $total 页"
                )
            )
        }
    }

    private suspend fun downloadGallerySingle(
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        workDir: File,
        pagesDir: File,
        onProgress: (ComicDownloadProgress) -> Unit
    ) {
        val stateFile = File(workDir, "gallery_single_state.json")
        val visited = LinkedHashSet<String>()
        var nextIndex: Int
        var nextPageUrl: String?
        var accBytes = collectOrderedPageFiles(pagesDir).sumOf { it.length() }
        val startMs = System.currentTimeMillis()

        if (stateFile.exists()) {
            val st = JSONObject(stateFile.readText())
            nextIndex = st.optInt("nextIndex", 0)
            nextPageUrl = st.optString("nextPageUrl").takeIf { it.isNotBlank() && it != "null" }
            val arr = st.optJSONArray("visited")
            if (arr != null) {
                for (i in 0 until arr.length()) visited.add(arr.optString(i))
            }
        } else {
            nextIndex = 0
            val startUrl = spec.singleStartPageUrl ?: spec.pageUrl
            visited.add(startUrl)
            // Page 0: if we already have first image URL from DOM scan, fetch it directly without extra HTML fetch
            val firstImg = spec.singleFirstImageUrl
            if (!firstImg.isNullOrBlank()) {
                val firstHeaders = headersWithReferer(headers, startUrl)
                var chosenFirst = firstImg
                val bytes = (if (spec.preferOriginalImage && !spec.singleFirstOriginalImageUrl.isNullOrBlank()) {
                    runCatching { fetchImageBytesOnce(spec.singleFirstOriginalImageUrl, firstHeaders) }.getOrNull()?.also {
                        chosenFirst = spec.singleFirstOriginalImageUrl
                    }
                } else null) ?: fetchImageBytesWithRetry(firstImg, firstHeaders)
                writePageAtomically(pagesDir, 0, bytes, extensionHintFromUrl(chosenFirst))
                accBytes += bytes.size
                nextIndex = 1
                nextPageUrl = spec.singleNextPageUrl
                saveSingleState(stateFile, nextIndex, nextPageUrl, visited)
                onProgress(
                    ComicDownloadProgress(
                        completedPages = 1,
                        totalPages = spec.maxPages,
                        downloadedBytes = accBytes,
                        speedBytesPerSec = computeSpeed(accBytes, startMs),
                        stageDetail = "单页跟随已抓取第 1 页..."
                    )
                )
            } else {
                nextPageUrl = startUrl
            }
        }

        while (nextPageUrl != null && nextIndex < spec.maxPages) {
            val currentUrl = nextPageUrl!!
            if (currentUrl in visited) break
            visited.add(currentUrl)

            if (nextIndex > 0 && spec.requestDelayMs > 0L) {
                delay(spec.requestDelayMs)
            }

            onProgress(
                ComicDownloadProgress(
                    completedPages = nextIndex,
                    totalPages = maxOf(nextIndex + 1, spec.maxPages),
                    downloadedBytes = accBytes,
                    speedBytesPerSec = computeSpeed(accBytes, startMs),
                    stageDetail = "单页跟随抓取第 ${nextIndex + 1} 页..."
                )
            )

            val html = fetchTextWithRetry(currentUrl, headersWithReferer(headers, spec.pageUrl))
            val parsed = GalleryHtmlParser.parseViewerPage(html, currentUrl)
            val imgUrl = parsed.imageUrl ?: break

            val curHeaders = headersWithReferer(headers, currentUrl)
            var chosenUrl = imgUrl
            val origBytes = if (spec.preferOriginalImage && !parsed.originalImageUrl.isNullOrBlank()) {
                runCatching { fetchImageBytesOnce(parsed.originalImageUrl, curHeaders) }.getOrNull()?.also {
                    chosenUrl = parsed.originalImageUrl
                }
            } else null

            val bytes = origBytes ?: try {
                fetchImageBytesWithRetry(imgUrl, curHeaders)
            } catch (ce: CancellationException) {
                throw ce
            } catch (firstErr: Throwable) {
                val reloadToken = parsed.reloadToken
                if (reloadToken != null) {
                    val reloadUrl = GalleryHtmlParser.appendQueryParam(currentUrl, "nl", reloadToken)
                    if (spec.requestDelayMs > 0L) delay(minOf(spec.requestDelayMs, 1000L))
                    val retryHtml = fetchTextWithRetry(reloadUrl, headersWithReferer(headers, spec.pageUrl))
                    val retryImg = GalleryHtmlParser.parseViewerPage(retryHtml, reloadUrl).imageUrl ?: throw firstErr
                    chosenUrl = retryImg
                    fetchImageBytesWithRetry(retryImg, headersWithReferer(headers, reloadUrl))
                } else {
                    throw firstErr
                }
            }

            writePageAtomically(pagesDir, nextIndex, bytes, extensionHintFromUrl(chosenUrl))
            accBytes += bytes.size
            nextIndex++
            nextPageUrl = parsed.nextPageUrl?.takeIf { it !in visited }
            saveSingleState(stateFile, nextIndex, nextPageUrl, visited)

            onProgress(
                ComicDownloadProgress(
                    completedPages = nextIndex,
                    totalPages = if (nextPageUrl == null) nextIndex else maxOf(nextIndex + 1, spec.maxPages),
                    downloadedBytes = accBytes,
                    speedBytesPerSec = computeSpeed(accBytes, startMs),
                    stageDetail = "单页跟随已抓取 $nextIndex 页"
                )
            )
        }
    }

    private suspend fun downloadCanvas(
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        pagesDir: File,
        onProgress: (ComicDownloadProgress) -> Unit
    ) {
        val bridge = comicBridge ?: throw IllegalStateException("Canvas 捕获桥接未初始化")
        val captureId = UUID.randomUUID().toString()
        val doneSignal = CompletableDeferred<Unit>()
        val capturedBytes = AtomicLong(0L)
        val capturedCount = AtomicInteger(0)
        val startMs = System.currentTimeMillis()

        val startRes = bridge.startCanvasCapture(
            targetUrl = spec.pageUrl,
            captureId = captureId,
            quality = spec.canvasQuality,
            selectedIndices = spec.canvasSelectedIndices,
            format = spec.canvasFormat,
            listener = object : ComicBridge.CanvasCaptureListener {
                override suspend fun onPage(payload: CanvasPagePayload) {
                    val bytes = when {
                        !payload.base64Data.isNullOrEmpty() -> {
                            payload.base64Data.decodeBase64()?.toByteArray()
                        }
                        !payload.fallbackUrl.isNullOrEmpty() -> {
                            runCatching {
                                fetchImageBytesWithRetry(payload.fallbackUrl, headers)
                            }.getOrNull()
                        }
                        else -> null
                    }
                    if (bytes != null && bytes.size > 64) {
                        val hint = when {
                            payload.mimeType.contains("png", true) -> "png"
                            payload.mimeType.contains("webp", true) -> "webp"
                            !payload.fallbackUrl.isNullOrEmpty() -> extensionHintFromUrl(payload.fallbackUrl)
                            else -> "jpg"
                        }
                        writePageAtomically(pagesDir, payload.pageIndex, bytes, hint)
                        val done = capturedCount.incrementAndGet()
                        val acc = capturedBytes.addAndGet(bytes.size.toLong())
                        onProgress(
                            ComicDownloadProgress(
                                completedPages = done,
                                totalPages = payload.totalPages.coerceAtLeast(done),
                                downloadedBytes = acc,
                                speedBytesPerSec = computeSpeed(acc, startMs),
                                stageDetail = "Canvas 还原捕获 $done / ${payload.totalPages} 页（请保持网页前台）"
                            )
                        )
                    }
                }

                override suspend fun onDone(captured: Int, failed: Int) {
                    doneSignal.complete(Unit)
                }

                override suspend fun onError(message: String) {
                    doneSignal.completeExceptionally(IOException(message))
                }
            }
        )
        startRes.getOrThrow()

        try {
            doneSignal.await()
        } finally {
            bridge.cancelCanvasCapture(captureId)
        }

        if (capturedCount.get() == 0 && collectOrderedPageFiles(pagesDir).isEmpty()) {
            throw IOException("未能捕获到任何 Canvas 画面，请确认漫画页已加载完成")
        }
    }

    private fun fetchImageBytesOnce(url: String, headers: Map<String, String>): ByteArray {
        val req = buildRequest(url, headers, isImage = true)
        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 429 || resp.code == 503) {
                throw RateLimitException("HTTP ${resp.code}")
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} ($url)")
            }
            val ct = resp.header("Content-Type").orEmpty().lowercase()
            val body = resp.body?.bytes() ?: throw IOException("空响应体")
            if (ct.contains("image/svg") || body.take(64).toByteArray().toString(Charsets.UTF_8).trimStart().startsWith("<svg", ignoreCase = true)) {
                throw IOException("跳过矢量图标 SVG（非位图漫画页）")
            }
            if (ct.contains("text/html") && body.size < 256 * 1024) {
                throw IOException("服务器返回了 HTML 而非图片（可能触发限流或防盗链）")
            }
            if (body.size < 64) {
                throw IOException("图片数据过小（${body.size} B）")
            }
            return body
        }
    }

    private suspend fun fetchImageBytesWithRetry(url: String, headers: Map<String, String>): ByteArray {
        var lastError: Throwable? = null
        repeat(MAX_RETRIES) { attempt ->
            try {
                return fetchImageBytesOnce(url, headers)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                if (attempt < MAX_RETRIES - 1) {
                    val backoff = if (t is RateLimitException) {
                        2500L * (attempt + 1)
                    } else {
                        500L * (1 shl attempt)
                    }
                    delay(backoff)
                }
            }
        }
        throw lastError ?: IOException("图片下载失败: $url")
    }

    private suspend fun fetchTextWithRetry(url: String, headers: Map<String, String>): String {
        var lastError: Throwable? = null
        repeat(MAX_RETRIES) { attempt ->
            try {
                val req = buildRequest(url, headers, isImage = false)
                okHttpClient.newCall(req).execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        throw RateLimitException("HTTP ${resp.code}")
                    }
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code} ($url)")
                    }
                    return resp.body?.string() ?: throw IOException("空页面响应")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastError = t
                if (attempt < MAX_RETRIES - 1) {
                    val backoff = if (t is RateLimitException) {
                        3000L * (attempt + 1)
                    } else {
                        600L * (1 shl attempt)
                    }
                    delay(backoff)
                }
            }
        }
        throw lastError ?: IOException("页面请求失败: $url")
    }

    private fun buildRequest(url: String, headers: Map<String, String>, isImage: Boolean): Request {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) ->
            val key = k.trim()
            if (key.isEmpty() || key.startsWith(":") || v.isBlank()) return@forEach
            val lower = key.lowercase()
            if (lower !in SKIPPED_HEADERS && !lower.startsWith("sec-fetch-") && !lower.startsWith("sec-ch-")) {
                builder.header(key, v)
            }
        }
        builder.header(
            "Accept",
            if (isImage) "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
            else "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        )
        return builder.build()
    }

    private fun headersWithReferer(base: Map<String, String>, referer: String): Map<String, String> {
        val copy = LinkedHashMap<String, String>()
        base.forEach { (k, v) ->
            if (!k.equals("Referer", ignoreCase = true)) {
                copy[k] = v
            }
        }
        copy["Referer"] = referer
        return copy
    }

    private fun writePageAtomically(pagesDir: File, index: Int, bytes: ByteArray, hintExt: String): File {
        val ext = CbzArchive.detectImageExtension(bytes, hintExt)
        val prefix = index.toString().padStart(5, '0')
        val target = File(pagesDir, "$prefix.$ext")
        val part = File(pagesDir, "$prefix.$ext.part")
        part.writeBytes(bytes)
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        return target
    }

    private fun findExistingPageFile(pagesDir: File, index: Int): File? {
        val prefix = "${index.toString().padStart(5, '0')}."
        return pagesDir.listFiles { f ->
            f.isFile && f.name.startsWith(prefix) && !f.name.endsWith(".part") && f.length() > 64L
        }?.firstOrNull()
    }

    private fun collectOrderedPageFiles(pagesDir: File): List<File> {
        return pagesDir.listFiles { f ->
            f.isFile && !f.name.endsWith(".part") && f.length() > 64L && CbzArchive.isImageEntryName(f.name)
        }?.sortedWith(compareBy(CbzArchive.naturalSortComparator()) { it.name })
            .orEmpty()
    }

    private fun extensionHintFromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        return path.substringAfterLast('.', "jpg").lowercase()
    }

    private fun computeSpeed(bytes: Long, startMs: Long): Long {
        val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(250L)
        return (bytes * 1000L) / elapsedMs
    }

    private fun saveStringList(file: File, items: List<String>) {
        file.writeText(JSONArray(items).toString())
    }

    private fun loadStringList(file: File): List<String> {
        val arr = JSONArray(file.readText())
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i).trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    private fun saveSingleState(file: File, nextIndex: Int, nextPageUrl: String?, visited: Set<String>) {
        val obj = JSONObject().apply {
            put("nextIndex", nextIndex)
            put("nextPageUrl", nextPageUrl ?: JSONObject.NULL)
            put("visited", JSONArray(visited.toList()))
        }
        file.writeText(obj.toString())
    }

    private class RateLimitException(msg: String) : IOException(msg)

    companion object {
        private const val MAX_RETRIES = 4
        private val SKIPPED_HEADERS = setOf(
            "host",
            "content-length",
            "connection",
            "keep-alive",
            "proxy-connection",
            "transfer-encoding",
            "upgrade",
            "te",
            "accept",
            "accept-encoding",
            "upgrade-insecure-requests",
            "range",
            "if-range",
            "if-modified-since",
            "if-none-match",
            "origin",
            "priority"
        )
    }
}
