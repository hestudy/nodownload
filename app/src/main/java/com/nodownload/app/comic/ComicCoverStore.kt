package com.nodownload.app.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.roundToInt

/**
 * Encodes arbitrary image bytes (JPEG / PNG / WebP / GIF) into a bounded JPEG cover thumbnail
 * and returns both the decoded [Bitmap] and compressed JPEG bytes strictly in memory.
 */
object CoverImageEncoder {

    fun encodeToJpeg(
        rawBytes: ByteArray,
        maxWidth: Int = 640,
        maxHeight: Int = 960,
        quality: Int = 84
    ): Pair<Bitmap, ByteArray>? {
        if (rawBytes.isEmpty()) return null
        val bmp = decodeBoundedBitmap(rawBytes, maxWidth, maxHeight) ?: return null
        val baos = ByteArrayOutputStream()
        val ok = bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 96), baos)
        if (!ok || baos.size() == 0) {
            bmp.recycle()
            return null
        }
        return bmp to baos.toByteArray()
    }

    fun encodeBitmapToJpeg(
        bitmap: Bitmap,
        maxWidth: Int = 480,
        maxHeight: Int = 640,
        quality: Int = 82
    ): Pair<Bitmap, ByteArray>? {
        val scaled = scaleIfNeeded(bitmap, maxWidth, maxHeight)
        val baos = ByteArrayOutputStream()
        val ok = scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 96), baos)
        if (!ok || baos.size() == 0) {
            if (scaled !== bitmap) scaled.recycle()
            return null
        }
        return scaled to baos.toByteArray()
    }

    fun decodeBoundedBitmap(rawBytes: ByteArray, maxWidth: Int, maxHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            val fallback = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            val scaled = scaleIfNeeded(fallback, maxWidth, maxHeight)
            if (scaled !== fallback) fallback.recycle()
            return scaled
        }
        var sample = 1
        while ((bounds.outWidth / (sample * 2)) >= maxWidth && (bounds.outHeight / (sample * 2)) >= maxHeight) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
        val scaled = scaleIfNeeded(decoded, maxWidth, maxHeight)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun scaleIfNeeded(src: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        if (src.width <= maxWidth && src.height <= maxHeight) return src
        val ratio = minOf(
            maxWidth.toFloat() / src.width.coerceAtLeast(1).toFloat(),
            maxHeight.toFloat() / src.height.coerceAtLeast(1).toFloat()
        )
        val dstW = (src.width * ratio).roundToInt().coerceAtLeast(1)
        val dstH = (src.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, dstW, dstH, true)
    }
}

/**
 * Manages cached auto-extracted covers AND user-selected custom covers for local public CBZ comics.
 * Custom covers persist in `filesDir/comic_covers/`; auto-extracted page-0 thumbnails live in
 * `cacheDir/comic_thumbs/`. Private vault covers are NEVER stored here.
 */
class ComicCoverStore(context: Context) {

    private val customCoversDir = File(context.filesDir, "comic_covers").apply { mkdirs() }
    private val autoThumbsDir = File(context.cacheDir, "comic_thumbs").apply { mkdirs() }

    private val memoryCache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    private val _coverRevision = MutableStateFlow(0L)
    val coverRevision: StateFlow<Long> = _coverRevision.asStateFlow()

    fun hasCustomCover(filePath: String): Boolean {
        val f = customCoverFile(filePath)
        return f.isFile && f.length() > 0L
    }

    fun readCustomCoverBytes(filePath: String): ByteArray? {
        val f = customCoverFile(filePath)
        if (!f.isFile || f.length() == 0L) return null
        return runCatching { f.readBytes() }.getOrNull()
    }

    suspend fun getOrLoadCover(filePath: String): Bitmap? = withContext(Dispatchers.IO) {
        val cbzFile = File(filePath)
        if (!cbzFile.exists() || cbzFile.length() == 0L) return@withContext null

        val key = keyForPath(filePath)
        memoryCache.get(key)?.let { return@withContext it }

        val customFile = File(customCoversDir, "$key.jpg")
        if (customFile.isFile && customFile.length() > 0L) {
            BitmapFactory.decodeFile(customFile.absolutePath)?.let { bmp ->
                memoryCache.put(key, bmp)
                return@withContext bmp
            }
        }

        val autoCacheFile = File(autoThumbsDir, "${key}_${cbzFile.length()}.jpg")
        if (autoCacheFile.isFile && autoCacheFile.length() > 0L) {
            BitmapFactory.decodeFile(autoCacheFile.absolutePath)?.let { bmp ->
                memoryCache.put(key, bmp)
                return@withContext bmp
            }
        }

        val coverRaw = runCatching {
            CbzArchive.inspectCbz(cbzFile, readCover = true).coverBytes
        }.getOrNull() ?: return@withContext null

        val encoded = CoverImageEncoder.encodeToJpeg(coverRaw, maxWidth = 480, maxHeight = 640, quality = 82)
            ?: return@withContext null
        val (bmp, jpegBytes) = encoded
        runCatching { writeAtomic(autoCacheFile, jpegBytes) }
        memoryCache.put(key, bmp)
        bmp
    }

    suspend fun setCustomCover(filePath: String, imageBytes: ByteArray): Result<Bitmap> =
        withContext(Dispatchers.IO) {
            runCatching {
                val encoded = CoverImageEncoder.encodeToJpeg(
                    rawBytes = imageBytes,
                    maxWidth = 640,
                    maxHeight = 960,
                    quality = 85
                ) ?: throw IllegalArgumentException("无法解析所选封面图片")
                val (bmp, jpegBytes) = encoded
                val key = keyForPath(filePath)
                writeAtomic(File(customCoversDir, "$key.jpg"), jpegBytes)
                memoryCache.put(key, bmp)
                _coverRevision.value += 1L
                bmp
            }
        }

    suspend fun resetCustomCover(filePath: String): Result<Bitmap?> = withContext(Dispatchers.IO) {
        runCatching {
            val key = keyForPath(filePath)
            File(customCoversDir, "$key.jpg").delete()
            memoryCache.remove(key)
            _coverRevision.value += 1L
            getOrLoadCover(filePath)
        }
    }

    fun invalidate(filePath: String) {
        val key = keyForPath(filePath)
        memoryCache.remove(key)
        File(customCoversDir, "$key.jpg").delete()
        autoThumbsDir.listFiles { f -> f.name.startsWith(key) }?.forEach { it.delete() }
        _coverRevision.value += 1L
    }

    private fun customCoverFile(filePath: String): File =
        File(customCoversDir, "${keyForPath(filePath)}.jpg")

    private fun keyForPath(filePath: String): String {
        val canonical = runCatching { File(filePath).canonicalPath }.getOrDefault(filePath)
        val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun writeAtomic(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { it.write(data) }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }
}
