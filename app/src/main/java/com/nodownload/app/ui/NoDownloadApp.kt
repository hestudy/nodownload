package com.nodownload.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nodownload.app.browser.BrowserController
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.ComicCoverStore
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.comic.RemoteEncryptedCbzPageSource
import com.nodownload.app.comic.RemotePublicCbzPageSource
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.DownloadManager
import com.nodownload.app.download.DownloadSettingsStore
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.download.m3u8.Variant
import com.nodownload.app.remote.RemoteDownloadPolicy
import com.nodownload.app.remote.RemoteFile
import com.nodownload.app.remote.RemoteVaultVideo
import com.nodownload.app.remote.RemoteWorkerRepository
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.ui.components.AnimatedCounterText
import com.nodownload.app.ui.components.LiquidBackdropState
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.LocalLiquidBackdropState
import com.nodownload.app.ui.components.ObsidianMotion
import com.nodownload.app.ui.components.ObsidianStatusDot
import com.nodownload.app.ui.components.liquidBackdropSource
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.liquidRefractiveGlass
import com.nodownload.app.ui.components.rememberLiquidBackdropState
import com.nodownload.app.ui.components.rememberReducedMotion
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import kotlin.math.abs
import com.nodownload.app.update.AppUpdateManager
import com.nodownload.app.update.UpdateUiState
import com.nodownload.app.vault.VaultMode
import com.nodownload.app.vault.VaultRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

enum class AppDestination {
    BROWSER,
    DOWNLOADS,
    LIBRARY
}

private data class PlayingMedia(
    val title: String,
    val filePath: String,
    val durationMs: Long = 0L,
    val isEncryptedVault: Boolean = false,
    val vaultVideoId: String? = null,
    val remoteStreamUrl: String? = null,
    val remoteHeaders: Map<String, String> = emptyMap(),
    val customVaultKeyBytes: ByteArray? = null
)

private data class ReadingComic(
    val title: String,
    val filePath: String = "",
    val isEncryptedVault: Boolean = false,
    val localComic: LibraryComic? = null,
    val vaultComic: VaultComic? = null,
    val remotePublicFile: RemoteFile? = null,
    val remotePublicFileId: String? = null,
    val remoteVaultComic: RemoteVaultVideo? = null,
    val remoteVaultStreamUrl: String? = null,
    val remoteVaultCipherBytes: Long = -1L,
    val remoteHeaders: Map<String, String> = emptyMap(),
    val customVaultKeyBytes: ByteArray? = null,
    val subtitleHint: String? = null
)

private sealed interface ComicCoverEditTarget {
    val title: String
    val isEncryptedVault: Boolean

    data class LocalPublic(val comic: LibraryComic) : ComicCoverEditTarget {
        override val title: String get() = comic.title
        override val isEncryptedVault: Boolean get() = false
    }

    data class LocalVault(val comic: VaultComic) : ComicCoverEditTarget {
        override val title: String get() = comic.title
        override val isEncryptedVault: Boolean get() = true
    }

    data class RemotePublic(val file: RemoteFile) : ComicCoverEditTarget {
        override val title: String get() = file.title
        override val isEncryptedVault: Boolean get() = false
    }

    data class RemoteVault(val comic: RemoteVaultVideo, val keyBytes: ByteArray) : ComicCoverEditTarget {
        override val title: String get() = comic.title
        override val isEncryptedVault: Boolean get() = true
    }
}

@Composable
fun NoDownloadApp(
    browserController: BrowserController,
    mediaRepository: MediaRepository,
    downloadManager: DownloadManager,
    settingsStore: DownloadSettingsStore,
    thumbnailCache: VideoThumbnailCache,
    comicCoverStore: ComicCoverStore,
    previewEngine: VideoFramePreviewEngine,
    vaultRepository: VaultRepository,
    appUpdateManager: AppUpdateManager,
    remoteWorkerRepository: RemoteWorkerRepository,
    okHttpClient: OkHttpClient,
    onSecureScreenChanged: (Boolean) -> Unit,
    onKeepScreenOnChanged: (Boolean) -> Unit,
    onImmersiveLandscapeChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    val browserState by browserController.uiState.collectAsState()
    val browserHistory by browserController.history.collectAsState()
    val pendingPrompt by browserController.pendingPrompt.collectAsState()
    val pendingContextMenu by browserController.pendingContextMenu.collectAsState()
    val browserNotice by browserController.noticeEvent.collectAsState()
    val snifferState by mediaRepository.state.collectAsState()
    val tabSniffedCounts by mediaRepository.tabSniffedCounts.collectAsState()
    val tasks by downloadManager.tasks.collectAsState()
    val library by downloadManager.library.collectAsState()
    val libraryComics by downloadManager.libraryComics.collectAsState()
    val settings by settingsStore.settings.collectAsState()
    val recommendation by settingsStore.recommendation.collectAsState()
    val vaultMode by vaultRepository.mode.collectAsState()
    val vaultVideos by vaultRepository.videos.collectAsState()
    val vaultComics by vaultRepository.comics.collectAsState()
    val updateState by appUpdateManager.state.collectAsState()
    val availableRelease by appUpdateManager.availableRelease.collectAsState()
    val showUpdateDialog by appUpdateManager.dialogVisible.collectAsState()
    val remoteSettings by remoteWorkerRepository.settings.collectAsState()
    val remoteTasks by remoteWorkerRepository.tasks.collectAsState()
    val remoteFiles by remoteWorkerRepository.files.collectAsState()
    val remoteHealth by remoteWorkerRepository.health.collectAsState()
    val remoteError by remoteWorkerRepository.connectionError.collectAsState()
    val remoteVaultVideos by remoteWorkerRepository.vaultVideos.collectAsState()
    val remoteVaultTasks by remoteWorkerRepository.vaultTasks.collectAsState()
    val remoteVaultError by remoteWorkerRepository.vaultError.collectAsState()
    val remoteVaultFreeBytes by remoteWorkerRepository.vaultFreeBytes.collectAsState()
    val remoteVaultPullTasksMap by remoteWorkerRepository.vaultPullTasks.collectAsState()
    val remoteVaultPullTasks = remember(remoteVaultPullTasksMap) { remoteVaultPullTasksMap.values.toList() }
    val localVaultCryptoTasksMap by vaultRepository.cryptoTasks.collectAsState()
    val localVaultCryptoTasks = remember(localVaultCryptoTasksMap) { localVaultCryptoTasksMap.values.toList() }
    val remoteVaultImportTasksMap by remoteWorkerRepository.vaultImportTasks.collectAsState()
    val remoteVaultImportTasks = remember(remoteVaultImportTasksMap) { remoteVaultImportTasksMap.values.toList() }
    val comicTransferTasksMap by remoteWorkerRepository.comicTransferTasks.collectAsState()
    val comicTransferTasks = remember(comicTransferTasksMap) { comicTransferTasksMap.values.toList() }
    val localComicCoverRev by comicCoverStore.coverRevision.collectAsState()
    val vaultCoverRev by vaultRepository.coverRevision.collectAsState()
    val remoteCoverRev by remoteWorkerRepository.coverRevision.collectAsState()
    var remoteComicSmoothMode by remember { mutableStateOf(false) }

    var destination by remember { mutableStateOf(AppDestination.BROWSER) }
    var showSnifferSheet by remember { mutableStateOf(false) }
    var showComicExtractorSheet by remember { mutableStateOf(false) }
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showConcurrencySheet by remember { mutableStateOf(false) }
    var showRemoteSettingsSheet by remember { mutableStateOf(false) }
    var showVaultUnlockDialog by remember { mutableStateOf(false) }
    var vaultUnlockRequirePinOnly by remember { mutableStateOf(false) }
    var streamPreviewRequest by remember { mutableStateOf<StreamPreviewRequest?>(null) }
    var playingMedia by remember { mutableStateOf<PlayingMedia?>(null) }
    var readingComic by remember { mutableStateOf<ReadingComic?>(null) }
    var coverEditTarget by remember { mutableStateOf<ComicCoverEditTarget?>(null) }
    var playerLandscape by remember { mutableStateOf(false) }
    var lastPlayed by remember { mutableStateOf<LibraryVideo?>(null) }

    val isVaultUnlocked = vaultMode != VaultMode.LOCKED

    // Enable FLAG_SECURE (block screenshots/Recents preview) whenever in Vault, Private Browsing, or viewing encrypted media
    val needSecureFlag = isVaultUnlocked ||
        showVaultUnlockDialog ||
        browserState.isPrivateMode ||
        playingMedia?.isEncryptedVault == true ||
        readingComic?.isEncryptedVault == true ||
        coverEditTarget?.isEncryptedVault == true

    val needKeepScreenOn = browserState.isWebFullscreen || playingMedia != null || readingComic != null
    val needImmersiveLandscape = browserState.isWebFullscreen || (playingMedia != null && playerLandscape)

    LaunchedEffect(needSecureFlag) {
        onSecureScreenChanged(needSecureFlag)
    }

    LaunchedEffect(needKeepScreenOn) {
        onKeepScreenOnChanged(needKeepScreenOn)
    }

    LaunchedEffect(needImmersiveLandscape) {
        onImmersiveLandscapeChanged(needImmersiveLandscape)
    }

    LaunchedEffect(browserNotice) {
        val msg = browserNotice
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            browserController.consumeNoticeEvent()
        }
    }

    fun copyTextToClipboard(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(context, "已复制链接", Toast.LENGTH_SHORT).show()
    }

    // Auto-lock Private Vault immediately when app moves to background
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && vaultRepository.mode.value != VaultMode.LOCKED) {
                if (playingMedia?.isEncryptedVault == true) {
                    playingMedia = null
                }
                if (readingComic?.isEncryptedVault == true) {
                    readingComic = null
                }
                if (coverEditTarget?.isEncryptedVault == true) {
                    (coverEditTarget as? ComicCoverEditTarget.RemoteVault)?.keyBytes?.fill(0)
                    coverEditTarget = null
                }
                previewEngine.clearVaultMemoryCache()
                remoteWorkerRepository.clearRemoteVaultMemoryCache()
                vaultRepository.lock()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(vaultMode, remoteSettings.isConfigured) {
        if (vaultMode == VaultMode.REAL && remoteSettings.isConfigured) {
            remoteWorkerRepository.refreshRemoteVault(vaultRepository)
        } else {
            remoteWorkerRepository.clearRemoteVaultMemoryCache()
        }
    }

    val activeDownloadCount = remember(tasks) { tasks.count { it.status != com.nodownload.app.download.DownloadStatus.COMPLETED } }
    val concurrencyLabel = remember(settings, recommendation) {
        val m3u8 = if (settings.autoRecommend) recommendation.m3u8Concurrency else settings.customM3u8Concurrency
        val mp4 = if (settings.autoRecommend) recommendation.mp4Threads else settings.customMp4Threads
        val mode = if (settings.autoRecommend) "智能推荐" else "自定义"
        "$mode · M3U8 $m3u8 / MP4 $mp4"
    }

    BackHandler(
        enabled = browserState.isWebFullscreen ||
            isVaultUnlocked ||
            destination != AppDestination.BROWSER ||
            browserState.canGoBack
    ) {
        when {
            browserState.isWebFullscreen -> browserController.exitWebFullscreen()
            isVaultUnlocked -> vaultRepository.lock()
            destination != AppDestination.BROWSER -> destination = AppDestination.BROWSER
            browserState.canGoBack -> browserController.goBack()
        }
    }

    val navBackdropState = rememberLiquidBackdropState()
    LaunchedEffect(destination, tasks.size, library.size, remoteTasks.size, remoteFiles.size) {
        navBackdropState.invalidate()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Keep BrowserScreen mounted at all times so switching Browser <-> Downloads <-> Library
        // never destroys/recreates GeckoView or drops page paint state.
        if (!isVaultUnlocked) {
            CompositionLocalProvider(LocalLiquidBackdropState provides navBackdropState) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (destination != AppDestination.BROWSER) {
                            Modifier.liquidBackdropSource(navBackdropState)
                        } else Modifier
                    )
            ) {
            BrowserScreen(
                controller = browserController,
                browserState = browserState,
                history = browserHistory,
                snifferState = snifferState,
                isForeground = destination == AppDestination.BROWSER,
                activeDownloadCount = activeDownloadCount,
                libraryCount = library.size,
                currentVersion = appUpdateManager.currentVersionName,
                updateVersionBadge = availableRelease?.versionName,
                updateDownloadPercent = (updateState as? UpdateUiState.Downloading)?.let {
                    (it.progressFraction * 100f).toInt()
                },
                onCheckUpdate = {
                    if (availableRelease != null || updateState is UpdateUiState.Downloading || updateState is UpdateUiState.ReadyToInstall) {
                        appUpdateManager.openDialog()
                    } else {
                        appUpdateManager.checkForUpdates(silent = false)
                    }
                },
                onCopyCurrentUrl = { url -> copyTextToClipboard("url", url) },
                onOpenSnifferSheet = { showSnifferSheet = true },
                onOpenComicExtractor = { showComicExtractorSheet = true },
                onOpenTabSwitcher = { showTabSwitcher = true },
                onOpenDownloads = { destination = AppDestination.DOWNLOADS },
                onOpenLibrary = {
                    downloadManager.refreshLibrary()
                    downloadManager.refreshComicLibrary()
                    destination = AppDestination.LIBRARY
                }
            )

            AnimatedContent(
                targetState = destination,
                transitionSpec = {
                    val enterDur = ObsidianMotion.ScreenEnterMs
                    val exitDur = ObsidianMotion.ScreenExitMs
                    when {
                        initialState == AppDestination.BROWSER -> {
                            (fadeIn(tween(enterDur, easing = FastOutSlowInEasing)) +
                                slideInVertically(tween(enterDur, easing = FastOutSlowInEasing)) { it / 16 } +
                                scaleIn(tween(enterDur, easing = FastOutSlowInEasing), initialScale = 0.985f)) togetherWith
                                fadeOut(tween(exitDur))
                        }
                        targetState == AppDestination.BROWSER -> {
                            fadeIn(tween(150)) togetherWith
                                (fadeOut(tween(exitDur, easing = FastOutSlowInEasing)) +
                                    slideOutVertically(tween(exitDur, easing = FastOutSlowInEasing)) { it / 16 } +
                                    scaleOut(tween(exitDur), targetScale = 0.985f))
                        }
                        targetState.ordinal > initialState.ordinal -> {
                            (slideInHorizontally(tween(enterDur, easing = FastOutSlowInEasing)) { it / 5 } +
                                fadeIn(tween(enterDur))) togetherWith
                                (slideOutHorizontally(tween(exitDur, easing = FastOutSlowInEasing)) { -it / 6 } +
                                    fadeOut(tween(exitDur)))
                        }
                        else -> {
                            (slideInHorizontally(tween(enterDur, easing = FastOutSlowInEasing)) { -it / 5 } +
                                fadeIn(tween(enterDur))) togetherWith
                                (slideOutHorizontally(tween(exitDur, easing = FastOutSlowInEasing)) { it / 6 } +
                                    fadeOut(tween(exitDur)))
                        }
                    }
                },
                label = "overlayDestination"
            ) { target ->
                when (target) {
                    AppDestination.BROWSER -> Unit
                    AppDestination.DOWNLOADS -> {
                        DownloadsScreen(
                            tasks = tasks,
                            concurrencyLabel = concurrencyLabel,
                            onOpenConcurrencySettings = {
                                settingsStore.refreshRecommendation()
                                showConcurrencySheet = true
                            },
                            onPause = { downloadManager.pauseTask(it) },
                            onResume = { downloadManager.startTask(it) },
                            onDelete = { downloadManager.deleteTask(it) },
                            onPlayCompleted = { path ->
                                val linkedTask = tasks.firstOrNull { it.outputFilePath == path }
                                if (linkedTask?.type == MediaType.COMIC || path.endsWith(".cbz", ignoreCase = true)) {
                                    readingComic = ReadingComic(
                                        title = linkedTask?.title ?: "离线漫画",
                                        filePath = path,
                                        isEncryptedVault = false
                                    )
                                } else {
                                    playingMedia = PlayingMedia(
                                        title = linkedTask?.title ?: "离线视频",
                                        filePath = path
                                    )
                                }
                            },
                            onNavigateToBrowser = { destination = AppDestination.BROWSER },
                            remoteConfigured = remoteSettings.isConfigured,
                            remoteTasks = remoteTasks,
                            remoteError = remoteError,
                            onOpenRemoteSettings = { showRemoteSettingsSheet = true },
                            onRefreshRemoteTasks = { remoteWorkerRepository.refreshTasksAsync() },
                            onPauseRemote = { id ->
                                remoteWorkerRepository.pauseTask(id) { err ->
                                    scope.launch { Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                                }
                            },
                            onResumeRemote = { id ->
                                remoteWorkerRepository.resumeTask(id) { err ->
                                    scope.launch { Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                                }
                            },
                            onDeleteRemote = { id ->
                                remoteWorkerRepository.deleteTask(id) { err ->
                                    scope.launch { Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                                }
                            },
                            onPlayRemoteFile = { fileId, title ->
                                val linkedTask = remoteTasks.firstOrNull { it.outputFileId == fileId }
                                val linkedFile = remoteFiles.firstOrNull { it.id == fileId }
                                val isComic = linkedTask?.type == MediaType.COMIC ||
                                    linkedTask?.outputFileName?.endsWith(".cbz", ignoreCase = true) == true ||
                                    linkedFile?.isComic == true
                                if (isComic) {
                                    readingComic = ReadingComic(
                                        title = title,
                                        remotePublicFileId = fileId,
                                        remoteHeaders = remoteWorkerRepository.authHeaders(),
                                        subtitleHint = "软路由按页远程阅读 · 不占手机空间"
                                    )
                                } else {
                                    playingMedia = PlayingMedia(
                                        title = title,
                                        filePath = "",
                                        remoteStreamUrl = remoteWorkerRepository.streamUrlFor(fileId),
                                        remoteHeaders = remoteWorkerRepository.authHeaders()
                                    )
                                }
                            },
                            onFallbackRemoteToLocal = { rTask ->
                                scope.launch {
                                    val res = remoteWorkerRepository.resolveFallbackPayload(rTask)
                                    res.onSuccess { payload ->
                                        val eq = if (payload.media.type == MediaType.COMIC && !payload.comicSpecJson.isNullOrBlank()) {
                                            val spec = com.nodownload.app.comic.ComicDownloadSpec.fromJson(payload.comicSpecJson)
                                            downloadManager.enqueueComic(
                                                title = rTask.title,
                                                spec = spec.copy(uploadToRemoteAfterPack = false),
                                                headers = payload.media.headers,
                                                isPrivate = false
                                            )
                                        } else {
                                            downloadManager.enqueue(
                                                media = payload.media,
                                                overrideUrl = payload.overrideUrl,
                                                audioUrl = payload.audioUrl,
                                                qualityLabel = payload.qualityLabel,
                                                isPrivate = false
                                            )
                                        }
                                        val msg = eq.errorMessage ?: "已改用本机下载：${rTask.title}"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }.onFailure { err ->
                                        Toast.makeText(context, "回退失败：${err.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onSaveFailedComicLocally = { taskId ->
                                val target = tasks.firstOrNull { it.id == taskId }
                                if (target?.isPrivate == true && !vaultRepository.isConfigured) {
                                    Toast.makeText(context, "请先设置私密空间密码", Toast.LENGTH_SHORT).show()
                                    showVaultUnlockDialog = true
                                } else {
                                    downloadManager.saveFailedComicUploadToLocal(taskId) { res ->
                                        scope.launch {
                                            val msg = if (res.isSuccess) {
                                                if (target?.isPrivate == true) "已加密保存到本机私密漫画库" else "已保存到本机离线漫画库"
                                            } else {
                                                "保存本机失败：${res.exceptionOrNull()?.message}"
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            isVideoPlaying = playingMedia != null
                        )
                    }
                    AppDestination.LIBRARY -> {
                        LibraryScreen(
                            videos = library,
                            thumbnailCache = thumbnailCache,
                            previewEngine = previewEngine,
                            lastPlayedVideo = lastPlayed,
                            onPlay = { video ->
                                lastPlayed = video
                                playingMedia = PlayingMedia(
                                    title = video.title,
                                    filePath = video.filePath,
                                    durationMs = video.durationMs
                                )
                            },
                            onHideToVault = { video ->
                                if (!vaultRepository.isConfigured) {
                                    Toast.makeText(context, "请先设置私密空间密码", Toast.LENGTH_SHORT).show()
                                    showVaultUnlockDialog = true
                                } else {
                                    if (lastPlayed?.id == video.id) lastPlayed = null
                                    previewEngine.invalidatePlain(video.filePath)
                                    downloadManager.hideLibraryVideoToVault(video) { res ->
                                        scope.launch {
                                            val msg = if (res.isSuccess) "已加密隐藏并移出相册" else "隐藏失败：${res.exceptionOrNull()?.message}"
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            onShare = { video ->
                                runCatching {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        File(video.filePath)
                                    )
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "video/mp4"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "分享视频"))
                                }.onFailure {
                                    Toast.makeText(context, "分享失败：${it.message}", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDelete = {
                                if (lastPlayed?.id == it.id) lastPlayed = null
                                previewEngine.invalidatePlain(it.filePath)
                                downloadManager.deleteLibraryVideo(it)
                            },
                            onOpenVaultStealth = {
                                vaultUnlockRequirePinOnly = false
                                showVaultUnlockDialog = true
                            },
                            onNavigateToBrowser = { destination = AppDestination.BROWSER },
                            comics = libraryComics,
                            comicCoverRevision = localComicCoverRev,
                            comicCoverLoader = { comic -> comicCoverStore.getOrLoadCover(comic.filePath) },
                            onOpenComic = { comic ->
                                readingComic = ReadingComic(
                                    title = comic.title,
                                    filePath = comic.filePath,
                                    isEncryptedVault = false,
                                    localComic = comic
                                )
                            },
                            onChangeComicCover = { comic ->
                                coverEditTarget = ComicCoverEditTarget.LocalPublic(comic)
                            },
                            onHideComicToVault = { comic ->
                                if (!vaultRepository.isConfigured) {
                                    Toast.makeText(context, "请先设置私密空间密码", Toast.LENGTH_SHORT).show()
                                    showVaultUnlockDialog = true
                                } else {
                                    downloadManager.hideLibraryComicToVault(comic) { res ->
                                        scope.launch {
                                            val msg = if (res.isSuccess) "漫画已加密隐藏至私密空间" else "隐藏失败：${res.exceptionOrNull()?.message}"
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            onPushComicToRemote = { comic ->
                                Toast.makeText(context, "正在上传 CBZ 至软路由：${comic.title}", Toast.LENGTH_SHORT).show()
                                scope.launch {
                                    try {
                                        val res = remoteWorkerRepository.uploadComicCbz(
                                            cbzFile = File(comic.filePath),
                                            title = comic.title,
                                            isPrivate = false,
                                            vaultRepository = vaultRepository,
                                            transferId = comic.id,
                                            customCoverBytes = comicCoverStore.readCustomCoverBytes(comic.filePath)
                                        )
                                        val msg = if (res.isSuccess) "已上传至软路由库：${comic.title}" else "上传失败：${res.exceptionOrNull()?.message}"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    } catch (_: CancellationException) {
                                        Toast.makeText(context, "已取消上传：${comic.title}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onPushComicToRemoteVault = { comic ->
                                if (!vaultRepository.isConfigured || !vaultRepository.hasRemoteVaultPinBinding) {
                                    Toast.makeText(context, "请先设置或输入一次 6 位 PIN 以绑定远端私密密钥", Toast.LENGTH_SHORT).show()
                                    vaultUnlockRequirePinOnly = true
                                    showVaultUnlockDialog = true
                                } else {
                                    Toast.makeText(context, "正在加密上传至软路由私密空间：${comic.title}", Toast.LENGTH_SHORT).show()
                                    scope.launch {
                                        try {
                                            val res = remoteWorkerRepository.uploadComicCbz(
                                                cbzFile = File(comic.filePath),
                                                title = comic.title,
                                                isPrivate = true,
                                                vaultRepository = vaultRepository,
                                                transferId = comic.id,
                                                customCoverBytes = comicCoverStore.readCustomCoverBytes(comic.filePath)
                                            )
                                            val msg = if (res.isSuccess) "已加密上传至软路由私密空间：${comic.title}" else "上传失败：${res.exceptionOrNull()?.message}"
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        } catch (_: CancellationException) {
                                            Toast.makeText(context, "已取消上传：${comic.title}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            },
                            onShareComic = { comic ->
                                runCatching {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        File(comic.filePath)
                                    )
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/vnd.comicbook+zip"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "分享 CBZ 漫画"))
                                }.onFailure {
                                    Toast.makeText(context, "分享失败：${it.message}", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDeleteComic = { comic -> downloadManager.deleteLibraryComic(comic) },
                            remoteConfigured = remoteSettings.isConfigured,
                            remoteFiles = remoteFiles,
                            remoteCoverRevision = remoteCoverRev,
                            remoteCoverLoader = { rf ->
                                remoteWorkerRepository.loadRemotePublicCover(rf, previewEngine)
                            },
                            onChangeRemoteComicCover = { rf ->
                                coverEditTarget = ComicCoverEditTarget.RemotePublic(rf)
                            },
                            remoteError = remoteError,
                            remoteFreeBytes = remoteHealth?.freeSpaceBytes,
                            localCryptoTasks = localVaultCryptoTasks.filter {
                                it.operation == com.nodownload.app.vault.CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT
                            },
                            remoteCryptoTasks = remoteVaultImportTasks,
                            comicTransferTasks = comicTransferTasks.filterNot { it.isPrivate },
                            onCancelComicTransfer = { id -> remoteWorkerRepository.cancelComicTransfer(id) },
                            okHttpClient = okHttpClient,
                            remoteStreamUrlProvider = { rf -> remoteWorkerRepository.streamUrlFor(rf.id) },
                            remoteHeadersProvider = { remoteWorkerRepository.authHeaders() },
                            onOpenRemoteSettings = { showRemoteSettingsSheet = true },
                            onRefreshRemoteFiles = {
                                remoteWorkerRepository.refreshFilesAsync()
                                scope.launch { remoteWorkerRepository.refreshHealth() }
                            },
                            onPlayRemote = { rf ->
                                if (rf.isComic) {
                                    readingComic = ReadingComic(
                                        title = rf.title,
                                        remotePublicFile = rf,
                                        remotePublicFileId = rf.id,
                                        remoteHeaders = remoteWorkerRepository.authHeaders(),
                                        subtitleHint = "软路由按页远程阅读 · 不占手机空间"
                                    )
                                } else {
                                    playingMedia = PlayingMedia(
                                        title = rf.title,
                                        filePath = "",
                                        durationMs = rf.durationMs,
                                        remoteStreamUrl = remoteWorkerRepository.streamUrlFor(rf.id),
                                        remoteHeaders = remoteWorkerRepository.authHeaders()
                                    )
                                }
                            },
                            onPullRemoteToLocal = { rf, isPrivate ->
                                if (isPrivate && !vaultRepository.isConfigured) {
                                    Toast.makeText(context, "请先设置私密空间密码", Toast.LENGTH_SHORT).show()
                                    showVaultUnlockDialog = true
                                } else if (rf.isComic) {
                                    Toast.makeText(
                                        context,
                                        if (isPrivate) "正在加密拉入本机私密漫画库：${rf.title}" else "正在拉回本机漫画库：${rf.title}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    scope.launch {
                                        try {
                                            val res = remoteWorkerRepository.pullRemoteComicToLocal(
                                                file = rf,
                                                isPrivate = isPrivate,
                                                exporter = MediaStoreExporter(context),
                                                vaultRepository = vaultRepository
                                            )
                                            if (res.isSuccess && !isPrivate) {
                                                downloadManager.refreshComicLibrary()
                                            }
                                            val msg = if (res.isSuccess) {
                                                if (isPrivate) "已加密拉入本机私密漫画库：${rf.title}" else "已拉回本机离线漫画库：${rf.title}"
                                            } else {
                                                "拉回失败：${res.exceptionOrNull()?.message}"
                                            }
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        } catch (_: CancellationException) {
                                            Toast.makeText(context, "已取消拉回：${rf.title}", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else {
                                    val pullMedia = RemoteDownloadPolicy.buildPullToLocalMedia(remoteSettings, rf)
                                    val eq = downloadManager.enqueue(media = pullMedia, isPrivate = isPrivate)
                                    val msg = when {
                                        eq.alreadyActive -> "该视频已在拉回队列中"
                                        eq.errorMessage != null -> eq.errorMessage
                                        isPrivate -> "正在加密拉入私密空间：${rf.title}"
                                        else -> "正在多线程拉回本机相册：${rf.title}"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            onHideRemoteToRemoteVault = { rf ->
                                if (!vaultRepository.isConfigured || !vaultRepository.hasRemoteVaultPinBinding) {
                                    Toast.makeText(context, "请先设置或输入一次 6 位 PIN 以绑定远端私密密钥", Toast.LENGTH_SHORT).show()
                                    vaultUnlockRequirePinOnly = true
                                    showVaultUnlockDialog = true
                                } else {
                                    Toast.makeText(context, "正在软路由端 AES-256 加密入库...", Toast.LENGTH_SHORT).show()
                                    scope.launch {
                                        val res = remoteWorkerRepository.hidePublicRemoteFileToRemoteVault(rf, vaultRepository)
                                        val msg = if (res.isSuccess) "已加密移入软路由私密空间" else "加密移入失败：${res.exceptionOrNull()?.message}"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onDeleteRemoteFile = { rf ->
                                remoteWorkerRepository.deleteFile(rf.id) { res ->
                                    scope.launch {
                                        val msg = if (res.isSuccess) "已删除软路由视频" else "删除失败：${res.exceptionOrNull()?.message}"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    }
                }
            }
            }
            }

            AnimatedVisibility(
                visible = destination != AppDestination.BROWSER,
                enter = fadeIn(tween(200)) + slideInVertically(
                    spring(dampingRatio = 0.82f, stiffness = 480f)
                ) { it },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                FloatingBottomNavBar(
                    current = destination,
                    activeDownloadCount = activeDownloadCount,
                    backdropState = navBackdropState,
                    onSelect = { target ->
                        if (target == AppDestination.LIBRARY) {
                            downloadManager.refreshLibrary()
                            downloadManager.refreshComicLibrary()
                        }
                        destination = target
                    }
                )
            }
        }

        AnimatedVisibility(
            visible = isVaultUnlocked,
            enter = fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                scaleIn(tween(260, easing = FastOutSlowInEasing), initialScale = 0.96f),
            exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.97f)
        ) {
            VaultScreen(
                videos = vaultVideos,
                vaultRepository = vaultRepository,
                previewEngine = previewEngine,
                onPlay = { v ->
                    playingMedia = PlayingMedia(
                        title = v.title,
                        filePath = v.encryptedFilePath,
                        durationMs = v.durationMs,
                        isEncryptedVault = true,
                        vaultVideoId = v.id
                    )
                },
                onUnhideToGallery = { v ->
                    previewEngine.invalidateVault(v.id)
                    downloadManager.unhideVaultVideoToGallery(v) { res ->
                        scope.launch {
                            val msg = if (res.isSuccess) "已还原至系统相册" else "还原失败：${res.exceptionOrNull()?.message}"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDelete = { v ->
                    previewEngine.invalidateVault(v.id)
                    scope.launch { vaultRepository.deleteVaultVideo(v) }
                },
                onLock = {
                    if (coverEditTarget?.isEncryptedVault == true) {
                        (coverEditTarget as? ComicCoverEditTarget.RemoteVault)?.keyBytes?.fill(0)
                        coverEditTarget = null
                    }
                    previewEngine.clearVaultMemoryCache()
                    remoteWorkerRepository.clearRemoteVaultMemoryCache()
                    vaultRepository.lock()
                },
                isDecoyMode = vaultMode == VaultMode.DECOY,
                comics = vaultComics,
                vaultCoverRevision = vaultCoverRev,
                onOpenVaultComic = { vc ->
                    readingComic = ReadingComic(
                        title = vc.title,
                        filePath = vc.encryptedFilePath,
                        isEncryptedVault = true,
                        vaultComic = vc
                    )
                },
                onChangeVaultComicCover = { vc ->
                    coverEditTarget = ComicCoverEditTarget.LocalVault(vc)
                },
                onUnhideVaultComic = { vc ->
                    downloadManager.unhideVaultComicToLibrary(vc) { res ->
                        scope.launch {
                            val msg = if (res.isSuccess) "已解密还原至离线漫画库" else "还原失败：${res.exceptionOrNull()?.message}"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onPushVaultComicToRemote = { vc ->
                    if (!vaultRepository.hasRemoteVaultPinBinding) {
                        Toast.makeText(context, "请先输入一次 6 位 PIN 以绑定远端派生密钥", Toast.LENGTH_SHORT).show()
                        vaultUnlockRequirePinOnly = true
                        showVaultUnlockDialog = true
                    } else if (remoteWorkerRepository.isTransferringComic(vc.id)) {
                        Toast.makeText(context, "该私密漫画正在加密上传至软路由", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "正在零明文转加密上传至软路由私密库：${vc.title}", Toast.LENGTH_SHORT).show()
                        scope.launch {
                            try {
                                val res = remoteWorkerRepository.uploadLocalVaultComicToRemoteVault(vc, vaultRepository)
                                val msg = if (res.isSuccess) "已加密上传至软路由私密漫画库：${vc.title}" else "上传失败：${res.exceptionOrNull()?.message}"
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } catch (_: CancellationException) {
                                Toast.makeText(context, "已取消上传：${vc.title}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                onDeleteVaultComic = { vc ->
                    scope.launch { vaultRepository.deleteVaultComic(vc) }
                },
                remoteConfigured = remoteSettings.isConfigured,
                remoteVaultVideos = remoteVaultVideos,
                remoteVaultCoverRevision = remoteCoverRev,
                onChangeRemoteVaultComicCover = { rc ->
                    val rKey = remoteWorkerRepository.currentRemoteVaultKey()
                    if (rKey == null) {
                        Toast.makeText(context, "请先用 6 位 PIN 解锁一次以派生远端密钥", Toast.LENGTH_SHORT).show()
                        vaultUnlockRequirePinOnly = true
                        showVaultUnlockDialog = true
                    } else {
                        coverEditTarget = ComicCoverEditTarget.RemoteVault(rc, rKey)
                    }
                },
                remoteVaultTasks = remoteVaultTasks,
                remoteVaultError = remoteVaultError,
                remoteVaultFreeBytes = remoteVaultFreeBytes,
                remoteVaultPullTasks = remoteVaultPullTasks,
                comicTransferTasks = comicTransferTasks.filter { it.isPrivate },
                onCancelComicTransfer = { id -> remoteWorkerRepository.cancelComicTransfer(id) },
                failedLocalPrivateComicUploads = tasks.filter {
                    it.isPrivate && it.isRemoteComicUpload && it.status == com.nodownload.app.download.DownloadStatus.FAILED
                },
                onRetryLocalPrivateComicUpload = { taskId -> downloadManager.startTask(taskId) },
                onSaveFailedLocalPrivateComicLocally = { taskId ->
                    downloadManager.saveFailedComicUploadToLocal(taskId) { res ->
                        scope.launch {
                            val msg = if (res.isSuccess) "已加密保存到本机私密漫画库" else "保存失败：${res.exceptionOrNull()?.message}"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDeleteLocalPrivateComicUpload = { taskId -> downloadManager.deleteTask(taskId) },
                cryptoTasks = localVaultCryptoTasks,
                okHttpClient = okHttpClient,
                remoteVaultStreamUrlProvider = { rv -> remoteWorkerRepository.vaultStreamUrlFor(rv.id) },
                remoteHeadersProvider = { remoteWorkerRepository.authHeaders() },
                remoteVaultKeyProvider = { remoteWorkerRepository.currentRemoteVaultKey() },
                remoteVaultCoverLoader = { rv ->
                    remoteWorkerRepository.loadDecryptedRemoteVaultCover(rv, previewEngine)
                },
                onRefreshRemoteVault = {
                    scope.launch { remoteWorkerRepository.refreshRemoteVault(vaultRepository) }
                },
                onPlayRemoteVault = { rv ->
                    val rKey = remoteWorkerRepository.currentRemoteVaultKey()
                    if (rKey == null) {
                        Toast.makeText(context, "请先用 6 位 PIN 解锁一次以派生远端密钥", Toast.LENGTH_SHORT).show()
                        vaultUnlockRequirePinOnly = true
                        showVaultUnlockDialog = true
                    } else if (rv.isComic) {
                        readingComic = ReadingComic(
                            title = rv.title,
                            isEncryptedVault = true,
                            remoteVaultComic = rv,
                            remoteVaultStreamUrl = remoteWorkerRepository.vaultStreamUrlFor(rv.id),
                            remoteVaultCipherBytes = if (rv.sizeBytes > 0L) rv.sizeBytes + com.nodownload.app.vault.VaultCipher.HEADER_SIZE else -1L,
                            remoteHeaders = remoteWorkerRepository.authHeaders(),
                            customVaultKeyBytes = rKey,
                            subtitleHint = "软路由零明文 Range 流式解密 · 防截屏已开启"
                        )
                    } else {
                        playingMedia = PlayingMedia(
                            title = rv.title,
                            filePath = "",
                            durationMs = rv.durationMs,
                            isEncryptedVault = true,
                            remoteStreamUrl = remoteWorkerRepository.vaultStreamUrlFor(rv.id),
                            remoteHeaders = remoteWorkerRepository.authHeaders(),
                            customVaultKeyBytes = rKey
                        )
                    }
                },
                onPullRemoteVaultToLocal = { rv ->
                    if (rv.isComic) {
                        if (remoteWorkerRepository.isPullingVaultVideo(rv.id)) {
                            Toast.makeText(context, "该私密漫画正在加密拉回本机保险箱", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "正在零明文加密拉回至本机私密漫画库：${rv.title}", Toast.LENGTH_SHORT).show()
                            scope.launch {
                                try {
                                    val res = remoteWorkerRepository.pullRemoteVaultComicToLocalVault(
                                        comic = rv,
                                        vaultRepository = vaultRepository
                                    )
                                    val msg = if (res.isSuccess) "已加密复制到本机私密漫画库：${rv.title}" else "拉回失败：${res.exceptionOrNull()?.message}"
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                } catch (_: CancellationException) {
                                    Toast.makeText(context, "已取消拉回：${rv.title}", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    } else if (remoteWorkerRepository.isPullingVaultVideo(rv.id)) {
                        Toast.makeText(context, "该视频正在加密拉回本机保险箱", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "正在加密复制一份至本机保险箱（保留远端副本）：${rv.title}", Toast.LENGTH_SHORT).show()
                        scope.launch {
                            try {
                                val res = remoteWorkerRepository.pullRemoteVaultVideoToLocalVault(rv, vaultRepository)
                                val msg = if (res.isSuccess) "已加密复制到本机私密空间：${rv.title}" else "拉回失败：${res.exceptionOrNull()?.message}"
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } catch (_: CancellationException) {
                                Toast.makeText(context, "已取消拉回：${rv.title}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
                onCancelRemoteVaultPull = { videoId ->
                    remoteWorkerRepository.cancelVaultPull(videoId)
                },
                onDeleteRemoteVault = { rv ->
                    scope.launch {
                        val res = remoteWorkerRepository.deleteRemoteVaultFile(rv.id, vaultRepository)
                        val msg = if (res.isSuccess) "已永久销毁软路由密文" else "删除失败：${res.exceptionOrNull()?.message}"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onPauseRemoteVaultTask = { taskId ->
                    scope.launch {
                        remoteWorkerRepository.pauseVaultTask(taskId, vaultRepository).onFailure { err ->
                            Toast.makeText(context, "暂停失败：${err.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onResumeRemoteVaultTask = { taskId ->
                    scope.launch {
                        val res = remoteWorkerRepository.resumeVaultTask(taskId, vaultRepository)
                        val msg = if (res.isSuccess) "已从断点恢复私密下载" else "恢复失败：${res.exceptionOrNull()?.message}"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onDeleteRemoteVaultTask = { taskId ->
                    remoteWorkerRepository.deleteTask(taskId) { err ->
                        scope.launch { Toast.makeText(context, err, Toast.LENGTH_SHORT).show() }
                    }
                    scope.launch { remoteWorkerRepository.refreshRemoteVault(vaultRepository) }
                },
                onFallbackRemoteVaultTaskToLocal = { rTask ->
                    scope.launch {
                        val res = remoteWorkerRepository.resolveFallbackPayload(rTask)
                        res.onSuccess { payload ->
                            val eq = if (payload.media.type == MediaType.COMIC && !payload.comicSpecJson.isNullOrBlank()) {
                                val spec = com.nodownload.app.comic.ComicDownloadSpec.fromJson(payload.comicSpecJson)
                                downloadManager.enqueueComic(
                                    title = rTask.title,
                                    spec = spec.copy(uploadToRemoteAfterPack = false),
                                    headers = payload.media.headers,
                                    isPrivate = true
                                )
                            } else {
                                val fixedMedia = payload.media.copy(pageTitle = rTask.title)
                                downloadManager.enqueue(
                                    media = fixedMedia,
                                    overrideUrl = payload.overrideUrl,
                                    audioUrl = payload.audioUrl,
                                    qualityLabel = payload.qualityLabel,
                                    isPrivate = true
                                )
                            }
                            val msg = eq.errorMessage ?: "已改用本机私密加密下载：${rTask.title}"
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }.onFailure { err ->
                            Toast.makeText(context, "回退失败：${err.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onReauthenticatePin = {
                    vaultUnlockRequirePinOnly = true
                    showVaultUnlockDialog = true
                },
                isVideoPlaying = playingMedia != null
            )
        }

        readingComic?.let { comic ->
            val isRemotePublic = !comic.remotePublicFileId.isNullOrBlank()
            val customFactory: (suspend () -> com.nodownload.app.comic.CbzPageSource)? = remember(
                comic.remotePublicFileId,
                comic.remoteVaultStreamUrl,
                comic.remoteVaultCipherBytes,
                comic.filePath,
                remoteComicSmoothMode
            ) {
                when {
                    isRemotePublic -> {
                        {
                            RemotePublicCbzPageSource(
                                okHttpClient = okHttpClient,
                                baseUrl = remoteWorkerRepository.baseUrl(),
                                fileId = comic.remotePublicFileId!!,
                                headers = comic.remoteHeaders,
                                smoothMaxWidth = if (remoteComicSmoothMode) 1440 else 0,
                                diskCacheDir = File(context.cacheDir, "remote_comic_cache")
                            )
                        }
                    }
                    !comic.remoteVaultStreamUrl.isNullOrBlank() -> {
                        {
                            val key = requireNotNull(comic.customVaultKeyBytes) { "缺少远端私密派生密钥" }
                            RemoteEncryptedCbzPageSource(
                                okHttpClient = okHttpClient,
                                streamUrl = comic.remoteVaultStreamUrl,
                                headers = comic.remoteHeaders,
                                keyBytes = key,
                                knownTotalCipherBytes = comic.remoteVaultCipherBytes
                            )
                        }
                    }
                    else -> null
                }
            }
            ComicReaderDialog(
                title = comic.title,
                filePath = comic.filePath,
                isEncryptedVault = comic.isEncryptedVault,
                vaultKeyBytes = if (comic.isEncryptedVault) (comic.customVaultKeyBytes ?: vaultRepository.dataKey()) else null,
                subtitleHint = comic.subtitleHint,
                customPageSourceFactory = customFactory,
                smoothMode = remoteComicSmoothMode,
                onToggleSmoothMode = if (isRemotePublic) {
                    { remoteComicSmoothMode = !remoteComicSmoothMode }
                } else null,
                onSetPageAsCover = { pageIdx, pageBytes ->
                    scope.launch {
                        val res: Result<Unit> = when {
                            comic.remoteVaultComic != null ->
                                remoteWorkerRepository.updateRemoteVaultComicCover(comic.remoteVaultComic, pageBytes).map { Unit }
                            comic.vaultComic != null ->
                                vaultRepository.updateVaultComicCover(comic.vaultComic, pageBytes).map { Unit }
                            comic.remotePublicFile != null ->
                                remoteWorkerRepository.updateRemotePublicComicCover(comic.remotePublicFile, pageBytes).map { Unit }
                            !comic.remotePublicFileId.isNullOrBlank() -> {
                                val target = remoteFiles.firstOrNull { it.id == comic.remotePublicFileId }
                                    ?: RemoteFile(
                                        id = comic.remotePublicFileId,
                                        title = comic.title,
                                        fileName = "${comic.title}.cbz",
                                        sizeBytes = 0L,
                                        durationMs = 0L,
                                        mediaKind = "comic"
                                    )
                                remoteWorkerRepository.updateRemotePublicComicCover(target, pageBytes).map { Unit }
                            }
                            comic.filePath.isNotBlank() && !comic.isEncryptedVault ->
                                comicCoverStore.setCustomCover(comic.filePath, pageBytes).map { Unit }
                            else -> Result.failure(IllegalStateException("不支持设置该漫画封面"))
                        }
                        val msg = if (res.isSuccess) {
                            "已将第 ${pageIdx + 1} 页设为漫画封面"
                        } else {
                            "设置封面失败：${res.exceptionOrNull()?.message}"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onDismiss = { readingComic = null }
            )
        }

        coverEditTarget?.let { target ->
            val pickerSourceFactory: suspend () -> com.nodownload.app.comic.CbzPageSource = remember(target) {
                when (target) {
                    is ComicCoverEditTarget.LocalPublic -> {
                        { CbzArchive.openPlain(File(target.comic.filePath)) }
                    }
                    is ComicCoverEditTarget.LocalVault -> {
                        { CbzArchive.openEncrypted(File(target.comic.encryptedFilePath), vaultRepository.dataKey()) }
                    }
                    is ComicCoverEditTarget.RemotePublic -> {
                        {
                            RemotePublicCbzPageSource(
                                okHttpClient = okHttpClient,
                                baseUrl = remoteWorkerRepository.baseUrl(),
                                fileId = target.file.id,
                                headers = remoteWorkerRepository.authHeaders(),
                                smoothMaxWidth = 600,
                                diskCacheDir = File(context.cacheDir, "remote_comic_cache")
                            )
                        }
                    }
                    is ComicCoverEditTarget.RemoteVault -> {
                        {
                            val cipherLen = if (target.comic.sizeBytes > 0L) {
                                target.comic.sizeBytes + com.nodownload.app.vault.VaultCipher.HEADER_SIZE
                            } else -1L
                            RemoteEncryptedCbzPageSource(
                                okHttpClient = okHttpClient,
                                streamUrl = remoteWorkerRepository.vaultStreamUrlFor(target.comic.id),
                                headers = remoteWorkerRepository.authHeaders(),
                                keyBytes = target.keyBytes,
                                knownTotalCipherBytes = cipherLen
                            )
                        }
                    }
                }
            }

            ComicCoverPickerSheet(
                title = target.title,
                isEncryptedVault = target.isEncryptedVault,
                pageSourceFactory = pickerSourceFactory,
                onApplyCoverBytes = { rawBytes ->
                    val res = when (target) {
                        is ComicCoverEditTarget.LocalPublic ->
                            comicCoverStore.setCustomCover(target.comic.filePath, rawBytes).map { Unit }
                        is ComicCoverEditTarget.LocalVault ->
                            vaultRepository.updateVaultComicCover(target.comic, rawBytes).map { Unit }
                        is ComicCoverEditTarget.RemotePublic ->
                            remoteWorkerRepository.updateRemotePublicComicCover(target.file, rawBytes).map { Unit }
                        is ComicCoverEditTarget.RemoteVault ->
                            remoteWorkerRepository.updateRemoteVaultComicCover(target.comic, rawBytes).map { Unit }
                    }
                    if (res.isSuccess) {
                        Toast.makeText(context, "漫画封面已更新", Toast.LENGTH_SHORT).show()
                    }
                    res
                },
                onResetDefaultCover = {
                    val res = when (target) {
                        is ComicCoverEditTarget.LocalPublic ->
                            comicCoverStore.resetCustomCover(target.comic.filePath).map { Unit }
                        is ComicCoverEditTarget.LocalVault ->
                            vaultRepository.resetVaultComicCover(target.comic).map { Unit }
                        is ComicCoverEditTarget.RemotePublic ->
                            remoteWorkerRepository.resetRemotePublicComicCover(target.file).map { Unit }
                        is ComicCoverEditTarget.RemoteVault ->
                            remoteWorkerRepository.resetRemoteVaultComicCover(target.comic).map { Unit }
                    }
                    if (res.isSuccess) {
                        Toast.makeText(context, "已恢复默认封面（第 1 页）", Toast.LENGTH_SHORT).show()
                    }
                    res
                },
                onDismiss = {
                    (target as? ComicCoverEditTarget.RemoteVault)?.keyBytes?.fill(0)
                    coverEditTarget = null
                }
            )
        }
    }

    fun startLocalDownload(media: DetectedMedia, variant: Variant?, isPrivate: Boolean) {
        val enqueueResult = downloadManager.enqueue(
            media = media,
            overrideUrl = variant?.url,
            audioUrl = variant?.audioUrl,
            qualityLabel = variant?.displayQuality,
            isPrivate = isPrivate
        )
        val msg = when {
            enqueueResult.alreadyActive -> "该视频已在下载队列中"
            enqueueResult.errorMessage != null -> enqueueResult.errorMessage
            isPrivate -> "已开启私密加密下载（不入相册）"
            else -> "已开始下载：${media.displayTitle}"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun startRemoteDownload(media: DetectedMedia, variant: Variant?, isPrivate: Boolean) {
        if (isPrivate && (!vaultRepository.isConfigured || !vaultRepository.hasRemoteVaultPinBinding)) {
            Toast.makeText(context, "请先设置或输入一次 6 位 PIN 以绑定远端私密密钥", Toast.LENGTH_SHORT).show()
            vaultUnlockRequirePinOnly = true
            showVaultUnlockDialog = true
        } else {
            scope.launch {
                val res = remoteWorkerRepository.submitTask(
                    media = media,
                    overrideUrl = variant?.url,
                    audioUrl = variant?.audioUrl,
                    qualityLabel = variant?.displayQuality,
                    isPrivate = isPrivate,
                    vaultRepository = vaultRepository
                )
                val msg = when {
                    res.errorMessage != null -> "推送软路由失败：${res.errorMessage}"
                    res.alreadyActive -> "软路由已在下载该视频"
                    isPrivate -> "已推送至软路由私密加密下载（零明文落盘）"
                    else -> "已推送至软路由下载：${media.displayTitle}"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    if (showSnifferSheet) {
        SnifferBottomSheet(
            snifferState = snifferState,
            defaultPrivateDownload = browserState.isPrivateMode,
            onDismiss = { showSnifferSheet = false },
            onClearAll = {
                mediaRepository.clearForNewPage(browserState.activeTabId)
                Toast.makeText(context, "已清空当前标签页嗅探记录", Toast.LENGTH_SHORT).show()
            },
            onPreview = { media, variant, isPrivate, sendToRemote ->
                streamPreviewRequest = StreamPreviewRequest(
                    media = media,
                    variant = variant,
                    isPrivateDownload = isPrivate,
                    sendToRemote = sendToRemote
                )
            },
            onStartDownload = { media, variant, isPrivate ->
                startLocalDownload(media, variant, isPrivate)
            },
            remoteConfigured = remoteSettings.isConfigured,
            defaultRemoteDownload = RemoteDownloadPolicy.shouldDefaultToRemote(
                settings = remoteSettings,
                isPrivateTab = browserState.isPrivateMode
            ),
            onStartRemoteDownload = { media, variant, isPrivate ->
                startRemoteDownload(media, variant, isPrivate)
            }
        )
    }

    streamPreviewRequest?.let { req ->
        StreamPreviewDialog(
            request = req,
            okHttpClient = okHttpClient,
            onConfirmDownload = {
                if (req.sendToRemote) {
                    startRemoteDownload(req.media, req.variant, req.isPrivateDownload)
                } else {
                    startLocalDownload(req.media, req.variant, req.isPrivateDownload)
                }
                showSnifferSheet = false
            },
            onDismiss = { streamPreviewRequest = null }
        )
    }

    if (showTabSwitcher) {
        TabSwitcherSheet(
            tabs = browserState.tabs,
            tabSniffedCounts = tabSniffedCounts,
            onSelectTab = { browserController.switchToTab(it) },
            onCloseTab = { browserController.closeTab(it) },
            onNewTab = { browserController.createNewTab(switchTo = true, isPrivate = false) },
            onNewPrivateTab = { browserController.createNewTab(switchTo = true, isPrivate = true) },
            onCloseAll = { browserController.closeAllTabs() },
            onDismiss = { showTabSwitcher = false }
        )
    }

    if (showConcurrencySheet) {
        ConcurrencySettingsSheet(
            settings = settings,
            recommendation = recommendation,
            onRefreshRecommendation = { settingsStore.refreshRecommendation() },
            onToggleAuto = { settingsStore.setAutoRecommend(it) },
            onChangeM3u8 = { settingsStore.setCustomM3u8Concurrency(it) },
            onChangeMp4 = { settingsStore.setCustomMp4Threads(it) },
            onApplyRecommended = { settingsStore.applyRecommendedToCustom() },
            onDismiss = { showConcurrencySheet = false }
        )
    }

    if (showRemoteSettingsSheet) {
        RemoteSettingsSheet(
            settings = remoteSettings,
            initialHealth = remoteHealth,
            onTestConnection = { url, tok -> remoteWorkerRepository.testConnection(url, tok) },
            onSave = { enabled, url, tok, defaultRemote ->
                remoteWorkerRepository.settingsStore.save(enabled, url, tok, defaultRemote)
                if (enabled && url.isNotBlank()) {
                    remoteWorkerRepository.refreshTasksAsync()
                    remoteWorkerRepository.refreshFilesAsync()
                    Toast.makeText(context, "软路由配置已保存", Toast.LENGTH_SHORT).show()
                }
            },
            onDismiss = { showRemoteSettingsSheet = false }
        )
    }

    if (showVaultUnlockDialog) {
        VaultUnlockDialog(
            vaultRepository = vaultRepository,
            requirePinOnly = vaultUnlockRequirePinOnly,
            onUnlocked = {
                showVaultUnlockDialog = false
                vaultUnlockRequirePinOnly = false
            },
            onDismiss = {
                showVaultUnlockDialog = false
                vaultUnlockRequirePinOnly = false
            }
        )
    }

    if (showUpdateDialog) {
        UpdateDialog(
            state = updateState,
            currentVersion = appUpdateManager.currentVersionName,
            updateManager = appUpdateManager,
            onDismiss = { appUpdateManager.dismissDialog() }
        )
    }

    pendingPrompt?.let { promptReq ->
        WebPromptDialog(
            request = promptReq,
            onResolved = { browserController.clearPendingPrompt() }
        )
    }

    pendingContextMenu?.let { menuReq ->
        WebContextMenuDialog(
            request = menuReq,
            onOpenInNewTab = { url, isPrivate ->
                browserController.openUrlInNewTab(url, isPrivate)
            },
            onCopyLink = { url -> copyTextToClipboard("link", url) },
            onDismiss = { browserController.clearContextMenu() }
        )
    }

    if (showComicExtractorSheet) {
        ComicExtractorSheet(
            activeTabId = browserState.activeTabId,
            defaultPrivateDownload = browserState.isPrivateMode,
            onScanPage = {
                browserController.comicBridge.scanActivePage(browserState.currentUrl)
            },
            onStartComicDownload = { title, spec, headers, isPrivate ->
                if (isPrivate && (!vaultRepository.isConfigured || (spec.uploadToRemoteAfterPack && !vaultRepository.hasRemoteVaultPinBinding))) {
                    Toast.makeText(context, "请先设置或输入一次 6 位 PIN 以绑定私密空间密钥", Toast.LENGTH_SHORT).show()
                    vaultUnlockRequirePinOnly = spec.uploadToRemoteAfterPack
                    showVaultUnlockDialog = true
                } else {
                    val eq = downloadManager.enqueueComic(
                        title = title,
                        spec = spec,
                        headers = headers,
                        isPrivate = isPrivate
                    )
                    val msg = when {
                        eq.alreadyActive -> "该漫画已在下载队列中"
                        eq.errorMessage != null -> eq.errorMessage
                        spec.uploadToRemoteAfterPack && isPrivate ->
                            "开始 Canvas 捕获，完成后自动加密上传软路由私密空间..."
                        spec.uploadToRemoteAfterPack ->
                            "开始 Canvas 捕获，完成后自动上传至软路由..."
                        spec.mode == com.nodownload.app.comic.ComicExtractionMode.CANVAS ->
                            "开始 Canvas 捕获，请保持当前漫画页在前台..."
                        isPrivate -> "已开启私密漫画加密下载：$title"
                        else -> "已开始下载漫画：$title"
                    }
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            },
            remoteConfigured = remoteSettings.isConfigured,
            defaultRemoteDownload = RemoteDownloadPolicy.shouldDefaultToRemote(
                settings = remoteSettings,
                isPrivateTab = browserState.isPrivateMode
            ),
            onStartRemoteComicDownload = { title, spec, headers, isPrivate ->
                if (isPrivate && (!vaultRepository.isConfigured || !vaultRepository.hasRemoteVaultPinBinding)) {
                    Toast.makeText(context, "请先设置或输入一次 6 位 PIN 以绑定远端私密密钥", Toast.LENGTH_SHORT).show()
                    vaultUnlockRequirePinOnly = true
                    showVaultUnlockDialog = true
                } else {
                    scope.launch {
                        val res = remoteWorkerRepository.submitComicTask(
                            title = title,
                            spec = spec,
                            headers = headers,
                            isPrivate = isPrivate,
                            vaultRepository = vaultRepository
                        )
                        val msg = when {
                            res.errorMessage != null -> "推送软路由失败：${res.errorMessage}"
                            res.alreadyActive -> "软路由已在抓取该漫画"
                            isPrivate -> "已推送至软路由私密加密抓取（零明文落盘）"
                            else -> "已推送至软路由后台抓取漫画：$title"
                        }
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDismiss = { showComicExtractorSheet = false }
        )
    }

    playingMedia?.let { media ->
        VideoPlayerDialog(
            title = media.title,
            filePath = media.filePath,
            durationHintMs = media.durationMs,
            previewEngine = previewEngine,
            isEncryptedVault = media.isEncryptedVault,
            vaultKeyBytes = if (media.isEncryptedVault) (media.customVaultKeyBytes ?: vaultRepository.dataKey()) else null,
            vaultVideoId = media.vaultVideoId,
            remoteStreamUrl = media.remoteStreamUrl,
            remoteHeaders = media.remoteHeaders,
            okHttpClient = okHttpClient,
            isLandscape = playerLandscape,
            onToggleLandscape = { playerLandscape = !playerLandscape },
            onDismiss = {
                playerLandscape = false
                playingMedia = null
            }
        )
    }
}

@Composable
internal fun FloatingBottomNavBar(
    current: AppDestination,
    activeDownloadCount: Int,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier,
    backdropState: LiquidBackdropState? = null
) {
    val reducedMotion = rememberReducedMotion()
    val selectedIndex = current.ordinal.coerceIn(0, 2)
    val outerShape = RoundedCornerShape(999.dp)
    val pillShape = RoundedCornerShape(999.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(62.dp)
            .graphicsLayer {
                shadowElevation = 22.dp.toPx()
                shape = outerShape
                clip = false
                ambientShadowColor = ObsidianColors.Cyan.copy(alpha = 0.22f)
                spotShadowColor = Color.Black.copy(alpha = 0.85f)
            }
            .liquidRefractiveGlass(
                backdropState = backdropState,
                shape = outerShape,
                tint = Color(0x52081224),
                blurRadius = 8.dp,
                refraction = 18.dp,
                chromaticDispersion = 2.6.dp,
                borderWidth = 0.95.dp,
                cornerRadiusHint = 31.dp,
                highlightBoost = 0.86f
            )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 5.5.dp)
        ) {
            val slotWidth = maxWidth / 3
            val targetX = slotWidth * selectedIndex
            val indicatorX by animateDpAsState(
                targetValue = targetX,
                animationSpec = if (reducedMotion) {
                    tween(durationMillis = 120)
                } else {
                    spring(dampingRatio = 0.76f, stiffness = 440f)
                },
                label = "bottomNavPill"
            )
            val travelFraction = if (reducedMotion) 0f else {
                (abs((indicatorX - targetX).value) / slotWidth.value.coerceAtLeast(1f)).coerceIn(0f, 1f)
            }

            // Sliding convex liquid-glass lens droplet
            Box(
                modifier = Modifier
                    .offset(x = indicatorX)
                    .width(slotWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = 1f + travelFraction * 0.07f
                        scaleY = 1f - travelFraction * 0.04f
                    }
                    .liquidGlassSurface(
                        shape = pillShape,
                        tier = LiquidGlassTier.DROPLET,
                        tint = Color(0xC20B4572),
                        accent = ObsidianColors.Cyan,
                        borderWidth = 1.dp,
                        cornerRadiusHint = 26.dp,
                        highlightBoost = 1.02f
                    )
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NavTabItem(
                    icon = Icons.Rounded.Explore,
                    label = "浏览",
                    selected = current == AppDestination.BROWSER,
                    badgeCount = 0,
                    onClick = { onSelect(AppDestination.BROWSER) },
                    modifier = Modifier.weight(1f)
                )
                NavTabItem(
                    icon = Icons.Rounded.Download,
                    label = "下载",
                    selected = current == AppDestination.DOWNLOADS,
                    badgeCount = activeDownloadCount,
                    onClick = { onSelect(AppDestination.DOWNLOADS) },
                    modifier = Modifier.weight(1f)
                )
                NavTabItem(
                    icon = Icons.Rounded.VideoLibrary,
                    label = "视频库",
                    selected = current == AppDestination.LIBRARY,
                    badgeCount = 0,
                    onClick = { onSelect(AppDestination.LIBRARY) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun NavTabItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contentColor by animateColorAsState(
        targetValue = if (selected) Color(0xFFF8FCFF) else ObsidianColors.TextSecondary,
        animationSpec = tween(200),
        label = "navContent"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1.10f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = 520f
        ),
        label = "navIconPop"
    )
    val pillShape = RoundedCornerShape(16.dp)

    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxHeight()
            .clip(pillShape)
            .tactileClickable(pressedScale = 0.94f, haptic = true, onClick = onClick)
            .padding(horizontal = 8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                }
        )
        Text(
            text = label,
            color = contentColor,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(start = 6.dp)
        )
        if (badgeCount > 0) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                modifier = Modifier
                    .padding(start = 5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) Color(0x4A03192C) else ObsidianColors.Cyan.copy(alpha = 0.18f))
                    .padding(horizontal = 5.5.dp, vertical = 1.dp)
            ) {
                ObsidianStatusDot(color = if (selected) Color(0xFF7DD3FC) else ObsidianColors.Cyan, pulsing = true, size = 5.dp)
                AnimatedCounterText(
                    count = badgeCount,
                    style = ObsidianType.TelemetrySmall,
                    color = if (selected) Color.White else ObsidianColors.Cyan,
                    fontSize = 10.sp
                )
            }
        }
    }
}
