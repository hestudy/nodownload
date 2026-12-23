package com.nodownload.app.download

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import android.util.LruCache
import com.nodownload.app.vault.EncryptedMediaDataSource
import com.nodownload.app.vault.RemoteHttpMediaDataSource
import com.nodownload.app.vault.RemotePrefixCache
import com.nodownload.app.vault.VaultCipher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class TileRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int
)

/**
 * Pure tile-grid coordinate math for Sprite Sheets (unit-testable on JVM).
 */
object SpriteTileMath {
    const val DEFAULT_COLS = 4
    const val DEFAULT_ROWS = 6
    const val DEFAULT_FRAME_COUNT = DEFAULT_COLS * DEFAULT_ROWS // 24 frames
    const val DEFAULT_TILE_WIDTH = 240
    const val DEFAULT_TILE_HEIGHT = 135

    fun frameIndexForPosition(positionMs: Long, durationMs: Long, frameCount: Int): Int {
        if (frameCount <= 1 || durationMs <= 0L) return 0
        val clamped = positionMs.coerceIn(0L, durationMs)
        val fraction = clamped.toDouble() / durationMs.toDouble()
        return (fraction * (frameCount - 1)).toInt().coerceIn(0, frameCount - 1)
    }

    fun timestampForFrame(index: Int, frameCount: Int, durationMs: Long): Long {
        if (durationMs <= 0L || frameCount <= 1) return 0L
        val safeIdx = index.coerceIn(0, frameCount - 1)
        // Sample between 2% and 96% to avoid leading/trailing pure black fade frames
        val startMs = (durationMs * 0.02).toLong()
        val endMs = (durationMs * 0.96).toLong().coerceAtLeast(startMs)
        val span = (endMs - startMs).coerceAtLeast(1L)
        return startMs + (span * safeIdx) / (frameCount - 1)
    }

    fun tileRectForIndex(
        index: Int,
        cols: Int = DEFAULT_COLS,
        tileWidth: Int = DEFAULT_TILE_WIDTH,
        tileHeight: Int = DEFAULT_TILE_HEIGHT
    ): TileRect {
        val safeIdx = index.coerceAtLeast(0)
        val col = safeIdx % cols
        val row = safeIdx / cols
        return TileRect(
            x = col * tileWidth,
            y = row * tileHeight,
            width = tileWidth,
            height = tileHeight
        )
    }
}

data class SpriteSheet(
    val bitmap: Bitmap,
    val cols: Int,
    val rows: Int,
    val frameCount: Int,
    val tileWidth: Int,
    val tileHeight: Int,
    val durationMs: Long
) {
    fun tileForPosition(positionMs: Long): TileRect {
        val idx = SpriteTileMath.frameIndexForPosition(positionMs, durationMs, frameCount)
        return SpriteTileMath.tileRectForIndex(idx, cols, tileWidth, tileHeight)
    }

    fun tileForIndex(index: Int): TileRect =
        SpriteTileMath.tileRectForIndex(index, cols, tileWidth, tileHeight)

    fun timestampForIndex(index: Int): Long =
        SpriteTileMath.timestampForFrame(index, frameCount, durationMs)
}

/**
 * Progressive A + B frame preview manager:
 * - Plan B: Generates and caches 24-frame (4x6) Sprite Sheets (plaintext JPEG in cacheDir for
 *   normal videos; AES-256-GCM .senc in filesDir/vault/sprites/ for encrypted Vault videos).
 * - Plan A: Provides a persistent single-threaded RealtimeFrameExtractor for instant on-demand
 *   scrubbing frames while a Sprite Sheet is still being built.
 */
class VideoFramePreviewEngine(context: Context) {

    private val plainSpritesDir = File(context.cacheDir, "sprites").apply { mkdirs() }
    private val vaultSpritesDir = File(File(context.filesDir, "vault"), "sprites").apply { mkdirs() }

    // 16 MB in-memory sprite cache
    private val memoryCache = object : LruCache<String, SpriteSheet>(16 * 1024) {
        override fun sizeOf(key: String, value: SpriteSheet): Int =
            (value.bitmap.byteCount / 1024).coerceAtLeast(1)
    }

    /**
     * Loads a previously cached SpriteSheet from memory or disk without spawning
     * MediaMetadataRetriever hardware decoding (safe to call immediately on playback start).
     */
    suspend fun getCachedSprite(
        filePath: String,
        durationMs: Long,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray? = null,
        vaultVideoId: String? = null
    ): SpriteSheet? = withContext(Dispatchers.IO) {
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) return@withContext null

        val cacheKey = if (isEncryptedVault && !vaultVideoId.isNullOrBlank()) {
            "vault_$vaultVideoId"
        } else {
            "plain_${file.nameWithoutExtension}_${file.length()}"
        }

        memoryCache.get(cacheKey)?.let { return@withContext it }

        val diskBitmap = if (isEncryptedVault && vaultKeyBytes != null && !vaultVideoId.isNullOrBlank()) {
            val encSprite = File(vaultSpritesDir, "$vaultVideoId.senc")
            if (encSprite.exists() && encSprite.length() > 32L) {
                runCatching {
                    val plainJpeg = VaultCipher.decryptGcm(encSprite.readBytes(), vaultKeyBytes)
                    BitmapFactory.decodeByteArray(plainJpeg, 0, plainJpeg.size)
                }.getOrNull()
            } else null
        } else {
            val jpgSprite = File(plainSpritesDir, "$cacheKey.jpg")
            if (jpgSprite.exists() && jpgSprite.length() > 0L) {
                BitmapFactory.decodeFile(jpgSprite.absolutePath)
            } else null
        }

        if (diskBitmap != null) {
            val resolvedDur = if (durationMs > 0L) durationMs else probeDurationMs(file, isEncryptedVault, vaultKeyBytes)
            val sheet = SpriteSheet(
                bitmap = diskBitmap,
                cols = SpriteTileMath.DEFAULT_COLS,
                rows = SpriteTileMath.DEFAULT_ROWS,
                frameCount = SpriteTileMath.DEFAULT_FRAME_COUNT,
                tileWidth = SpriteTileMath.DEFAULT_TILE_WIDTH,
                tileHeight = SpriteTileMath.DEFAULT_TILE_HEIGHT,
                durationMs = resolvedDur
            )
            memoryCache.put(cacheKey, sheet)
            return@withContext sheet
        }
        null
    }

    suspend fun getOrGenerateSprite(
        filePath: String,
        durationMs: Long,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray? = null,
        vaultVideoId: String? = null
    ): SpriteSheet? = withContext(Dispatchers.IO) {
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) return@withContext null

        getCachedSprite(filePath, durationMs, isEncryptedVault, vaultKeyBytes, vaultVideoId)?.let {
            return@withContext it
        }

        val cacheKey = if (isEncryptedVault && !vaultVideoId.isNullOrBlank()) {
            "vault_$vaultVideoId"
        } else {
            "plain_${file.nameWithoutExtension}_${file.length()}"
        }

        // 2. Generate 4x6 sprite sheet in one MediaMetadataRetriever pass
        val generated = generateSpriteSheet(file, durationMs, isEncryptedVault, vaultKeyBytes)
            ?: return@withContext null

        // 3. Persist sprite sheet safely (AES-256-GCM for Vault, JPEG for normal Library)
        runCatching {
            if (isEncryptedVault && vaultKeyBytes != null && !vaultVideoId.isNullOrBlank()) {
                val baos = ByteArrayOutputStream()
                generated.bitmap.compress(Bitmap.CompressFormat.JPEG, 76, baos)
                val enc = VaultCipher.encryptGcm(baos.toByteArray(), vaultKeyBytes)
                File(vaultSpritesDir, "$vaultVideoId.senc").writeBytes(enc)
            } else {
                FileOutputStream(File(plainSpritesDir, "$cacheKey.jpg")).use { out ->
                    generated.bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out)
                }
            }
        }

        memoryCache.put(cacheKey, generated)
        generated
    }

    fun invalidatePlain(videoFilePath: String) {
        val prefix = "plain_${File(videoFilePath).nameWithoutExtension}"
        plainSpritesDir.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
    }

    fun invalidateVault(vaultVideoId: String) {
        memoryCache.remove("vault_$vaultVideoId")
        File(vaultSpritesDir, "$vaultVideoId.senc").delete()
    }

    fun clearVaultMemoryCache() {
        memoryCache.snapshot().keys
            .filter { it.startsWith("vault_") }
            .forEach { memoryCache.remove(it) }
        RemotePrefixCache.clear()
    }

    fun openRealtimeExtractor(
        filePath: String,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray?
    ): RealtimeFrameExtractor = RealtimeFrameExtractor(
        file = File(filePath),
        isEncryptedVault = isEncryptedVault,
        vaultKeyBytes = vaultKeyBytes
    )

    fun openRemoteRealtimeExtractor(
        streamUrl: String,
        headers: Map<String, String>,
        okHttpClient: OkHttpClient,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray?
    ): RealtimeFrameExtractor = RealtimeFrameExtractor(
        file = null,
        remoteStreamUrl = streamUrl,
        remoteHeaders = headers,
        okHttpClient = okHttpClient,
        isEncryptedVault = isEncryptedVault,
        vaultKeyBytes = vaultKeyBytes
    )

    private fun generateSpriteSheet(
        file: File,
        hintDurationMs: Long,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray?
    ): SpriteSheet? {
        val retriever = MediaMetadataRetriever()
        var encryptedSource: EncryptedMediaDataSource? = null
        return try {
            if (isEncryptedVault && vaultKeyBytes != null) {
                encryptedSource = EncryptedMediaDataSource(file, vaultKeyBytes)
                retriever.setDataSource(encryptedSource)
            } else {
                retriever.setDataSource(file.absolutePath)
            }

            val resolvedDuration = if (hintDurationMs > 0L) {
                hintDurationMs
            } else {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            }
            if (resolvedDuration <= 0L) return null

            val cols = SpriteTileMath.DEFAULT_COLS
            val rows = SpriteTileMath.DEFAULT_ROWS
            val count = SpriteTileMath.DEFAULT_FRAME_COUNT
            val tw = SpriteTileMath.DEFAULT_TILE_WIDTH
            val th = SpriteTileMath.DEFAULT_TILE_HEIGHT

            val atlas = Bitmap.createBitmap(cols * tw, rows * th, Bitmap.Config.RGB_565)
            val canvas = Canvas(atlas)
            canvas.drawColor(Color.BLACK)

            var extractedAny = false
            for (idx in 0 until count) {
                val tsMs = SpriteTileMath.timestampForFrame(idx, count, resolvedDuration)
                val frame = extractScaledFrame(retriever, tsMs * 1000L, tw, th) ?: continue
                extractedAny = true
                val rect = SpriteTileMath.tileRectForIndex(idx, cols, tw, th)
                val dst = Rect(rect.x, rect.y, rect.x + rect.width, rect.y + rect.height)
                drawCenterCrop(canvas, frame, dst)
                frame.recycle()
            }

            if (!extractedAny) {
                atlas.recycle()
                return null
            }

            SpriteSheet(
                bitmap = atlas,
                cols = cols,
                rows = rows,
                frameCount = count,
                tileWidth = tw,
                tileHeight = th,
                durationMs = resolvedDuration
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
            runCatching { encryptedSource?.close() }
        }
    }

    private fun probeDurationMs(
        file: File,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray?
    ): Long {
        val retriever = MediaMetadataRetriever()
        var encSrc: EncryptedMediaDataSource? = null
        return try {
            if (isEncryptedVault && vaultKeyBytes != null) {
                encSrc = EncryptedMediaDataSource(file, vaultKeyBytes)
                retriever.setDataSource(encSrc)
            } else {
                retriever.setDataSource(file.absolutePath)
            }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
            runCatching { encSrc?.close() }
        }
    }

    companion object {
        internal fun extractScaledFrame(
            retriever: MediaMetadataRetriever,
            timeUs: Long,
            targetWidth: Int,
            targetHeight: Int
        ): Bitmap? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                val scaled = runCatching {
                    retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        targetWidth,
                        targetHeight
                    )
                }.getOrNull()
                if (scaled != null) return scaled
            }
            // Fallback for vendor ROMs / codecs where getScaledFrameAtTime or OPTION_CLOSEST_SYNC returns null
            val fallbackOptions = intArrayOf(
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                MediaMetadataRetriever.OPTION_PREVIOUS_SYNC
            )
            for (opt in fallbackOptions) {
                val raw = runCatching { retriever.getFrameAtTime(timeUs, opt) }.getOrNull() ?: continue
                val scaled = scalePreservingAspect(raw, targetWidth, targetHeight)
                if (scaled !== raw) raw.recycle()
                return scaled
            }
            return null
        }

        private fun scalePreservingAspect(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
            if (src.width <= maxW && src.height <= maxH) return src
            val ratio = minOf(
                maxW.toFloat() / src.width.coerceAtLeast(1).toFloat(),
                maxH.toFloat() / src.height.coerceAtLeast(1).toFloat()
            )
            val dstW = (src.width * ratio).toInt().coerceAtLeast(1)
            val dstH = (src.height * ratio).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(src, dstW, dstH, true)
        }

        private fun drawCenterCrop(canvas: Canvas, src: Bitmap, dst: Rect) {
            val srcRatio = src.width.toFloat() / src.height.coerceAtLeast(1).toFloat()
            val dstRatio = dst.width().toFloat() / dst.height().coerceAtLeast(1).toFloat()
            val cropRect = if (srcRatio > dstRatio) {
                val cropW = (src.height * dstRatio).toInt().coerceAtMost(src.width)
                val left = (src.width - cropW) / 2
                Rect(left, 0, left + cropW, src.height)
            } else {
                val cropH = (src.width / dstRatio).toInt().coerceAtMost(src.height)
                val top = (src.height - cropH) / 2
                Rect(0, top, src.width, top + cropH)
            }
            canvas.drawBitmap(src, cropRect, dst, null)
        }
    }
}

/**
 * Plan A fallback & live-frame engine: single persistent MediaMetadataRetriever on a dedicated
 * serial thread supporting local files (plaintext or AES-256-CTR vault) AND remote HTTP Range
 * streams (plaintext or AES-256-CTR remote vault).
 */
class RealtimeFrameExtractor(
    private val file: File? = null,
    private val remoteStreamUrl: String? = null,
    private val remoteHeaders: Map<String, String> = emptyMap(),
    private val okHttpClient: OkHttpClient? = null,
    private val isEncryptedVault: Boolean = false,
    private val vaultKeyBytes: ByteArray? = null
) : Closeable {

    private val executor = Executors.newSingleThreadExecutor()
    private val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private var retriever: MediaMetadataRetriever? = null
    @Volatile
    private var mediaDataSource: MediaDataSource? = null
    @Volatile
    private var closed = false
    private val latestRequestSeq = AtomicLong(0L)
    private var consecutiveExtractFailures = 0

    private val bucketCache = object : LruCache<Long, Bitmap>(28) {}

    /**
     * Pre-initializes [MediaMetadataRetriever] (parsing MP4 moov on the serial extractor thread)
     * so subsequent scrubbing or long-press frame requests return immediately.
     */
    suspend fun warmUp(): Boolean = withContext(dispatcher) {
        if (closed) return@withContext false
        ensureRetriever() != null
    }

    suspend fun probeDurationMs(): Long = withContext(dispatcher) {
        if (closed) return@withContext 0L
        val r = ensureRetriever() ?: return@withContext 0L
        runCatching {
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
    }

    suspend fun extractFrameAt(
        positionMs: Long,
        bucketMs: Long = 2000L,
        targetWidth: Int = 320,
        targetHeight: Int = 180
    ): Bitmap? {
        if (closed) return null
        val safeBucketMs = bucketMs.coerceAtLeast(250L)
        val bucket = positionMs.coerceAtLeast(0L) / safeBucketMs
        val cacheKey = (bucket shl 16) xor (safeBucketMs and 0xFFFFL)
        synchronized(bucketCache) {
            bucketCache.get(cacheKey)
        }?.let { return it }

        val reqSeq = latestRequestSeq.incrementAndGet()
        return withContext(dispatcher) {
            if (closed || !isActive || reqSeq != latestRequestSeq.get()) return@withContext null
            synchronized(bucketCache) {
                bucketCache.get(cacheKey)
            }?.let { return@withContext it }

            val r = ensureRetriever() ?: return@withContext null
            if (closed || !isActive || reqSeq != latestRequestSeq.get()) return@withContext null

            val sampleTimeUs = (bucket * safeBucketMs) * 1000L
            val bmp = runCatching {
                VideoFramePreviewEngine.extractScaledFrame(r, sampleTimeUs, targetWidth, targetHeight)
            }.onFailure { err ->
                Log.w("RealtimeFrameExtractor", "Frame extraction failed at ${sampleTimeUs / 1000L}ms: ${err.message}")
            }.getOrNull()
            if (bmp != null && !closed) {
                consecutiveExtractFailures = 0
                synchronized(bucketCache) {
                    bucketCache.put(cacheKey, bmp)
                }
            } else if (!closed) {
                consecutiveExtractFailures++
                // Recover from a transiently poisoned native MediaMetadataRetriever (e.g. after a Mesh timeout)
                if (consecutiveExtractFailures >= 2) {
                    resetRetrieverLocked()
                }
            }
            bmp
        }
    }

    private fun resetRetrieverLocked() {
        runCatching { retriever?.release() }
        runCatching { mediaDataSource?.close() }
        retriever = null
        mediaDataSource = null
        consecutiveExtractFailures = 0
    }

    private fun ensureRetriever(): MediaMetadataRetriever? {
        if (closed) return null
        retriever?.let { return it }
        return runCatching {
            val r = MediaMetadataRetriever()
            when {
                !remoteStreamUrl.isNullOrBlank() && okHttpClient != null -> {
                    val src = RemoteHttpMediaDataSource(
                        url = remoteStreamUrl,
                        baseClient = okHttpClient,
                        headers = remoteHeaders,
                        vaultKeyBytes = if (isEncryptedVault) vaultKeyBytes else null
                    )
                    mediaDataSource = src
                    r.setDataSource(src)
                }
                file != null && isEncryptedVault && vaultKeyBytes != null -> {
                    val src = EncryptedMediaDataSource(file, vaultKeyBytes)
                    mediaDataSource = src
                    r.setDataSource(src)
                }
                file != null -> {
                    r.setDataSource(file.absolutePath)
                }
                else -> {
                    r.release()
                    return null
                }
            }
            retriever = r
            r
        }.onFailure { err ->
            Log.w("RealtimeFrameExtractor", "Failed to initialize MediaMetadataRetriever: ${err.message}")
            runCatching { mediaDataSource?.close() }
            mediaDataSource = null
        }.getOrNull()
    }

    override fun close() {
        closed = true
        latestRequestSeq.incrementAndGet()
        // Immediately close remote/local MediaDataSource to abort any blocking HTTP range read
        runCatching { mediaDataSource?.close() }
        runCatching {
            executor.execute {
                runCatching { retriever?.release() }
                runCatching { mediaDataSource?.close() }
                retriever = null
                mediaDataSource = null
                synchronized(bucketCache) {
                    bucketCache.evictAll()
                }
                executor.shutdown()
            }
        }
    }
}
