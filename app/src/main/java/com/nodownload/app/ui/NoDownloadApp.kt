package com.nodownload.app.ui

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.nodownload.app.browser.BrowserController
import com.nodownload.app.download.DownloadManager
import com.nodownload.app.download.DownloadSettingsStore
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.ui.theme.ObsidianColors
import java.io.File

enum class AppDestination {
    BROWSER,
    DOWNLOADS,
    LIBRARY
}

@Composable
fun NoDownloadApp(
    browserController: BrowserController,
    mediaRepository: MediaRepository,
    downloadManager: DownloadManager,
    settingsStore: DownloadSettingsStore,
    thumbnailCache: VideoThumbnailCache
) {
    val context = LocalContext.current
    val browserState by browserController.uiState.collectAsState()
    val snifferState by mediaRepository.state.collectAsState()
    val tabSniffedCounts by mediaRepository.tabSniffedCounts.collectAsState()
    val tasks by downloadManager.tasks.collectAsState()
    val library by downloadManager.library.collectAsState()
    val settings by settingsStore.settings.collectAsState()
    val recommendation by settingsStore.recommendation.collectAsState()

    var destination by remember { mutableStateOf(AppDestination.BROWSER) }
    var showSnifferSheet by remember { mutableStateOf(false) }
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showConcurrencySheet by remember { mutableStateOf(false) }
    var playingVideo by remember { mutableStateOf<Pair<String, String>?>(null) }
    var lastPlayed by remember { mutableStateOf<LibraryVideo?>(null) }

    val activeDownloadCount = remember(tasks) { tasks.count { it.isActive } }
    val concurrencyLabel = remember(settings, recommendation) {
        val m3u8 = if (settings.autoRecommend) recommendation.m3u8Concurrency else settings.customM3u8Concurrency
        val mp4 = if (settings.autoRecommend) recommendation.mp4Threads else settings.customMp4Threads
        val mode = if (settings.autoRecommend) "智能推荐" else "自定义"
        "$mode · M3U8 $m3u8 / MP4 $mp4"
    }

    BackHandler(enabled = destination != AppDestination.BROWSER || browserState.canGoBack) {
        if (destination != AppDestination.BROWSER) {
            destination = AppDestination.BROWSER
        } else if (browserState.canGoBack) {
            browserController.goBack()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        when (destination) {
            AppDestination.BROWSER -> {
                BrowserScreen(
                    controller = browserController,
                    browserState = browserState,
                    snifferState = snifferState,
                    activeDownloadCount = activeDownloadCount,
                    onOpenSnifferSheet = { showSnifferSheet = true },
                    onOpenTabSwitcher = { showTabSwitcher = true },
                    onOpenDownloads = { destination = AppDestination.DOWNLOADS },
                    onOpenLibrary = {
                        downloadManager.refreshLibrary()
                        destination = AppDestination.LIBRARY
                    }
                )
            }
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
                        playingVideo = title to path
                    }
                )
            }
            AppDestination.LIBRARY -> {
                LibraryScreen(
                    videos = library,
                    thumbnailCache = thumbnailCache,
                    lastPlayedVideo = lastPlayed,
                    onPlay = { video ->
                        lastPlayed = video
                        playingVideo = video.title to video.filePath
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
                    onDelete = { downloadManager.deleteLibraryVideo(it) }
                )
            }
        }

        // Bottom App Navigation shown on Downloads & Library screens (Browser has its own omnibox dock)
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

    if (showSnifferSheet) {
        SnifferBottomSheet(
            snifferState = snifferState,
            onDismiss = { showSnifferSheet = false },
            onStartDownload = { media, variant ->
                downloadManager.enqueue(
                    media = media,
                    overrideUrl = variant?.url,
                    audioUrl = variant?.audioUrl,
                    qualityLabel = variant?.displayQuality
                )
                Toast.makeText(
                    context,
                    "已开始下载：${media.displayTitle}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        )
    }

    if (showTabSwitcher) {
        TabSwitcherSheet(
            tabs = browserState.tabs,
            tabSniffedCounts = tabSniffedCounts,
            onSelectTab = { browserController.switchToTab(it) },
            onCloseTab = { browserController.closeTab(it) },
            onNewTab = { browserController.createNewTab(switchTo = true) },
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

    playingVideo?.let { (title, path) ->
        VideoPlayerDialog(
            title = title,
            filePath = path,
            onDismiss = { playingVideo = null }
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
