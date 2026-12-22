package com.nodownload.app.download

import android.content.Context
import android.util.Log
import com.nodownload.app.download.m3u8.M3u8AdFilter
import com.nodownload.app.download.m3u8.M3u8Downloader
import com.nodownload.app.download.mp4.Mp4Downloader
import com.nodownload.app.download.remux.AndroidMediaMuxerRemuxer
import com.nodownload.app.download.remux.VideoRemuxer
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.vault.VaultRepository
import com.nodownload.app.vault.VaultVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class DownloadManager(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val settingsStore: DownloadSettingsStore,
    private val thumbnailCache: VideoThumbnailCache,
    private val vaultRepository: VaultRepository,
    private val remuxer: VideoRemuxer = AndroidMediaMuxerRemuxer()
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val exporter = MediaStoreExporter(context)

    private val workRoot: File = File(context.cacheDir, "download_work").apply { mkdirs() }
    private val tasksStoreFile: File = File(context.filesDir, "download_tasks.json")
    private val runningJobs = ConcurrentHashMap<String, Job>()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _library = MutableStateFlow<List<LibraryVideo>>(emptyList())
    val library: StateFlow<List<LibraryVideo>> = _library.asStateFlow()

    init {
        loadPersistedTasks()
        refreshLibrary()
    }

    fun enqueue(
        media: DetectedMedia,
        overrideUrl: String? = null,
        audioUrl: String? = null,
        qualityLabel: String? = null,
        isPrivate: Boolean = false
    ): String {
        val targetUrl = overrideUrl ?: media.url
        val task = DownloadTask(
            title = media.displayTitle,
            url = targetUrl,
            audioUrl = audioUrl,
            type = media.type,
            headers = media.headers,
            rawM3u8Text = if (overrideUrl == null) media.rawM3u8Text else null,
            qualityLabel = qualityLabel,
            totalBytes = media.contentLength ?: -1L,
            isAesEncrypted = media.isAesEncrypted,
            isFmp4 = media.isFmp4,
            isPrivate = isPrivate,
            status = DownloadStatus.QUEUED,
            statusDetail = when {
                isPrivate -> "私密下载队列（加密不入相册）"
                audioUrl != null -> "已加入队列（音视频双轨合流）"
                else -> "已加入队列"
            }
        )
        _tasks.update { listOf(task) + it }
        persistTasks()
        startTask(task.id)
        return task.id
    }

    fun hideLibraryVideoToVault(video: LibraryVideo, onComplete: (Result<Unit>) -> Unit = {}) {
        scope.launch {
            val res = runCatching {
                vaultRepository.hideExistingLibraryVideo(video)
                _library.update { it.filterNot { item -> item.id == video.id } }
                _tasks.update { it.filterNot { t -> t.outputFilePath == video.filePath } }
                persistTasks()
            }
            onComplete(res)
        }
    }

    fun unhideVaultVideoToGallery(video: VaultVideo, onComplete: (Result<Unit>) -> Unit = {}) {
        scope.launch {
            val res = runCatching {
                vaultRepository.unhideToGallery(video)
                refreshLibrary()
            }
            onComplete(res)
        }
    }

    fun startTask(taskId: String) {
        if (runningJobs[taskId]?.isActive == true) return
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (task.status == DownloadStatus.COMPLETED) return

        runCatching { DownloadForegroundService.start(context) }

        val job = scope.launch {
            try {
                if (task.type == MediaType.M3U8) {
                    executeM3u8(task)
                } else {
                    executeMp4(task)
                }
            } catch (_: CancellationException) {
                updateTask(taskId) {
                    if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED) {
                        it.copy(
                            status = DownloadStatus.PAUSED,
                            speedBytesPerSec = 0L,
                            statusDetail = "已暂停（断点已保存）"
                        )
                    } else it
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Download failed for ${task.title}", t)
                updateTask(taskId) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        speedBytesPerSec = 0L,
                        errorMessage = t.message ?: "下载失败",
                        statusDetail = "失败：${t.message ?: "网络异常"}"
                    )
                }
            } finally {
                runningJobs.remove(taskId)
                persistTasks()
            }
        }
        runningJobs[taskId] = job
    }

    fun pauseTask(taskId: String) {
        updateTask(taskId) {
            it.copy(
                status = DownloadStatus.PAUSED,
                speedBytesPerSec = 0L,
                statusDetail = "已暂停（断点已保存）"
            )
        }
        runningJobs.remove(taskId)?.cancel()
        persistTasks()
    }

    fun deleteTask(taskId: String) {
        runningJobs.remove(taskId)?.cancel()
        val task = _tasks.value.firstOrNull { it.id == taskId }
        _tasks.update { it.filterNot { item -> item.id == taskId } }
        File(workRoot, taskId).deleteRecursively()
        if (task?.status != DownloadStatus.COMPLETED && !task?.outputFilePath.isNullOrBlank()) {
            File(task!!.outputFilePath!!).delete()
        }
        persistTasks()
    }

    fun deleteLibraryVideo(video: LibraryVideo) {
        File(video.filePath).delete()
        thumbnailCache.invalidate(video.filePath)
        _library.update { it.filterNot { v -> v.id == video.id } }
    }

    fun refreshLibrary() {
        scope.launch {
            val files = exporter.localVideosDir
                .listFiles { f -> f.isFile && f.extension.equals("mp4", true) && f.length() > 0L }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()

            val taskByPath = _tasks.value.associateBy { it.outputFilePath }
            val videos = files.map { file ->
                val linked = taskByPath[file.absolutePath]
                val (durationMs, res) = exporter.inspectVideoMetadata(file)
                LibraryVideo(
                    id = linked?.id ?: file.name,
                    title = linked?.title ?: file.nameWithoutExtension,
                    filePath = file.absolutePath,
                    mediaStoreUri = linked?.mediaStoreUri,
                    sizeBytes = file.length(),
                    durationMs = durationMs,
                    resolutionLabel = linked?.qualityLabel ?: res,
                    syncedToGallery = linked?.mediaStoreUri != null,
                    addedAt = file.lastModified()
                )
            }
            _library.value = videos
        }
    }

    private suspend fun executeM3u8(task: DownloadTask) {
        val workDir = File(workRoot, task.id).apply { mkdirs() }
        val hasAudioTrack = !task.audioUrl.isNullOrBlank()
        val videoDir = if (hasAudioTrack) File(workDir, "video").apply { mkdirs() } else workDir
        val m3u8Concurrency = settingsStore.effectiveM3u8Concurrency()
        val m3u8Downloader = M3u8Downloader(okHttpClient, concurrency = m3u8Concurrency)

        updateTask(task.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, statusDetail = "解析 M3U8 索引 ($m3u8Concurrency 协程)...")
        }

        val rawVideoPlaylist = m3u8Downloader.resolveMediaPlaylist(
            url = task.url,
            rawM3u8Text = task.rawM3u8Text,
            headers = task.headers
        )
        val filtered = M3u8AdFilter.filterDiscontinuityAds(rawVideoPlaylist)
        val videoPlaylist = filtered.playlist
        val adSkipSuffix = if (filtered.removedSegmentCount > 0) {
            "（已跳过 ${filtered.removedSegmentCount} 个插播广告分片）"
        } else ""

        updateTask(task.id) {
            it.copy(
                totalSegments = videoPlaylist.segments.size,
                isAesEncrypted = videoPlaylist.hasAesEncryption,
                isFmp4 = videoPlaylist.isFmp4,
                statusDetail = "准备拉取 ${videoPlaylist.segments.size} 个视频分片$adSkipSuffix"
            )
        }

        val videoProgressWeight = if (hasAudioTrack) 0.7f else 0.9f
        val videoResult = m3u8Downloader.download(
            playlist = videoPlaylist,
            headers = task.headers,
            workDir = videoDir
        ) { p ->
            val segLabel = buildString {
                append(if (hasAudioTrack) "视频轨 ${p.completedSegments} / ${p.totalSegments}" else "分片 ${p.completedSegments} / ${p.totalSegments}")
                if (p.isAesEncrypted) append(" · AES-128 解密中")
                else if (p.isFmp4) append(" · fMP4 流")
            }
            updateTask(task.id) {
                it.copy(
                    status = DownloadStatus.DOWNLOADING,
                    completedSegments = p.completedSegments,
                    totalSegments = p.totalSegments,
                    downloadedBytes = p.downloadedBytes,
                    speedBytesPerSec = p.speedBytesPerSec,
                    progress = (p.completedSegments.toFloat() / p.totalSegments.coerceAtLeast(1)) * videoProgressWeight,
                    statusDetail = segLabel
                )
            }
        }

        val audioResult = if (hasAudioTrack) {
            val audioDir = File(workDir, "audio").apply { mkdirs() }
            updateTask(task.id) {
                it.copy(statusDetail = "解析伴随音轨 M3U8...")
            }
            val audioPlaylist = m3u8Downloader.resolveMediaPlaylist(
                url = task.audioUrl!!,
                rawM3u8Text = null,
                headers = task.headers
            )
            m3u8Downloader.download(
                playlist = audioPlaylist,
                headers = task.headers,
                workDir = audioDir
            ) { p ->
                updateTask(task.id) {
                    it.copy(
                        status = DownloadStatus.DOWNLOADING,
                        downloadedBytes = videoResult.totalBytes + p.downloadedBytes,
                        speedBytesPerSec = p.speedBytesPerSec,
                        progress = 0.7f + (p.completedSegments.toFloat() / p.totalSegments.coerceAtLeast(1)) * 0.2f,
                        statusDetail = "音频轨 ${p.completedSegments} / ${p.totalSegments}"
                    )
                }
            }
        } else null

        updateTask(task.id) {
            it.copy(
                status = DownloadStatus.REMUXING,
                speedBytesPerSec = 0L,
                progress = 0.9f,
                statusDetail = if (audioResult != null) "无损音视频合流 MP4 中..." else "无损封装 MP4 中..."
            )
        }

        val tempMp4 = File(workDir, "muxed.mp4")
        if (audioResult != null) {
            remuxer.remuxAudioVideoToMp4(
                videoSegments = videoResult.files,
                videoIsFmp4 = videoResult.isFmp4,
                audioSegments = audioResult.files,
                audioIsFmp4 = audioResult.isFmp4,
                workDir = workDir,
                outputMp4 = tempMp4
            ) { muxProgress ->
                updateTask(task.id) {
                    it.copy(
                        progress = 0.9f + muxProgress * 0.09f,
                        statusDetail = "无损音视频合流 MP4 (${(muxProgress * 100).toInt()}%)..."
                    )
                }
            }
        } else {
            remuxer.remuxSegmentsToMp4(
                segmentFiles = videoResult.files,
                isFmp4 = videoResult.isFmp4,
                workDir = workDir,
                outputMp4 = tempMp4
            ) { muxProgress ->
                updateTask(task.id) {
                    it.copy(
                        progress = 0.9f + muxProgress * 0.09f,
                        statusDetail = "无损封装 MP4 (${(muxProgress * 100).toInt()}%)..."
                    )
                }
            }
        }

        finalizeOutput(task, tempMp4, workDir)
    }

    private suspend fun executeMp4(task: DownloadTask) {
        val workDir = File(workRoot, task.id).apply { mkdirs() }
        val tempMp4 = File(workDir, "raw.mp4")
        val mp4Threads = settingsStore.effectiveMp4Threads()
        val mp4Downloader = Mp4Downloader(okHttpClient, chunkCount = mp4Threads)

        updateTask(task.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, statusDetail = "探测 Range 多线程支持 ($mp4Threads 线程)...")
        }

        mp4Downloader.download(
            url = task.url,
            headers = task.headers,
            outputFile = tempMp4,
            workDir = workDir
        ) { p ->
            val progress = if (p.totalBytes > 0L) {
                (p.downloadedBytes.toFloat() / p.totalBytes.toFloat()).coerceIn(0f, 0.98f)
            } else 0f
            updateTask(task.id) {
                it.copy(
                    status = DownloadStatus.DOWNLOADING,
                    downloadedBytes = p.downloadedBytes,
                    totalBytes = p.totalBytes,
                    speedBytesPerSec = p.speedBytesPerSec,
                    progress = progress,
                    statusDetail = if (p.threadCount > 1) {
                        "${p.threadCount} 线程 Range 分片 · 断点续传就绪"
                    } else {
                        "单线程流式下载中"
                    }
                )
            }
        }

        finalizeOutput(task, tempMp4, workDir)
    }

    private suspend fun finalizeOutput(task: DownloadTask, tempMp4: File, workDir: File) {
        if (task.isPrivate) {
            updateTask(task.id) {
                it.copy(status = DownloadStatus.REMUXING, statusDetail = "AES-256 加密写入私密空间...")
            }
            vaultRepository.ingestMp4Directly(tempMp4, task.title, task.qualityLabel)
            workDir.deleteRecursively()
            _tasks.update { list -> list.filterNot { it.id == task.id } }
            persistTasks()
            return
        }

        val exported = exporter.exportToGallery(tempMp4, task.title)
        workDir.deleteRecursively()

        updateTask(task.id) {
            it.copy(
                status = DownloadStatus.COMPLETED,
                progress = 1f,
                downloadedBytes = exported.localFile.length(),
                totalBytes = exported.localFile.length(),
                speedBytesPerSec = 0L,
                outputFilePath = exported.localFile.absolutePath,
                mediaStoreUri = exported.mediaStoreUri?.toString(),
                statusDetail = if (exported.syncedToGallery) "已完成 · 已同步至相册" else "已完成"
            )
        }
        refreshLibrary()
    }

    private fun updateTask(taskId: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list ->
            list.map { if (it.id == taskId) transform(it) else it }
        }
    }

    private fun persistTasks() {
        runCatching {
            val arr = JSONArray()
            _tasks.value.filterNot { it.isPrivate }.forEach { t ->
                val obj = JSONObject().apply {
                    put("id", t.id)
                    put("title", t.title)
                    put("url", t.url)
                    put("audioUrl", t.audioUrl ?: JSONObject.NULL)
                    put("type", t.type.name)
                    put("qualityLabel", t.qualityLabel ?: JSONObject.NULL)
                    put("status", t.status.name)
                    put("progress", t.progress.toDouble())
                    put("downloadedBytes", t.downloadedBytes)
                    put("totalBytes", t.totalBytes)
                    put("completedSegments", t.completedSegments)
                    put("totalSegments", t.totalSegments)
                    put("isAesEncrypted", t.isAesEncrypted)
                    put("isFmp4", t.isFmp4)
                    put("statusDetail", t.statusDetail)
                    put("outputFilePath", t.outputFilePath ?: JSONObject.NULL)
                    put("mediaStoreUri", t.mediaStoreUri ?: JSONObject.NULL)
                    put("createdAt", t.createdAt)
                    val hdrs = JSONObject()
                    t.headers.forEach { (k, v) -> hdrs.put(k, v) }
                    put("headers", hdrs)
                }
                arr.put(obj)
            }
            tasksStoreFile.writeText(arr.toString())
        }
    }

    private fun loadPersistedTasks() {
        if (!tasksStoreFile.exists()) return
        runCatching {
            val arr = JSONArray(tasksStoreFile.readText())
            val loaded = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val rawStatus = runCatching { DownloadStatus.valueOf(o.getString("status")) }
                        .getOrDefault(DownloadStatus.PAUSED)
                    // Any active task interrupted by process death resumes cleanly as PAUSED
                    val safeStatus = if (rawStatus == DownloadStatus.DOWNLOADING ||
                        rawStatus == DownloadStatus.QUEUED ||
                        rawStatus == DownloadStatus.REMUXING
                    ) DownloadStatus.PAUSED else rawStatus

                    val headersObj = o.optJSONObject("headers")
                    val headers = buildMap {
                        headersObj?.keys()?.forEach { k -> put(k, headersObj.optString(k)) }
                    }
                    add(
                        DownloadTask(
                            id = o.getString("id"),
                            title = o.getString("title"),
                            url = o.getString("url"),
                            audioUrl = o.optString("audioUrl").takeIf { it.isNotBlank() && it != "null" },
                            type = runCatching { MediaType.valueOf(o.getString("type")) }
                                .getOrDefault(MediaType.MP4),
                            headers = headers,
                            qualityLabel = o.optString("qualityLabel").takeIf { it.isNotBlank() && it != "null" },
                            status = safeStatus,
                            progress = o.optDouble("progress", 0.0).toFloat(),
                            downloadedBytes = o.optLong("downloadedBytes", 0L),
                            totalBytes = o.optLong("totalBytes", -1L),
                            completedSegments = o.optInt("completedSegments", 0),
                            totalSegments = o.optInt("totalSegments", 0),
                            isAesEncrypted = o.optBoolean("isAesEncrypted", false),
                            isFmp4 = o.optBoolean("isFmp4", false),
                            statusDetail = if (safeStatus == DownloadStatus.PAUSED) "已暂停（点击继续）" else o.optString("statusDetail"),
                            outputFilePath = o.optString("outputFilePath").takeIf { it.isNotBlank() && it != "null" },
                            mediaStoreUri = o.optString("mediaStoreUri").takeIf { it.isNotBlank() && it != "null" },
                            createdAt = o.optLong("createdAt", System.currentTimeMillis())
                        )
                    )
                }
            }
            _tasks.value = loaded
        }
    }

    companion object {
        private const val TAG = "DownloadManager"
    }
}
