package com.nodownload.app.remote

import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class RemoteApiException(
    val statusCode: Int,
    override val message: String
) : IOException(message)

class RemoteWorkerClient(
    baseClient: OkHttpClient
) {
    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    // Long-running router-side encryption and large CBZ uploads over Mesh/USB storage need extended read & write timeouts
    private val longOpClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    suspend fun checkHealth(baseUrl: String, token: String): Result<RemoteHealth> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/health"
                val obj = executeJson(newRequest(url, token).get().build())
                RemoteHealth(
                    status = obj.optString("status", "ok"),
                    version = obj.optString("version", ""),
                    arch = obj.optString("arch", ""),
                    outputDir = obj.optString("outputDir", ""),
                    mountHealthy = obj.optBoolean("mountHealthy", true),
                    mountError = obj.optString("mountError").takeIf { it.isNotBlank() },
                    freeSpaceBytes = obj.optLong("freeSpaceBytes", 0L),
                    totalSpaceBytes = obj.optLong("totalSpaceBytes", 0L),
                    ffmpegAvailable = obj.optBoolean("ffmpegAvailable", false),
                    pureGoRemuxEnabled = obj.optBoolean("pureGoRemuxEnabled", true),
                    activeTasks = obj.optInt("activeTasks", 0),
                    libraryCount = obj.optInt("libraryCount", 0)
                )
            }
        }

    suspend fun submitTask(
        baseUrl: String,
        token: String,
        media: DetectedMedia,
        overrideUrl: String? = null,
        audioUrl: String? = null,
        qualityLabel: String? = null,
        isPrivate: Boolean = false,
        vaultKeyB64: String? = null
    ): RemoteSubmitResult = withContext(Dispatchers.IO) {
        val targetUrl = overrideUrl ?: media.url
        val payload = JSONObject().apply {
            put("title", media.displayTitle)
            put("url", targetUrl)
            if (!audioUrl.isNullOrBlank()) put("audioUrl", audioUrl)
            put("type", media.type.name)
            if (!qualityLabel.isNullOrBlank()) put("qualityLabel", qualityLabel)
            if (media.contentLength != null && media.contentLength > 0L) {
                put("totalBytes", media.contentLength)
            }
            if (overrideUrl == null && !media.rawM3u8Text.isNullOrBlank()) {
                put("rawM3u8Text", media.rawM3u8Text)
            }
            if (media.headers.isNotEmpty()) {
                val hdrs = JSONObject()
                media.headers.forEach { (k, v) -> hdrs.put(k, v) }
                put("headers", hdrs)
            }
            if (isPrivate) {
                put("isPrivate", true)
                if (!vaultKeyB64.isNullOrBlank()) put("vaultKeyB64", vaultKeyB64)
            }
        }

        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/tasks"
            val reqBody = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val obj = executeJson(newRequest(url, token).post(reqBody).build())
            val taskObj = obj.optJSONObject("task")
                ?: throw IOException("远端响应缺少 task 字段")
            RemoteSubmitResult(
                task = parseTask(taskObj),
                alreadyActive = obj.optBoolean("alreadyActive", false)
            )
        }.getOrElse { err ->
            RemoteSubmitResult(errorMessage = formatFriendlyError(err))
        }
    }

    suspend fun submitComicTask(
        baseUrl: String,
        token: String,
        title: String,
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        isPrivate: Boolean = false,
        vaultKeyB64: String? = null
    ): RemoteSubmitResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("title", title.ifBlank { "未命名漫画" })
            put("url", spec.pageUrl)
            put("type", MediaType.COMIC.name)
            put("comicSpecJson", spec.toJson())
            put("qualityLabel", spec.mode.displayLabel)
            if (headers.isNotEmpty()) {
                val hdrs = JSONObject()
                headers.forEach { (k, v) -> hdrs.put(k, v) }
                put("headers", hdrs)
            }
            if (isPrivate) {
                put("isPrivate", true)
                if (!vaultKeyB64.isNullOrBlank()) put("vaultKeyB64", vaultKeyB64)
            }
        }
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/tasks"
            val reqBody = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val obj = executeJson(newRequest(url, token).post(reqBody).build())
            val taskObj = obj.optJSONObject("task")
                ?: throw IOException("远端响应缺少 task 字段")
            RemoteSubmitResult(
                task = parseTask(taskObj),
                alreadyActive = obj.optBoolean("alreadyActive", false)
            )
        }.getOrElse { err ->
            RemoteSubmitResult(errorMessage = formatFriendlyError(err))
        }
    }

    suspend fun uploadComicCbz(
        baseUrl: String,
        token: String,
        cbzFile: File,
        title: String,
        isPrivate: Boolean = false,
        vaultKeyB64: String? = null,
        onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)? = null,
        onCallCreated: ((Call) -> Unit)? = null
    ): Result<Unit> = uploadComicCbzBodyWithId(
        baseUrl = baseUrl,
        token = token,
        body = CountingFileRequestBody(cbzFile, CBZ_MEDIA_TYPE, onProgress),
        title = title,
        isPrivate = isPrivate,
        vaultKeyB64 = vaultKeyB64,
        onCallCreated = onCallCreated
    ).map { Unit }

    suspend fun uploadComicCbzWithId(
        baseUrl: String,
        token: String,
        cbzFile: File,
        title: String,
        isPrivate: Boolean = false,
        vaultKeyB64: String? = null,
        onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)? = null,
        onCallCreated: ((Call) -> Unit)? = null
    ): Result<String?> = uploadComicCbzBodyWithId(
        baseUrl = baseUrl,
        token = token,
        body = CountingFileRequestBody(cbzFile, CBZ_MEDIA_TYPE, onProgress),
        title = title,
        isPrivate = isPrivate,
        vaultKeyB64 = vaultKeyB64,
        onCallCreated = onCallCreated
    )

    suspend fun uploadComicCbzBody(
        baseUrl: String,
        token: String,
        body: RequestBody,
        title: String,
        isPrivate: Boolean = false,
        vaultKeyB64: String? = null,
        onCallCreated: ((Call) -> Unit)? = null
    ): Result<Unit> = uploadComicCbzBodyWithId(
        baseUrl = baseUrl,
        token = token,
        body = body,
        title = title,
        isPrivate = isPrivate,
        vaultKeyB64 = vaultKeyB64,
        onCallCreated = onCallCreated
    ).map { Unit }

    suspend fun uploadComicCbzBodyWithId(
        baseUrl: String,
        token: String,
        body: RequestBody,
        title: String,
        isPrivate: Boolean = false,
        vaultKeyB64: String? = null,
        onCallCreated: ((Call) -> Unit)? = null
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/comics/upload"
            val encodedTitle = URLEncoder.encode(title.ifBlank { "未命名漫画" }, "UTF-8").replace("+", "%20")
            val reqBuilder = newRequest(url, token)
                .post(body)
                .header("X-Comic-Title", encodedTitle)
            if (isPrivate) {
                reqBuilder.header("X-Comic-Private", "true")
                if (!vaultKeyB64.isNullOrBlank()) {
                    reqBuilder.header("X-Vault-Key-B64", vaultKeyB64)
                }
            }
            val obj = executeJson(reqBuilder.build(), httpClient = longOpClient, onCallCreated = onCallCreated)
            if (isPrivate) {
                obj.optJSONObject("vaultFile")?.optString("id")?.takeIf { it.isNotBlank() }
            } else {
                obj.optJSONObject("file")?.optString("id")?.takeIf { it.isNotBlank() }
            }
        }.recoverCatching { err ->
            if (err is RemoteApiException) throw err
            throw IOException(formatFriendlyError(err), err)
        }
    }

    /**
     * Uploads an already client-side AES-256-CTR encrypted NDVLT001 blob directly into the
     * router's `.nodownload_vault/` so zero plaintext ever leaves the phone.
     */
    suspend fun uploadEncryptedVaultBlob(
        baseUrl: String,
        token: String,
        body: RequestBody,
        metaEncB64: String,
        thumbEncB64: String? = null,
        onCallCreated: ((Call) -> Unit)? = null
    ): Result<RemoteVaultEncryptedFile> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/vault/upload"
            val reqBuilder = newRequest(url, token)
                .post(body)
                .header("X-Vault-Meta-Enc-B64", metaEncB64)
            if (!thumbEncB64.isNullOrBlank()) {
                reqBuilder.header("X-Vault-Thumb-Enc-B64", thumbEncB64)
            }
            val obj = executeJson(reqBuilder.build(), httpClient = longOpClient, onCallCreated = onCallCreated)
            val vf = obj.optJSONObject("vaultFile")
                ?: throw IOException("远端响应缺少 vaultFile 字段")
            RemoteVaultEncryptedFile(
                id = vf.optString("id"),
                encSizeBytes = vf.optLong("encSizeBytes", 0L),
                metaEncB64 = vf.optString("metaEncB64", metaEncB64),
                hasThumbnail = vf.optBoolean("hasThumbnail", !thumbEncB64.isNullOrBlank()),
                addedAt = vf.optLong("addedAt", System.currentTimeMillis())
            )
        }.recoverCatching { err ->
            if (err is RemoteApiException) throw err
            throw IOException(formatFriendlyError(err), err)
        }
    }

    suspend fun fetchPublicThumbnail(
        baseUrl: String,
        token: String,
        fileId: String
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/files/$fileId/thumb"
            client.newCall(newRequest(url, token).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw RemoteApiException(resp.code, "获取远端封面失败 (HTTP ${resp.code})")
                }
                resp.body?.bytes()?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("远端封面为空")
            }
        }
    }

    suspend fun uploadPublicThumbnail(
        baseUrl: String,
        token: String,
        fileId: String,
        imageBytes: ByteArray,
        contentType: String = "image/jpeg"
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/files/$fileId/thumb"
            val body = imageBytes.toRequestBody(contentType.toMediaType())
            executeJson(newRequest(url, token).put(body).build())
            Unit
        }.recoverCatching { err ->
            if (err is RemoteApiException) throw err
            throw IOException(formatFriendlyError(err), err)
        }
    }

    suspend fun fetchPublicComicPage(
        baseUrl: String,
        token: String,
        fileId: String,
        pageIndex: Int
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/files/$fileId/pages/$pageIndex"
            client.newCall(newRequest(url, token).header("Accept-Encoding", "identity").get().build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw RemoteApiException(resp.code, "拉取远端漫画第 ${pageIndex + 1} 页失败 (HTTP ${resp.code})")
                }
                resp.body?.bytes()?.takeIf { it.isNotEmpty() }
                    ?: throw IOException("远端漫画页面为空")
            }
        }
    }

    suspend fun fetchVaultThumbnail(
        baseUrl: String,
        token: String,
        fileId: String
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/vault/files/$fileId/thumb"
            client.newCall(newRequest(url, token).get().build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw RemoteApiException(resp.code, "获取远端私密封面失败 (HTTP ${resp.code})")
                }
                resp.body?.bytes() ?: throw IOException("远端私密封面为空")
            }
        }
    }

    suspend fun uploadVaultThumbnail(
        baseUrl: String,
        token: String,
        fileId: String,
        encryptedThumbBytes: ByteArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/vault/files/$fileId/thumb"
            val body = encryptedThumbBytes.toRequestBody("application/octet-stream".toMediaType())
            executeJson(newRequest(url, token).put(body).build())
            Unit
        }.recoverCatching { err ->
            if (err is RemoteApiException) throw err
            throw IOException(formatFriendlyError(err), err)
        }
    }

    suspend fun listTasks(baseUrl: String, token: String): Result<List<RemoteTask>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/tasks"
                val obj = executeJson(newRequest(url, token).get().build())
                val arr = obj.optJSONArray("tasks") ?: JSONArray()
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(parseTask(it)) }
                    }
                }
            }
        }

    suspend fun getTask(baseUrl: String, token: String, taskId: String): Result<RemoteTask> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/tasks/$taskId"
                parseTask(executeJson(newRequest(url, token).get().build()))
            }
        }

    suspend fun pauseTask(baseUrl: String, token: String, taskId: String): Result<RemoteTask> =
        postTaskAction(baseUrl, token, taskId, "pause")

    suspend fun resumeTask(
        baseUrl: String,
        token: String,
        taskId: String,
        vaultKeyB64: String? = null
    ): Result<RemoteTask> = postTaskAction(
        baseUrl = baseUrl,
        token = token,
        taskId = taskId,
        action = "resume",
        jsonBody = vaultKeyB64?.takeIf { it.isNotBlank() }?.let {
            JSONObject().put("vaultKeyB64", it).toString()
        }
    )

    suspend fun deleteTask(baseUrl: String, token: String, taskId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/tasks/$taskId"
                executeJson(newRequest(url, token).delete().build())
                Unit
            }
        }

    suspend fun listFiles(baseUrl: String, token: String): Result<List<RemoteFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/files"
                val obj = executeJson(newRequest(url, token).get().build())
                val arr = obj.optJSONArray("files") ?: JSONArray()
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(parseFile(it)) }
                    }
                }
            }
        }

    suspend fun deleteFile(baseUrl: String, token: String, fileId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/files/$fileId"
                executeJson(newRequest(url, token).delete().build())
                Unit
            }
        }

    suspend fun getVaultInfo(baseUrl: String, token: String): Result<RemoteVaultInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/vault/info"
                val obj = executeJson(newRequest(url, token).get().build())
                RemoteVaultInfo(
                    saltBase64 = obj.optString("saltBase64", ""),
                    fileCount = obj.optInt("fileCount", 0),
                    activeTaskCount = obj.optInt("activeTaskCount", 0),
                    totalEncBytes = obj.optLong("totalEncBytes", 0L),
                    freeSpaceBytes = obj.optLong("freeSpaceBytes", 0L)
                )
            }
        }

    suspend fun listVaultTasks(baseUrl: String, token: String): Result<List<RemoteTask>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/vault/tasks"
                val obj = executeJson(newRequest(url, token).get().build())
                val arr = obj.optJSONArray("tasks") ?: JSONArray()
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { add(parseTask(it)) }
                    }
                }
            }
        }

    suspend fun listVaultFiles(baseUrl: String, token: String): Result<List<RemoteVaultEncryptedFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/vault/files"
                val obj = executeJson(newRequest(url, token).get().build())
                val arr = obj.optJSONArray("files") ?: JSONArray()
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { o ->
                            add(
                                RemoteVaultEncryptedFile(
                                    id = o.optString("id"),
                                    encSizeBytes = o.optLong("encSizeBytes", 0L),
                                    metaEncB64 = o.optString("metaEncB64", ""),
                                    hasThumbnail = o.optBoolean("hasThumbnail", false),
                                    addedAt = o.optLong("addedAt", 0L)
                                )
                            )
                        }
                    }
                }
            }
        }

    suspend fun deleteVaultFile(baseUrl: String, token: String, fileId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${normalizeUrl(baseUrl)}/api/v1/vault/files/$fileId"
                executeJson(newRequest(url, token).delete().build())
                Unit
            }
        }

    suspend fun importPublicFileToVault(
        baseUrl: String,
        token: String,
        fileId: String,
        vaultKeyB64: String
    ): Result<RemoteVaultEncryptedFile> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/vault/import/$fileId"
            val body = JSONObject().put("vaultKeyB64", vaultKeyB64).toString().toRequestBody(JSON_MEDIA_TYPE)
            val o = executeJson(newRequest(url, token).post(body).build(), httpClient = longOpClient)
            RemoteVaultEncryptedFile(
                id = o.optString("id"),
                encSizeBytes = o.optLong("encSizeBytes", 0L),
                metaEncB64 = o.optString("metaEncB64", ""),
                addedAt = o.optLong("addedAt", 0L)
            )
        }
    }

    suspend fun getVaultImportProgress(
        baseUrl: String,
        token: String,
        fileId: String
    ): Result<RemoteVaultImportProgressResponse> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/vault/import/$fileId/progress"
            val o = executeJson(newRequest(url, token).get().build())
            RemoteVaultImportProgressResponse(
                fileId = o.optString("fileId", fileId),
                bytesProcessed = o.optLong("bytesProcessed", 0L),
                totalBytes = o.optLong("totalBytes", 0L),
                speedBytesPerSec = o.optLong("speedBytesPerSec", 0L),
                done = o.optBoolean("done", false)
            )
        }
    }

    private suspend fun postTaskAction(
        baseUrl: String,
        token: String,
        taskId: String,
        action: String,
        jsonBody: String? = null
    ): Result<RemoteTask> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "${normalizeUrl(baseUrl)}/api/v1/tasks/$taskId/$action"
            val body = if (jsonBody != null) {
                jsonBody.toRequestBody(JSON_MEDIA_TYPE)
            } else {
                ByteArray(0).toRequestBody(null)
            }
            parseTask(executeJson(newRequest(url, token).post(body).build()))
        }
    }

    private fun newRequest(url: String, token: String): Request.Builder {
        val b = Request.Builder().url(url)
        val t = token.trim()
        if (t.isNotEmpty()) {
            b.header("Authorization", "Bearer $t")
        }
        return b
    }

    private fun executeJson(
        request: Request,
        httpClient: OkHttpClient = client,
        onCallCreated: ((Call) -> Unit)? = null
    ): JSONObject {
        val call = httpClient.newCall(request)
        onCallCreated?.invoke(call)
        call.execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val serverMsg = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                val msg = when (resp.code) {
                    401 -> "Token 鉴权失败（401），请检查远端密钥"
                    else -> serverMsg ?: "远端返回 HTTP ${resp.code}"
                }
                throw RemoteApiException(resp.code, msg)
            }
            if (raw.isBlank()) return JSONObject()
            return JSONObject(raw)
        }
    }

    private fun parseTask(obj: JSONObject): RemoteTask {
        val headersMap = buildMap<String, String> {
            val h = obj.optJSONObject("headers")
            if (h != null) {
                val keys = h.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    put(k, h.optString(k))
                }
            }
        }
        val status = runCatching {
            DownloadStatus.valueOf(obj.optString("status", "QUEUED").uppercase())
        }.getOrDefault(DownloadStatus.QUEUED)
        val type = runCatching {
            MediaType.valueOf(obj.optString("type", "M3U8").uppercase())
        }.getOrDefault(MediaType.M3U8)

        return RemoteTask(
            id = obj.optString("id"),
            title = obj.optString("title", "未命名视频"),
            url = obj.optString("url"),
            audioUrl = obj.optString("audioUrl").takeIf { it.isNotBlank() },
            type = type,
            headers = headersMap,
            hasRawM3u8 = obj.optBoolean("hasRawM3u8", false),
            comicSpecJson = obj.optString("comicSpecJson").takeIf { it.isNotBlank() && it != "null" },
            qualityLabel = obj.optString("qualityLabel").takeIf { it.isNotBlank() },
            status = status,
            progress = obj.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f),
            downloadedBytes = obj.optLong("downloadedBytes", 0L),
            totalBytes = obj.optLong("totalBytes", -1L),
            completedSegments = obj.optInt("completedSegments", 0),
            totalSegments = obj.optInt("totalSegments", 0),
            isAesEncrypted = obj.optBoolean("isAesEncrypted", false),
            isFmp4 = obj.optBoolean("isFmp4", false),
            isPrivate = obj.optBoolean("isPrivate", false),
            titleEncB64 = obj.optString("titleEncB64").takeIf { it.isNotBlank() },
            speedBytesPerSec = obj.optLong("speedBytesPerSec", 0L),
            statusDetail = obj.optString("statusDetail", ""),
            errorKind = RemoteErrorKind.fromWire(obj.optString("errorKind")),
            errorMessage = obj.optString("errorMessage").takeIf { it.isNotBlank() },
            outputFileId = obj.optString("outputFileId").takeIf { it.isNotBlank() },
            outputFileName = obj.optString("outputFileName").takeIf { it.isNotBlank() },
            createdAt = obj.optLong("createdAt", 0L)
        )
    }

    private fun parseFile(obj: JSONObject): RemoteFile = RemoteFile(
        id = obj.optString("id"),
        title = obj.optString("title", "未命名视频"),
        fileName = obj.optString("fileName", ""),
        mediaKind = obj.optString("mediaKind", "video").ifBlank { "video" },
        pageCount = obj.optInt("pageCount", 0),
        sizeBytes = obj.optLong("sizeBytes", 0L),
        durationMs = obj.optLong("durationMs", 0L),
        width = obj.optInt("width", 0),
        height = obj.optInt("height", 0),
        resolutionLabel = obj.optString("resolutionLabel", ""),
        hasThumbnail = obj.optBoolean("hasThumbnail", false),
        addedAt = obj.optLong("addedAt", 0L)
    )

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "未配置远端软路由地址" }
        return if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val CBZ_MEDIA_TYPE = "application/vnd.comicbook+zip".toMediaType()

        fun formatFriendlyError(err: Throwable): String = when (err) {
            is RemoteApiException -> err.message
            is java.net.SocketTimeoutException -> {
                val detail = err.message?.takeIf { it.isNotBlank() } ?: "timeout"
                "软路由传输超时（$detail），请检查网络或软路由磁盘负载"
            }
            else -> err.message?.takeIf { it.isNotBlank() } ?: "连接软路由失败"
        }
    }
}

internal class CountingFileRequestBody(
    private val file: File,
    private val mediaType: okhttp3.MediaType,
    private val onProgress: ((bytesSent: Long, totalBytes: Long) -> Unit)? = null
) : RequestBody() {

    override fun contentType(): okhttp3.MediaType = mediaType

    override fun contentLength(): Long = file.length()

    override fun writeTo(sink: BufferedSink) {
        val total = file.length()
        var sent = 0L
        var lastReportMs = 0L
        onProgress?.invoke(0L, total)
        file.source().use { source ->
            val buf = okio.Buffer()
            while (true) {
                val read = source.read(buf, 64L * 1024L)
                if (read == -1L) break
                sink.write(buf, read)
                sent += read
                if (onProgress != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 100L || sent >= total) {
                        lastReportMs = now
                        onProgress.invoke(sent, total)
                    }
                }
            }
        }
    }
}
