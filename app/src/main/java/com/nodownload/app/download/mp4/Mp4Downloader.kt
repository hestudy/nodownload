package com.nodownload.app.download.mp4

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicLong

data class Mp4Progress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    val threadCount: Int
)

class Mp4Downloader(
    private val client: OkHttpClient,
    private val chunkCount: Int = 4
) {
    suspend fun download(
        url: String,
        headers: Map<String, String>,
        outputFile: File,
        workDir: File,
        onProgress: (Mp4Progress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        workDir.mkdirs()
        outputFile.parentFile?.mkdirs()

        val probe = probeRangeSupport(url, headers)
        if (probe.supportsRange && probe.totalBytes >= 2L * 1024L * 1024L) {
            downloadChunked(url, headers, outputFile, workDir, probe.totalBytes, onProgress)
        } else {
            downloadSingleStream(url, headers, outputFile, probe.totalBytes, onProgress)
        }
        outputFile
    }

    private data class RangeProbe(
        val supportsRange: Boolean,
        val totalBytes: Long
    )

    private fun probeRangeSupport(url: String, headers: Map<String, String>): RangeProbe {
        val req = buildRequest(url, headers)
            .header("Range", "bytes=0-0")
            .build()
        return runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.code == 206) {
                    val contentRange = resp.header("Content-Range").orEmpty()
                    val total = contentRange.substringAfterLast("/", "").toLongOrNull() ?: -1L
                    RangeProbe(supportsRange = total > 0L, totalBytes = total)
                } else {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    RangeProbe(supportsRange = false, totalBytes = len)
                }
            }
        }.getOrDefault(RangeProbe(supportsRange = false, totalBytes = -1L))
    }

    private suspend fun downloadChunked(
        url: String,
        headers: Map<String, String>,
        outputFile: File,
        workDir: File,
        totalBytes: Long,
        onProgress: (Mp4Progress) -> Unit
    ) {
        val partFile = File(workDir, "video.mp4.part")
        val metaFile = File(workDir, "chunks.json")

        val partMatchesSize = partFile.exists() && partFile.length() == totalBytes
        if (!partMatchesSize) {
            RandomAccessFile(partFile, "rw").use { it.setLength(totalBytes) }
            metaFile.delete()
        }

        // Preserve previously saved chunk layout so changing concurrency settings never wipes resume progress
        val savedOffsets: LongArray? = if (partMatchesSize && metaFile.exists()) {
            runCatching {
                val arr = JSONArray(metaFile.readText())
                if (arr.length() > 0) LongArray(arr.length()) { i -> arr.getLong(i) } else null
            }.getOrNull()
        } else null

        val effectiveChunks = (savedOffsets?.size ?: chunkCount).coerceAtLeast(1)
        val chunkSize = totalBytes / effectiveChunks
        val ranges = (0 until effectiveChunks).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == effectiveChunks - 1) totalBytes - 1 else (start + chunkSize - 1)
            start to end
        }

        val chunkOffsets = LongArray(effectiveChunks) { idx ->
            val saved = savedOffsets?.getOrNull(idx)
            if (saved != null && saved in ranges[idx].first..(ranges[idx].second + 1)) {
                saved
            } else {
                ranges[idx].first
            }
        }

        val initialDone = ranges.indices.sumOf { i -> (chunkOffsets[i] - ranges[i].first).coerceAtLeast(0L) }
        val totalDownloaded = AtomicLong(initialDone)
        val sessionBytes = AtomicLong(0L)
        val startMs = System.currentTimeMillis()
        val lastReportMs = AtomicLong(0L)
        val metaLock = Any()

        fun persistMeta() {
            synchronized(metaLock) {
                runCatching {
                    val arr = JSONArray()
                    chunkOffsets.forEach { arr.put(it) }
                    val tmp = File(workDir, "chunks.json.tmp")
                    tmp.writeText(arr.toString())
                    if (!tmp.renameTo(metaFile)) {
                        metaFile.writeText(arr.toString())
                        tmp.delete()
                    }
                }
            }
        }

        var completedAll = false
        try {
            coroutineScope {
                ranges.mapIndexed { idx, (_, end) ->
                    async {
                        var cursor = chunkOffsets[idx]
                        if (cursor > end) return@async
                        var lastErr: Throwable? = null
                        for (attempt in 0 until CHUNK_MAX_RETRIES) {
                            try {
                                ensureActive()
                                val req = buildRequest(url, headers)
                                    .header("Range", "bytes=$cursor-$end")
                                    .build()
                                client.newCall(req).execute().use { resp ->
                                    check(resp.isSuccessful) { "HTTP ${resp.code} Range $cursor-$end" }
                                    val stream = resp.body?.byteStream() ?: error("空 MP4 分片流")
                                    RandomAccessFile(partFile, "rw").use { raf ->
                                        raf.seek(cursor)
                                        val buf = ByteArray(32 * 1024)
                                        while (true) {
                                            ensureActive()
                                            val read = stream.read(buf)
                                            if (read <= 0) break
                                            raf.write(buf, 0, read)
                                            cursor += read
                                            chunkOffsets[idx] = cursor
                                            val done = totalDownloaded.addAndGet(read.toLong())
                                            val session = sessionBytes.addAndGet(read.toLong())

                                            val now = System.currentTimeMillis()
                                            val prev = lastReportMs.get()
                                            if (now - prev >= 250L && lastReportMs.compareAndSet(prev, now)) {
                                                persistMeta()
                                                val elapsedSec = ((now - startMs).coerceAtLeast(250L)) / 1000.0
                                                onProgress(
                                                    Mp4Progress(
                                                        downloadedBytes = done.coerceAtMost(totalBytes),
                                                        totalBytes = totalBytes,
                                                        speedBytesPerSec = (session / elapsedSec).toLong(),
                                                        threadCount = effectiveChunks
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                                lastErr = null
                                break
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                lastErr = t
                                persistMeta()
                                if (attempt < CHUNK_MAX_RETRIES - 1) {
                                    delay(500L * (1L shl attempt))
                                }
                            }
                        }
                        if (lastErr != null) throw lastErr
                    }
                }.awaitAll()
            }
            completedAll = true
            persistMeta()
            if (outputFile.exists()) outputFile.delete()
            if (!partFile.renameTo(outputFile)) {
                partFile.copyTo(outputFile, overwrite = true)
                partFile.delete()
            }
            metaFile.delete()
            onProgress(
                Mp4Progress(
                    downloadedBytes = totalBytes,
                    totalBytes = totalBytes,
                    speedBytesPerSec = 0L,
                    threadCount = effectiveChunks
                )
            )
        } finally {
            // Always flush chunk offsets on BOTH cancellation AND network failures
            if (!completedAll) {
                persistMeta()
            }
        }
    }

    private suspend fun downloadSingleStream(
        url: String,
        headers: Map<String, String>,
        outputFile: File,
        expectedTotal: Long,
        onProgress: (Mp4Progress) -> Unit
    ) {
        val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
        var lastErr: Throwable? = null

        for (attempt in 0 until CHUNK_MAX_RETRIES) {
            try {
                kotlin.coroutines.coroutineContext.ensureActive()
                val existingBytes = if (tmpFile.exists()) tmpFile.length() else 0L
                val reqBuilder = buildRequest(url, headers)
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                val startMs = System.currentTimeMillis()
                var lastReportMs = 0L
                var sessionBytes = 0L

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 416 && tmpFile.exists()) {
                        tmpFile.delete()
                        error("断点偏移超出范围，正在重新开始")
                    }
                    check(resp.isSuccessful) { "HTTP ${resp.code} ($url)" }
                    val appendMode = resp.code == 206 && existingBytes > 0L
                    var downloaded = if (appendMode) existingBytes else 0L
                    val bodyLen = resp.body?.contentLength() ?: -1L
                    val total = when {
                        appendMode && bodyLen > 0L -> existingBytes + bodyLen
                        bodyLen > 0L -> bodyLen
                        else -> expectedTotal
                    }
                    val stream = resp.body?.byteStream() ?: error("空响应流")

                    FileOutputStream(tmpFile, appendMode).use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val read = stream.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            downloaded += read
                            sessionBytes += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 250L) {
                                lastReportMs = now
                                val elapsedSec = ((now - startMs).coerceAtLeast(250L)) / 1000.0
                                onProgress(
                                    Mp4Progress(
                                        downloadedBytes = downloaded,
                                        totalBytes = total,
                                        speedBytesPerSec = (sessionBytes / elapsedSec).toLong(),
                                        threadCount = 1
                                    )
                                )
                            }
                        }
                    }
                    if (outputFile.exists()) outputFile.delete()
                    if (!tmpFile.renameTo(outputFile)) {
                        tmpFile.copyTo(outputFile, overwrite = true)
                        tmpFile.delete()
                    }
                    onProgress(
                        Mp4Progress(
                            downloadedBytes = downloaded,
                            totalBytes = if (total > 0L) total else downloaded,
                            speedBytesPerSec = 0L,
                            threadCount = 1
                        )
                    )
                }
                lastErr = null
                break
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                lastErr = t
                if (attempt < CHUNK_MAX_RETRIES - 1) {
                    delay(500L * (1L shl attempt))
                }
            }
        }
        if (lastErr != null) throw lastErr
    }

    companion object {
        private const val CHUNK_MAX_RETRIES = 4
    }

    private fun buildRequest(url: String, headers: Map<String, String>): Request.Builder {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (!k.equals("Host", true) &&
                !k.equals("Accept-Encoding", true) &&
                !k.equals("Range", true) &&
                !k.equals("Content-Length", true)
            ) {
                builder.header(k, v)
            }
        }
        return builder
    }
}
