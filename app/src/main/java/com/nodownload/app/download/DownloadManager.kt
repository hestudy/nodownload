package com.nodownload.app.download

import android.content.Context
import android.util.Log
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.ComicBridge
import com.nodownload.app.comic.ComicCoverStore
import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.comic.ComicDownloader
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.comic.VaultComic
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

data class EnqueueResult(
    val taskId: String?,
    val alreadyActive: Boolean = false,
    val errorMessage: String? = null
)

class DownloadManager(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val settingsStore: DownloadSettingsStore,
    private val thumbnailCache: VideoThumbnailCache,
    private val vaultRepository: VaultRepository,
    private val remuxer: VideoRemuxer = AndroidMediaMuxerRemuxer(),
    private val comicBridge: ComicBridge? = null,
    private val remoteComicUploader: (suspend (cbzFile: File, title: String, isPrivate: Boolean) -> Result<Unit>)? = null,
    private val comicCoverStore: ComicCoverStore? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val exporter = MediaStoreExporter(context)

    private val workRoot: File = File(context.cacheDir, "download_work").apply { mkdirs() }
    private val tasksStoreFile: File = File(context.filesDir, "download_tasks.json")
    private val runningJobs = ConcurrentHashMap<String, Job>()
    private val taskGenerations = ConcurrentHashMap<String, Long>()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val _library = MutableStateFlow<List<LibraryVideo>>(emptyList())
    val library: StateFlow<List<LibraryVideo>> = _library.asStateFlow()

    private val _libraryComics = MutableStateFlow<List<LibraryComic>>(emptyList())
    val libraryComics: StateFlow<List<LibraryComic>> = _libraryComics.asStateFlow()

    init {
        loadPersistedTasks()
        cleanupOrphanWorkDirs()
        refreshLibrary()
        refreshComicLibrary()
    }

    fun enqueue(
        media: DetectedMedia,
        overrideUrl: String? = null,
        audioUrl: String? = null,
        qualityLabel: String? = null,
        isPrivate: Boolean = false
    ): EnqueueResult {
        val targetUrl = overrideUrl ?: media.url
        val targetCanonical = DetectedMedia.canonicalizeUrl(media.type, targetUrl)
        val duplicate = _tasks.value.firstOrNull { existing ->
            existing.isActive &&
                existing.isPrivate == isPrivate &&
                DetectedMedia.canonicalizeUrl(existing.type, existing.url) == targetCanonical
        }
        if (duplicate != null) {
            return EnqueueResult(taskId = duplicate.id, alreadyActive = true)
        }

        val spaceError = checkDiskSpaceError(
            expectedBytes = media.contentLength ?: -1L,
            isM3u8 = media.type == MediaType.M3U8
        )
        if (spaceError != null) {
            return EnqueueResult(taskId = null, errorMessage = spaceError)
        }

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
        return EnqueueResult(taskId = task.id)
    }

    fun enqueueComic(
        title: String,
        spec: ComicDownloadSpec,
        headers: Map<String, String>,
        isPrivate: Boolean = false
    ): EnqueueResult {
        val canonicalKey = "COMIC:${spec.mode.name}:${spec.pageUrl}"
        val duplicate = _tasks.value.firstOrNull { existing ->
            existing.isActive &&
                existing.type == MediaType.COMIC &&
                existing.isPrivate == isPrivate &&
                "COMIC:${existing.qualityLabel}:${existing.url}" == canonicalKey
        }
        if (duplicate != null) {
            return EnqueueResult(taskId = duplicate.id, alreadyActive = true)
        }

        val spaceError = checkDiskSpaceError(expectedBytes = -1L, isM3u8 = false)
        if (spaceError != null) {
            return EnqueueResult(taskId = null, errorMessage = spaceError)
        }

        val estimatedPages = when {
            spec.imageUrls.isNotEmpty() -> spec.imageUrls.size
            spec.viewerUrls.isNotEmpty() -> spec.viewerUrls.size
            spec.canvasSelectedIndices.isNotEmpty() -> spec.canvasSelectedIndices.size
            else -> 0
        }

        val task = DownloadTask(
            title = title.ifBlank { "未命名漫画" },
            url = spec.pageUrl,
            type = MediaType.COMIC,
            headers = headers,
            comicSpecJson = spec.toJson(),
            qualityLabel = spec.mode.displayLabel,
            totalSegments = estimatedPages,
            isPrivate = isPrivate,
            status = DownloadStatus.QUEUED,
            statusDetail = if (isPrivate) {
                "私密漫画队列（${spec.mode.displayLabel} · 加密打包 CBZ）"
            } else {
                "漫画下载队列（${spec.mode.displayLabel}）"
            }
        )
        _tasks.update { listOf(task) + it }
        persistTasks()
        startTask(task.id)
        return EnqueueResult(taskId = task.id)
    }

    private fun cleanupOrphanWorkDirs() {
        scope.launch {
            runCatching {
                val activeIds = _tasks.value
                    .filter { it.status != DownloadStatus.COMPLETED }
                    .map { it.id }
                    .toSet()
                workRoot.listFiles()?.forEach { child ->
                    if (child.name !in activeIds) {
                        child.deleteRecursively()
                    }
                }
            }
        }
    }

    private fun checkDiskSpaceError(expectedBytes: Long, isM3u8: Boolean): String? {
        val usable = workRoot.usableSpace
        if (usable <= 0L) return null
        val required = if (expectedBytes > 0L) {
            val multiplier = if (isM3u8) 2L else 1L
            expectedBytes * multiplier + MIN_DISK_BUFFER_BYTES
        } else {
            MIN_UNKNOWN_SIZE_DISK_BYTES
        }
        return if (usable < required) {
            "可用存储空间不足（剩余 ${Formatters.formatBytes(usable)}，需预留约 ${Formatters.formatBytes(required)}）"
        } else {
            null
        }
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

    fun hideLibraryComicToVault(comic: LibraryComic, onComplete: (Result<Unit>) -> Unit = {}) {
        scope.launch {
            val res = runCatching {
                val customCover = comicCoverStore?.readCustomCoverBytes(comic.filePath)
                vaultRepository.hideExistingLibraryComic(comic, customCoverBytes = customCover)
                comicCoverStore?.invalidate(comic.filePath)
                _libraryComics.update { it.filterNot { item -> item.id == comic.id } }
                _tasks.update { it.filterNot { t -> t.outputFilePath == comic.filePath } }
                persistTasks()
            }
            onComplete(res)
        }
    }

    fun unhideVaultComicToLibrary(comic: VaultComic, onComplete: (Result<Unit>) -> Unit = {}) {
        scope.launch {
            val res = runCatching {
                vaultRepository.unhideComicToDownloads(comic)
                refreshComicLibrary()
            }
            onComplete(res)
        }
    }

    fun deleteLibraryComic(comic: LibraryComic) {
        File(comic.filePath).delete()
        comicCoverStore?.invalidate(comic.filePath)
        _libraryComics.update { it.filterNot { c -> c.id == comic.id } }
    }

    /**
     * Saves a failed remote-upload comic task (e.g. Canvas capture whose CBZ was already packed
     * locally before router upload failed) directly to the phone's local comic library or local
     * encrypted Private Vault without re-capturing or re-downloading.
     */
    fun saveFailedComicUploadToLocal(
        taskId: String,
        onComplete: (Result<Unit>) -> Unit = {}
    ) {
        if (runningJobs[taskId]?.isActive == true) {
            onComplete(Result.failure(IllegalStateException("任务正在执行中")))
            return
        }
        val task = _tasks.value.firstOrNull { it.id == taskId }
        if (task == null || task.type != MediaType.COMIC) {
            onComplete(Result.failure(IllegalStateException("未找到对应的漫画任务")))
            return
        }
        val rawSpec = task.comicSpecJson
        if (rawSpec.isNullOrBlank()) {
            onComplete(Result.failure(IllegalStateException("缺少漫画抓取参数")))
            return
        }
        val updatedSpecJson = runCatching {
            ComicDownloadSpec.fromJson(rawSpec).copy(uploadToRemoteAfterPack = false).toJson()
        }.getOrElse {
            onComplete(Result.failure(it))
            return
        }

        _tasks.update { list ->
            list.map { item ->
                if (item.id == taskId) {
                    item.copy(
                        comicSpecJson = updatedSpecJson,
                        errorMessage = null,
                        statusDetail = if (item.isPrivate) "正在加密保存到本机私密漫画库..." else "正在保存到本机漫画库..."
                    )
                } else item
            }
        }
        persistTasks()

        val updatedTask = _tasks.value.firstOrNull { it.id == taskId } ?: return
        val workDir = File(workRoot, taskId)
        val existingCbz = File(workDir, "comic.cbz")
        val existingPages = if (existingCbz.isFile && existingCbz.length() > 22L) {
            runCatching { CbzArchive.inspectCbz(existingCbz, readCover = false).pageCount }.getOrDefault(0)
        } else 0

        if (existingPages > 0) {
            if (DownloadStateMachine.transition(updatedTask.status, DownloadEvent.START) == null) {
                onComplete(Result.failure(IllegalStateException("当前任务状态不允许转存本机")))
                return
            }
            val runGen = nextGeneration(taskId)
            updateTaskByEvent(taskId, DownloadEvent.START, expectedGen = runGen) {
                it.copy(errorMessage = null)
            }
            val job = scope.launch {
                try {
                    finalizeComicOutput(updatedTask, existingCbz, existingPages, false, workDir, runGen)
                    onComplete(Result.success(Unit))
                } catch (ce: CancellationException) {
                    updateTaskByEvent(taskId, DownloadEvent.PAUSE, expectedGen = runGen) {
                        it.copy(speedBytesPerSec = 0L, statusDetail = "已暂停（断点已保存）")
                    }
                    onComplete(Result.failure(ce))
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to save comic locally for ${updatedTask.title}", t)
                    updateTaskByEvent(taskId, DownloadEvent.FAIL, expectedGen = runGen) {
                        it.copy(
                            speedBytesPerSec = 0L,
                            errorMessage = t.message ?: "保存本机失败",
                            statusDetail = "保存本机失败：${t.message ?: "存储异常"}"
                        )
                    }
                    onComplete(Result.failure(t))
                } finally {
                    runningJobs.remove(taskId)
                    persistTasks()
                }
            }
            runningJobs[taskId] = job
        } else {
            // CBZ not packed yet; re-run task with local target
            startTask(taskId)
            onComplete(Result.success(Unit))
        }
    }

    fun refreshComicLibrary() {
        scope.launch {
            val files = exporter.localComicsDir
                .listFiles { f -> f.isFile && f.extension.equals("cbz", true) && f.length() > 0L }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()

            val taskByPath = _tasks.value.associateBy { it.outputFilePath }
            val comics = files.map { file ->
                val linked = taskByPath[file.absolutePath]
                val pageCount = runCatching { CbzArchive.inspectCbz(file, readCover = false).pageCount }
                    .getOrDefault(linked?.totalSegments ?: 0)
                LibraryComic(
                    id = linked?.id ?: file.name,
                    title = linked?.title ?: file.nameWithoutExtension,
                    filePath = file.absolutePath,
                    publicUri = linked?.mediaStoreUri,
                    sizeBytes = file.length(),
                    pageCount = pageCount,
                    addedAt = file.lastModified()
                )
            }
            _libraryComics.value = comics
        }
    }

    fun startTask(taskId: String) {
        if (runningJobs[taskId]?.isActive == true) return
        val task = _tasks.value.firstOrNull { it.id == taskId } ?: return
        if (DownloadStateMachine.transition(task.status, DownloadEvent.START) == null) return

        val runGen = nextGeneration(taskId)
        updateTaskByEvent(taskId, DownloadEvent.START, expectedGen = runGen) {
            it.copy(errorMessage = null)
        }

        runCatching { DownloadForegroundService.start(context) }

        val job = scope.launch {
            try {
                checkDiskSpaceError(task.totalBytes, task.type == MediaType.M3U8)?.let { err ->
                    throw IllegalStateException(err)
                }
                when (task.type) {
                    MediaType.M3U8 -> executeM3u8(task, runGen)
                    MediaType.MP4 -> executeMp4(task, runGen)
                    MediaType.COMIC -> executeComic(task, runGen)
                }
            } catch (_: CancellationException) {
                updateTaskByEvent(taskId, DownloadEvent.PAUSE, expectedGen = runGen) {
                    it.copy(
                        speedBytesPerSec = 0L,
                        statusDetail = "已暂停（断点已保存）"
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Download failed for ${task.title}", t)
                updateTaskByEvent(taskId, DownloadEvent.FAIL, expectedGen = runGen) {
                    it.copy(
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
        nextGeneration(taskId)
        updateTaskByEvent(taskId, DownloadEvent.PAUSE) {
            it.copy(
                speedBytesPerSec = 0L,
                statusDetail = "已暂停（断点已保存）"
            )
        }
        runningJobs.remove(taskId)?.cancel()
        persistTasks()
    }

    fun deleteTask(taskId: String) {
        nextGeneration(taskId)
        runningJobs.remove(taskId)?.cancel()
        val task = _tasks.value.firstOrNull { it.id == taskId }
        _tasks.update { it.filterNot { item -> item.id == taskId } }
        taskGenerations.remove(taskId)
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

    private suspend fun executeM3u8(task: DownloadTask, runGen: Long) {
        val workDir = File(workRoot, task.id).apply { mkdirs() }
        val hasAudioTrack = !task.audioUrl.isNullOrBlank()
        val videoDir = if (hasAudioTrack) File(workDir, "video").apply { mkdirs() } else workDir
        val m3u8Concurrency = settingsStore.effectiveM3u8Concurrency()
        val m3u8Downloader = M3u8Downloader(okHttpClient, concurrency = m3u8Concurrency)

        updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
            it.copy(statusDetail = "解析 M3U8 索引 ($m3u8Concurrency 协程)...")
        }

        val rawVideoPlaylist = m3u8Downloader.resolveMediaPlaylist(
            url = task.url,
            rawM3u8Text = task.rawM3u8Text,
            headers = task.headers,
            cacheFile = File(videoDir, "playlist.m3u8")
        )
        val filtered = M3u8AdFilter.filterDiscontinuityAds(rawVideoPlaylist)
        val videoPlaylist = filtered.playlist
        val adSkipSuffix = if (filtered.removedSegmentCount > 0) {
            "（已跳过 ${filtered.removedSegmentCount} 个插播广告分片）"
        } else ""

        updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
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
            updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                it.copy(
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
            updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                it.copy(statusDetail = "解析伴随音轨 M3U8...")
            }
            val audioPlaylist = m3u8Downloader.resolveMediaPlaylist(
                url = task.audioUrl!!,
                rawM3u8Text = null,
                headers = task.headers,
                cacheFile = File(audioDir, "playlist.m3u8")
            )
            m3u8Downloader.download(
                playlist = audioPlaylist,
                headers = task.headers,
                workDir = audioDir
            ) { p ->
                updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                    it.copy(
                        downloadedBytes = videoResult.totalBytes + p.downloadedBytes,
                        speedBytesPerSec = p.speedBytesPerSec,
                        progress = 0.7f + (p.completedSegments.toFloat() / p.totalSegments.coerceAtLeast(1)) * 0.2f,
                        statusDetail = "音频轨 ${p.completedSegments} / ${p.totalSegments}"
                    )
                }
            }
        } else null

        updateTaskByEvent(task.id, DownloadEvent.ENTER_REMUX, expectedGen = runGen) {
            it.copy(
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
                updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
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
                updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                    it.copy(
                        progress = 0.9f + muxProgress * 0.09f,
                        statusDetail = "无损封装 MP4 (${(muxProgress * 100).toInt()}%)..."
                    )
                }
            }
        }

        finalizeOutput(task, tempMp4, workDir, runGen)
    }

    private suspend fun executeMp4(task: DownloadTask, runGen: Long) {
        val workDir = File(workRoot, task.id).apply { mkdirs() }
        val tempMp4 = File(workDir, "raw.mp4")
        val mp4Threads = settingsStore.effectiveMp4Threads()
        val mp4Downloader = Mp4Downloader(okHttpClient, chunkCount = mp4Threads)

        updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
            it.copy(statusDetail = "探测 Range 多线程支持 ($mp4Threads 线程)...")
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
            updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                it.copy(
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

        finalizeOutput(task, tempMp4, workDir, runGen)
    }

    private suspend fun executeComic(task: DownloadTask, runGen: Long) {
        val rawSpec = task.comicSpecJson
            ?: throw IllegalStateException("缺少漫画抓取参数，请重新扫描漫画页")
        val spec = ComicDownloadSpec.fromJson(rawSpec)
        val workDir = File(workRoot, task.id).apply { mkdirs() }

        // Reuse an already-packed CBZ (e.g. retrying upload or saving a failed upload locally)
        // instead of forcing a full Canvas re-capture from scratch.
        val existingCbz = File(workDir, "comic.cbz")
        if (existingCbz.isFile && existingCbz.length() > 22L) {
            val existingPages = runCatching { CbzArchive.inspectCbz(existingCbz, readCover = false).pageCount }
                .getOrDefault(0)
            if (existingPages > 0) {
                finalizeComicOutput(task, existingCbz, existingPages, spec.uploadToRemoteAfterPack, workDir, runGen)
                return
            }
        }

        val downloader = ComicDownloader(
            okHttpClient = okHttpClient,
            comicBridge = comicBridge,
            webtoonConcurrency = settingsStore.effectiveMp4Threads().coerceIn(2, 6)
        )

        val result = downloader.download(
            title = task.title,
            spec = spec,
            headers = task.headers,
            workDir = workDir,
            onProgress = { p ->
                val frac = if (p.totalPages > 0) {
                    (p.completedPages.toFloat() / p.totalPages.toFloat()).coerceIn(0f, 0.92f)
                } else 0f
                updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                    it.copy(
                        completedSegments = p.completedPages,
                        totalSegments = p.totalPages,
                        downloadedBytes = p.downloadedBytes,
                        speedBytesPerSec = p.speedBytesPerSec,
                        progress = frac,
                        statusDetail = p.stageDetail
                    )
                }
            },
            onEnterPacking = {
                updateTaskByEvent(task.id, DownloadEvent.ENTER_REMUX, expectedGen = runGen) {
                    it.copy(
                        speedBytesPerSec = 0L,
                        progress = 0.92f,
                        statusDetail = "正在封装 CBZ 漫画包..."
                    )
                }
            }
        )

        finalizeComicOutput(task, result.cbzFile, result.pageCount, spec.uploadToRemoteAfterPack, workDir, runGen)
    }

    private suspend fun finalizeComicOutput(
        task: DownloadTask,
        tempCbz: File,
        pageCount: Int,
        uploadToRemote: Boolean,
        workDir: File,
        runGen: Long
    ) {
        if (uploadToRemote) {
            val uploader = remoteComicUploader
                ?: throw IllegalStateException("未配置软路由上传通道")
            updateTaskByEvent(task.id, DownloadEvent.ENTER_REMUX, expectedGen = runGen) {
                it.copy(
                    progress = 0.95f,
                    speedBytesPerSec = 0L,
                    statusDetail = if (task.isPrivate) "正在加密上传至软路由私密空间..." else "正在上传 CBZ 至软路由..."
                )
            }
            uploader(tempCbz, task.title, task.isPrivate).getOrThrow()
            workDir.deleteRecursively()
            if (task.isPrivate) {
                _tasks.update { list -> list.filterNot { it.id == task.id } }
                taskGenerations.remove(task.id)
                persistTasks()
                return
            }
            updateTaskByEvent(task.id, DownloadEvent.COMPLETE, expectedGen = runGen) {
                it.copy(
                    progress = 1f,
                    completedSegments = pageCount,
                    totalSegments = pageCount,
                    speedBytesPerSec = 0L,
                    statusDetail = "已上传至软路由 · ${pageCount}P CBZ"
                )
            }
            return
        }

        if (task.isPrivate) {
            updateTaskByEvent(task.id, DownloadEvent.ENTER_REMUX, expectedGen = runGen) {
                it.copy(progress = 0.94f, speedBytesPerSec = 0L, statusDetail = "AES-256 加密写入私密漫画库...")
            }
            vaultRepository.ingestCbzDirectly(tempCbz, task.title, pageCount) { done, total ->
                val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                    it.copy(
                        progress = 0.94f + frac * 0.05f,
                        statusDetail = "AES-256 加密写入私密漫画库 (${(frac * 100).toInt()}%)"
                    )
                }
            }
            workDir.deleteRecursively()
            _tasks.update { list -> list.filterNot { it.id == task.id } }
            taskGenerations.remove(task.id)
            persistTasks()
            return
        }

        val exported = exporter.exportComicToDownloads(tempCbz, task.title)
        workDir.deleteRecursively()
        updateTaskByEvent(task.id, DownloadEvent.COMPLETE, expectedGen = runGen) {
            it.copy(
                progress = 1f,
                completedSegments = pageCount,
                totalSegments = pageCount,
                downloadedBytes = exported.localFile.length(),
                totalBytes = exported.localFile.length(),
                speedBytesPerSec = 0L,
                outputFilePath = exported.localFile.absolutePath,
                mediaStoreUri = exported.mediaStoreUri?.toString(),
                statusDetail = if (exported.syncedToGallery) "已完成 · ${pageCount}P CBZ（已导出至 Downloads/noDownload）" else "已完成 · ${pageCount}P CBZ"
            )
        }
        refreshComicLibrary()
    }

    private suspend fun finalizeOutput(task: DownloadTask, tempMp4: File, workDir: File, runGen: Long) {
        if (task.isPrivate) {
            updateTaskByEvent(task.id, DownloadEvent.ENTER_REMUX, expectedGen = runGen) {
                it.copy(progress = 0.90f, speedBytesPerSec = 0L, statusDetail = "AES-256 加密写入私密空间 (0%)...")
            }
            vaultRepository.ingestMp4Directly(tempMp4, task.title, task.qualityLabel) { done, total ->
                val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                val pct = (frac * 100f).toInt().coerceIn(0, 100)
                updateTaskByEvent(task.id, DownloadEvent.PROGRESS, expectedGen = runGen) {
                    it.copy(
                        progress = 0.90f + frac * 0.09f,
                        statusDetail = "AES-256 加密写入私密空间 ($pct%) · ${Formatters.formatBytes(done)} / ${Formatters.formatBytes(total)}"
                    )
                }
            }
            workDir.deleteRecursively()
            _tasks.update { list -> list.filterNot { it.id == task.id } }
            taskGenerations.remove(task.id)
            persistTasks()
            return
        }

        val exported = exporter.exportToGallery(tempMp4, task.title)
        workDir.deleteRecursively()

        updateTaskByEvent(task.id, DownloadEvent.COMPLETE, expectedGen = runGen) {
            it.copy(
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

    private fun nextGeneration(taskId: String): Long {
        return taskGenerations.compute(taskId) { _, prev -> (prev ?: 0L) + 1L } ?: 1L
    }

    private fun updateTaskByEvent(
        taskId: String,
        event: DownloadEvent,
        expectedGen: Long? = null,
        transform: (DownloadTask) -> DownloadTask
    ) {
        if (expectedGen != null && taskGenerations[taskId] != expectedGen) return
        _tasks.update { list ->
            list.map { item ->
                if (item.id != taskId) {
                    item
                } else {
                    val nextStatus = DownloadStateMachine.transition(item.status, event)
                    if (nextStatus == null) {
                        item
                    } else {
                        transform(item).copy(status = nextStatus)
                    }
                }
            }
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
                    put("comicSpecJson", t.comicSpecJson ?: JSONObject.NULL)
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
                    val safeStatus = DownloadStateMachine.transition(rawStatus, DownloadEvent.PROCESS_RESTART)
                        ?: DownloadStatus.PAUSED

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
                            comicSpecJson = o.optString("comicSpecJson").takeIf { it.isNotBlank() && it != "null" },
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
        private const val MIN_DISK_BUFFER_BYTES = 50L * 1024L * 1024L
        private const val MIN_UNKNOWN_SIZE_DISK_BYTES = 180L * 1024L * 1024L
    }
}
