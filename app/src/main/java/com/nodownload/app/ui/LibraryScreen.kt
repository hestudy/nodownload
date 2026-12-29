package com.nodownload.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.SpriteSheet
import com.nodownload.app.download.SpriteTileMath
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.remote.RemoteComicTransferProgress
import com.nodownload.app.remote.RemoteFile
import com.nodownload.app.ui.components.LiquidAtmosphereMode
import com.nodownload.app.ui.components.LiquidGlassBackdrop
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.LocalLiquidBackdropState
import com.nodownload.app.ui.components.ObserveBackdropGridScroll
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianConfirmDialog
import com.nodownload.app.ui.components.ObsidianEmptyState
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.ObsidianSegmentedControl
import com.nodownload.app.ui.components.liquidBackdropSource
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.liquidRefractiveGlass
import com.nodownload.app.ui.components.rememberLiquidBackdropState
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.components.tactileCombinedClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import com.nodownload.app.vault.VaultCryptoTaskProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

private val CoverGradients = listOf(
    Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF0E7490))),
    Brush.linearGradient(listOf(Color(0xFF4C1D95), Color(0xFF9D174D))),
    Brush.linearGradient(listOf(Color(0xFF064E3B), Color(0xFF0F766E))),
    Brush.linearGradient(listOf(Color(0xFF78350F), Color(0xFFC2410C)))
)

internal enum class LibrarySortOption(val label: String) {
    NEWEST("最新"),
    LARGEST("最大"),
    LONGEST("最长"),
    TITLE("名称")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    videos: List<LibraryVideo>,
    thumbnailCache: VideoThumbnailCache,
    previewEngine: VideoFramePreviewEngine,
    lastPlayedVideo: LibraryVideo?,
    onPlay: (LibraryVideo) -> Unit,
    onHideToVault: (LibraryVideo) -> Unit,
    onShare: (LibraryVideo) -> Unit,
    onDelete: (LibraryVideo) -> Unit,
    onOpenVaultStealth: () -> Unit,
    onNavigateToBrowser: (() -> Unit)? = null,
    comics: List<LibraryComic> = emptyList(),
    comicCoverRevision: Long = 0L,
    comicCoverLoader: (suspend (LibraryComic) -> Bitmap?)? = null,
    onOpenComic: ((LibraryComic) -> Unit)? = null,
    onChangeComicCover: ((LibraryComic) -> Unit)? = null,
    onHideComicToVault: ((LibraryComic) -> Unit)? = null,
    onPushComicToRemote: ((LibraryComic) -> Unit)? = null,
    onPushComicToRemoteVault: ((LibraryComic) -> Unit)? = null,
    onShareComic: ((LibraryComic) -> Unit)? = null,
    onDeleteComic: ((LibraryComic) -> Unit)? = null,
    remoteConfigured: Boolean = false,
    remoteFiles: List<RemoteFile> = emptyList(),
    remoteCoverRevision: Long = 0L,
    remoteCoverLoader: (suspend (RemoteFile) -> Bitmap?)? = null,
    onChangeRemoteComicCover: ((RemoteFile) -> Unit)? = null,
    remoteError: String? = null,
    remoteFreeBytes: Long? = null,
    localCryptoTasks: List<VaultCryptoTaskProgress> = emptyList(),
    remoteCryptoTasks: List<VaultCryptoTaskProgress> = emptyList(),
    comicTransferTasks: List<RemoteComicTransferProgress> = emptyList(),
    onCancelComicTransfer: ((String) -> Unit)? = null,
    okHttpClient: OkHttpClient? = null,
    remoteStreamUrlProvider: ((RemoteFile) -> String)? = null,
    remoteHeadersProvider: (() -> Map<String, String>)? = null,
    onOpenRemoteSettings: (() -> Unit)? = null,
    onRefreshRemoteFiles: (() -> Unit)? = null,
    onPlayRemote: ((RemoteFile) -> Unit)? = null,
    onPullRemoteToLocal: ((RemoteFile, Boolean) -> Unit)? = null,
    onHideRemoteToRemoteVault: ((RemoteFile) -> Unit)? = null,
    onDeleteRemoteFile: ((RemoteFile) -> Unit)? = null
) {
    val totalBytes = remember(videos) { videos.sumOf { it.sizeBytes } }
    val comicTotalBytes = remember(comics) { comics.sumOf { it.sizeBytes } }
    val remoteTotalBytes = remember(remoteFiles) { remoteFiles.sumOf { it.sizeBytes } }
    val localCryptoById = remember(localCryptoTasks) { localCryptoTasks.associateBy { it.id } }
    val remoteCryptoById = remember(remoteCryptoTasks) { remoteCryptoTasks.associateBy { it.id } }
    val comicTransferById = remember(comicTransferTasks) { comicTransferTasks.associateBy { it.id } }
    var tapCount by remember { mutableIntStateOf(0) }
    var lastTapMs by remember { mutableLongStateOf(0L) }
    var libraryTab by remember { mutableIntStateOf(0) } // 0=视频, 1=漫画, 2=软路由库
    var previewingVideoId by remember { mutableStateOf<String?>(null) }
    var previewingRemoteFileId by remember { mutableStateOf<String?>(null) }
    var sortOption by remember { mutableStateOf(LibrarySortOption.NEWEST) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var pendingDeleteVideo by remember { mutableStateOf<LibraryVideo?>(null) }
    var pendingDeleteComic by remember { mutableStateOf<LibraryComic?>(null) }
    var pendingDeleteRemoteFile by remember { mutableStateOf<RemoteFile?>(null) }

    LaunchedEffect(libraryTab) {
        previewingVideoId = null
        previewingRemoteFileId = null
    }

    LaunchedEffect(remoteConfigured) {
        if (!remoteConfigured && libraryTab == 2) libraryTab = 0
    }
    LaunchedEffect(libraryTab, remoteConfigured) {
        if (remoteConfigured && libraryTab == 2) {
            onRefreshRemoteFiles?.invoke()
        }
    }

    val displayedComics = remember(comics, sortOption, searchQuery) {
        val filtered = if (searchQuery.isBlank()) {
            comics
        } else {
            val q = searchQuery.trim().lowercase()
            comics.filter { it.title.lowercase().contains(q) }
        }
        when (sortOption) {
            LibrarySortOption.NEWEST -> filtered.sortedByDescending { it.addedAt }
            LibrarySortOption.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
            LibrarySortOption.LONGEST -> filtered.sortedByDescending { it.pageCount }
            LibrarySortOption.TITLE -> filtered.sortedBy { it.title.lowercase() }
        }
    }

    val displayedRemoteFiles = remember(remoteFiles, sortOption, searchQuery) {
        val filtered = if (searchQuery.isBlank()) {
            remoteFiles
        } else {
            val q = searchQuery.trim().lowercase()
            remoteFiles.filter { it.title.lowercase().contains(q) }
        }
        when (sortOption) {
            LibrarySortOption.NEWEST -> filtered.sortedByDescending { it.addedAt }
            LibrarySortOption.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
            LibrarySortOption.LONGEST -> filtered.sortedByDescending { it.durationMs }
            LibrarySortOption.TITLE -> filtered.sortedBy { it.title.lowercase() }
        }
    }

    val displayedVideos = remember(videos, sortOption, searchQuery) {
        val filtered = if (searchQuery.isBlank()) {
            videos
        } else {
            val q = searchQuery.trim().lowercase()
            videos.filter { it.title.lowercase().contains(q) }
        }
        when (sortOption) {
            LibrarySortOption.NEWEST -> filtered.sortedByDescending { it.addedAt }
            LibrarySortOption.LARGEST -> filtered.sortedByDescending { it.sizeBytes }
            LibrarySortOption.LONGEST -> filtered.sortedByDescending { it.durationMs }
            LibrarySortOption.TITLE -> filtered.sortedBy { it.title.lowercase() }
        }
    }

    val navBackdrop = LocalLiquidBackdropState.current
    val miniPlayerBackdrop = rememberLiquidBackdropState()
    val localGridState = rememberLazyGridState()
    val remoteGridState = rememberLazyGridState()
    ObserveBackdropGridScroll(localGridState, miniPlayerBackdrop)
    ObserveBackdropGridScroll(localGridState, navBackdrop)
    ObserveBackdropGridScroll(remoteGridState, miniPlayerBackdrop)
    ObserveBackdropGridScroll(remoteGridState, navBackdrop)
    LaunchedEffect(libraryTab, displayedVideos.size, displayedRemoteFiles.size, sortOption, searchQuery) {
        miniPlayerBackdrop.invalidate()
        navBackdrop?.invalidate()
    }

    val resumeItem = if (libraryTab == 0) (lastPlayedVideo ?: videos.firstOrNull()) else null

    Box(modifier = Modifier.fillMaxSize()) {
    LiquidGlassBackdrop(
        mode = LiquidAtmosphereMode.STANDARD,
        modifier = Modifier
            .fillMaxSize()
            .liquidBackdropSource(miniPlayerBackdrop)
    ) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Stealth vault trigger: long-press title OR tap 5 times quickly
            Text(
                text = "离线视频库",
                style = ObsidianType.ScreenTitle,
                modifier = Modifier.combinedClickable(
                    onClick = {
                        val now = System.currentTimeMillis()
                        tapCount = if (now - lastTapMs <= 1200L) tapCount + 1 else 1
                        lastTapMs = now
                        if (tapCount >= 5) {
                            tapCount = 0
                            onOpenVaultStealth()
                        }
                    },
                    onLongClick = {
                        tapCount = 0
                        onOpenVaultStealth()
                    }
                )
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (videos.isNotEmpty() || comics.isNotEmpty()) {
                    ObsidianIconButton(
                        icon = if (searchVisible) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = if (searchVisible) "关闭搜索" else "搜索视频",
                        size = 34.dp,
                        iconSize = 17.dp,
                        tint = if (searchVisible) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                        containerColor = ObsidianColors.ElevatedCard,
                        borderColor = if (searchVisible) ObsidianColors.Cyan.copy(alpha = 0.4f) else ObsidianColors.BorderHairline,
                        onClick = {
                            if (searchVisible) {
                                searchQuery = ""
                                searchVisible = false
                            } else {
                                searchVisible = true
                            }
                        }
                    )
                }

                // Functional Liquid Glass Sort Menu Pill
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .height(35.dp)
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(999.dp),
                                tier = LiquidGlassTier.DROPLET,
                                tint = ObsidianColors.GlassDropletBody,
                                borderWidth = 1.dp,
                                cornerRadiusHint = 18.dp
                            )
                            .tactileClickable(pressedScale = 0.95f) { sortMenuExpanded = true }
                            .padding(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Sort,
                            contentDescription = "排序方式",
                            tint = ObsidianColors.Cyan,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "排序：${sortOption.label}",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ObsidianColors.TextPrimary
                        )
                    }

                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                        shape = RoundedCornerShape(14.dp),
                        containerColor = ObsidianColors.SheetSurface,
                        border = BorderStroke(1.dp, ObsidianColors.BorderBright)
                    ) {
                        LibrarySortOption.entries.forEach { opt ->
                            val isSelected = opt == sortOption
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = when (opt) {
                                            LibrarySortOption.NEWEST -> "最新添加"
                                            LibrarySortOption.LARGEST -> "体积从大到小"
                                            LibrarySortOption.LONGEST -> "时长从长到短"
                                            LibrarySortOption.TITLE -> "按标题名称"
                                        },
                                        color = if (isSelected) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                trailingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = ObsidianColors.Cyan,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                onClick = {
                                    sortOption = opt
                                    sortMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        }

        // Videos / Comics / optional Remote Router segmented switch
        val segmentItems = buildList {
            add("本机视频 (${videos.size})")
            add("离线漫画 (${comics.size})")
            if (remoteConfigured) add("软路由库 (${remoteFiles.size})")
        }
        ObsidianSegmentedControl(
            items = segmentItems,
            selectedIndex = libraryTab.coerceIn(0, segmentItems.lastIndex),
            onSelect = { libraryTab = it }
        )
        Spacer(Modifier.height(10.dp))

        // Expandable Search Field
        AnimatedVisibility(
            visible = searchVisible,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .height(42.dp)
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        tier = LiquidGlassTier.ELEVATED,
                        tint = ObsidianColors.GlassElevatedBody,
                        accent = ObsidianColors.Cyan,
                        borderWidth = 1.dp,
                        cornerRadiusHint = 21.dp
                    )
                    .padding(horizontal = 14.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = ObsidianColors.Cyan,
                    modifier = Modifier.size(16.dp)
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (searchQuery.isEmpty()) {
                        Text("按视频标题筛选...", color = ObsidianColors.TextMuted, fontSize = 13.sp)
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = ObsidianColors.TextPrimary, fontSize = 13.sp),
                        cursorBrush = SolidColor(ObsidianColors.Cyan),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "清除搜索",
                        tint = ObsidianColors.TextMuted,
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { searchQuery = "" }
                    )
                }
            }
        }

        if (remoteConfigured && libraryTab == 2) {
            // Remote Router Library Summary Bar (Liquid Glass)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(20.dp),
                        tier = LiquidGlassTier.CARD,
                        tint = ObsidianColors.Emerald.copy(alpha = 0.14f),
                        accent = ObsidianColors.Emerald,
                        borderWidth = 1.1.dp,
                        cornerRadiusHint = 20.dp
                    )
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianColors.Emerald.copy(alpha = 0.18f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Router,
                            contentDescription = null,
                            tint = ObsidianColors.Emerald,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${remoteFiles.size} 项远端资源 · ${Formatters.formatBytes(remoteTotalBytes)}",
                            style = ObsidianType.Telemetry,
                            fontSize = 13.5.sp
                        )
                        Text(
                            text = when {
                                !remoteError.isNullOrBlank() -> remoteError
                                remoteFreeBytes != null && remoteFreeBytes > 0L ->
                                    "软路由剩余 ${Formatters.formatBytes(remoteFreeBytes)} · 点击串流 · 长按播放实时帧"
                                else -> "经 Mesh 远程串流播放 · 长按卡片播放实时帧"
                            },
                            fontSize = 11.sp,
                            color = if (!remoteError.isNullOrBlank()) ObsidianColors.Danger else ObsidianColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (onRefreshRemoteFiles != null) {
                        ObsidianIconButton(
                            icon = Icons.Rounded.Refresh,
                            contentDescription = "刷新远端库",
                            size = 32.dp,
                            iconSize = 16.dp,
                            tint = ObsidianColors.Emerald,
                            onClick = onRefreshRemoteFiles
                        )
                    }
                    if (onOpenRemoteSettings != null) {
                        ObsidianIconButton(
                            icon = Icons.Rounded.Router,
                            contentDescription = "软路由设置",
                            size = 32.dp,
                            iconSize = 16.dp,
                            tint = ObsidianColors.TextSecondary,
                            onClick = onOpenRemoteSettings
                        )
                    }
                }
            }

            if (remoteCryptoTasks.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                VaultCryptoProgressList(tasks = remoteCryptoTasks)
            }

            if (comicTransferTasks.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                ComicTransferProgressList(
                    tasks = comicTransferTasks,
                    onCancel = onCancelComicTransfer
                )
            }

            Spacer(Modifier.height(14.dp))

            if (displayedRemoteFiles.isEmpty()) {
                ObsidianEmptyState(
                    icon = Icons.Rounded.Router,
                    title = if (searchQuery.isNotBlank()) "未找到匹配的远端视频" else "软路由视频库为空",
                    subtitle = if (!remoteError.isNullOrBlank()) {
                        remoteError
                    } else {
                        "在嗅探弹窗中选择「推给软路由」完成下载后，视频会出现在这里并支持经 Mesh 直接播放"
                    },
                    accent = ObsidianColors.Emerald,
                    actionLabel = if (onRefreshRemoteFiles != null) "重新加载" else null,
                    onAction = onRefreshRemoteFiles,
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = 82.dp)
                )
            } else {
                LazyVerticalGrid(
                    state = remoteGridState,
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                    contentPadding = PaddingValues(bottom = 112.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    itemsIndexed(displayedRemoteFiles, key = { _, f -> f.id }) { idx, file ->
                        RemoteLibraryCard(
                            file = file,
                            previewEngine = previewEngine,
                            okHttpClient = okHttpClient,
                            streamUrl = remoteStreamUrlProvider?.invoke(file),
                            headers = remoteHeadersProvider?.invoke().orEmpty(),
                            coverRevision = remoteCoverRevision,
                            coverLoader = remoteCoverLoader,
                            cryptoProgress = remoteCryptoById[file.id],
                            transferProgress = comicTransferById[file.id],
                            isPreviewing = previewingRemoteFileId == file.id,
                            onTogglePreview = {
                                previewingRemoteFileId = if (previewingRemoteFileId == file.id) null else file.id
                            },
                            coverBrush = CoverGradients[idx % CoverGradients.size],
                            onPlay = {
                                previewingRemoteFileId = null
                                onPlayRemote?.invoke(file)
                            },
                            onChangeCover = if (file.isComic && onChangeRemoteComicCover != null) {
                                { onChangeRemoteComicCover(file) }
                            } else null,
                            onPullToGallery = { onPullRemoteToLocal?.invoke(file, false) },
                            onPullToVault = { onPullRemoteToLocal?.invoke(file, true) },
                            onHideToRemoteVault = onHideRemoteToRemoteVault?.let { cb -> { cb(file) } },
                            onRequestDelete = { pendingDeleteRemoteFile = file },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        } else if (libraryTab == 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(20.dp),
                        tier = LiquidGlassTier.CARD,
                        tint = ObsidianColors.Violet.copy(alpha = 0.14f),
                        accent = ObsidianColors.VioletSoft,
                        borderWidth = 1.1.dp,
                        cornerRadiusHint = 20.dp
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianColors.Violet.copy(alpha = 0.18f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoStories,
                            contentDescription = null,
                            tint = ObsidianColors.VioletSoft,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${comics.size} 本离线漫画 · ${Formatters.formatBytes(comicTotalBytes)}",
                            style = ObsidianType.Telemetry,
                            fontSize = 14.sp
                        )
                        Text(
                            text = "Downloads/noDownload/ · 标准 CBZ · 点击立即阅读",
                            fontSize = 11.sp,
                            color = ObsidianColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                ObsidianBadge(text = "CBZ", color = ObsidianColors.VioletSoft)
            }

            if (comicTransferTasks.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                ComicTransferProgressList(
                    tasks = comicTransferTasks,
                    onCancel = onCancelComicTransfer
                )
            }

            Spacer(Modifier.height(14.dp))

            if (displayedComics.isEmpty()) {
                ObsidianEmptyState(
                    icon = Icons.Rounded.AutoStories,
                    title = if (searchQuery.isNotBlank()) "未找到匹配漫画" else "离线漫画库还是空的",
                    subtitle = if (searchQuery.isNotBlank()) {
                        "没有标题包含「$searchQuery」的漫画"
                    } else {
                        "打开漫画网站后，点击底栏书本图标即可按条漫直采、Canvas 还原或画廊逐页打包 CBZ"
                    },
                    accent = ObsidianColors.VioletSoft,
                    actionLabel = when {
                        searchQuery.isNotBlank() -> "清除筛选"
                        onNavigateToBrowser != null -> "去浏览并抓取漫画"
                        else -> null
                    },
                    onAction = {
                        if (searchQuery.isNotBlank()) searchQuery = "" else onNavigateToBrowser?.invoke()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = 82.dp)
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                    contentPadding = PaddingValues(bottom = 112.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    itemsIndexed(displayedComics, key = { _, c -> c.id }) { idx, comic ->
                        LibraryComicCard(
                            comic = comic,
                            coverBrush = CoverGradients[idx % CoverGradients.size],
                            coverRevision = comicCoverRevision,
                            coverLoader = comicCoverLoader,
                            transferProgress = comicTransferById[comic.id],
                            onOpen = { onOpenComic?.invoke(comic) },
                            onChangeCover = onChangeComicCover?.let { cb -> { cb(comic) } },
                            onHideToVault = onHideComicToVault?.let { cb -> { cb(comic) } },
                            onPushToRemote = if (remoteConfigured && onPushComicToRemote != null) {
                                { onPushComicToRemote(comic) }
                            } else null,
                            onPushToRemoteVault = if (remoteConfigured && onPushComicToRemoteVault != null) {
                                { onPushComicToRemoteVault(comic) }
                            } else null,
                            onShare = onShareComic?.let { cb -> { cb(comic) } },
                            onRequestDelete = { pendingDeleteComic = comic },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        } else {
        // Storage Summary Telemetry Card (Liquid Glass)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassSurface(
                    shape = RoundedCornerShape(20.dp),
                    tier = LiquidGlassTier.CARD,
                    tint = Color(0x88112438),
                    accent = ObsidianColors.Cyan,
                    borderWidth = 1.1.dp,
                    cornerRadiusHint = 20.dp
                )
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianColors.Cyan.copy(alpha = 0.16f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FolderSpecial,
                        contentDescription = null,
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "${videos.size} 个视频 · ${Formatters.formatBytes(totalBytes)}",
                        style = ObsidianType.Telemetry,
                        fontSize = 14.sp
                    )
                    Text(
                        text = "Movies/noDownload/ · 长按卡片播放实时帧",
                        fontSize = 11.sp,
                        color = ObsidianColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            ObsidianBadge(text = "已同步相册", color = ObsidianColors.Emerald, icon = Icons.Rounded.Check)
        }

        if (localCryptoTasks.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            VaultCryptoProgressList(tasks = localCryptoTasks)
        }

        Spacer(Modifier.height(14.dp))

        if (displayedVideos.isEmpty()) {
            ObsidianEmptyState(
                icon = if (searchQuery.isNotBlank()) Icons.Rounded.Search else Icons.Rounded.VideoLibrary,
                title = if (searchQuery.isNotBlank()) "未找到匹配视频" else "离线视频库还是空的",
                subtitle = if (searchQuery.isNotBlank()) {
                    "没有标题包含「$searchQuery」的视频，请尝试其他关键词"
                } else {
                    "下载完成的 MP4 视频会自动归档到这里并同步至系统相册，支持 24 帧故事板与长按巡览"
                },
                accent = ObsidianColors.Cyan,
                actionLabel = when {
                    searchQuery.isNotBlank() -> "清除筛选"
                    onNavigateToBrowser != null -> "去浏览并下载视频"
                    else -> null
                },
                onAction = {
                    if (searchQuery.isNotBlank()) searchQuery = "" else onNavigateToBrowser?.invoke()
                },
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyVerticalGrid(
                state = localGridState,
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                verticalArrangement = Arrangement.spacedBy(11.dp),
                contentPadding = PaddingValues(bottom = if (resumeItem != null) 168.dp else 112.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(displayedVideos, key = { _, v -> v.id }) { idx, video ->
                    LibraryVideoCard(
                        video = video,
                        thumbnailCache = thumbnailCache,
                        previewEngine = previewEngine,
                        cryptoProgress = localCryptoById[video.id],
                        isPreviewing = previewingVideoId == video.id,
                        onTogglePreview = {
                            previewingVideoId = if (previewingVideoId == video.id) null else video.id
                        },
                        onPlay = {
                            previewingVideoId = null
                            onPlay(video)
                        },
                        onHideToVault = { onHideToVault(video) },
                        onShare = { onShare(video) },
                        onRequestDelete = { pendingDeleteVideo = video },
                        coverBrush = CoverGradients[idx % CoverGradients.size],
                        modifier = Modifier.animateItem()
                    )
                }
            }
        }
        }
    }
    }

    // Floating Liquid-Glass Mini-Player Resume Bar (refracts live video thumbnails scrolling beneath it)
    if (resumeItem != null) {
        val miniThumb by produceState<Bitmap?>(initialValue = null, resumeItem.filePath) {
            value = thumbnailCache.getOrExtract(resumeItem.filePath, resumeItem.durationMs)
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 86.dp)
                .liquidRefractiveGlass(
                    backdropState = miniPlayerBackdrop,
                    shape = RoundedCornerShape(22.dp),
                    tint = Color(0x62081224),
                    blurRadius = 8.dp,
                    refraction = 14.dp,
                    chromaticDispersion = 2.0.dp,
                    borderWidth = 0.85.dp,
                    cornerRadiusHint = 22.dp,
                    highlightBoost = 0.74f
                )
                .tactileClickable(pressedScale = 0.985f) { onPlay(resumeItem) }
                .padding(horizontal = 10.dp, vertical = 9.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(width = 56.dp, height = 38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ObsidianColors.PrimaryGradient)
            ) {
                if (miniThumb != null) {
                    Image(
                        bitmap = miniThumb!!.asImageBitmap(),
                        contentDescription = resumeItem.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Movie,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.90f),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = resumeItem.title,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "继续播放 · ${Formatters.formatDurationSeconds(resumeItem.durationMs / 1000L)}",
                    style = ObsidianType.TelemetrySmall,
                    color = ObsidianColors.Cyan,
                    fontSize = 11.sp
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .liquidGlassSurface(
                        shape = CircleShape,
                        tier = LiquidGlassTier.DROPLET,
                        tint = ObsidianColors.Cyan.copy(alpha = 0.22f),
                        accent = ObsidianColors.Cyan,
                        borderWidth = 1.dp,
                        cornerRadiusHint = 19.dp
                    )
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放",
                    tint = ObsidianColors.Cyan,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
    }

    pendingDeleteVideo?.let { target ->
        ObsidianConfirmDialog(
            title = "删除离线视频？",
            message = "将彻底删除「${target.title}」(${Formatters.formatBytes(target.sizeBytes)}) 及其相册副本，此操作不可撤销。",
            confirmText = "确认删除",
            onConfirm = { onDelete(target) },
            onDismiss = { pendingDeleteVideo = null }
        )
    }

    pendingDeleteRemoteFile?.let { target ->
        ObsidianConfirmDialog(
            title = "删除软路由视频？",
            message = "将从软路由外接硬盘永久删除「${target.title}」(${Formatters.formatBytes(target.sizeBytes)})，此操作不可撤销。",
            confirmText = "确认删除",
            onConfirm = { onDeleteRemoteFile?.invoke(target) },
            onDismiss = { pendingDeleteRemoteFile = null }
        )
    }

    pendingDeleteComic?.let { target ->
        ObsidianConfirmDialog(
            title = "删除离线漫画？",
            message = "将删除「${target.title}」(${target.pageCount}P · ${Formatters.formatBytes(target.sizeBytes)})，此操作不可撤销。",
            confirmText = "确认删除",
            onConfirm = { onDeleteComic?.invoke(target) },
            onDismiss = { pendingDeleteComic = null }
        )
    }
}

@Composable
private fun LibraryComicCard(
    comic: LibraryComic,
    coverBrush: Brush,
    coverRevision: Long = 0L,
    coverLoader: (suspend (LibraryComic) -> Bitmap?)? = null,
    transferProgress: RemoteComicTransferProgress? = null,
    onOpen: () -> Unit,
    onChangeCover: (() -> Unit)? = null,
    onHideToVault: (() -> Unit)?,
    onPushToRemote: (() -> Unit)? = null,
    onPushToRemoteVault: (() -> Unit)? = null,
    onShare: (() -> Unit)?,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember(comic.id) { mutableStateOf(false) }
    val transferPct = transferProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }
    val cover by produceState<Bitmap?>(initialValue = null, comic.id, comic.filePath, coverRevision) {
        value = if (coverLoader != null) {
            runCatching { coverLoader(comic) }.getOrNull()
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = CbzArchive.inspectCbz(File(comic.filePath), readCover = true).coverBytes
                        ?: return@runCatching null
                    decodeSampledBitmap(bytes, maxWidth = 480, maxHeight = 640)
                }.getOrNull()
            }
        }
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .tactileClickable(pressedScale = 0.965f, onClick = onOpen)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .background(coverBrush)
        ) {
            if (cover != null) {
                Image(
                    bitmap = cover!!.asImageBitmap(),
                    contentDescription = comic.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.AutoStories,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                ObsidianBadge(
                    text = if (transferPct != null) "上传中 $transferPct%" else "CBZ",
                    color = if (transferPct != null) ObsidianColors.Emerald else ObsidianColors.VioletSoft,
                    filled = true
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xB8050811))
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text(
                    text = "${comic.pageCount}P",
                    style = ObsidianType.TelemetrySmall,
                    color = Color.White,
                    fontSize = 10.5.sp
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = comic.title,
                    color = ObsidianColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = Formatters.formatBytes(comic.sizeBytes),
                    style = ObsidianType.TelemetrySmall,
                    color = ObsidianColors.TextMuted,
                    fontSize = 10.5.sp
                )
            }
            Box {
                ObsidianIconButton(
                    icon = Icons.Rounded.MoreVert,
                    contentDescription = "漫画选项",
                    size = 30.dp,
                    iconSize = 16.dp,
                    tint = ObsidianColors.TextSecondary,
                    onClick = { menuExpanded = true }
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(14.dp),
                    containerColor = ObsidianColors.SheetSurface,
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright)
                ) {
                    if (onChangeCover != null) {
                        DropdownMenuItem(
                            text = { Text("更换封面", color = ObsidianColors.VioletSoft, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                            leadingIcon = { Icon(Icons.Rounded.Image, null, tint = ObsidianColors.VioletSoft, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                menuExpanded = false
                                onChangeCover()
                            }
                        )
                    }
                    if (onHideToVault != null) {
                        DropdownMenuItem(
                            text = { Text("隐藏至私密空间", color = ObsidianColors.Amber, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Lock, null, tint = ObsidianColors.Amber, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                menuExpanded = false
                                onHideToVault()
                            }
                        )
                    }
                    if (onPushToRemote != null) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (transferPct != null) "正在上传 ($transferPct%)…" else "上传至软路由",
                                    color = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Emerald,
                                    fontSize = 13.sp
                                )
                            },
                            enabled = transferPct == null,
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.Router,
                                    null,
                                    tint = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Emerald,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onPushToRemote()
                            }
                        )
                    }
                    if (onPushToRemoteVault != null) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (transferPct != null) "正在上传 ($transferPct%)…" else "加密上传至软路由私密空间",
                                    color = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                    fontSize = 13.sp
                                )
                            },
                            enabled = transferPct == null,
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.Lock,
                                    null,
                                    tint = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onPushToRemoteVault()
                            }
                        )
                    }
                    if (onShare != null) {
                        DropdownMenuItem(
                            text = { Text("分享 CBZ 文件", color = ObsidianColors.TextPrimary, fontSize = 13.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Share, null, tint = ObsidianColors.Cyan, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                menuExpanded = false
                                onShare()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("删除漫画", color = ObsidianColors.Danger, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = ObsidianColors.Danger, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onRequestDelete()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteLibraryCard(
    file: RemoteFile,
    previewEngine: VideoFramePreviewEngine,
    okHttpClient: OkHttpClient?,
    streamUrl: String?,
    headers: Map<String, String>,
    coverRevision: Long = 0L,
    coverLoader: (suspend (RemoteFile) -> Bitmap?)? = null,
    cryptoProgress: VaultCryptoTaskProgress? = null,
    transferProgress: RemoteComicTransferProgress? = null,
    isPreviewing: Boolean,
    onTogglePreview: () -> Unit,
    coverBrush: Brush,
    onPlay: () -> Unit,
    onChangeCover: (() -> Unit)? = null,
    onPullToGallery: () -> Unit,
    onPullToVault: () -> Unit,
    onHideToRemoteVault: (() -> Unit)?,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember(file.id) { mutableStateOf(false) }
    var liveFrame by remember(file.id) { mutableStateOf<Bitmap?>(null) }
    var liveTimestampMs by remember(file.id) { mutableStateOf(0L) }
    var liveProgress by remember(file.id) { mutableStateOf(0f) }
    var previewFailed by remember(file.id) { mutableStateOf(false) }
    val cryptoPct = cryptoProgress?.takeIf { !it.isIndeterminate }?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }
    val transferPct = transferProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }

    val remoteCover by produceState<Bitmap?>(
        initialValue = null,
        file.id,
        file.isComic,
        file.hasThumbnail,
        streamUrl,
        coverRevision
    ) {
        value = if (coverLoader != null) {
            runCatching { coverLoader(file) }.getOrNull()
        } else if (okHttpClient != null && !streamUrl.isNullOrBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val thumbUrl = streamUrl.replace("/stream", "/thumb")
                    val req = Request.Builder()
                        .url(thumbUrl)
                        .apply { headers.forEach { (k, v) -> if (v.isNotBlank()) header(k, v) } }
                        .get()
                        .build()
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val bytes = resp.body?.bytes() ?: return@use null
                        decodeSampledBitmap(
                            bytes,
                            maxWidth = 480,
                            maxHeight = if (file.isComic) 640 else 270
                        )
                    }
                }.getOrNull()
            }
        } else null
    }

    LaunchedEffect(isPreviewing, file.id, streamUrl, file.isComic) {
        if (!isPreviewing || file.isComic) {
            liveFrame = null
            liveTimestampMs = 0L
            liveProgress = 0f
            previewFailed = false
            return@LaunchedEffect
        }
        if (okHttpClient == null || streamUrl.isNullOrBlank()) {
            previewFailed = true
            return@LaunchedEffect
        }
        previewFailed = false
        val extractor = previewEngine.openRemoteRealtimeExtractor(
            streamUrl = streamUrl,
            headers = headers,
            okHttpClient = okHttpClient,
            isEncryptedVault = false,
            vaultKeyBytes = null
        )
        try {
            val resolvedDuration = if (file.durationMs > 0L) file.durationMs else extractor.probeDurationMs()
            val sampleCount = 16
            var consecutiveFailures = 0
            while (isPreviewing) {
                for (idx in 0 until sampleCount) {
                    if (!isPreviewing) break
                    val tsMs = if (resolvedDuration > 0L) {
                        SpriteTileMath.timestampForFrame(idx, sampleCount, resolvedDuration)
                    } else {
                        (idx + 1) * 5_000L
                    }
                    val startAt = System.currentTimeMillis()
                    val bmp = extractor.extractFrameAt(tsMs, bucketMs = 1000L)
                    if (bmp != null) {
                        liveFrame = bmp
                        liveTimestampMs = tsMs
                        liveProgress = (idx + 1).toFloat() / sampleCount.toFloat()
                        previewFailed = false
                        consecutiveFailures = 0
                    } else {
                        consecutiveFailures++
                        if (liveFrame == null && consecutiveFailures >= 2) {
                            previewFailed = true
                            return@LaunchedEffect
                        }
                    }
                    val elapsed = System.currentTimeMillis() - startAt
                    delay((560L - elapsed).coerceAtLeast(160L))
                }
            }
        } finally {
            extractor.close()
        }
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = when {
            cryptoProgress != null -> ObsidianColors.Amber
            isPreviewing -> ObsidianColors.Emerald
            else -> null
        },
        borderWidth = if (isPreviewing || cryptoProgress != null) 1.3.dp else 0.75.dp,
        highlightBoost = if (isPreviewing || cryptoProgress != null) 0.9f else 0.38f,
        modifier = modifier
            .fillMaxWidth()
            .tactileCombinedClickable(
                pressedScale = 0.965f,
                rippleColor = ObsidianColors.Emerald,
                onClick = onPlay,
                onLongClick = onTogglePreview
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(coverBrush)
        ) {
            val activeLive = liveFrame
            if (file.isComic && remoteCover != null) {
                Image(
                    bitmap = remoteCover!!.asImageBitmap(),
                    contentDescription = file.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (file.isComic) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .border(1.dp, ObsidianColors.VioletSoft.copy(alpha = 0.55f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoStories,
                        contentDescription = "远程阅读漫画",
                        tint = ObsidianColors.VioletSoft,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else if (isPreviewing && activeLive != null) {
                Image(
                    bitmap = activeLive.asImageBitmap(),
                    contentDescription = file.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!isPreviewing) {
                if (remoteCover != null) {
                    Image(
                        bitmap = remoteCover!!.asImageBitmap(),
                        contentDescription = file.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(if (remoteCover != null) 34.dp else 40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = if (remoteCover != null) 0.44f else 0.56f))
                        .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.55f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "远程播放",
                        tint = Color.White,
                        modifier = Modifier.size(if (remoteCover != null) 19.dp else 22.dp)
                    )
                }
            } else if (previewFailed) {
                DarkPillTag(
                    text = "暂无实时帧",
                    accent = ObsidianColors.TextSecondary,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                CircularProgressIndicator(
                    color = ObsidianColors.Emerald,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(24.dp)
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.24f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.50f)
                            )
                        )
                    )
            )

            DarkPillTag(
                text = when {
                    transferPct != null -> "拉回中 $transferPct%"
                    cryptoPct != null -> "加密中 $cryptoPct%"
                    cryptoProgress != null -> "加密中…"
                    file.isComic -> "CBZ 漫画"
                    isPreviewing -> "实时帧"
                    file.resolutionLabel.isNotBlank() -> file.resolutionLabel
                    else -> "软路由"
                },
                accent = when {
                    transferPct != null -> ObsidianColors.Cyan
                    cryptoProgress != null -> ObsidianColors.Amber
                    file.isComic -> ObsidianColors.VioletSoft
                    else -> ObsidianColors.Emerald
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
            )

            val shownSec = when {
                isPreviewing && activeLive != null -> liveTimestampMs / 1000L
                file.durationMs > 0L -> file.durationMs / 1000L
                else -> 0L
            }
            if (file.isComic && file.pageCount > 0) {
                DarkPillTag(
                    text = "${file.pageCount}P",
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                )
            } else if (shownSec > 0L || (isPreviewing && activeLive != null)) {
                DarkPillTag(
                    text = Formatters.formatDurationSeconds(shownSec),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(7.dp)
                )
            }

            if (cryptoProgress != null && !cryptoProgress.isIndeterminate) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(cryptoProgress.progress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ObsidianColors.Amber)
                    )
                }
            } else if (isPreviewing && activeLive != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(liveProgress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ObsidianColors.Emerald)
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 9.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = file.title,
                    fontSize = 12.5.sp,
                    lineHeight = 16.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = Formatters.formatBytes(file.sizeBytes),
                    style = ObsidianType.TelemetrySmall,
                    fontSize = 11.sp,
                    color = ObsidianColors.TextSecondary
                )
            }

            Box {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .tactileClickable(pressedScale = 0.88f) { menuExpanded = true }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "远端视频操作",
                        tint = ObsidianColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(14.dp),
                    containerColor = ObsidianColors.SheetSurface,
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright)
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (file.isComic) "远程按页阅读" else "远程串流播放",
                                color = ObsidianColors.Emerald,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (file.isComic) Icons.Rounded.AutoStories else Icons.Rounded.PlayArrow,
                                null,
                                tint = ObsidianColors.Emerald,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onPlay()
                        }
                    )
                    if (onChangeCover != null) {
                        DropdownMenuItem(
                            text = { Text("更换封面", color = ObsidianColors.VioletSoft, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                            leadingIcon = { Icon(Icons.Rounded.Image, null, tint = ObsidianColors.VioletSoft, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                menuExpanded = false
                                onChangeCover()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = when {
                                    transferPct != null -> "正在拉回 ($transferPct%)…"
                                    file.isComic -> "拉回本机漫画库"
                                    else -> "拉回本机相册"
                                },
                                color = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Cyan,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        enabled = transferPct == null,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Download,
                                null,
                                tint = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Cyan,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onPullToGallery()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = when {
                                    transferPct != null -> "正在加密拉入 ($transferPct%)…"
                                    file.isComic -> "加密拉入本机私密漫画库"
                                    else -> "加密拉入本机私密空间"
                                },
                                color = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        enabled = transferPct == null,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Lock,
                                null,
                                tint = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onPullToVault()
                        }
                    )
                    if (onHideToRemoteVault != null) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = when {
                                        cryptoPct != null -> "正在加密移入 ($cryptoPct%)…"
                                        cryptoProgress != null -> "正在软路由加密入库…"
                                        else -> "移入软路由私密空间"
                                    },
                                    color = if (cryptoProgress != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            enabled = cryptoProgress == null,
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.Router,
                                    null,
                                    tint = if (cryptoProgress != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onHideToRemoteVault()
                            }
                        )
                    }
                    HorizontalDivider(color = ObsidianColors.BorderHairline, modifier = Modifier.padding(vertical = 2.dp))
                    DropdownMenuItem(
                        text = { Text("删除软路由文件", color = ObsidianColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = ObsidianColors.Danger, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onRequestDelete()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryVideoCard(
    video: LibraryVideo,
    thumbnailCache: VideoThumbnailCache,
    previewEngine: VideoFramePreviewEngine,
    cryptoProgress: VaultCryptoTaskProgress? = null,
    isPreviewing: Boolean,
    onTogglePreview: () -> Unit,
    coverBrush: Brush,
    onPlay: () -> Unit,
    onHideToVault: () -> Unit,
    onShare: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumbnail by produceState<Bitmap?>(initialValue = null, video.filePath) {
        value = thumbnailCache.getOrExtract(video.filePath, video.durationMs)
    }

    var sprite by remember(video.id) { mutableStateOf<SpriteSheet?>(null) }
    var previewFrameIdx by remember(video.id) { mutableIntStateOf(0) }
    var liveFrame by remember(video.id) { mutableStateOf<Bitmap?>(null) }
    var liveTimestampMs by remember(video.id) { mutableStateOf(0L) }
    var liveProgress by remember(video.id) { mutableStateOf(0f) }
    var menuExpanded by remember(video.id) { mutableStateOf(false) }
    val cryptoPct = cryptoProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }

    // Long-press plays cached 24-frame SpriteSheet immediately, or streams live frames right away
    LaunchedEffect(isPreviewing, video.filePath) {
        if (!isPreviewing) {
            previewFrameIdx = 0
            liveFrame = null
            liveTimestampMs = 0L
            liveProgress = 0f
            return@LaunchedEffect
        }
        val cached = sprite ?: previewEngine.getCachedSprite(
            filePath = video.filePath,
            durationMs = video.durationMs,
            isEncryptedVault = false
        )?.also { sprite = it }

        if (cached != null) {
            while (isPreviewing) {
                for (i in 0 until cached.frameCount) {
                    previewFrameIdx = i
                    delay(500L)
                }
            }
            return@LaunchedEffect
        }

        val extractor = previewEngine.openRealtimeExtractor(
            filePath = video.filePath,
            isEncryptedVault = false,
            vaultKeyBytes = null
        )
        try {
            val resolvedDuration = if (video.durationMs > 0L) video.durationMs else extractor.probeDurationMs()
            val sampleCount = 16
            while (isPreviewing) {
                for (idx in 0 until sampleCount) {
                    if (!isPreviewing) break
                    val tsMs = if (resolvedDuration > 0L) {
                        SpriteTileMath.timestampForFrame(idx, sampleCount, resolvedDuration)
                    } else {
                        (idx + 1) * 5_000L
                    }
                    val startAt = System.currentTimeMillis()
                    val bmp = extractor.extractFrameAt(tsMs, bucketMs = 1000L)
                    if (bmp != null) {
                        liveFrame = bmp
                        liveTimestampMs = tsMs
                        liveProgress = (idx + 1).toFloat() / sampleCount.toFloat()
                    }
                    val elapsed = System.currentTimeMillis() - startAt
                    delay((500L - elapsed).coerceAtLeast(140L))
                }
            }
        } finally {
            extractor.close()
        }
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = when {
            cryptoProgress != null -> ObsidianColors.Amber
            isPreviewing -> ObsidianColors.Cyan
            else -> null
        },
        borderWidth = if (isPreviewing || cryptoProgress != null) 1.3.dp else 0.75.dp,
        highlightBoost = if (isPreviewing || cryptoProgress != null) 0.9f else 0.38f,
        modifier = modifier
            .fillMaxWidth()
            .tactileCombinedClickable(
                pressedScale = 0.965f,
                onClick = onPlay,
                onLongClick = onTogglePreview
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(coverBrush)
        ) {
            val activeSprite = sprite
            val activeLive = liveFrame
            if (isPreviewing && activeSprite != null) {
                SpriteTileCanvas(
                    sprite = activeSprite,
                    tile = activeSprite.tileForIndex(previewFrameIdx),
                    modifier = Modifier.fillMaxSize()
                )
            } else if (isPreviewing && activeLive != null) {
                Image(
                    bitmap = activeLive.asImageBitmap(),
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (thumbnail != null) {
                Image(
                    bitmap = thumbnail!!.asImageBitmap(),
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isPreviewing && activeSprite == null && activeLive == null) {
                CircularProgressIndicator(
                    color = ObsidianColors.Cyan,
                    strokeWidth = 2.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(22.dp)
                )
            }

            if (cryptoProgress != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(cryptoProgress.progress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ObsidianColors.Amber)
                    )
                }
            } else if (isPreviewing && (activeSprite != null || activeLive != null)) {
                val frac = if (activeSprite != null) {
                    (previewFrameIdx + 1).toFloat() / activeSprite.frameCount.toFloat()
                } else {
                    liveProgress.coerceIn(0.02f, 1f)
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(3.dp)
                            .background(ObsidianColors.Cyan)
                    )
                }
            }

            // Soft vignette scrim so overlay badges stay crisp on any frame luminance
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.36f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.52f)
                            )
                        )
                    )
            )

            // Top-left resolution / preview / crypto tag with smooth crossfade
            AnimatedContent(
                targetState = Triple(cryptoPct, isPreviewing, activeSprite != null),
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
                label = "libPreviewTag"
            ) { (pct, preview, hasSprite) ->
                DarkPillTag(
                    text = when {
                        pct != null -> "加密中 $pct%"
                        preview && hasSprite -> "多帧巡览"
                        preview -> "实时帧"
                        else -> video.resolutionLabel
                    },
                    accent = when {
                        pct != null -> ObsidianColors.Amber
                        preview -> ObsidianColors.Cyan
                        else -> Color.White
                    }
                )
            }

            // Bottom-right tabular duration pill
            val shownSec = when {
                isPreviewing && activeSprite != null -> activeSprite.timestampForIndex(previewFrameIdx) / 1000L
                isPreviewing && activeLive != null -> liveTimestampMs / 1000L
                else -> video.durationMs / 1000L
            }
            DarkPillTag(
                text = Formatters.formatDurationSeconds(shownSec),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
            )
        }

        // Clean Card Footer with 2-line title support & Safe Overflow Menu
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 9.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = video.title,
                    fontSize = 12.5.sp,
                    lineHeight = 16.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = Formatters.formatBytes(video.sizeBytes),
                    style = ObsidianType.TelemetrySmall,
                    fontSize = 11.sp,
                    color = ObsidianColors.TextSecondary
                )
            }

            Box {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .tactileClickable(pressedScale = 0.88f) { menuExpanded = true }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "视频操作",
                        tint = ObsidianColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(14.dp),
                    containerColor = ObsidianColors.SheetSurface,
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright)
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (cryptoPct != null) "正在加密入库 ($cryptoPct%)…" else "隐藏至私密空间",
                                color = if (cryptoPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        enabled = cryptoPct == null,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Lock,
                                null,
                                tint = if (cryptoPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onHideToVault()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("分享视频文件", color = ObsidianColors.TextPrimary, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.Share, null, tint = ObsidianColors.Cyan, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onShare()
                        }
                    )
                    HorizontalDivider(color = ObsidianColors.BorderHairline, modifier = Modifier.padding(vertical = 2.dp))
                    DropdownMenuItem(
                        text = { Text("删除视频", color = ObsidianColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = ObsidianColors.Danger, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onRequestDelete()
                        }
                    )
                }
            }
        }
    }
}

@Composable
internal fun DarkPillTag(
    text: String,
    accent: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .liquidGlassSurface(
                shape = RoundedCornerShape(999.dp),
                tier = LiquidGlassTier.HUD_PILL,
                tint = Color(0xB408101E),
                accent = accent.takeIf { it != Color.White },
                borderWidth = 0.85.dp,
                cornerRadiusHint = 10.dp
            )
            .padding(horizontal = 7.dp, vertical = 2.5.dp)
    ) {
        Text(
            text = text,
            style = ObsidianType.TelemetrySmall,
            color = accent,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
