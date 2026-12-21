package com.nodownload.app.download

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

class VideoThumbnailCache(context: Context) {

    private val thumbDir: File = File(context.cacheDir, "thumbnails").apply { mkdirs() }

    // 16 MB in-memory bitmap cache for smooth 60fps grid scrolling
    private val memoryCache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }

    suspend fun getOrExtract(videoFilePath: String, durationMs: Long): Bitmap? =
        withContext(Dispatchers.IO) {
            val videoFile = File(videoFilePath)
            if (!videoFile.exists() || videoFile.length() == 0L) return@withContext null

            val cacheKey = "${videoFile.nameWithoutExtension}_${videoFile.length()}"
            memoryCache.get(cacheKey)?.let { return@withContext it }

            val diskFile = File(thumbDir, "$cacheKey.jpg")
            if (diskFile.exists() && diskFile.length() > 0L) {
                BitmapFactory.decodeFile(diskFile.absolutePath)?.let { cached ->
                    memoryCache.put(cacheKey, cached)
                    return@withContext cached
                }
            }

            val extracted = extractFrame(videoFile.absolutePath, durationMs) ?: return@withContext null
            runCatching {
                FileOutputStream(diskFile).use { out ->
                    extracted.compress(Bitmap.CompressFormat.JPEG, 82, out)
                }
            }
            memoryCache.put(cacheKey, extracted)
            extracted
        }

    fun invalidate(videoFilePath: String) {
        val videoFile = File(videoFilePath)
        val prefix = videoFile.nameWithoutExtension
        thumbDir.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
    }

    private fun extractFrame(path: String, durationMs: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            val resolvedDurationMs = if (durationMs > 0L) {
                durationMs
            } else {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            }

            // Avoid dark fade-in frames at t=0: sample around 15% of video, capped at 8s
            val sampleTimeUs = when {
                resolvedDurationMs > 10_000L -> minOf((resolvedDurationMs * 0.15).toLong(), 8_000L) * 1000L
                resolvedDurationMs > 2_000L -> (resolvedDurationMs / 3L) * 1000L
                else -> 500_000L
            }

            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    sampleTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    480,
                    270
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    480,
                    270
                )
            } else {
                val frame = retriever.getFrameAtTime(sampleTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                frame?.let { scaleDown(it, 480) }
            }
            raw
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleDown(src: Bitmap, maxWidth: Int): Bitmap {
        if (src.width <= maxWidth) return src
        val ratio = maxWidth.toFloat() / src.width.toFloat()
        val dstHeight = (src.height * ratio).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(src, maxWidth, dstHeight, true)
        if (scaled != src) src.recycle()
        return scaled
    }
}
