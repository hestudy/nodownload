package com.nodownload.app.remote

import com.nodownload.app.sniffer.DetectedMedia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap

data class LocalFallbackPayload(
    val media: DetectedMedia,
    val overrideUrl: String?,
    val audioUrl: String?,
    val qualityLabel: String?
)

class RemoteWorkerRepository(
    val settingsStore: RemoteSettingsStore,
    okHttpClient: OkHttpClient
) {
    private val client = RemoteWorkerClient(okHttpClient)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settings: StateFlow<RemoteWorkerSettings> = settingsStore.settings

    private val _tasks = MutableStateFlow<List<RemoteTask>>(emptyList())
    val tasks: StateFlow<List<RemoteTask>> = _tasks.asStateFlow()

    private val _files = MutableStateFlow<List<RemoteFile>>(emptyList())
    val files: StateFlow<List<RemoteFile>> = _files.asStateFlow()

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
        qualityLabel: String? = null
    ): RemoteSubmitResult {
        val s = settings.value
        if (!s.isConfigured) {
            return RemoteSubmitResult(errorMessage = "尚未启用或配置软路由地址")
        }
        val res = client.submitTask(
            baseUrl = s.normalizedBaseUrl(),
            token = s.token,
            media = media,
            overrideUrl = overrideUrl,
            audioUrl = audioUrl,
            qualityLabel = qualityLabel
        )
        res.task?.let { t ->
            fallbackCache[t.id] = LocalFallbackPayload(
                media = media,
                overrideUrl = overrideUrl,
                audioUrl = audioUrl,
                qualityLabel = qualityLabel
            )
            refreshTasksAsync()
        }
        return res
    }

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
                qualityLabel = full.qualityLabel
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
