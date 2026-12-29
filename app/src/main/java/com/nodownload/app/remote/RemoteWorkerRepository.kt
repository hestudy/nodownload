package com.nodownload.app.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.comic.CoverImageEncoder
import com.nodownload.app.comic.RemoteEncryptedCbzPageSource
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.vault.CryptoOperationType
import com.nodownload.app.vault.RemotePrefixCache
import com.nodownload.app.vault.VaultCipher
import com.nodownload.app.vault.VaultCryptoTaskProgress
import com.nodownload.app.vault.VaultMode
import com.nodownload.app.vault.VaultRepository
import com.nodownload.app.vault.VaultVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class LocalFallbackPayload(
    val media: DetectedMedia,
    val overrideUrl: String?,
    val audioUrl: String?,
    val qualityLabel: String?,
    val comicSpecJson: String? = null
)

class RemoteWorkerRepository(
    val settingsStore: RemoteSettingsStore,
    private val okHttpClient: OkHttpClient,
    private val importPollIntervalMs: Long = 350L,
    private val publicThumbCacheDir: File? = null
) {
    private val client = RemoteWorkerClient(okHttpClient)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settings: StateFlow<RemoteWorkerSettings> = settingsStore.settings

    private val _tasks = MutableStateFlow<List<RemoteTask>>(emptyList())
    val tasks: StateFlow<List<RemoteTask>> = _tasks.asStateFlow()

    private val _files = MutableStateFlow<List<RemoteFile>>(emptyList())
    val files: StateFlow<List<RemoteFile>> = _files.asStateFlow()

    private val _vaultVideos = MutableStateFlow<List<RemoteVaultVideo>>(emptyList())
    val vaultVideos: StateFlow<List<RemoteVaultVideo>> = _vaultVideos.asStateFlow()

    private val _vaultTasks = MutableStateFlow<List<RemoteTask>>(emptyList())
    val vaultTasks: StateFlow<List<RemoteTask>> = _vaultTasks.asStateFlow()

    private val _vaultError = MutableStateFlow<String?>(null)
    val vaultError: StateFlow<String?> = _vaultError.asStateFlow()

    private val _vaultFreeBytes = MutableStateFlow<Long?>(null)
    val vaultFreeBytes: StateFlow<Long?> = _vaultFreeBytes.asStateFlow()

    private val _vaultPullTasks = MutableStateFlow<Map<String, RemoteVaultPullProgress>>(emptyMap())
    val vaultPullTasks: StateFlow<Map<String, RemoteVaultPullProgress>> = _vaultPullTasks.asStateFlow()

    private val _vaultImportTasks = MutableStateFlow<Map<String, VaultCryptoTaskProgress>>(emptyMap())
    val vaultImportTasks: StateFlow<Map<String, VaultCryptoTaskProgress>> = _vaultImportTasks.asStateFlow()

    private val _comicTransferTasks = MutableStateFlow<Map<String, RemoteComicTransferProgress>>(emptyMap())
    val comicTransferTasks: StateFlow<Map<String, RemoteComicTransferProgress>> = _comicTransferTasks.asStateFlow()

    private val activeVaultPullJobs = ConcurrentHashMap<String, Job>()
    private val activeComicTransferJobs = ConcurrentHashMap<String, Job>()
    private val activeVaultImportIds = ConcurrentHashMap<String, Boolean>()

    private val _coverRevision = MutableStateFlow(0L)
    val coverRevision: StateFlow<Long> = _coverRevision.asStateFlow()

    // Public remote cover cache (RAM + optional disk cacheDir; never stores private vault items)
    private val remotePublicThumbCache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    // RAM-only decrypted thumbnail cache for remote private vault videos & comics (cleared on lock/background)
    private val remoteVaultThumbCache = object : LruCache<String, Bitmap>(10 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    // Bounds simultaneous Range frame/cover extractions so scrolling a large remote grid stays responsive
    private val remoteCoverExtractSem = Semaphore(2)

    @Volatile
    private var cachedVaultSalt: Pair<String, ByteArray>? = null

    private val remoteKeyLock = Any()

    private var unlockedRemoteVaultKey: ByteArray? = null

    private var unlockedRemoteVaultKeyBase: String? = null

    private val _health = MutableStateFlow<RemoteHealth?>(null)
    val health: StateFlow<RemoteHealth?> = _health.asStateFlow()

    private val _connectionError = MutableStateFlow<String?>(null)
    val connectionError: StateFlow<String?> = _connectionError.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    // In-memory snapshot of recently submitted tasks so 1-tap "改用本机下载" keeps rawM3u8Text & headers
    private val fallbackCache = ConcurrentHashMap<String, LocalFallbackPayload>()

    fun streamUrlFor(fileId: String): String {
        val base = settings.value.normalizedBaseUrl()
        return "$base/api/v1/files/$fileId/stream"
    }

    fun thumbUrlFor(fileId: String): String {
        val base = settings.value.normalizedBaseUrl()
        return "$base/api/v1/files/$fileId/thumb"
    }

    fun baseUrl(): String = settings.value.normalizedBaseUrl()

    fun vaultStreamUrlFor(fileId: String): String {
        val base = settings.value.normalizedBaseUrl()
        return "$base/api/v1/vault/files/$fileId/stream"
    }

    fun currentRemoteVaultKey(): ByteArray? = synchronized(remoteKeyLock) {
        unlockedRemoteVaultKey?.copyOf()
    }

    fun clearRemoteVaultMemoryCache() {
        activeVaultPullJobs.values.forEach { it.cancel() }
        activeVaultPullJobs.clear()
        _vaultPullTasks.value = emptyMap()
        activeComicTransferJobs.entries.filter { _comicTransferTasks.value[it.key]?.isPrivate == true }
            .forEach { (k, job) ->
                job.cancel()
                activeComicTransferJobs.remove(k)
            }
        _comicTransferTasks.update { cur -> cur.filterValues { !it.isPrivate } }
        synchronized(remoteKeyLock) {
            unlockedRemoteVaultKey?.fill(0)
            unlockedRemoteVaultKey = null
            unlockedRemoteVaultKeyBase = null
        }
        remoteVaultThumbCache.evictAll()
        com.nodownload.app.comic.RemoteComicMemoryCache.clearVaultCaches()
        RemotePrefixCache.clear()
        _vaultVideos.value = emptyList()
        _vaultTasks.value = emptyList()
        _vaultError.value = null
    }

    fun isPullingVaultVideo(videoId: String): Boolean = _vaultPullTasks.value.containsKey(videoId)

    fun cancelVaultPull(videoId: String) {
        activeVaultPullJobs.remove(videoId)?.cancel()
        _vaultPullTasks.update { it - videoId }
    }

    fun isTransferringComic(id: String): Boolean = _comicTransferTasks.value.containsKey(id)

    fun cancelComicTransfer(id: String) {
        activeComicTransferJobs.remove(id)?.cancel()
        _comicTransferTasks.update { it - id }
    }

    /**
     * Loads a cover/thumbnail for a public remote file (video OR comic).
     * 1. Checks RAM & optional local disk cache.
     * 2. Fetches `/api/v1/files/{id}/thumb` from the router.
     * 3. If unavailable (e.g. ffmpeg-less router for video, or legacy router for comic), falls back
     *    to extracting a frame via HTTP Range (video) or page 0 (comic) and best-effort uploads the
     *    generated JPEG back to `/api/v1/files/{id}/thumb` so future opens and WebUI load instantly.
     */
    suspend fun loadRemotePublicCover(
        file: RemoteFile,
        previewEngine: VideoFramePreviewEngine? = null
    ): Bitmap? = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext null
        val base = s.normalizedBaseUrl()
        val cacheKey = publicThumbKey(base, file.id)

        remotePublicThumbCache.get(cacheKey)?.let { return@withContext it }

        val diskFile = publicThumbDiskFile(cacheKey)
        if (diskFile != null && diskFile.isFile && diskFile.length() > 0L) {
            BitmapFactory.decodeFile(diskFile.absolutePath)?.let { cached ->
                remotePublicThumbCache.put(cacheKey, cached)
                return@withContext cached
            }
        }

        val maxW = 480
        val maxH = if (file.isComic) 640 else 270
        val fetchedBytes = client.fetchPublicThumbnail(base, s.token, file.id).getOrNull()
        if (fetchedBytes != null) {
            val bmp = CoverImageEncoder.decodeBoundedBitmap(fetchedBytes, maxW, maxH)
            if (bmp != null) {
                remotePublicThumbCache.put(cacheKey, bmp)
                if (diskFile != null) {
                    runCatching { writePublicThumbDisk(diskFile, fetchedBytes) }
                }
                return@withContext bmp
            }
        }

        // Fallback extraction under bounded concurrency
        remoteCoverExtractSem.withPermit {
            remotePublicThumbCache.get(cacheKey)?.let { return@withPermit it }

            val extracted: Pair<Bitmap, ByteArray>? = if (file.isComic) {
                val page0 = client.fetchPublicComicPage(base, s.token, file.id, 0).getOrNull()
                    ?: return@withPermit null
                CoverImageEncoder.encodeToJpeg(page0, maxWidth = 480, maxHeight = 640, quality = 82)
            } else if (previewEngine != null) {
                val frame = extractRemoteVideoPosterFrame(
                    previewEngine = previewEngine,
                    streamUrl = streamUrlFor(file.id),
                    durationHintMs = file.durationMs,
                    isEncryptedVault = false,
                    vaultKeyBytes = null
                ) ?: return@withPermit null
                CoverImageEncoder.encodeBitmapToJpeg(frame, maxWidth = 480, maxHeight = 270, quality = 82)
            } else {
                null
            }

            if (extracted == null) return@withPermit null
            val (bmp, jpegBytes) = extracted
            remotePublicThumbCache.put(cacheKey, bmp)
            if (diskFile != null) {
                runCatching { writePublicThumbDisk(diskFile, jpegBytes) }
            }
            // Best-effort backfill to router so other clients & WebUI get instant covers
            scope.launch {
                val up = client.uploadPublicThumbnail(base, s.token, file.id, jpegBytes, "image/jpeg")
                if (up.isSuccess) {
                    _files.update { list ->
                        list.map { f -> if (f.id == file.id) f.copy(hasThumbnail = true) else f }
                    }
                }
            }
            bmp
        }
    }

    /**
     * Uploads a user-chosen custom cover for a public remote comic and refreshes caches immediately.
     */
    suspend fun updateRemotePublicComicCover(
        file: RemoteFile,
        imageBytes: ByteArray
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        runCatching {
            val encoded = CoverImageEncoder.encodeToJpeg(
                rawBytes = imageBytes,
                maxWidth = 640,
                maxHeight = 960,
                quality = 85
            ) ?: throw IllegalArgumentException("无法解析所选封面图片")
            val (bmp, jpegBytes) = encoded
            val base = s.normalizedBaseUrl()
            client.uploadPublicThumbnail(base, s.token, file.id, jpegBytes, "image/jpeg").getOrThrow()
            val cacheKey = publicThumbKey(base, file.id)
            remotePublicThumbCache.put(cacheKey, bmp)
            publicThumbDiskFile(cacheKey)?.let { df -> runCatching { writePublicThumbDisk(df, jpegBytes) } }
            _files.update { list ->
                list.map { f -> if (f.id == file.id) f.copy(hasThumbnail = true) else f }
            }
            _coverRevision.value += 1L
            bmp
        }
    }

    /**
     * Resets a public remote comic's cover back to page 0 of its CBZ archive.
     */
    suspend fun resetRemotePublicComicCover(file: RemoteFile): Result<Bitmap> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        val page0 = client.fetchPublicComicPage(s.normalizedBaseUrl(), s.token, file.id, 0)
            .getOrElse { return@withContext Result.failure(it) }
        updateRemotePublicComicCover(file, page0)
    }

    /**
     * Loads a decrypted cover strictly into RAM for a remote private vault item (video OR comic).
     * Never writes plaintext thumbnails to disk. When `.tenc` is missing (e.g. ffmpeg-less router
     * for private videos, or legacy/WebP private comics), extracts a cover via zero-plaintext Range
     * decryption in RAM and best-effort uploads the AES-256-GCM encrypted `.tenc` back to the router.
     */
    suspend fun loadDecryptedRemoteVaultCover(
        item: RemoteVaultVideo,
        previewEngine: VideoFramePreviewEngine? = null
    ): Bitmap? = withContext(Dispatchers.IO) {
        remoteVaultThumbCache.get(item.id)?.let { return@withContext it }
        val s = settings.value
        if (!s.isConfigured) return@withContext null
        val key = currentRemoteVaultKey() ?: return@withContext null
        val base = s.normalizedBaseUrl()
        val maxW = 480
        val maxH = if (item.isComic) 640 else 270
        try {
            if (item.hasThumbnail) {
                val encBytes = client.fetchVaultThumbnail(base, s.token, item.id).getOrNull()
                if (encBytes != null) {
                    val plainBytes = runCatching { VaultCipher.decryptGcm(encBytes, key) }.getOrNull()
                    if (plainBytes != null) {
                        val bmp = CoverImageEncoder.decodeBoundedBitmap(plainBytes, maxW, maxH)
                        plainBytes.fill(0)
                        if (bmp != null) {
                            remoteVaultThumbCache.put(item.id, bmp)
                            return@withContext bmp
                        }
                    }
                }
            }

            // Fallback: zero-plaintext Range extraction in RAM + best-effort encrypted .tenc backfill
            remoteCoverExtractSem.withPermit {
                remoteVaultThumbCache.get(item.id)?.let { return@withPermit it }
                val extracted: Pair<Bitmap, ByteArray>? = if (item.isComic) {
                    runCatching {
                        val cipherLen = if (item.sizeBytes > 0L) {
                            item.sizeBytes + VaultCipher.HEADER_SIZE.toLong()
                        } else -1L
                        RemoteEncryptedCbzPageSource(
                            okHttpClient = okHttpClient,
                            streamUrl = vaultStreamUrlFor(item.id),
                            headers = authHeaders(),
                            keyBytes = key,
                            knownTotalCipherBytes = cipherLen
                        ).use { src ->
                            if (src.pageCount <= 0) return@use null
                            val rawPage0 = src.readPageBytes(0)
                            val res = CoverImageEncoder.encodeToJpeg(rawPage0, maxWidth = 480, maxHeight = 640, quality = 82)
                            rawPage0.fill(0)
                            res
                        }
                    }.getOrNull()
                } else if (previewEngine != null) {
                    val frame = extractRemoteVideoPosterFrame(
                        previewEngine = previewEngine,
                        streamUrl = vaultStreamUrlFor(item.id),
                        durationHintMs = item.durationMs,
                        isEncryptedVault = true,
                        vaultKeyBytes = key
                    ) ?: return@withPermit null
                    CoverImageEncoder.encodeBitmapToJpeg(frame, maxWidth = 480, maxHeight = 270, quality = 82)
                } else {
                    null
                }

                if (extracted == null) return@withPermit null
                val (bmp, jpegBytes) = extracted
                remoteVaultThumbCache.put(item.id, bmp)

                val encThumb = runCatching { VaultCipher.encryptGcm(jpegBytes, key) }.getOrNull()
                jpegBytes.fill(0)
                if (encThumb != null) {
                    scope.launch {
                        val up = client.uploadVaultThumbnail(base, s.token, item.id, encThumb)
                        if (up.isSuccess) {
                            _vaultVideos.update { list ->
                                list.map { v -> if (v.id == item.id) v.copy(hasThumbnail = true) else v }
                            }
                        }
                    }
                }
                bmp
            }
        } catch (_: Throwable) {
            null
        } finally {
            key.fill(0)
        }
    }

    /**
     * Encrypts a user-chosen cover image strictly in RAM with the remote vault key and uploads
     * only the AES-256-GCM ciphertext (`.tenc`) to the router (zero plaintext leaves the phone).
     */
    suspend fun updateRemoteVaultComicCover(
        comic: RemoteVaultVideo,
        imageBytes: ByteArray
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        val key = currentRemoteVaultKey()
            ?: return@withContext Result.failure(IllegalStateException("请先用 6 位 PIN 解锁以派生远端私密密钥"))
        try {
            runCatching {
                val encoded = CoverImageEncoder.encodeToJpeg(
                    rawBytes = imageBytes,
                    maxWidth = 640,
                    maxHeight = 960,
                    quality = 85
                ) ?: throw IllegalArgumentException("无法解析所选封面图片")
                val (bmp, jpegBytes) = encoded
                val encBytes = try {
                    VaultCipher.encryptGcm(jpegBytes, key)
                } finally {
                    jpegBytes.fill(0)
                }
                client.uploadVaultThumbnail(s.normalizedBaseUrl(), s.token, comic.id, encBytes).getOrThrow()
                remoteVaultThumbCache.put(comic.id, bmp)
                _vaultVideos.update { list ->
                    list.map { v -> if (v.id == comic.id) v.copy(hasThumbnail = true) else v }
                }
                _coverRevision.value += 1L
                bmp
            }
        } finally {
            key.fill(0)
        }
    }

    /**
     * Resets a remote private vault comic's cover back to page 0 strictly in RAM.
     */
    suspend fun resetRemoteVaultComicCover(comic: RemoteVaultVideo): Result<Bitmap> = withContext(Dispatchers.IO) {
        val key = currentRemoteVaultKey()
            ?: return@withContext Result.failure(IllegalStateException("请先用 6 位 PIN 解锁以派生远端私密密钥"))
        val page0Bytes = try {
            val cipherLen = if (comic.sizeBytes > 0L) {
                comic.sizeBytes + VaultCipher.HEADER_SIZE.toLong()
            } else -1L
            RemoteEncryptedCbzPageSource(
                okHttpClient = okHttpClient,
                streamUrl = vaultStreamUrlFor(comic.id),
                headers = authHeaders(),
                keyBytes = key,
                knownTotalCipherBytes = cipherLen
            ).use { src ->
                require(src.pageCount > 0) { "漫画不含可用页面" }
                src.readPageBytes(0)
            }
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        } finally {
            key.fill(0)
        }
        try {
            updateRemoteVaultComicCover(comic, page0Bytes)
        } finally {
            page0Bytes.fill(0)
        }
    }

    private suspend fun extractRemoteVideoPosterFrame(
        previewEngine: VideoFramePreviewEngine,
        streamUrl: String,
        durationHintMs: Long,
        isEncryptedVault: Boolean,
        vaultKeyBytes: ByteArray?
    ): Bitmap? {
        val extractor = previewEngine.openRemoteRealtimeExtractor(
            streamUrl = streamUrl,
            headers = authHeaders(),
            okHttpClient = okHttpClient,
            isEncryptedVault = isEncryptedVault,
            vaultKeyBytes = vaultKeyBytes
        )
        return try {
            val resolvedDuration = if (durationHintMs > 0L) durationHintMs else extractor.probeDurationMs()
            val primaryMs = when {
                resolvedDuration > 10_000L -> minOf((resolvedDuration * 0.15).toLong(), 8_000L)
                resolvedDuration > 2_000L -> resolvedDuration / 3L
                else -> 500L
            }
            extractor.extractFrameAt(primaryMs, bucketMs = 500L, targetWidth = 480, targetHeight = 270)
                ?: extractor.extractFrameAt(0L, bucketMs = 250L, targetWidth = 480, targetHeight = 270)
        } catch (_: Throwable) {
            null
        } finally {
            extractor.close()
        }
    }

    private fun publicThumbKey(baseUrl: String, fileId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$baseUrl|$fileId".toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun publicThumbDiskFile(cacheKey: String): File? {
        val dir = publicThumbCacheDir ?: return null
        return File(dir, "$cacheKey.jpg")
    }

    private fun writePublicThumbDisk(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun invalidatePublicThumbCache(fileId: String) {
        val base = settings.value.normalizedBaseUrl()
        if (base.isBlank()) return
        val key = publicThumbKey(base, fileId)
        remotePublicThumbCache.remove(key)
        publicThumbDiskFile(key)?.delete()
    }

    fun authHeaders(): Map<String, String> = settings.value.authHeaders()

    suspend fun testConnection(baseUrl: String, token: String): Result<RemoteHealth> {
        val res = client.checkHealth(baseUrl, token)
        res.onSuccess { h ->
            _health.value = h
            _connectionError.value = if (!h.mountHealthy) h.mountError ?: "外接硬盘未挂载" else null
        }.onFailure { err ->
            _connectionError.value = RemoteWorkerClient.formatFriendlyError(err)
        }
        return res
    }

    suspend fun submitTask(
        media: DetectedMedia,
        overrideUrl: String? = null,
        audioUrl: String? = null,
        qualityLabel: String? = null,
        isPrivate: Boolean = false,
        vaultRepository: VaultRepository? = null
    ): RemoteSubmitResult {
        val s = settings.value
        if (!s.isConfigured) {
            return RemoteSubmitResult(errorMessage = "尚未启用或配置软路由地址")
        }

        var keyBytes: ByteArray? = null
        var keyB64: String? = null
        if (isPrivate) {
            val repo = vaultRepository
                ?: return RemoteSubmitResult(errorMessage = "缺少私密空间密钥上下文")
            val derived = resolveRemoteVaultKey(repo, requireRealUnlocked = false)
                .getOrElse { return RemoteSubmitResult(errorMessage = it.message ?: "无法派生远端私密密钥") }
            keyBytes = derived
            keyB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        }

        return try {
            val res = client.submitTask(
                baseUrl = s.normalizedBaseUrl(),
                token = s.token,
                media = media,
                overrideUrl = overrideUrl,
                audioUrl = audioUrl,
                qualityLabel = qualityLabel,
                isPrivate = isPrivate,
                vaultKeyB64 = keyB64
            )
            res.task?.let { t ->
                fallbackCache[t.id] = LocalFallbackPayload(
                    media = media,
                    overrideUrl = overrideUrl,
                    audioUrl = audioUrl,
                    qualityLabel = qualityLabel
                )
                if (!isPrivate) {
                    refreshTasksAsync()
                }
            }
            res
        } finally {
            keyBytes?.fill(0)
        }
    }

    suspend fun submitComicTask(
        title: String,
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        isPrivate: Boolean = false,
        vaultRepository: VaultRepository? = null
    ): RemoteSubmitResult {
        val s = settings.value
        if (!s.isConfigured) {
            return RemoteSubmitResult(errorMessage = "尚未启用或配置软路由地址")
        }

        var keyBytes: ByteArray? = null
        var keyB64: String? = null
        if (isPrivate) {
            val repo = vaultRepository
                ?: return RemoteSubmitResult(errorMessage = "缺少私密空间密钥上下文")
            val derived = resolveRemoteVaultKey(repo, requireRealUnlocked = false)
                .getOrElse { return RemoteSubmitResult(errorMessage = it.message ?: "无法派生远端私密密钥") }
            keyBytes = derived
            keyB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        }

        return try {
            val specJson = spec.toJson()
            val res = client.submitComicTask(
                baseUrl = s.normalizedBaseUrl(),
                token = s.token,
                title = title,
                spec = spec,
                headers = headers,
                isPrivate = isPrivate,
                vaultKeyB64 = keyB64
            )
            res.task?.let { t ->
                fallbackCache[t.id] = LocalFallbackPayload(
                    media = DetectedMedia(
                        url = spec.pageUrl,
                        type = com.nodownload.app.sniffer.MediaType.COMIC,
                        pageUrl = spec.pageUrl,
                        pageTitle = title.ifBlank { "未命名漫画" },
                        headers = headers
                    ),
                    overrideUrl = null,
                    audioUrl = null,
                    qualityLabel = spec.mode.displayLabel,
                    comicSpecJson = specJson
                )
                if (!isPrivate) {
                    refreshTasksAsync()
                }
            }
            res
        } finally {
            keyBytes?.fill(0)
        }
    }

    suspend fun uploadComicCbz(
        cbzFile: java.io.File,
        title: String,
        isPrivate: Boolean,
        vaultRepository: VaultRepository? = null,
        transferId: String? = null,
        customCoverBytes: ByteArray? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) {
            return@withContext Result.failure(IllegalStateException("尚未配置软路由地址"))
        }
        if (transferId != null && _comicTransferTasks.value.containsKey(transferId)) {
            return@withContext Result.failure(IllegalStateException("该漫画正在传输中"))
        }
        var keyBytes: ByteArray? = null
        var keyB64: String? = null
        if (isPrivate) {
            val repo = vaultRepository
                ?: return@withContext Result.failure(IllegalStateException("缺少私密空间密钥上下文"))
            val derived = resolveRemoteVaultKey(repo, requireRealUnlocked = false)
                .getOrElse { return@withContext Result.failure(it) }
            keyBytes = derived
            keyB64 = Base64.encodeToString(derived, Base64.NO_WRAP)
        }
        val job = currentCoroutineContext()[Job]
        if (transferId != null && job != null) {
            activeComicTransferJobs[transferId] = job
            _comicTransferTasks.update {
                it + (
                    transferId to RemoteComicTransferProgress(
                        id = transferId,
                        title = title,
                        direction = ComicTransferDirection.UPLOAD_TO_REMOTE,
                        isPrivate = isPrivate,
                        bytesTransferred = 0L,
                        totalBytes = cbzFile.length().coerceAtLeast(0L),
                        stageLabel = if (isPrivate) "正在加密上传至软路由私密空间" else "正在上传 CBZ 至软路由"
                    )
                )
            }
        }
        var activeCall: okhttp3.Call? = null
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) activeCall?.cancel()
        }
        var lastReportMs = System.currentTimeMillis()
        var lastReportBytes = 0L
        return@withContext try {
            val res = client.uploadComicCbzWithId(
                baseUrl = s.normalizedBaseUrl(),
                token = s.token,
                cbzFile = cbzFile,
                title = title,
                isPrivate = isPrivate,
                vaultKeyB64 = keyB64,
                onProgress = if (transferId != null) { sent, total ->
                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastReportMs).coerceAtLeast(1L)
                    val speed = if (elapsed >= 120L) {
                        val spd = ((sent - lastReportBytes).coerceAtLeast(0L) * 1000L) / elapsed
                        lastReportMs = now
                        lastReportBytes = sent
                        spd
                    } else {
                        _comicTransferTasks.value[transferId]?.speedBytesPerSec ?: 0L
                    }
                    _comicTransferTasks.update { cur ->
                        if (!cur.containsKey(transferId)) cur else cur + (
                            transferId to RemoteComicTransferProgress(
                                id = transferId,
                                title = title,
                                direction = ComicTransferDirection.UPLOAD_TO_REMOTE,
                                isPrivate = isPrivate,
                                bytesTransferred = sent,
                                totalBytes = total.coerceAtLeast(cbzFile.length()),
                                speedBytesPerSec = speed,
                                stageLabel = if (isPrivate) "上传并加密至软路由私密空间" else "上传 CBZ 至软路由"
                            )
                        )
                    }
                } else null,
                onCallCreated = { activeCall = it }
            )
            val createdId = res.getOrNull()
            if (res.isSuccess && !createdId.isNullOrBlank() && customCoverBytes != null && customCoverBytes.isNotEmpty()) {
                runCatching {
                    val encoded = CoverImageEncoder.encodeToJpeg(customCoverBytes, maxWidth = 640, maxHeight = 960, quality = 85)
                    if (encoded != null) {
                        val (bmp, jpegBytes) = encoded
                        bmp.recycle()
                        if (isPrivate && keyBytes != null) {
                            val encThumb = VaultCipher.encryptGcm(jpegBytes, keyBytes)
                            jpegBytes.fill(0)
                            client.uploadVaultThumbnail(s.normalizedBaseUrl(), s.token, createdId, encThumb)
                        } else {
                            client.uploadPublicThumbnail(s.normalizedBaseUrl(), s.token, createdId, jpegBytes, "image/jpeg")
                        }
                    }
                }
            }
            if (res.isSuccess) {
                if (isPrivate && vaultRepository != null && vaultRepository.mode.value == VaultMode.REAL) {
                    refreshRemoteVault(vaultRepository)
                } else if (!isPrivate) {
                    refreshFilesAsync()
                }
            }
            res.map { Unit }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            cancelHandle?.dispose()
            if (transferId != null) {
                activeComicTransferJobs.remove(transferId)
                _comicTransferTasks.update { it - transferId }
            }
            keyBytes?.fill(0)
        }
    }

    /**
     * Uploads an encrypted local VaultComic (`.cenc`) straight into the router's encrypted
     * `.nodownload_vault/` by streaming `localKey CTR decrypt -> remoteKey CTR re-encrypt` in RAM.
     * Zero plaintext touches phone storage, network, or router storage. Falls back seamlessly to
     * `/api/v1/comics/upload` (still zero plaintext on phone disk) if talking to an older router.
     */
    suspend fun uploadLocalVaultComicToRemoteVault(
        comic: VaultComic,
        vaultRepository: VaultRepository
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) {
            return@withContext Result.failure(IllegalStateException("尚未配置软路由地址"))
        }
        if (_comicTransferTasks.value.containsKey(comic.id)) {
            return@withContext Result.failure(IllegalStateException("该私密漫画正在上传至软路由"))
        }
        val encFile = File(comic.encryptedFilePath)
        if (!encFile.exists() || encFile.length() < VaultCipher.HEADER_SIZE) {
            return@withContext Result.failure(IllegalStateException("本地加密漫画文件不存在或已损坏"))
        }
        val remoteKey = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = true)
            .getOrElse { return@withContext Result.failure(it) }
        val localKey = vaultRepository.dataKey().copyOf()

        val job = currentCoroutineContext()[Job]
        if (job != null) {
            activeComicTransferJobs[comic.id] = job
        }
        val localHeaderBytes = ByteArray(VaultCipher.HEADER_SIZE)
        val localHeader = try {
            encFile.inputStream().use { inp ->
                var filled = 0
                while (filled < VaultCipher.HEADER_SIZE) {
                    val n = inp.read(localHeaderBytes, filled, VaultCipher.HEADER_SIZE - filled)
                    if (n <= 0) throw IOException("本地加密漫画文件头损坏")
                    filled += n
                }
            }
            VaultCipher.parseHeader(localHeaderBytes)
        } catch (t: Throwable) {
            remoteKey.fill(0)
            localKey.fill(0)
            activeComicTransferJobs.remove(comic.id)
            return@withContext Result.failure(t)
        }

        val plainLen = localHeader.plaintextLength
        _comicTransferTasks.update {
            it + (
                comic.id to RemoteComicTransferProgress(
                    id = comic.id,
                    title = comic.title,
                    direction = ComicTransferDirection.UPLOAD_TO_REMOTE,
                    isPrivate = true,
                    bytesTransferred = 0L,
                    totalBytes = plainLen,
                    stageLabel = "端到端零明文转加密上传至软路由"
                )
            )
        }

        var activeCall: okhttp3.Call? = null
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) activeCall?.cancel()
        }
        var lastReportMs = System.currentTimeMillis()
        var lastReportBytes = 0L
        fun reportProgress(done: Long, total: Long, stage: String) {
            val now = System.currentTimeMillis()
            val elapsed = (now - lastReportMs).coerceAtLeast(1L)
            val speed = if (elapsed >= 120L) {
                val spd = ((done - lastReportBytes).coerceAtLeast(0L) * 1000L) / elapsed
                lastReportMs = now
                lastReportBytes = done
                spd
            } else {
                _comicTransferTasks.value[comic.id]?.speedBytesPerSec ?: 0L
            }
            _comicTransferTasks.update { cur ->
                if (!cur.containsKey(comic.id)) cur else cur + (
                    comic.id to RemoteComicTransferProgress(
                        id = comic.id,
                        title = comic.title,
                        direction = ComicTransferDirection.UPLOAD_TO_REMOTE,
                        isPrivate = true,
                        bytesTransferred = done,
                        totalBytes = total.coerceAtLeast(1L),
                        speedBytesPerSec = speed,
                        stageLabel = stage
                    )
                )
            }
        }

        return@withContext try {
            val metaJson = JSONObject().apply {
                put("title", comic.title)
                put("mediaKind", "comic")
                put("pageCount", comic.pageCount)
                put("sizeBytes", plainLen)
                put("resolutionLabel", "${comic.pageCount}P CBZ")
                put("addedAt", System.currentTimeMillis())
            }.toString()
            val metaEncB64 = Base64.encodeToString(
                VaultCipher.encryptGcm(metaJson.toByteArray(Charsets.UTF_8), remoteKey),
                Base64.NO_WRAP
            )
            // Re-encrypt local cover thumbnail in RAM if present (zero plaintext disk writes)
            val thumbEncB64 = comic.encryptedThumbPath?.let { path ->
                runCatching {
                    val tf = File(path)
                    if (!tf.exists()) null else {
                        val plainThumb = VaultCipher.decryptGcm(tf.readBytes(), localKey)
                        Base64.encodeToString(VaultCipher.encryptGcm(plainThumb, remoteKey), Base64.NO_WRAP)
                    }
                }.getOrNull()
            }

            val reEncryptBody = ReEncryptingVaultRequestBody(
                sourceEncFile = encFile,
                localHeader = localHeader,
                localKey = localKey,
                remoteKey = remoteKey,
                onProgress = { done, total -> reportProgress(done, total, "端到端密文直传软路由私密库") }
            )

            val directRes = client.uploadEncryptedVaultBlob(
                baseUrl = s.normalizedBaseUrl(),
                token = s.token,
                body = reEncryptBody,
                metaEncB64 = metaEncB64,
                thumbEncB64 = thumbEncB64,
                onCallCreated = { activeCall = it }
            )

            val finalRes: Result<Unit> = if (directRes.isSuccess) {
                Result.success(Unit)
            } else {
                val err = directRes.exceptionOrNull()
                if (err is RemoteApiException && err.statusCode == 404) {
                    // Graceful compatibility fallback for older routers without /api/v1/vault/upload
                    lastReportMs = System.currentTimeMillis()
                    lastReportBytes = 0L
                    val decryptBody = StreamingDecryptingRequestBody(
                        sourceEncFile = encFile,
                        localHeader = localHeader,
                        localKey = localKey,
                        onProgress = { done, total -> reportProgress(done, total, "兼容模式上传至软路由私密库") }
                    )
                    val remoteKeyB64 = Base64.encodeToString(remoteKey, Base64.NO_WRAP)
                    client.uploadComicCbzBody(
                        baseUrl = s.normalizedBaseUrl(),
                        token = s.token,
                        body = decryptBody,
                        title = comic.title,
                        isPrivate = true,
                        vaultKeyB64 = remoteKeyB64,
                        onCallCreated = { activeCall = it }
                    )
                } else {
                    Result.failure(err ?: IOException("上传私密漫画失败"))
                }
            }

            if (finalRes.isSuccess && vaultRepository.mode.value == VaultMode.REAL) {
                refreshRemoteVault(vaultRepository)
            }
            finalRes
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            cancelHandle?.dispose()
            activeComicTransferJobs.remove(comic.id)
            _comicTransferTasks.update { it - comic.id }
            remoteKey.fill(0)
            localKey.fill(0)
        }
    }

    suspend fun pullRemoteComicToLocal(
        file: RemoteFile,
        isPrivate: Boolean,
        exporter: MediaStoreExporter,
        vaultRepository: VaultRepository
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        if (_comicTransferTasks.value.containsKey(file.id)) {
            return@withContext Result.failure(IllegalStateException("该漫画正在拉回本机"))
        }
        val job = currentCoroutineContext()[Job]
        if (job != null) {
            activeComicTransferJobs[file.id] = job
        }
        val expectedTotal = file.sizeBytes.coerceAtLeast(0L)
        _comicTransferTasks.update {
            it + (
                file.id to RemoteComicTransferProgress(
                    id = file.id,
                    title = file.title,
                    direction = ComicTransferDirection.PULL_TO_LOCAL,
                    isPrivate = isPrivate,
                    bytesTransferred = 0L,
                    totalBytes = expectedTotal,
                    stageLabel = if (isPrivate) "流式加密拉入本机私密漫画库" else "拉回本机离线漫画库"
                )
            )
        }
        var activeCall: okhttp3.Call? = null
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) activeCall?.cancel()
        }
        val tempCbz = if (isPrivate) null else java.io.File(exporter.localComicsDir, "pull_${file.id}.cbz.tmp")
        return@withContext try {
            val req = Request.Builder()
                .url(streamUrlFor(file.id))
                .header("Accept-Encoding", "identity")
                .apply { s.authHeaders().forEach { (k, v) -> header(k, v) } }
                .get()
                .build()
            val call = okHttpClient.newCall(req)
            activeCall = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("拉取远端漫画失败 (HTTP ${resp.code})")
                val body = resp.body ?: throw IOException("空响应体")
                val totalLen = body.contentLength().takeIf { it > 0L } ?: expectedTotal
                var lastReportMs = System.currentTimeMillis()
                var lastReportBytes = 0L
                fun emitProgress(done: Long, stage: String) {
                    val now = System.currentTimeMillis()
                    val elapsed = (now - lastReportMs).coerceAtLeast(1L)
                    if (elapsed >= 120L || (totalLen > 0L && done >= totalLen)) {
                        val speed = ((done - lastReportBytes).coerceAtLeast(0L) * 1000L) / elapsed
                        lastReportMs = now
                        lastReportBytes = done
                        _comicTransferTasks.update { cur ->
                            if (!cur.containsKey(file.id)) cur else cur + (
                                file.id to RemoteComicTransferProgress(
                                    id = file.id,
                                    title = file.title,
                                    direction = ComicTransferDirection.PULL_TO_LOCAL,
                                    isPrivate = isPrivate,
                                    bytesTransferred = done,
                                    totalBytes = totalLen.coerceAtLeast(done),
                                    speedBytesPerSec = speed,
                                    stageLabel = stage
                                )
                            )
                        }
                    }
                }

                if (isPrivate) {
                    val remoteThumbBytes = if (file.hasThumbnail) {
                        client.fetchPublicThumbnail(s.normalizedBaseUrl(), s.token, file.id).getOrNull()
                    } else null
                    // Zero-plaintext streaming ingest directly into local encrypted vault
                    if (totalLen > 0L) {
                        vaultRepository.ingestDecryptedComicStreamDirectly(
                            plaintextStream = body.byteStream(),
                            plaintextLength = totalLen,
                            title = file.title,
                            pageCountHint = file.pageCount,
                            customCoverBytes = remoteThumbBytes,
                            onProgress = { done, _ -> emitProgress(done, "流式加密写入本机私密漫画库") }
                        )
                    } else {
                        // Fallback if server omitted Content-Length
                        val bufStream = java.io.ByteArrayOutputStream()
                        body.byteStream().copyTo(bufStream)
                        val raw = bufStream.toByteArray()
                        vaultRepository.ingestDecryptedComicStreamDirectly(
                            plaintextStream = raw.inputStream(),
                            plaintextLength = raw.size.toLong(),
                            title = file.title,
                            pageCountHint = file.pageCount,
                            customCoverBytes = remoteThumbBytes,
                            onProgress = { done, _ -> emitProgress(done, "流式加密写入本机私密漫画库") }
                        )
                    }
                } else {
                    val target = tempCbz!!
                    val buf = ByteArray(64 * 1024)
                    var copied = 0L
                    target.outputStream().buffered(256 * 1024).use { out ->
                        body.byteStream().use { inp ->
                            while (true) {
                                val n = inp.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                copied += n
                                emitProgress(copied, "拉回本机离线漫画库")
                            }
                        }
                    }
                    exporter.exportComicToDownloads(target, file.title)
                }
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            cancelHandle?.dispose()
            tempCbz?.delete()
            activeComicTransferJobs.remove(file.id)
            _comicTransferTasks.update { it - file.id }
        }
    }

    /**
     * Copies an encrypted remote vault comic straight into the phone's local encrypted Vault
     * via zero-plaintext streaming `remoteKey CTR decrypt -> localKey CTR re-encrypt` with
     * full progress tracking and cancellation (preserving the remote copy).
     */
    suspend fun pullRemoteVaultComicToLocalVault(
        comic: RemoteVaultVideo,
        vaultRepository: VaultRepository,
        @Suppress("UNUSED_PARAMETER") cacheDir: java.io.File? = null
    ): Result<VaultComic> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        if (_vaultPullTasks.value.containsKey(comic.id)) {
            return@withContext Result.failure(IllegalStateException("该私密漫画正在拉回本机保险箱"))
        }
        val remoteKey = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = true)
            .getOrElse { return@withContext Result.failure(it) }
        val job = currentCoroutineContext()[Job]
        if (job != null) {
            activeVaultPullJobs[comic.id] = job
        }
        _vaultPullTasks.update { current ->
            current + (
                comic.id to RemoteVaultPullProgress(
                    videoId = comic.id,
                    title = comic.title,
                    bytesCopied = 0L,
                    totalBytes = comic.sizeBytes.coerceAtLeast(0L)
                )
            )
        }
        var call: okhttp3.Call? = null
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) call?.cancel()
        }
        try {
            val reqBuilder = Request.Builder()
                .url(vaultStreamUrlFor(comic.id))
                .header("Accept-Encoding", "identity")
            s.authHeaders().forEach { (k, v) -> reqBuilder.header(k, v) }
            val activeCall = okHttpClient.newCall(reqBuilder.build())
            call = activeCall
            activeCall.execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("拉取远端私密漫画失败 (HTTP ${resp.code})"))
                }
                val bodyStream = resp.body?.byteStream()
                    ?: return@withContext Result.failure(IOException("远端密文响应为空"))
                val hdrBytes = ByteArray(VaultCipher.HEADER_SIZE)
                var readOff = 0
                while (readOff < VaultCipher.HEADER_SIZE) {
                    val n = bodyStream.read(hdrBytes, readOff, VaultCipher.HEADER_SIZE - readOff)
                    if (n <= 0) return@withContext Result.failure(IOException("远端密文头部损坏"))
                    readOff += n
                }
                val hdr = VaultCipher.parseHeader(hdrBytes)
                val expectedTotal = hdr.plaintextLength.takeIf { it > 0L } ?: comic.sizeBytes.coerceAtLeast(0L)
                _vaultPullTasks.update { current ->
                    current + (
                        comic.id to RemoteVaultPullProgress(
                            videoId = comic.id,
                            title = comic.title,
                            bytesCopied = 0L,
                            totalBytes = expectedTotal
                        )
                    )
                }
                val ctrCipher = VaultCipher.createCtrCipherAtOffset(remoteKey, hdr.baseIv, 0L)
                val decryptingStream = object : FilterInputStream(bodyStream) {
                    private var scratch = ByteArray(64 * 1024)
                    private var totalCopied = 0L
                    private var lastReportTimeMs = System.currentTimeMillis()
                    private var lastReportBytes = 0L

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (len == 0) return 0
                        if (scratch.size < len) scratch = ByteArray(len)
                        val n = `in`.read(scratch, 0, len)
                        if (n <= 0) return n
                        val outLen = ctrCipher.update(scratch, 0, n, b, off)
                        totalCopied += outLen
                        val now = System.currentTimeMillis()
                        val elapsedMs = now - lastReportTimeMs
                        if (elapsedMs >= 150L || (expectedTotal > 0L && totalCopied >= expectedTotal)) {
                            val deltaBytes = (totalCopied - lastReportBytes).coerceAtLeast(0L)
                            val speed = if (elapsedMs > 0L) (deltaBytes * 1000L) / elapsedMs else 0L
                            lastReportTimeMs = now
                            lastReportBytes = totalCopied
                            _vaultPullTasks.update { current ->
                                current + (
                                    comic.id to RemoteVaultPullProgress(
                                        videoId = comic.id,
                                        title = comic.title,
                                        bytesCopied = totalCopied,
                                        totalBytes = expectedTotal,
                                        speedBytesPerSec = speed
                                    )
                                )
                            }
                        }
                        return outLen
                    }
                }
                val remotePlainCover = if (comic.hasThumbnail) {
                    client.fetchVaultThumbnail(s.normalizedBaseUrl(), s.token, comic.id).getOrNull()?.let { encThumb ->
                        runCatching { VaultCipher.decryptGcm(encThumb, remoteKey) }.getOrNull()
                    }
                } else null
                val saved = try {
                    vaultRepository.ingestDecryptedComicStreamDirectly(
                        plaintextStream = decryptingStream,
                        plaintextLength = hdr.plaintextLength,
                        title = comic.title,
                        pageCountHint = comic.pageCount,
                        customCoverBytes = remotePlainCover
                    )
                } finally {
                    remotePlainCover?.fill(0)
                }
                Result.success(saved)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            cancelHandle?.dispose()
            activeVaultPullJobs.remove(comic.id)
            _vaultPullTasks.update { it - comic.id }
            remoteKey.fill(0)
        }
    }

    suspend fun resolveRemoteVaultKey(
        vaultRepository: VaultRepository,
        requireRealUnlocked: Boolean
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("尚未配置软路由"))
        if (requireRealUnlocked && vaultRepository.mode.value != VaultMode.REAL) {
            return@withContext Result.failure(IllegalStateException("私密空间未解锁"))
        }
        val base = s.normalizedBaseUrl()
        if (vaultRepository.mode.value == VaultMode.REAL) {
            synchronized(remoteKeyLock) {
                if (unlockedRemoteVaultKeyBase == base) {
                    unlockedRemoteVaultKey?.let { cached ->
                        if (cached.size == 32) {
                            return@withContext Result.success(cached.copyOf())
                        }
                    }
                }
            }
        }
        val salt = cachedVaultSalt?.takeIf { it.first == base }?.second ?: run {
            val info = client.getVaultInfo(base, s.token).getOrElse {
                return@withContext Result.failure(it)
            }
            _vaultFreeBytes.value = info.freeSpaceBytes
            val decoded = runCatching { Base64.decode(info.saltBase64, Base64.NO_WRAP) }.getOrNull()
            if (decoded == null || decoded.size != 16) {
                return@withContext Result.failure(IllegalStateException("软路由未返回有效私密盐值（请升级软路由服务）"))
            }
            cachedVaultSalt = base to decoded
            decoded
        }
        val derived = vaultRepository.deriveRemoteVaultKey(salt, requireRealUnlocked = requireRealUnlocked)
            ?: return@withContext Result.failure(IllegalStateException("请先用 6 位 PIN 解锁一次私密空间以绑定远端派生密钥"))
        if (vaultRepository.mode.value == VaultMode.REAL) {
            synchronized(remoteKeyLock) {
                unlockedRemoteVaultKey?.fill(0)
                unlockedRemoteVaultKey = derived.copyOf()
                unlockedRemoteVaultKeyBase = base
            }
        }
        Result.success(derived)
    }

    suspend fun refreshRemoteVault(vaultRepository: VaultRepository): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured || vaultRepository.mode.value != VaultMode.REAL) {
            clearRemoteVaultMemoryCache()
            return@withContext Result.success(Unit)
        }
        val key = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = true).getOrElse { err ->
            _vaultError.value = err.message ?: "无法初始化远端私密密钥"
            return@withContext Result.failure(err)
        }

        val base = s.normalizedBaseUrl()
        val infoRes = client.getVaultInfo(base, s.token)
        infoRes.onSuccess { _vaultFreeBytes.value = it.freeSpaceBytes }

        val filesRes = client.listVaultFiles(base, s.token)
        val tasksRes = client.listVaultTasks(base, s.token)

        filesRes.onSuccess { encList ->
            val decrypted = encList.mapNotNull { enc -> decryptVaultFileMetadata(enc, key) }
            _vaultVideos.value = decrypted
            _vaultError.value = null
        }.onFailure { err ->
            _vaultError.value = RemoteWorkerClient.formatFriendlyError(err)
        }

        tasksRes.onSuccess { rawTasks ->
            _vaultTasks.value = rawTasks.map { t ->
                val plainTitle = t.titleEncB64?.let { b64 ->
                    runCatching {
                        VaultCipher.decryptGcm(Base64.decode(b64, Base64.NO_WRAP), key)
                            .toString(Charsets.UTF_8)
                    }.getOrNull()
                }
                if (!plainTitle.isNullOrBlank()) t.copy(title = plainTitle) else t
            }
        }

        key.fill(0)
        if (filesRes.isSuccess) Result.success(Unit) else Result.failure(filesRes.exceptionOrNull()!!)
    }

    suspend fun deleteRemoteVaultFile(fileId: String, vaultRepository: VaultRepository): Result<Unit> {
        val s = settings.value
        if (!s.isConfigured) return Result.failure(IllegalStateException("未配置软路由"))
        val res = client.deleteVaultFile(s.normalizedBaseUrl(), s.token, fileId)
        if (res.isSuccess) {
            refreshRemoteVault(vaultRepository)
        }
        return res
    }

    suspend fun hidePublicRemoteFileToRemoteVault(
        file: RemoteFile,
        vaultRepository: VaultRepository
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        // Atomically claim file.id BEFORE suspending on network I/O to eliminate TOCTOU duplicate imports
        if (activeVaultImportIds.putIfAbsent(file.id, true) != null) {
            return@withContext Result.failure(IllegalStateException("该视频正在软路由端加密入库中"))
        }

        val base = s.normalizedBaseUrl()
        _vaultImportTasks.update {
            it + (
                file.id to VaultCryptoTaskProgress(
                    id = file.id,
                    title = file.title,
                    operation = CryptoOperationType.ENCRYPT_TO_REMOTE_VAULT,
                    bytesProcessed = 0L,
                    totalBytes = file.sizeBytes.coerceAtLeast(0L),
                    stageLabel = "软路由端 AES-256 加密入库中…",
                    isIndeterminate = true
                )
            )
        }

        var key: ByteArray? = null
        var pollJob: Job? = null
        return@withContext try {
            val resolvedKey = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = false)
                .getOrElse { return@withContext Result.failure(it) }
            key = resolvedKey

            pollJob = scope.launch {
                var notFoundCount = 0
                while (true) {
                    delay(importPollIntervalMs)
                    val progressRes = client.getVaultImportProgress(base, s.token, file.id)
                    progressRes.onSuccess { p ->
                        notFoundCount = 0
                        val total = p.totalBytes.takeIf { it > 0L } ?: file.sizeBytes.coerceAtLeast(0L)
                        _vaultImportTasks.update { cur ->
                            if (!cur.containsKey(file.id)) cur else cur + (
                                file.id to VaultCryptoTaskProgress(
                                    id = file.id,
                                    title = file.title,
                                    operation = CryptoOperationType.ENCRYPT_TO_REMOTE_VAULT,
                                    bytesProcessed = p.bytesProcessed,
                                    totalBytes = total,
                                    speedBytesPerSec = p.speedBytesPerSec,
                                    stageLabel = "软路由端 AES-256-CTR 加密中",
                                    isIndeterminate = total <= 0L
                                )
                            )
                        }
                    }.onFailure { err ->
                        if (err is RemoteApiException && err.statusCode == 404) {
                            // Older router without /progress endpoint or not yet registered
                            notFoundCount++
                            if (notFoundCount >= 5) return@launch
                        }
                    }
                }
            }

            val keyB64 = Base64.encodeToString(resolvedKey, Base64.NO_WRAP)
            val res = client.importPublicFileToVault(base, s.token, file.id, keyB64)
            if (res.isSuccess) {
                refreshFiles()
            }
            res.map { Unit }
        } finally {
            pollJob?.cancel()
            activeVaultImportIds.remove(file.id)
            _vaultImportTasks.update { it - file.id }
            key?.fill(0)
        }
    }

    /**
     * Copies an encrypted remote vault video straight into the phone's local encrypted Vault
     * by decrypting the remote AES-256-CTR stream on the fly and re-encrypting with the local
     * KeyStore data key — zero plaintext bytes ever touch phone storage and the remote copy is preserved.
     */
    suspend fun pullRemoteVaultVideoToLocalVault(
        video: RemoteVaultVideo,
        vaultRepository: VaultRepository
    ): Result<VaultVideo> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        if (_vaultPullTasks.value.containsKey(video.id)) {
            return@withContext Result.failure(IllegalStateException("该视频正在拉回本机保险箱"))
        }
        val remoteKey = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = true)
            .getOrElse { return@withContext Result.failure(it) }
        val job = currentCoroutineContext()[Job]
        if (job != null) {
            activeVaultPullJobs[video.id] = job
        }
        _vaultPullTasks.update { current ->
            current + (
                video.id to RemoteVaultPullProgress(
                    videoId = video.id,
                    title = video.title,
                    bytesCopied = 0L,
                    totalBytes = video.sizeBytes.coerceAtLeast(0L)
                )
            )
        }
        var call: okhttp3.Call? = null
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause != null) {
                call?.cancel()
            }
        }
        try {
            val reqBuilder = Request.Builder().url(vaultStreamUrlFor(video.id))
            s.authHeaders().forEach { (k, v) -> reqBuilder.header(k, v) }
            val activeCall = okHttpClient.newCall(reqBuilder.build())
            call = activeCall
            activeCall.execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException("拉取远端密文失败 (HTTP ${resp.code})"))
                }
                val bodyStream = resp.body?.byteStream()
                    ?: return@withContext Result.failure(IOException("远端密文响应为空"))
                val hdrBytes = ByteArray(VaultCipher.HEADER_SIZE)
                var readOff = 0
                while (readOff < VaultCipher.HEADER_SIZE) {
                    val n = bodyStream.read(hdrBytes, readOff, VaultCipher.HEADER_SIZE - readOff)
                    if (n <= 0) return@withContext Result.failure(IOException("远端密文头部损坏"))
                    readOff += n
                }
                val hdr = VaultCipher.parseHeader(hdrBytes)
                val expectedTotal = hdr.plaintextLength.takeIf { it > 0L } ?: video.sizeBytes.coerceAtLeast(0L)
                _vaultPullTasks.update { current ->
                    current + (
                        video.id to RemoteVaultPullProgress(
                            videoId = video.id,
                            title = video.title,
                            bytesCopied = 0L,
                            totalBytes = expectedTotal
                        )
                    )
                }
                val ctrCipher = VaultCipher.createCtrCipherAtOffset(remoteKey, hdr.baseIv, 0L)
                val decryptingStream = object : FilterInputStream(bodyStream) {
                    private var scratch = ByteArray(64 * 1024)
                    private var totalCopied = 0L
                    private var lastReportTimeMs = System.currentTimeMillis()
                    private var lastReportBytes = 0L

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (len == 0) return 0
                        if (scratch.size < len) scratch = ByteArray(len)
                        val n = `in`.read(scratch, 0, len)
                        if (n <= 0) return n
                        val outLen = ctrCipher.update(scratch, 0, n, b, off)
                        totalCopied += outLen
                        val now = System.currentTimeMillis()
                        val elapsedMs = now - lastReportTimeMs
                        if (elapsedMs >= 150L || (expectedTotal > 0L && totalCopied >= expectedTotal)) {
                            val deltaBytes = (totalCopied - lastReportBytes).coerceAtLeast(0L)
                            val speed = if (elapsedMs > 0L) (deltaBytes * 1000L) / elapsedMs else 0L
                            lastReportTimeMs = now
                            lastReportBytes = totalCopied
                            _vaultPullTasks.update { current ->
                                current + (
                                    video.id to RemoteVaultPullProgress(
                                        videoId = video.id,
                                        title = video.title,
                                        bytesCopied = totalCopied,
                                        totalBytes = expectedTotal,
                                        speedBytesPerSec = speed
                                    )
                                )
                            }
                        }
                        return outLen
                    }
                }
                val remotePlainThumb = if (video.hasThumbnail) {
                    client.fetchVaultThumbnail(s.normalizedBaseUrl(), s.token, video.id).getOrNull()?.let { encThumb ->
                        runCatching { VaultCipher.decryptGcm(encThumb, remoteKey) }.getOrNull()
                    }
                } else null
                val saved = try {
                    vaultRepository.ingestDecryptedStreamDirectly(
                        plaintextStream = decryptingStream,
                        plaintextLength = hdr.plaintextLength,
                        title = video.title,
                        durationMs = video.durationMs,
                        resolutionLabel = video.resolutionLabel,
                        preExtractedThumbBytes = remotePlainThumb
                    )
                } finally {
                    remotePlainThumb?.fill(0)
                }
                Result.success(saved)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            cancelHandle?.dispose()
            activeVaultPullJobs.remove(video.id)
            _vaultPullTasks.update { it - video.id }
            remoteKey.fill(0)
        }
    }

    private fun decryptVaultFileMetadata(
        enc: RemoteVaultEncryptedFile,
        key: ByteArray
    ): RemoteVaultVideo? = runCatching {
        val raw = Base64.decode(enc.metaEncB64, Base64.NO_WRAP)
        val plain = VaultCipher.decryptGcm(raw, key).toString(Charsets.UTF_8)
        val obj = JSONObject(plain)
        RemoteVaultVideo(
            id = enc.id,
            title = obj.optString("title", "私密视频"),
            mediaKind = obj.optString("mediaKind", "video").ifBlank { "video" },
            pageCount = obj.optInt("pageCount", 0),
            sizeBytes = obj.optLong("sizeBytes", (enc.encSizeBytes - VaultCipher.HEADER_SIZE).coerceAtLeast(0L)),
            durationMs = obj.optLong("durationMs", 0L),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            resolutionLabel = obj.optString("resolutionLabel", ""),
            addedAt = obj.optLong("addedAt", enc.addedAt),
            hasThumbnail = enc.hasThumbnail
        )
    }.getOrNull()

    /**
     * Resolves everything needed to fall back a failed remote task (e.g. 403 IP-bound CDN)
     * to the phone's local DownloadManager.
     */
    suspend fun resolveFallbackPayload(task: RemoteTask): Result<LocalFallbackPayload> {
        fallbackCache[task.id]?.let { return Result.success(it) }
        val s = settings.value
        if (!s.isConfigured) {
            return Result.failure(IllegalStateException("未配置软路由连接"))
        }
        return client.getTask(s.normalizedBaseUrl(), s.token, task.id).map { full ->
            LocalFallbackPayload(
                media = DetectedMedia(
                    url = full.url,
                    type = full.type,
                    pageUrl = full.url,
                    pageTitle = full.title,
                    headers = full.headers,
                    contentLength = full.totalBytes.takeIf { it > 0L },
                    isAesEncrypted = full.isAesEncrypted,
                    isFmp4 = full.isFmp4
                ),
                overrideUrl = null,
                audioUrl = full.audioUrl,
                qualityLabel = full.qualityLabel,
                comicSpecJson = full.comicSpecJson ?: task.comicSpecJson
            )
        }
    }

    fun refreshTasksAsync() {
        scope.launch { refreshTasks() }
    }

    fun refreshFilesAsync() {
        scope.launch { refreshFiles() }
    }

    suspend fun refreshTasks(): Result<List<RemoteTask>> {
        val s = settings.value
        if (!s.isConfigured) {
            _tasks.value = emptyList()
            return Result.success(emptyList())
        }
        _isRefreshing.value = true
        return try {
            val res = client.listTasks(s.normalizedBaseUrl(), s.token)
            res.onSuccess { list ->
                _tasks.value = list
                _connectionError.value = null
            }.onFailure { err ->
                _connectionError.value = RemoteWorkerClient.formatFriendlyError(err)
            }
            res
        } finally {
            _isRefreshing.value = false
        }
    }

    suspend fun refreshFiles(): Result<List<RemoteFile>> {
        val s = settings.value
        if (!s.isConfigured) {
            _files.value = emptyList()
            return Result.success(emptyList())
        }
        _isRefreshing.value = true
        return try {
            val res = client.listFiles(s.normalizedBaseUrl(), s.token)
            res.onSuccess { list ->
                _files.value = list
                _connectionError.value = null
            }.onFailure { err ->
                _connectionError.value = RemoteWorkerClient.formatFriendlyError(err)
            }
            res
        } finally {
            _isRefreshing.value = false
        }
    }

    suspend fun refreshHealth(): Result<RemoteHealth> {
        val s = settings.value
        if (!s.isConfigured) return Result.failure(IllegalStateException("未配置软路由"))
        return testConnection(s.normalizedBaseUrl(), s.token)
    }

    fun pauseTask(taskId: String, onError: (String) -> Unit = {}) {
        val s = settings.value
        if (!s.isConfigured) return
        scope.launch {
            client.pauseTask(s.normalizedBaseUrl(), s.token, taskId)
                .onSuccess { refreshTasks() }
                .onFailure { onError(RemoteWorkerClient.formatFriendlyError(it)) }
        }
    }

    fun resumeTask(taskId: String, onError: (String) -> Unit = {}) {
        val s = settings.value
        if (!s.isConfigured) return
        scope.launch {
            client.resumeTask(s.normalizedBaseUrl(), s.token, taskId)
                .onSuccess { refreshTasks() }
                .onFailure { onError(RemoteWorkerClient.formatFriendlyError(it)) }
        }
    }

    suspend fun pauseVaultTask(taskId: String, vaultRepository: VaultRepository): Result<Unit> {
        val s = settings.value
        if (!s.isConfigured) return Result.failure(IllegalStateException("未配置软路由"))
        val res = client.pauseTask(s.normalizedBaseUrl(), s.token, taskId)
        if (res.isSuccess) refreshRemoteVault(vaultRepository)
        return res.map { Unit }
    }

    suspend fun resumeVaultTask(taskId: String, vaultRepository: VaultRepository): Result<Unit> {
        val s = settings.value
        if (!s.isConfigured) return Result.failure(IllegalStateException("未配置软路由"))
        val key = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = true)
            .getOrElse { return Result.failure(it) }
        return try {
            val keyB64 = Base64.encodeToString(key, Base64.NO_WRAP)
            val res = client.resumeTask(s.normalizedBaseUrl(), s.token, taskId, vaultKeyB64 = keyB64)
            if (res.isSuccess) refreshRemoteVault(vaultRepository)
            res.map { Unit }
        } finally {
            key.fill(0)
        }
    }

    fun deleteTask(taskId: String, onError: (String) -> Unit = {}) {
        val s = settings.value
        if (!s.isConfigured) return
        scope.launch {
            client.deleteTask(s.normalizedBaseUrl(), s.token, taskId)
                .onSuccess {
                    fallbackCache.remove(taskId)
                    refreshTasks()
                }
                .onFailure { onError(RemoteWorkerClient.formatFriendlyError(it)) }
        }
    }

    fun deleteFile(fileId: String, onResult: (Result<Unit>) -> Unit = {}) {
        val s = settings.value
        if (!s.isConfigured) return
        scope.launch {
            val res = client.deleteFile(s.normalizedBaseUrl(), s.token, fileId)
            if (res.isSuccess) {
                invalidatePublicThumbCache(fileId)
                refreshFiles()
            }
            onResult(res)
        }
    }
}

/**
 * Streams a locally encrypted `.cenc` file (`localKey` AES-256-CTR) into a freshly encrypted
 * `NDVLT001` (`remoteKey` AES-256-CTR) HTTP request body strictly in RAM.
 */
internal class ReEncryptingVaultRequestBody(
    private val sourceEncFile: File,
    private val localHeader: VaultCipher.EncryptedFileHeader,
    private val localKey: ByteArray,
    private val remoteKey: ByteArray,
    private val onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)? = null
) : RequestBody() {

    override fun contentType() = "application/octet-stream".toMediaType()

    override fun contentLength(): Long = VaultCipher.HEADER_SIZE.toLong() + localHeader.plaintextLength

    override fun writeTo(sink: BufferedSink) {
        val plainLen = localHeader.plaintextLength
        val remoteIv = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val remoteHeader = ByteBuffer.allocate(VaultCipher.HEADER_SIZE)
            .put(VaultCipher.MAGIC)
            .put(remoteIv)
            .putLong(plainLen)
            .array()
        sink.write(remoteHeader)

        val decryptCipher = VaultCipher.createCtrCipherAtOffset(localKey, localHeader.baseIv, 0L)
        val encryptCipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(remoteKey, "AES"), IvParameterSpec(remoteIv))
        }

        val inBuf = ByteArray(64 * 1024)
        val plainBuf = ByteArray(64 * 1024 + 32)
        val outBuf = ByteArray(64 * 1024 + 32)
        var remaining = plainLen
        var processed = 0L
        var lastReportMs = 0L
        onProgress?.invoke(0L, plainLen)

        sourceEncFile.inputStream().buffered(256 * 1024).use { inp ->
            var skipped = 0L
            while (skipped < VaultCipher.HEADER_SIZE) {
                val n = inp.skip(VaultCipher.HEADER_SIZE - skipped)
                if (n <= 0L) {
                    if (inp.read() == -1) throw IOException("本地加密文件头截断")
                    skipped += 1L
                } else {
                    skipped += n
                }
            }
            while (remaining > 0L) {
                val toRead = minOf(inBuf.size.toLong(), remaining).toInt()
                val read = inp.read(inBuf, 0, toRead)
                if (read <= 0) throw IOException("本地加密文件提前结束（缺 $remaining 字节）")
                val decLen = decryptCipher.update(inBuf, 0, read, plainBuf, 0)
                val encLen = encryptCipher.update(plainBuf, 0, decLen, outBuf, 0)
                if (encLen > 0) {
                    sink.write(outBuf, 0, encLen)
                }
                remaining -= read
                processed += read
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 100L || remaining == 0L) {
                        lastReportMs = now
                        onProgress(processed, plainLen)
                    }
                }
            }
        }
        plainBuf.fill(0)
    }
}

/**
 * Compatibility fallback RequestBody for older routers lacking `/api/v1/vault/upload`:
 * decrypts locally encrypted `.cenc` on the fly in RAM without writing plaintext temp files.
 */
internal class StreamingDecryptingRequestBody(
    private val sourceEncFile: File,
    private val localHeader: VaultCipher.EncryptedFileHeader,
    private val localKey: ByteArray,
    private val onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)? = null
) : RequestBody() {

    override fun contentType() = "application/vnd.comicbook+zip".toMediaType()

    override fun contentLength(): Long = localHeader.plaintextLength

    override fun writeTo(sink: BufferedSink) {
        val plainLen = localHeader.plaintextLength
        val decryptCipher = VaultCipher.createCtrCipherAtOffset(localKey, localHeader.baseIv, 0L)
        val inBuf = ByteArray(64 * 1024)
        val plainBuf = ByteArray(64 * 1024 + 32)
        var remaining = plainLen
        var processed = 0L
        var lastReportMs = 0L
        onProgress?.invoke(0L, plainLen)

        sourceEncFile.inputStream().buffered(256 * 1024).use { inp ->
            var skipped = 0L
            while (skipped < VaultCipher.HEADER_SIZE) {
                val n = inp.skip(VaultCipher.HEADER_SIZE - skipped)
                if (n <= 0L) {
                    if (inp.read() == -1) throw IOException("本地加密文件头截断")
                    skipped += 1L
                } else {
                    skipped += n
                }
            }
            while (remaining > 0L) {
                val toRead = minOf(inBuf.size.toLong(), remaining).toInt()
                val read = inp.read(inBuf, 0, toRead)
                if (read <= 0) throw IOException("本地加密文件提前结束（缺 $remaining 字节）")
                val decLen = decryptCipher.update(inBuf, 0, read, plainBuf, 0)
                if (decLen > 0) {
                    sink.write(plainBuf, 0, decLen)
                }
                remaining -= read
                processed += read
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 100L || remaining == 0L) {
                        lastReportMs = now
                        onProgress(processed, plainLen)
                    }
                }
            }
        }
        plainBuf.fill(0)
    }
}
