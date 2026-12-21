package com.nodownload.app.download.mp4

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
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
        val effectiveChunks = chunkCount.coerceAtLeast(1)

        if (!partFile.exists() || partFile.length() != totalBytes) {
            RandomAccessFile(partFile, "rw").use { it.setLength(totalBytes) }
            metaFile.delete()
        }

        val chunkSize = totalBytes / effectiveChunks
        val ranges = (0 until effectiveChunks).map { idx ->
            val start = idx * chunkSize
            val end = if (idx == effectiveChunks - 1) totalBytes - 1 else (start + chunkSize - 1)
            start to end
        }

        val chunkOffsets = LongArray(effectiveChunks) { idx -> ranges[idx].first }
        if (metaFile.exists()) {
            runCatching {
                val arr = JSONArray(metaFile.readText())
                if (arr.length() == effectiveChunks) {
                    for (i in 0 until effectiveChunks) {
                        val saved = arr.getLong(i)
                        if (saved in ranges[i].first..(ranges[i].second + 1)) {
                            chunkOffsets[i] = saved
                        }
                    }
                }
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
                val arr = JSONArray()
                chunkOffsets.forEach { arr.put(it) }
                metaFile.writeText(arr.toString())
            }
        }

        try {
            coroutineScope {
                ranges.mapIndexed { idx, (_, end) ->
                    async {
                        var cursor = chunkOffsets[idx]
                        if (cursor > end) return@async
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
                    }
                }.awaitAll()
            }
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
        } catch (e: CancellationException) {
            persistMeta()
            throw e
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
        val req = buildRequest(url, headers).build()
        val startMs = System.currentTimeMillis()
        var lastReportMs = 0L

        client.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "HTTP ${resp.code} ($url)" }
            val total = resp.body?.contentLength()?.takeIf { it > 0L } ?: expectedTotal
            val stream = resp.body?.byteStream() ?: error("空响应流")
            var downloaded = 0L

            tmpFile.outputStream().use { out ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    val read = stream.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                    downloaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 250L) {
                        lastReportMs = now
                        val elapsedSec = ((now - startMs).coerceAtLeast(250L)) / 1000.0
                        onProgress(
                            Mp4Progress(
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                speedBytesPerSec = (downloaded / elapsedSec).toLong(),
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
