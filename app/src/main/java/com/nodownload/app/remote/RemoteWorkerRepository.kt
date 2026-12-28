package com.nodownload.app.remote

import android.util.Base64
import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.download.MediaStoreExporter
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
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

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
    private val importPollIntervalMs: Long = 350L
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

    private val activeVaultPullJobs = ConcurrentHashMap<String, Job>()
    private val activeVaultImportIds = ConcurrentHashMap<String, Boolean>()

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
        synchronized(remoteKeyLock) {
            unlockedRemoteVaultKey?.fill(0)
            unlockedRemoteVaultKey = null
            unlockedRemoteVaultKeyBase = null
        }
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
        vaultRepository: VaultRepository? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) {
            return@withContext Result.failure(IllegalStateException("尚未配置软路由地址"))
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
        return@withContext try {
            val res = client.uploadComicCbz(
                baseUrl = s.normalizedBaseUrl(),
                token = s.token,
                cbzFile = cbzFile,
                title = title,
                isPrivate = isPrivate,
                vaultKeyB64 = keyB64
            )
            if (res.isSuccess) {
                if (isPrivate && vaultRepository != null && vaultRepository.mode.value == VaultMode.REAL) {
                    refreshRemoteVault(vaultRepository)
                } else if (!isPrivate) {
                    refreshFilesAsync()
                }
            }
            res
        } finally {
            keyBytes?.fill(0)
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
        val tempCbz = java.io.File(exporter.localComicsDir, "pull_${file.id}.cbz.tmp")
        return@withContext try {
            val req = Request.Builder()
                .url(streamUrlFor(file.id))
                .apply { s.authHeaders().forEach { (k, v) -> header(k, v) } }
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("拉取远端漫画失败 (HTTP ${resp.code})")
                val body = resp.body ?: throw IOException("空响应体")
                tempCbz.outputStream().buffered(256 * 1024).use { out ->
                    body.byteStream().copyTo(out)
                }
            }
            if (isPrivate) {
                vaultRepository.ingestCbzDirectly(tempCbz, file.title, file.pageCount)
            } else {
                exporter.exportComicToDownloads(tempCbz, file.title)
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempCbz.delete()
        }
    }

    suspend fun pullRemoteVaultComicToLocalVault(
        comic: RemoteVaultVideo,
        vaultRepository: VaultRepository,
        cacheDir: java.io.File
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val s = settings.value
        if (!s.isConfigured) return@withContext Result.failure(IllegalStateException("未配置软路由"))
        val remoteKey = resolveRemoteVaultKey(vaultRepository, requireRealUnlocked = true)
            .getOrElse { return@withContext Result.failure(it) }
        val tempPlain = java.io.File(cacheDir, "pull_vcomic_${comic.id}.cbz.tmp")
        return@withContext try {
            val req = Request.Builder()
                .url(vaultStreamUrlFor(comic.id))
                .apply { s.authHeaders().forEach { (k, v) -> header(k, v) } }
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("拉取远端私密漫画失败 (HTTP ${resp.code})")
                val body = resp.body ?: throw IOException("空响应体")
                tempPlain.outputStream().buffered(256 * 1024).use { out ->
                    VaultCipher.decryptFileToStream(body.byteStream(), out, remoteKey)
                }
            }
            vaultRepository.ingestCbzDirectly(tempPlain, comic.title, comic.pageCount)
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempPlain.delete()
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
                val saved = vaultRepository.ingestDecryptedStreamDirectly(
                    plaintextStream = decryptingStream,
                    plaintextLength = hdr.plaintextLength,
                    title = video.title,
                    durationMs = video.durationMs,
                    resolutionLabel = video.resolutionLabel
                )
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
            addedAt = obj.optLong("addedAt", enc.addedAt)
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
                refreshFiles()
            }
            onResult(res)
        }
    }
}
