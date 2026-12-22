package com.nodownload.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.nodownload.app.download.DownloadManager
import com.nodownload.app.download.DownloadSettingsStore
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.update.AppUpdateManager
import com.nodownload.app.update.UpdateUiState
import com.nodownload.app.vault.VaultMode
import com.nodownload.app.vault.VaultRepository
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
    val vaultVideoId: String? = null
)

@Composable
fun NoDownloadApp(
    browserController: BrowserController,
    mediaRepository: MediaRepository,
    downloadManager: DownloadManager,
    settingsStore: DownloadSettingsStore,
    thumbnailCache: VideoThumbnailCache,
    previewEngine: VideoFramePreviewEngine,
    vaultRepository: VaultRepository,
    appUpdateManager: AppUpdateManager,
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
    val settings by settingsStore.settings.collectAsState()
    val recommendation by settingsStore.recommendation.collectAsState()
    val vaultMode by vaultRepository.mode.collectAsState()
    val vaultVideos by vaultRepository.videos.collectAsState()
    val updateState by appUpdateManager.state.collectAsState()
    val availableRelease by appUpdateManager.availableRelease.collectAsState()
    val showUpdateDialog by appUpdateManager.dialogVisible.collectAsState()

    var destination by remember { mutableStateOf(AppDestination.BROWSER) }
    var showSnifferSheet by remember { mutableStateOf(false) }
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showConcurrencySheet by remember { mutableStateOf(false) }
    var showVaultUnlockDialog by remember { mutableStateOf(false) }
    var streamPreviewRequest by remember { mutableStateOf<StreamPreviewRequest?>(null) }
    var playingMedia by remember { mutableStateOf<PlayingMedia?>(null) }
    var playerLandscape by remember { mutableStateOf(false) }
    var lastPlayed by remember { mutableStateOf<LibraryVideo?>(null) }

    val isVaultUnlocked = vaultMode != VaultMode.LOCKED

    // Enable FLAG_SECURE (block screenshots/Recents preview) whenever in Vault, Private Browsing, or playing encrypted video
    val needSecureFlag = isVaultUnlocked ||
        showVaultUnlockDialog ||
        browserState.isPrivateMode ||
        playingMedia?.isEncryptedVault == true

    val needKeepScreenOn = browserState.isWebFullscreen || playingMedia != null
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
                previewEngine.clearVaultMemoryCache()
                vaultRepository.lock()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeDownloadCount = remember(tasks) { tasks.count { it.isActive } }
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

    Box(modifier = Modifier.fillMaxSize()) {
        if (isVaultUnlocked) {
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
                    previewEngine.clearVaultMemoryCache()
                    vaultRepository.lock()
                }
            )
        } else {
            // Keep BrowserScreen mounted at all times so switching Browser <-> Downloads <-> Library
            // never destroys/recreates GeckoView or drops page paint state.
            BrowserScreen(
                controller = browserController,
                browserState = browserState,
                history = browserHistory,
                snifferState = snifferState,
                isForeground = destination == AppDestination.BROWSER,
                activeDownloadCount = activeDownloadCount,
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
                onOpenTabSwitcher = { showTabSwitcher = true },
                onOpenDownloads = { destination = AppDestination.DOWNLOADS },
                onOpenLibrary = {
                    downloadManager.refreshLibrary()
                    destination = AppDestination.LIBRARY
                }
            )

            when (destination) {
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
                            val title = tasks.firstOrNull { it.outputFilePath == path }?.title ?: "离线视频"
                            playingMedia = PlayingMedia(title = title, filePath = path)
                        }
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
                        onOpenVaultStealth = { showVaultUnlockDialog = true }
                    )
                }
            }

            if (destination != AppDestination.BROWSER) {
                FloatingBottomNavBar(
                    current = destination,
                    activeDownloadCount = activeDownloadCount,
                    onSelect = { target ->
                        if (target == AppDestination.LIBRARY) downloadManager.refreshLibrary()
                        destination = target
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                )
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
            onPreview = { media, variant, isPrivate ->
                streamPreviewRequest = StreamPreviewRequest(
                    media = media,
                    variant = variant,
                    isPrivateDownload = isPrivate
                )
            },
            onStartDownload = { media, variant, isPrivate ->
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
        )
    }

    streamPreviewRequest?.let { req ->
        StreamPreviewDialog(
            request = req,
            okHttpClient = okHttpClient,
            onConfirmDownload = {
                val enqueueResult = downloadManager.enqueue(
                    media = req.media,
                    overrideUrl = req.variant?.url,
                    audioUrl = req.variant?.audioUrl,
                    qualityLabel = req.variant?.displayQuality,
                    isPrivate = req.isPrivateDownload
                )
                val msg = when {
                    enqueueResult.alreadyActive -> "该视频已在下载队列中"
                    enqueueResult.errorMessage != null -> enqueueResult.errorMessage
                    req.isPrivateDownload -> "已开启私密加密下载（不入相册）"
                    else -> "已开始下载：${req.media.displayTitle}"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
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

    if (showVaultUnlockDialog) {
        VaultUnlockDialog(
            vaultRepository = vaultRepository,
            onUnlocked = { showVaultUnlockDialog = false },
            onDismiss = { showVaultUnlockDialog = false }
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

    playingMedia?.let { media ->
        VideoPlayerDialog(
            title = media.title,
            filePath = media.filePath,
            durationHintMs = media.durationMs,
            previewEngine = previewEngine,
            isEncryptedVault = media.isEncryptedVault,
            vaultKeyBytes = if (media.isEncryptedVault) vaultRepository.dataKey() else null,
            vaultVideoId = media.vaultVideoId,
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
private fun FloatingBottomNavBar(
    current: AppDestination,
    activeDownloadCount: Int,
    onSelect: (AppDestination) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ObsidianColors.ElevatedCard.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, ObsidianColors.BorderBright),
        shadowElevation = 14.dp,
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            NavTabItem(
                icon = Icons.Rounded.Explore,
                label = "浏览",
                selected = current == AppDestination.BROWSER,
                onClick = { onSelect(AppDestination.BROWSER) }
            )
            NavTabItem(
                icon = Icons.Rounded.Download,
                label = if (activeDownloadCount > 0) "下载中 ($activeDownloadCount)" else "下载中",
                selected = current == AppDestination.DOWNLOADS,
                onClick = { onSelect(AppDestination.DOWNLOADS) }
            )
            NavTabItem(
                icon = Icons.Rounded.VideoLibrary,
                label = "视频库",
                selected = current == AppDestination.LIBRARY,
                onClick = { onSelect(AppDestination.LIBRARY) }
            )
        }
    }
}

@Composable
private fun NavTabItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val color = if (selected) ObsidianColors.Cyan else ObsidianColors.TextMuted
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = color,
            modifier = Modifier.size(19.dp)
        )
        Text(
            text = label,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
