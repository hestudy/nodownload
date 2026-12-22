package com.nodownload.app.download.m3u8

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class M3u8DownloadResult(
    val files: List<File>,
    val isFmp4: Boolean,
    val totalBytes: Long
)

data class M3u8Progress(
    val completedSegments: Int,
    val totalSegments: Int,
    val downloadedBytes: Long,
    val speedBytesPerSec: Long,
    val isAesEncrypted: Boolean,
    val isFmp4: Boolean
)

class M3u8Downloader(
    private val client: OkHttpClient,
    private val concurrency: Int = 6
) {
    suspend fun resolveMediaPlaylist(
        url: String,
        rawM3u8Text: String?,
        headers: Map<String, String>,
        cacheFile: File? = null
    ): M3u8Playlist.Media = withContext(Dispatchers.IO) {
        val cachedEntry = cacheFile?.takeIf { it.exists() && it.length() > 0L }
            ?.runCatching { readText(Charsets.UTF_8) }
            ?.getOrNull()
            ?.let { raw ->
                if (raw.startsWith(CACHE_BASE_PREFIX)) {
                    val nl = raw.indexOf('\n')
                    if (nl > CACHE_BASE_PREFIX.length) {
                        val savedBase = raw.substring(CACHE_BASE_PREFIX.length, nl).trim()
                        val body = raw.substring(nl + 1)
                        if (body.trimStart().startsWith("#EXTM3U")) savedBase to body else null
                    } else null
                } else if (raw.trimStart().startsWith("#EXTM3U")) {
                    url to raw
                } else null
            }

        val (sourceUrl, text) = when {
            !rawM3u8Text.isNullOrBlank() && rawM3u8Text.trimStart().startsWith("#EXTM3U") ->
                url to rawM3u8Text
            cachedEntry != null -> cachedEntry
            else -> url to fetchText(url, headers)
        }

        val resolvedPair: Pair<String, String> = when (val parsed = M3u8Parser.parse(sourceUrl, text)) {
            is M3u8Playlist.Media -> sourceUrl to text
            is M3u8Playlist.Master -> {
                val best = parsed.variants.firstOrNull()
                    ?: error("M3U8 Master Playlist 不包含可用清晰度流")
                val childText = fetchText(best.url, headers)
                best.url to childText
            }
        }

        val (effectiveBaseUrl, mediaText) = resolvedPair
        val media = M3u8Parser.parse(effectiveBaseUrl, mediaText)
        check(media is M3u8Playlist.Media) { "嵌套 M3U8 未能解析出媒体分片" }

        // Cache resolved playlist + its true base URL so retries / restarts resume cleanly even on single-use token URLs
        if (cacheFile != null && !cacheFile.exists()) {
            runCatching {
                cacheFile.parentFile?.mkdirs()
                val payload = "$CACHE_BASE_PREFIX$effectiveBaseUrl\n$mediaText"
                atomicWrite(cacheFile, payload.toByteArray(Charsets.UTF_8))
            }
        }
        media
    }

    companion object {
        private const val CACHE_BASE_PREFIX = "#NODOWNLOAD-BASE-URL:"
    }

    suspend fun download(
        playlist: M3u8Playlist.Media,
        headers: Map<String, String>,
        workDir: File,
        onProgress: (M3u8Progress) -> Unit
    ): M3u8DownloadResult = withContext(Dispatchers.IO) {
        require(playlist.segments.isNotEmpty()) { "M3U8 不包含任何分片" }
        workDir.mkdirs()

        val isFmp4 = playlist.isFmp4
        val hasAes = playlist.hasAesEncryption
        val ext = if (isFmp4) "m4s" else "ts"
        val keyCache = ConcurrentHashMap<String, ByteArray>()

        val initFile = playlist.initMapUrl?.let { mapUrl ->
            File(workDir, "000000_init.mp4").also { target ->
                if (!target.exists() || target.length() == 0L) {
                    val bytes = fetchBytesWithRetry(mapUrl, headers)
                    atomicWrite(target, bytes)
                }
            }
        }

        val semaphore = Semaphore(concurrency)
        val totalSegments = playlist.segments.size
        val completedCount = AtomicInteger(0)
        val totalBytes = AtomicLong(initFile?.length() ?: 0L)
        val newlyDownloadedBytes = AtomicLong(0L)
        val startTimeMs = System.currentTimeMillis()
        val lastReportMs = AtomicLong(0L)

        val segFiles = coroutineScope {
            playlist.segments.map { seg ->
                async {
                    ensureActive()
                    val outFile = File(workDir, "%06d.%s".format(seg.index, ext))
                    if (outFile.exists() && outFile.length() > 0L) {
                        totalBytes.addAndGet(outFile.length())
                    } else {
                        semaphore.withPermit {
                            ensureActive()
                            var data = fetchBytesWithRetry(seg.url, headers)
                            seg.key?.let { keyInfo ->
                                val keyBytes = keyCache.getOrPut(keyInfo.uri) {
                                    fetchBytesWithRetry(keyInfo.uri, headers)
                                }
                                val iv = TsSegmentUtils.resolveAesIv(keyInfo.ivHex, seg.sequence)
                                data = TsSegmentUtils.decryptAes128Cbc(data, keyBytes, iv)
                            }
                            if (!isFmp4) {
                                data = TsSegmentUtils.stripDisguisedHeader(data)
                            }
                            atomicWrite(outFile, data)
                            totalBytes.addAndGet(data.size.toLong())
                            newlyDownloadedBytes.addAndGet(data.size.toLong())
                        }
                    }

                    val done = completedCount.incrementAndGet()
                    val now = System.currentTimeMillis()
                    val prev = lastReportMs.get()
                    if (done == totalSegments || now - prev >= 250L) {
                        if (lastReportMs.compareAndSet(prev, now) || done == totalSegments) {
                            val elapsedSec = ((now - startTimeMs).coerceAtLeast(250L)) / 1000.0
                            val speed = (newlyDownloadedBytes.get() / elapsedSec).toLong()
                            onProgress(
                                M3u8Progress(
                                    completedSegments = done,
                                    totalSegments = totalSegments,
                                    downloadedBytes = totalBytes.get(),
                                    speedBytesPerSec = speed,
                                    isAesEncrypted = hasAes,
                                    isFmp4 = isFmp4
                                )
                            )
                        }
                    }
                    outFile
                }
            }.awaitAll()
        }

        val orderedFiles = if (initFile != null) listOf(initFile) + segFiles else segFiles
        M3u8DownloadResult(
            files = orderedFiles,
            isFmp4 = isFmp4,
            totalBytes = totalBytes.get()
        )
    }

    private suspend fun fetchText(url: String, headers: Map<String, String>): String {
        return fetchBytesWithRetry(url, headers).toString(Charsets.UTF_8)
    }

    private suspend fun fetchBytesWithRetry(
        url: String,
        headers: Map<String, String>,
        maxRetries: Int = 5
    ): ByteArray {
        var lastErr: Throwable? = null
        val backoffsMs = longArrayOf(500L, 1200L, 2500L, 4500L)
        repeat(maxRetries) { attempt ->
            try {
                return fetchBytes(url, headers)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < maxRetries - 1) {
                    delay(backoffsMs.getOrElse(attempt) { 4500L })
                }
            }
        }
        throw lastErr ?: IllegalStateException("分片下载失败: $url")
    }

    private fun fetchBytes(url: String, headers: Map<String, String>): ByteArray {
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (!k.equals("Host", true) &&
                !k.equals("Accept-Encoding", true) &&
                !k.equals("Range", true) &&
                !k.equals("Content-Length", true)
            ) {
                reqBuilder.header(k, v)
            }
        }
        client.newCall(reqBuilder.build()).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code} ($url)" }
            return resp.body?.bytes() ?: error("空响应体 ($url)")
        }
    }

    private fun atomicWrite(target: File, data: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(target)) {
            target.writeBytes(data)
            tmp.delete()
        }
    }
}
