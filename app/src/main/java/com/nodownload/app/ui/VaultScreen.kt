package com.nodownload.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.download.DownloadTask
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.SpriteSheet
import com.nodownload.app.download.SpriteTileMath
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.remote.ComicTransferDirection
import com.nodownload.app.remote.RemoteComicTransferProgress
import com.nodownload.app.remote.RemoteTask
import com.nodownload.app.remote.RemoteVaultPullProgress
import com.nodownload.app.remote.RemoteVaultVideo
import com.nodownload.app.ui.components.LiquidAtmosphereMode
import com.nodownload.app.ui.components.LiquidGlassBackdrop
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianConfirmDialog
import com.nodownload.app.ui.components.ObsidianEmptyState
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.ObsidianProgressTrack
import com.nodownload.app.ui.components.ObsidianSegmentedControl
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.components.tactileCombinedClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import com.nodownload.app.vault.CryptoOperationType
import com.nodownload.app.vault.VaultCryptoTaskProgress
import com.nodownload.app.vault.VaultRepository
import com.nodownload.app.vault.VaultVideo
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VaultScreen(
    videos: List<VaultVideo>,
    vaultRepository: VaultRepository,
    previewEngine: VideoFramePreviewEngine,
    onPlay: (VaultVideo) -> Unit,
    onUnhideToGallery: (VaultVideo) -> Unit,
    onDelete: (VaultVideo) -> Unit,
    onLock: () -> Unit,
    isDecoyMode: Boolean = false,
    comics: List<VaultComic> = emptyList(),
    vaultCoverRevision: Long = 0L,
    onOpenVaultComic: ((VaultComic) -> Unit)? = null,
    onChangeVaultComicCover: ((VaultComic) -> Unit)? = null,
    onUnhideVaultComic: ((VaultComic) -> Unit)? = null,
    onPushVaultComicToRemote: ((VaultComic) -> Unit)? = null,
    onDeleteVaultComic: ((VaultComic) -> Unit)? = null,
    remoteConfigured: Boolean = false,
    remoteVaultVideos: List<RemoteVaultVideo> = emptyList(),
    remoteVaultCoverRevision: Long = 0L,
    onChangeRemoteVaultComicCover: ((RemoteVaultVideo) -> Unit)? = null,
    remoteVaultTasks: List<RemoteTask> = emptyList(),
    remoteVaultError: String? = null,
    remoteVaultFreeBytes: Long? = null,
    remoteVaultPullTasks: List<RemoteVaultPullProgress> = emptyList(),
    comicTransferTasks: List<RemoteComicTransferProgress> = emptyList(),
    onCancelComicTransfer: ((String) -> Unit)? = null,
    failedLocalPrivateComicUploads: List<DownloadTask> = emptyList(),
    onRetryLocalPrivateComicUpload: ((String) -> Unit)? = null,
    onSaveFailedLocalPrivateComicLocally: ((String) -> Unit)? = null,
    onDeleteLocalPrivateComicUpload: ((String) -> Unit)? = null,
    cryptoTasks: List<VaultCryptoTaskProgress> = emptyList(),
    okHttpClient: OkHttpClient? = null,
    remoteVaultStreamUrlProvider: ((RemoteVaultVideo) -> String)? = null,
    remoteHeadersProvider: (() -> Map<String, String>)? = null,
    remoteVaultKeyProvider: (() -> ByteArray?)? = null,
    remoteVaultCoverLoader: (suspend (RemoteVaultVideo) -> Bitmap?)? = null,
    onRefreshRemoteVault: (() -> Unit)? = null,
    onPlayRemoteVault: ((RemoteVaultVideo) -> Unit)? = null,
    onPullRemoteVaultToLocal: ((RemoteVaultVideo) -> Unit)? = null,
    onCancelRemoteVaultPull: ((String) -> Unit)? = null,
    onDeleteRemoteVault: ((RemoteVaultVideo) -> Unit)? = null,
    onPauseRemoteVaultTask: ((String) -> Unit)? = null,
    onResumeRemoteVaultTask: ((String) -> Unit)? = null,
    onDeleteRemoteVaultTask: ((String) -> Unit)? = null,
    onFallbackRemoteVaultTaskToLocal: ((RemoteTask) -> Unit)? = null,
    onReauthenticatePin: (() -> Unit)? = null,
    isVideoPlaying: Boolean = false
) {
    val totalBytes = remember(videos, comics) {
        videos.sumOf { it.sizeBytes } + comics.sumOf { it.sizeBytes }
    }
    val remoteTotalBytes = remember(remoteVaultVideos) { remoteVaultVideos.sumOf { it.sizeBytes } }
    val activeRemoteVaultTasks = remember(remoteVaultTasks) {
        remoteVaultTasks.filter { it.status != DownloadStatus.COMPLETED }
    }
    val pullProgressByVideoId = remember(remoteVaultPullTasks) {
        remoteVaultPullTasks.associateBy { it.videoId }
    }
    val transferProgressById = remember(comicTransferTasks) {
        comicTransferTasks.associateBy { it.id }
    }
    val cryptoProgressByVideoId = remember(cryptoTasks) {
        cryptoTasks.associateBy { it.id }
    }
    var vaultTab by remember { mutableIntStateOf(0) }
    var localMediaTab by remember { mutableIntStateOf(0) } // 0=加密视频, 1=加密漫画
    var remoteMediaTab by remember { mutableIntStateOf(0) } // 0=加密视频, 1=加密漫画
    var previewingId by remember { mutableStateOf<String?>(null) }
    var previewingRemoteId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteVideo by remember { mutableStateOf<VaultVideo?>(null) }
    var pendingDeleteComic by remember { mutableStateOf<VaultComic?>(null) }
    var pendingDeleteRemoteVideo by remember { mutableStateOf<RemoteVaultVideo?>(null) }

    LaunchedEffect(vaultTab) {
        previewingId = null
        previewingRemoteId = null
    }

    LaunchedEffect(remoteConfigured) {
        if (!remoteConfigured && vaultTab == 1) vaultTab = 0
    }
    LaunchedEffect(vaultTab, remoteConfigured, isDecoyMode) {
        if (remoteConfigured && vaultTab == 1 && !isDecoyMode && onRefreshRemoteVault != null) {
            onRefreshRemoteVault()
        }
    }
    LaunchedEffect(vaultTab, remoteConfigured, isDecoyMode, isVideoPlaying, activeRemoteVaultTasks.isNotEmpty()) {
        if (
            remoteConfigured &&
            vaultTab == 1 &&
            !isDecoyMode &&
            !isVideoPlaying &&
            activeRemoteVaultTasks.isNotEmpty() &&
            onRefreshRemoteVault != null
        ) {
            while (true) {
                delay(2500L)
                onRefreshRemoteVault()
            }
        }
    }

    LiquidGlassBackdrop(
        mode = LiquidAtmosphereMode.VAULT,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                            .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = ObsidianColors.Amber,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Text(
                        text = "私密空间",
                        style = ObsidianType.ScreenTitle
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(999.dp),
                            tier = LiquidGlassTier.DROPLET,
                            tint = ObsidianColors.Amber.copy(alpha = 0.20f),
                            accent = ObsidianColors.Amber,
                            borderWidth = 1.1.dp,
                            cornerRadiusHint = 18.dp
                        )
                        .tactileClickable(pressedScale = 0.94f, haptic = true, onClick = onLock)
                        .padding(horizontal = 13.dp, vertical = 7.5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "立即锁定",
                        tint = ObsidianColors.Amber,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "立即锁定",
                        color = ObsidianColors.Amber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Local vs Remote Router Vault Segmented Control
            if (remoteConfigured) {
                ObsidianSegmentedControl(
                    items = listOf(
                        "本机保险箱 (${videos.size + comics.size})",
                        "软路由私密库 (${if (isDecoyMode) 0 else remoteVaultVideos.size})"
                    ),
                    selectedIndex = vaultTab,
                    onSelect = { vaultTab = it }
                )
                Spacer(Modifier.height(12.dp))
            }

            if (remoteConfigured && vaultTab == 1) {
                val allShownRemoteItems = if (isDecoyMode) emptyList() else remoteVaultVideos
                val shownRemoteVideos = remember(allShownRemoteItems) { allShownRemoteItems.filterNot { it.isComic } }
                val shownRemoteComics = remember(allShownRemoteItems) { allShownRemoteItems.filter { it.isComic } }
                val shownRemoteTasks = if (isDecoyMode) emptyList() else activeRemoteVaultTasks
                val shownFailedLocalUploads = if (isDecoyMode) emptyList() else failedLocalPrivateComicUploads

                ObsidianCard(
                    shape = RoundedCornerShape(18.dp),
                    containerColor = ObsidianColors.ElevatedCard,
                    accentBorder = ObsidianColors.Amber,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "${shownRemoteVideos.size} 视频 · ${shownRemoteComics.size} 漫画 · ${Formatters.formatBytes(remoteTotalBytes)}",
                                    style = ObsidianType.Telemetry,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = when {
                                        isDecoyMode -> "软路由私密空间 · 零明文落盘"
                                        !remoteVaultError.isNullOrBlank() -> remoteVaultError
                                        remoteVaultFreeBytes != null && remoteVaultFreeBytes > 0L ->
                                            "软路由可用 ${Formatters.formatBytes(remoteVaultFreeBytes)} · 零明文流式解密"
                                        else -> "PIN 派生密钥 · 软路由零密钥零明文 · 按需 Range 解密"
                                    },
                                    color = if (!isDecoyMode && !remoteVaultError.isNullOrBlank()) ObsidianColors.Danger else ObsidianColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!isDecoyMode && onRefreshRemoteVault != null) {
                                ObsidianIconButton(
                                    icon = Icons.Rounded.Refresh,
                                    contentDescription = "刷新软路由私密库",
                                    size = 32.dp,
                                    iconSize = 16.dp,
                                    tint = ObsidianColors.Amber,
                                    onClick = onRefreshRemoteVault
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ObsidianBadge("PIN 派生密钥", ObsidianColors.Amber, icon = Icons.Rounded.Router)
                            ObsidianBadge("零密钥落软路由", ObsidianColors.Emerald)
                            ObsidianBadge("内存流式解密", ObsidianColors.Cyan)
                        }
                        if (!isDecoyMode && !vaultRepository.hasRemoteVaultPinBinding && onReauthenticatePin != null) {
                            Text(
                                text = "点此输入一次 6 位 PIN 绑定远端派生密钥 →",
                                color = ObsidianColors.Amber,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ObsidianColors.Amber.copy(alpha = 0.14f))
                                    .tactileClickable(pressedScale = 0.96f, onClick = onReauthenticatePin)
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }

                // Active comic upload/pull progress
                if (!isDecoyMode && comicTransferTasks.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    ComicTransferProgressList(
                        tasks = comicTransferTasks,
                        onCancel = onCancelComicTransfer
                    )
                }

                // Active remote-to-local encrypted copy tasks
                if (!isDecoyMode && remoteVaultPullTasks.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    VaultPullProgressList(
                        tasks = remoteVaultPullTasks,
                        onCancel = onCancelRemoteVaultPull
                    )
                }

                // Failed local private comic remote uploads (e.g. Canvas packed locally then upload failed)
                if (shownFailedLocalUploads.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        shownFailedLocalUploads.take(3).forEach { localTask ->
                            ObsidianCard(
                                shape = RoundedCornerShape(14.dp),
                                accentBorder = ObsidianColors.Danger,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = localTask.title,
                                            color = ObsidianColors.TextPrimary,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (onRetryLocalPrivateComicUpload != null) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Refresh,
                                                    contentDescription = "重试上传私密漫画",
                                                    tint = ObsidianColors.Cyan,
                                                    modifier = Modifier
                                                        .size(17.dp)
                                                        .clickable { onRetryLocalPrivateComicUpload(localTask.id) }
                                                )
                                            }
                                            if (onDeleteLocalPrivateComicUpload != null) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = "删除失败任务",
                                                    tint = ObsidianColors.TextMuted,
                                                    modifier = Modifier
                                                        .size(17.dp)
                                                        .clickable { onDeleteLocalPrivateComicUpload(localTask.id) }
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = localTask.errorMessage ?: localTask.statusDetail,
                                        color = ObsidianColors.Danger,
                                        fontSize = 10.5.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (onSaveFailedLocalPrivateComicLocally != null) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                                                .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.42f), RoundedCornerShape(8.dp))
                                                .tactileClickable(pressedScale = 0.96f) {
                                                    onSaveFailedLocalPrivateComicLocally(localTask.id)
                                                }
                                                .padding(vertical = 6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Lock,
                                                contentDescription = null,
                                                tint = ObsidianColors.Amber,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = "  上传失败 · 加密保存到本机私密空间",
                                                color = ObsidianColors.Amber,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Active encrypted remote download tasks
                if (shownRemoteTasks.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        shownRemoteTasks.take(3).forEach { rTask ->
                            val pct = (rTask.progress * 100f).toInt().coerceIn(0, 100)
                            ObsidianCard(
                                shape = RoundedCornerShape(14.dp),
                                accentBorder = if (rTask.status == DownloadStatus.FAILED) ObsidianColors.Danger else ObsidianColors.Amber,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = rTask.title,
                                            color = ObsidianColors.TextPrimary,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = when (rTask.status) {
                                                    DownloadStatus.FAILED -> "失败"
                                                    DownloadStatus.PAUSED -> "已暂停"
                                                    else -> "$pct%"
                                                },
                                                style = ObsidianType.TelemetrySmall,
                                                color = if (rTask.status == DownloadStatus.FAILED) ObsidianColors.Danger else ObsidianColors.Amber,
                                                fontSize = 11.sp
                                            )
                                            if ((rTask.status == DownloadStatus.DOWNLOADING || rTask.status == DownloadStatus.QUEUED) && onPauseRemoteVaultTask != null) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Pause,
                                                    contentDescription = "暂停私密任务",
                                                    tint = ObsidianColors.Amber,
                                                    modifier = Modifier
                                                        .size(17.dp)
                                                        .clickable { onPauseRemoteVaultTask(rTask.id) }
                                                )
                                            }
                                            if ((rTask.status == DownloadStatus.FAILED || rTask.status == DownloadStatus.PAUSED) && onResumeRemoteVaultTask != null) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Refresh,
                                                    contentDescription = "断点重试私密任务",
                                                    tint = ObsidianColors.Cyan,
                                                    modifier = Modifier
                                                        .size(17.dp)
                                                        .clickable { onResumeRemoteVaultTask(rTask.id) }
                                                )
                                            }
                                            if (onDeleteRemoteVaultTask != null) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = "删除私密任务",
                                                    tint = ObsidianColors.TextMuted,
                                                    modifier = Modifier
                                                        .size(17.dp)
                                                        .clickable { onDeleteRemoteVaultTask(rTask.id) }
                                                )
                                            }
                                        }
                                    }
                                    ObsidianProgressTrack(
                                        progress = rTask.progress,
                                        brush = if (rTask.status == DownloadStatus.FAILED) ObsidianColors.DangerGradient else ObsidianColors.AmberGradient,
                                        height = 4.dp
                                    )
                                    Text(
                                        text = rTask.errorMessage?.takeIf { rTask.status == DownloadStatus.FAILED }
                                            ?: rTask.statusDetail,
                                        color = if (rTask.status == DownloadStatus.FAILED) ObsidianColors.Danger else ObsidianColors.TextMuted,
                                        fontSize = 10.5.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (rTask.status == DownloadStatus.FAILED && onFallbackRemoteVaultTaskToLocal != null) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(ObsidianColors.Amber.copy(alpha = 0.14f))
                                                .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.38f), RoundedCornerShape(8.dp))
                                                .tactileClickable(pressedScale = 0.96f) { onFallbackRemoteVaultTaskToLocal(rTask) }
                                                .padding(vertical = 5.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Smartphone,
                                                contentDescription = null,
                                                tint = ObsidianColors.Amber,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = if (rTask.isAuthOrIpBlocked) "  源站限 IP · 改用本机私密下载" else "  改用本机私密下载",
                                                color = ObsidianColors.Amber,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))

                ObsidianSegmentedControl(
                    items = listOf(
                        "加密视频 (${shownRemoteVideos.size})",
                        "加密漫画 (${shownRemoteComics.size})"
                    ),
                    selectedIndex = remoteMediaTab,
                    onSelect = { remoteMediaTab = it }
                )

                Spacer(Modifier.height(12.dp))

                if (remoteMediaTab == 1) {
                    if (shownRemoteComics.isEmpty()) {
                        ObsidianEmptyState(
                            icon = Icons.Rounded.AutoStories,
                            title = "软路由私密库暂无加密漫画",
                            subtitle = "在漫画抓取弹窗选择「推给软路由」并开启「软路由私密加密下载」，或从本机私密漫画库加密上传至软路由",
                            accent = ObsidianColors.Amber,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                            verticalArrangement = Arrangement.spacedBy(11.dp),
                            contentPadding = PaddingValues(bottom = 24.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(shownRemoteComics, key = { it.id }) { rc ->
                                RemoteVaultComicCard(
                                    comic = rc,
                                    coverRevision = remoteVaultCoverRevision,
                                    coverLoader = remoteVaultCoverLoader,
                                    pullProgress = pullProgressByVideoId[rc.id],
                                    onOpen = { onPlayRemoteVault?.invoke(rc) },
                                    onChangeCover = onChangeRemoteVaultComicCover?.let { cb -> { cb(rc) } },
                                    onPullToLocalVault = { onPullRemoteVaultToLocal?.invoke(rc) },
                                    onRequestDelete = { pendingDeleteRemoteVideo = rc },
                                    modifier = Modifier.animateItem()
                                )
                            }
                        }
                    }
                } else if (shownRemoteVideos.isEmpty()) {
                    ObsidianEmptyState(
                        icon = Icons.Rounded.Router,
                        title = "软路由私密库暂无加密视频",
                        subtitle = "嗅探视频后选择「推给软路由」并开启「软路由私密加密下载」，视频将零明文加密存入软路由",
                        accent = ObsidianColors.Amber,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                        verticalArrangement = Arrangement.spacedBy(11.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(shownRemoteVideos, key = { it.id }) { rv ->
                            RemoteVaultVideoCard(
                                video = rv,
                                previewEngine = previewEngine,
                                okHttpClient = okHttpClient,
                                streamUrl = remoteVaultStreamUrlProvider?.invoke(rv),
                                headers = remoteHeadersProvider?.invoke().orEmpty(),
                                vaultKeyProvider = remoteVaultKeyProvider,
                                coverRevision = remoteVaultCoverRevision,
                                coverLoader = remoteVaultCoverLoader,
                                isPreviewing = previewingRemoteId == rv.id,
                                onTogglePreview = {
                                    previewingRemoteId = if (previewingRemoteId == rv.id) null else rv.id
                                },
                                pullProgress = pullProgressByVideoId[rv.id],
                                onPlay = {
                                    previewingRemoteId = null
                                    onPlayRemoteVault?.invoke(rv)
                                },
                                onPullToLocalVault = { onPullRemoteVaultToLocal?.invoke(rv) },
                                onRequestDelete = { pendingDeleteRemoteVideo = rv },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            } else {
            // Security Telemetry Banner
            ObsidianCard(
                shape = RoundedCornerShape(18.dp),
                containerColor = ObsidianColors.ElevatedCard,
                accentBorder = ObsidianColors.Amber,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${videos.size} 视频 · ${comics.size} 漫画 · ${Formatters.formatBytes(totalBytes)}",
                            style = ObsidianType.Telemetry,
                            fontSize = 14.sp
                        )
                        Icon(
                            imageVector = Icons.Rounded.EnhancedEncryption,
                            contentDescription = null,
                            tint = ObsidianColors.Amber,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ObsidianBadge("AES-256-CTR", ObsidianColors.Amber)
                        ObsidianBadge("已防截屏", ObsidianColors.Emerald)
                        ObsidianBadge("退后台自动落锁", ObsidianColors.TextSecondary)
                    }
                }
            }

            if (!isDecoyMode && cryptoTasks.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                VaultCryptoProgressList(tasks = cryptoTasks)
            }

            if (!isDecoyMode && remoteVaultPullTasks.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                VaultPullProgressList(
                    tasks = remoteVaultPullTasks,
                    onCancel = onCancelRemoteVaultPull
                )
            }

            if (!isDecoyMode && comicTransferTasks.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                ComicTransferProgressList(
                    tasks = comicTransferTasks,
                    onCancel = onCancelComicTransfer
                )
            }

            Spacer(Modifier.height(12.dp))

            ObsidianSegmentedControl(
                items = listOf("加密视频 (${videos.size})", "加密漫画 (${comics.size})"),
                selectedIndex = localMediaTab,
                onSelect = { localMediaTab = it }
            )

            Spacer(Modifier.height(12.dp))

            if (localMediaTab == 1) {
                if (comics.isEmpty()) {
                    ObsidianEmptyState(
                        icon = Icons.Rounded.AutoStories,
                        title = "私密空间暂无加密漫画",
                        subtitle = "在漫画抓取弹窗开启「加密存入私密空间」，或在离线漫画库中隐藏入库，支持零明文内存解密阅读",
                        accent = ObsidianColors.Amber,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                        verticalArrangement = Arrangement.spacedBy(11.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(comics, key = { it.id }) { comic ->
                            VaultComicCard(
                                comic = comic,
                                vaultRepository = vaultRepository,
                                coverRevision = vaultCoverRevision,
                                transferProgress = transferProgressById[comic.id],
                                onOpen = { onOpenVaultComic?.invoke(comic) },
                                onChangeCover = onChangeVaultComicCover?.let { cb -> { cb(comic) } },
                                onUnhide = { onUnhideVaultComic?.invoke(comic) },
                                onPushToRemote = if (remoteConfigured && onPushVaultComicToRemote != null) {
                                    { onPushVaultComicToRemote(comic) }
                                } else null,
                                onRequestDelete = { pendingDeleteComic = comic },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            } else if (videos.isEmpty()) {
                ObsidianEmptyState(
                    icon = Icons.Rounded.Lock,
                    title = "私密空间暂无加密视频",
                    subtitle = "在嗅探列表开启「私密加密下载」，或在离线视频库的更多菜单中选择隐藏入库",
                    accent = ObsidianColors.Amber,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(videos, key = { it.id }) { video ->
                        VaultVideoCard(
                            video = video,
                            vaultRepository = vaultRepository,
                            previewEngine = previewEngine,
                            cryptoProgress = cryptoProgressByVideoId[video.id],
                            isPreviewing = previewingId == video.id,
                            onTogglePreview = {
                                previewingId = if (previewingId == video.id) null else video.id
                            },
                            onPlay = {
                                previewingId = null
                                onPlay(video)
                            },
                            onUnhide = { onUnhideToGallery(video) },
                            onRequestDelete = { pendingDeleteVideo = video },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
            }
        }
    }

    pendingDeleteVideo?.let { target ->
        ObsidianConfirmDialog(
            title = "彻底删除加密视频？",
            message = "将永久销毁密文视频「${target.title}」(${Formatters.formatBytes(target.sizeBytes)}) 与加密缩略图，无法恢复。",
            confirmText = "彻底删除",
            onConfirm = { onDelete(target) },
            onDismiss = { pendingDeleteVideo = null }
        )
    }

    pendingDeleteRemoteVideo?.let { target ->
        ObsidianConfirmDialog(
            title = if (target.isComic) "彻底删除软路由密文漫画？" else "彻底删除软路由密文？",
            message = if (target.isComic) {
                "将从软路由永久销毁加密漫画「${target.title}」(${target.pageCount}P · ${Formatters.formatBytes(target.sizeBytes)})，无法恢复。"
            } else {
                "将从软路由永久销毁加密视频「${target.title}」(${Formatters.formatBytes(target.sizeBytes)})，无法恢复。"
            },
            confirmText = "彻底删除",
            onConfirm = { onDeleteRemoteVault?.invoke(target) },
            onDismiss = { pendingDeleteRemoteVideo = null }
        )
    }

    pendingDeleteComic?.let { target ->
        ObsidianConfirmDialog(
            title = "彻底删除加密漫画？",
            message = "将永久销毁密文漫画「${target.title}」(${target.pageCount}P · ${Formatters.formatBytes(target.sizeBytes)})，无法恢复。",
            confirmText = "彻底删除",
            onConfirm = { onDeleteVaultComic?.invoke(target) },
            onDismiss = { pendingDeleteComic = null }
        )
    }
}

@Composable
private fun VaultComicCard(
    comic: VaultComic,
    vaultRepository: VaultRepository,
    coverRevision: Long = 0L,
    transferProgress: RemoteComicTransferProgress? = null,
    onOpen: () -> Unit,
    onChangeCover: (() -> Unit)? = null,
    onUnhide: () -> Unit,
    onPushToRemote: (() -> Unit)? = null,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember(comic.id) { mutableStateOf(false) }
    val transferPct = transferProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }
    val cover by produceState<Bitmap?>(initialValue = null, comic.id, comic.encryptedThumbPath, coverRevision) {
        value = vaultRepository.loadDecryptedComicCover(comic)
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = if (transferProgress != null) ObsidianColors.Emerald else ObsidianColors.Amber.copy(alpha = 0.45f),
        modifier = modifier
            .fillMaxWidth()
            .tactileClickable(pressedScale = 0.965f, onClick = onOpen)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .background(ObsidianColors.AmberGradient)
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
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                ObsidianBadge(
                    text = if (transferPct != null) "上传中 $transferPct%" else "AES-256",
                    color = if (transferPct != null) ObsidianColors.Emerald else ObsidianColors.Amber,
                    filled = true,
                    icon = if (transferPct != null) Icons.Rounded.Router else Icons.Rounded.Lock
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

            if (transferProgress != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(transferProgress.progress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ObsidianColors.Emerald)
                    )
                }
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
                    contentDescription = "加密漫画选项",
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
                            text = { Text("更换封面", color = ObsidianColors.Amber, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                            leadingIcon = { Icon(Icons.Rounded.Image, null, tint = ObsidianColors.Amber, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                menuExpanded = false
                                onChangeCover()
                            }
                        )
                    }
                    if (onPushToRemote != null) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (transferPct != null) "正在加密上传 ($transferPct%)…" else "加密上传至软路由",
                                    color = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            },
                            enabled = transferPct == null,
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.Router,
                                    null,
                                    tint = if (transferPct != null) ObsidianColors.TextMuted else ObsidianColors.Amber,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onPushToRemote()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("移出并还原 CBZ", color = ObsidianColors.Emerald, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Rounded.LockOpen, null, tint = ObsidianColors.Emerald, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onUnhide()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("彻底删除密文", color = ObsidianColors.Danger, fontSize = 13.sp) },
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
private fun RemoteVaultComicCard(
    comic: RemoteVaultVideo,
    coverRevision: Long = 0L,
    coverLoader: (suspend (RemoteVaultVideo) -> Bitmap?)?,
    pullProgress: RemoteVaultPullProgress? = null,
    onOpen: () -> Unit,
    onChangeCover: (() -> Unit)? = null,
    onPullToLocalVault: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember(comic.id) { mutableStateOf(false) }
    val pullPct = pullProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }
    val cover by produceState<Bitmap?>(initialValue = null, comic.id, comic.hasThumbnail, coverRevision) {
        value = if (coverLoader != null) {
            runCatching { coverLoader(comic) }.getOrNull()
        } else null
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = if (pullProgress != null) ObsidianColors.Cyan else ObsidianColors.Amber.copy(alpha = 0.45f),
        modifier = modifier
            .fillMaxWidth()
            .tactileClickable(pressedScale = 0.965f, onClick = onOpen)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF451A03), Color(0xFF78350F), Color(0xFF1E293B))
                    )
                )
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
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier
                        .size(34.dp)
                        .align(Alignment.Center)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
            ) {
                ObsidianBadge(
                    text = if (pullPct != null) "拉回中 $pullPct%" else "密文 CBZ",
                    color = if (pullPct != null) ObsidianColors.Cyan else ObsidianColors.Amber,
                    filled = true,
                    icon = if (pullPct != null) Icons.Rounded.Download else Icons.Rounded.Lock
                )
            }

            if (comic.pageCount > 0) {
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

            if (pullProgress != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(pullProgress.progress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ObsidianColors.Cyan)
                    )
                }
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
                    contentDescription = "远端密文漫画选项",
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
                    DropdownMenuItem(
                        text = { Text("流式解密阅读", color = ObsidianColors.Amber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Rounded.AutoStories, null, tint = ObsidianColors.Amber, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onOpen()
                        }
                    )
                    if (onChangeCover != null) {
                        DropdownMenuItem(
                            text = { Text("更换封面", color = ObsidianColors.Amber, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                            leadingIcon = { Icon(Icons.Rounded.Image, null, tint = ObsidianColors.Amber, modifier = Modifier.size(16.dp)) },
                            onClick = {
                                menuExpanded = false
                                onChangeCover()
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (pullPct != null) "正在加密拉回 ($pullPct%)…" else "加密拉回本机私密空间",
                                color = if (pullPct != null) ObsidianColors.TextMuted else ObsidianColors.Cyan,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        enabled = pullPct == null,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Download,
                                null,
                                tint = if (pullPct != null) ObsidianColors.TextMuted else ObsidianColors.Cyan,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onPullToLocalVault()
                        }
                    )
                    HorizontalDivider(color = ObsidianColors.BorderHairline, modifier = Modifier.padding(vertical = 2.dp))
                    DropdownMenuItem(
                        text = { Text("永久删除远端密文", color = ObsidianColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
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
internal fun ComicTransferProgressList(
    tasks: List<RemoteComicTransferProgress>,
    onCancel: ((String) -> Unit)?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        tasks.forEach { task ->
            val pct = (task.progress * 100f).toInt().coerceIn(0, 100)
            val isUpload = task.direction == ComicTransferDirection.UPLOAD_TO_REMOTE
            val accent = when {
                task.isPrivate -> ObsidianColors.Amber
                isUpload -> ObsidianColors.Emerald
                else -> ObsidianColors.Cyan
            }
            val brush = when {
                task.isPrivate -> ObsidianColors.AmberGradient
                isUpload -> ObsidianColors.EmeraldGradient
                else -> ObsidianColors.PrimaryGradient
            }

            ObsidianCard(
                shape = RoundedCornerShape(14.dp),
                accentBorder = accent,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (isUpload) Icons.Rounded.Router else Icons.Rounded.Download,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = task.title,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "$pct%",
                                style = ObsidianType.TelemetrySmall,
                                color = accent,
                                fontSize = 11.sp
                            )
                            if (onCancel != null) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "取消漫画传输",
                                    tint = ObsidianColors.TextMuted,
                                    modifier = Modifier
                                        .size(17.dp)
                                        .clickable { onCancel(task.id) }
                                )
                            }
                        }
                    }
                    ObsidianProgressTrack(
                        progress = task.progress,
                        brush = brush,
                        height = 4.dp
                    )
                    val detail = buildList {
                        add(task.stageLabel.ifBlank { if (isUpload) "上传漫画至软路由" else "拉回漫画至本机" })
                        if (task.totalBytes > 0L) {
                            add("${Formatters.formatBytes(task.bytesTransferred)} / ${Formatters.formatBytes(task.totalBytes)}")
                        } else if (task.bytesTransferred > 0L) {
                            add(Formatters.formatBytes(task.bytesTransferred))
                        }
                        if (task.speedBytesPerSec > 0L) {
                            add(Formatters.formatSpeed(task.speedBytesPerSec))
                        }
                    }.joinToString(" · ")
                    Text(
                        text = detail,
                        style = ObsidianType.TelemetrySmall,
                        color = ObsidianColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun VaultCryptoProgressList(
    tasks: List<VaultCryptoTaskProgress>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        tasks.forEach { task ->
            val isDecrypt = task.operation == CryptoOperationType.DECRYPT_TO_GALLERY
            val accent = if (isDecrypt) ObsidianColors.Emerald else ObsidianColors.Amber
            val brush = if (isDecrypt) ObsidianColors.EmeraldGradient else ObsidianColors.AmberGradient
            val pct = (task.progress * 100f).toInt().coerceIn(0, 100)

            ObsidianCard(
                shape = RoundedCornerShape(14.dp),
                accentBorder = accent,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (isDecrypt) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = task.title,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (task.isIndeterminate) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(start = 8.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = accent,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "加密中",
                                    style = ObsidianType.TelemetrySmall,
                                    color = accent,
                                    fontSize = 11.sp
                                )
                            }
                        } else {
                            Text(
                                text = "$pct%",
                                style = ObsidianType.TelemetrySmall,
                                color = accent,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                    }

                    if (task.isIndeterminate) {
                        LinearProgressIndicator(
                            color = accent,
                            trackColor = Color.White.copy(alpha = 0.08f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp))
                        )
                    } else {
                        ObsidianProgressTrack(
                            progress = task.progress,
                            brush = brush,
                            height = 4.dp
                        )
                    }

                    val detail = buildList {
                        val stage = task.stageLabel.ifBlank {
                            when (task.operation) {
                                CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT -> "AES-256 加密入库中"
                                CryptoOperationType.DECRYPT_TO_GALLERY -> "AES-256 解密还原中"
                                CryptoOperationType.ENCRYPT_TO_REMOTE_VAULT -> "软路由端 AES-256 加密中"
                            }
                        }
                        add(stage)
                        if (!task.isIndeterminate && task.totalBytes > 0L) {
                            add("${Formatters.formatBytes(task.bytesProcessed)} / ${Formatters.formatBytes(task.totalBytes)}")
                        } else if (task.totalBytes > 0L) {
                            add(Formatters.formatBytes(task.totalBytes))
                        }
                        if (task.speedBytesPerSec > 0L) {
                            add(Formatters.formatSpeed(task.speedBytesPerSec))
                        }
                    }.joinToString(" · ")
                    Text(
                        text = detail,
                        style = ObsidianType.TelemetrySmall,
                        color = ObsidianColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun VaultPullProgressList(
    tasks: List<RemoteVaultPullProgress>,
    onCancel: ((String) -> Unit)?
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tasks.forEach { task ->
            val pct = (task.progress * 100f).toInt().coerceIn(0, 100)
            ObsidianCard(
                shape = RoundedCornerShape(14.dp),
                accentBorder = ObsidianColors.Cyan,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = task.title,
                            color = ObsidianColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "$pct%",
                                style = ObsidianType.TelemetrySmall,
                                color = ObsidianColors.Cyan,
                                fontSize = 11.sp
                            )
                            if (onCancel != null) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "取消拉回",
                                    tint = ObsidianColors.TextMuted,
                                    modifier = Modifier
                                        .size(17.dp)
                                        .clickable { onCancel(task.videoId) }
                                )
                            }
                        }
                    }
                    ObsidianProgressTrack(
                        progress = task.progress,
                        brush = ObsidianColors.PrimaryGradient,
                        height = 4.dp
                    )
                    val detail = buildList {
                        add("加密复制至本机 · 保留远端副本")
                        if (task.totalBytes > 0L) {
                            add("${Formatters.formatBytes(task.bytesCopied)} / ${Formatters.formatBytes(task.totalBytes)}")
                        } else if (task.bytesCopied > 0L) {
                            add(Formatters.formatBytes(task.bytesCopied))
                        }
                        if (task.speedBytesPerSec > 0L) {
                            add(Formatters.formatSpeed(task.speedBytesPerSec))
                        }
                    }.joinToString(" · ")
                    Text(
                        text = detail,
                        style = ObsidianType.TelemetrySmall,
                        color = ObsidianColors.TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RemoteVaultVideoCard(
    video: RemoteVaultVideo,
    previewEngine: VideoFramePreviewEngine,
    okHttpClient: OkHttpClient?,
    streamUrl: String?,
    headers: Map<String, String>,
    vaultKeyProvider: (() -> ByteArray?)?,
    coverRevision: Long = 0L,
    coverLoader: (suspend (RemoteVaultVideo) -> Bitmap?)? = null,
    isPreviewing: Boolean,
    onTogglePreview: () -> Unit,
    pullProgress: RemoteVaultPullProgress? = null,
    onPlay: () -> Unit,
    onPullToLocalVault: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember(video.id) { mutableStateOf(false) }
    val pullPct = pullProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }
    var liveFrame by remember(video.id) { mutableStateOf<Bitmap?>(null) }
    var liveTimestampMs by remember(video.id) { mutableStateOf(0L) }
    var liveProgress by remember(video.id) { mutableStateOf(0f) }
    var previewFailed by remember(video.id) { mutableStateOf(false) }

    val videoCover by produceState<Bitmap?>(initialValue = null, video.id, video.hasThumbnail, coverRevision) {
        value = if (coverLoader != null) {
            runCatching { coverLoader(video) }.getOrNull()
        } else null
    }

    LaunchedEffect(isPreviewing, video.id, streamUrl, video.isComic) {
        if (!isPreviewing || video.isComic) {
            liveFrame = null
            liveTimestampMs = 0L
            liveProgress = 0f
            previewFailed = false
            return@LaunchedEffect
        }
        val keyBytes = vaultKeyProvider?.invoke()
        if (okHttpClient == null || streamUrl.isNullOrBlank() || keyBytes == null) {
            previewFailed = true
            return@LaunchedEffect
        }
        previewFailed = false
        val extractor = previewEngine.openRemoteRealtimeExtractor(
            streamUrl = streamUrl,
            headers = headers,
            okHttpClient = okHttpClient,
            isEncryptedVault = true,
            vaultKeyBytes = keyBytes
        )
        try {
            val resolvedDuration = if (video.durationMs > 0L) video.durationMs else extractor.probeDurationMs()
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
                        if (liveFrame == null && consecutiveFailures >= 3) {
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
        accentBorder = if (isPreviewing) ObsidianColors.Amber else ObsidianColors.Amber.copy(alpha = 0.45f),
        borderWidth = if (isPreviewing) 1.5.dp else 1.dp,
        modifier = modifier
            .fillMaxWidth()
            .tactileCombinedClickable(
                pressedScale = 0.965f,
                rippleColor = ObsidianColors.Amber,
                onClick = onPlay,
                onLongClick = onTogglePreview
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF451A03), Color(0xFF78350F), Color(0xFF1E293B))
                    )
                )
        ) {
            val activeLive = liveFrame
            if (isPreviewing && activeLive != null) {
                Image(
                    bitmap = activeLive.asImageBitmap(),
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (!isPreviewing) {
                if (videoCover != null) {
                    Image(
                        bitmap = videoCover!!.asImageBitmap(),
                        contentDescription = video.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(if (videoCover != null) 34.dp else 40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = if (videoCover != null) 0.44f else 0.56f))
                        .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.55f), CircleShape)
                ) {
                    Icon(
                        imageVector = if (video.isComic) Icons.Rounded.AutoStories else Icons.Rounded.PlayArrow,
                        contentDescription = if (video.isComic) "流式解密阅读漫画" else "流式解密播放",
                        tint = Color.White,
                        modifier = Modifier.size(if (videoCover != null) 19.dp else 22.dp)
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
                    color = ObsidianColors.Amber,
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
                            listOf(
                                Color.Black.copy(alpha = 0.30f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.50f)
                            )
                        )
                    )
            )

            DarkPillTag(
                text = when {
                    pullPct != null -> "拉回中 $pullPct%"
                    video.isComic -> "密文 CBZ"
                    isPreviewing -> "密文实时帧"
                    video.resolutionLabel.isNotBlank() -> "密文 · ${video.resolutionLabel}"
                    else -> "软路由密文"
                },
                accent = if (pullPct != null) ObsidianColors.Cyan else ObsidianColors.Amber,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
            )

            val shownSec = when {
                isPreviewing && activeLive != null -> liveTimestampMs / 1000L
                video.durationMs > 0L -> video.durationMs / 1000L
                else -> 0L
            }
            if (video.isComic && video.pageCount > 0) {
                DarkPillTag(
                    text = "${video.pageCount}P",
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

            if (pullProgress != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(pullProgress.progress.coerceIn(0.02f, 1f))
                            .height(3.dp)
                            .background(ObsidianColors.Cyan)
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
                            .background(ObsidianColors.Amber)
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
                        contentDescription = "远端私密视频操作",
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
                        text = { Text("流式解密播放", color = ObsidianColors.Amber, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Rounded.PlayArrow, null, tint = ObsidianColors.Amber, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onPlay()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (pullPct != null) "正在加密拉回 ($pullPct%)…" else "加密拉回本机保险箱",
                                color = if (pullPct != null) ObsidianColors.TextMuted else ObsidianColors.Cyan,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        enabled = pullPct == null,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Download,
                                null,
                                tint = if (pullPct != null) ObsidianColors.TextMuted else ObsidianColors.Cyan,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onPullToLocalVault()
                        }
                    )
                    HorizontalDivider(color = ObsidianColors.BorderHairline, modifier = Modifier.padding(vertical = 2.dp))
                    DropdownMenuItem(
                        text = { Text("永久删除远端密文", color = ObsidianColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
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
private fun VaultVideoCard(
    video: VaultVideo,
    vaultRepository: VaultRepository,
    previewEngine: VideoFramePreviewEngine,
    cryptoProgress: VaultCryptoTaskProgress? = null,
    isPreviewing: Boolean,
    onTogglePreview: () -> Unit,
    onPlay: () -> Unit,
    onUnhide: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumb by produceState<Bitmap?>(initialValue = null, video.id) {
        value = vaultRepository.loadDecryptedThumbnail(video)
    }

    var sprite by remember(video.id) { mutableStateOf<SpriteSheet?>(null) }
    var previewIdx by remember(video.id) { mutableIntStateOf(0) }
    var liveFrame by remember(video.id) { mutableStateOf<Bitmap?>(null) }
    var liveTimestampMs by remember(video.id) { mutableStateOf(0L) }
    var liveProgress by remember(video.id) { mutableStateOf(0f) }
    var menuExpanded by remember(video.id) { mutableStateOf(false) }
    val cryptoPct = cryptoProgress?.let { (it.progress * 100f).toInt().coerceIn(0, 100) }

    LaunchedEffect(isPreviewing, video.id) {
        if (!isPreviewing) {
            previewIdx = 0
            liveFrame = null
            liveTimestampMs = 0L
            liveProgress = 0f
            return@LaunchedEffect
        }
        val keyBytes = vaultRepository.dataKey()
        val cached = sprite ?: previewEngine.getCachedSprite(
            filePath = video.encryptedFilePath,
            durationMs = video.durationMs,
            isEncryptedVault = true,
            vaultKeyBytes = keyBytes,
            vaultVideoId = video.id
        )?.also { sprite = it }

        if (cached != null) {
            while (isPreviewing) {
                for (i in 0 until cached.frameCount) {
                    previewIdx = i
                    delay(500L)
                }
            }
            return@LaunchedEffect
        }

        val extractor = previewEngine.openRealtimeExtractor(
            filePath = video.encryptedFilePath,
            isEncryptedVault = true,
            vaultKeyBytes = keyBytes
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
            cryptoProgress != null -> ObsidianColors.Emerald
            isPreviewing -> ObsidianColors.Amber
            else -> ObsidianColors.Amber.copy(alpha = 0.45f)
        },
        borderWidth = if (isPreviewing || cryptoProgress != null) 1.5.dp else 1.dp,
        modifier = modifier
            .fillMaxWidth()
            .tactileCombinedClickable(
                pressedScale = 0.965f,
                rippleColor = ObsidianColors.Amber,
                onClick = onPlay,
                onLongClick = onTogglePreview
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(Brush.linearGradient(listOf(Color(0xFF2D225A), Color(0xFF1A1438))))
        ) {
            val activeSprite = sprite
            val activeLive = liveFrame
            if (isPreviewing && activeSprite != null) {
                SpriteTileCanvas(
                    sprite = activeSprite,
                    tile = activeSprite.tileForIndex(previewIdx),
                    modifier = Modifier.fillMaxSize()
                )
            } else if (isPreviewing && activeLive != null) {
                Image(
                    bitmap = activeLive.asImageBitmap(),
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else if (thumb != null) {
                Image(
                    bitmap = thumb!!.asImageBitmap(),
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isPreviewing && activeSprite == null && activeLive == null) {
                CircularProgressIndicator(
                    color = ObsidianColors.Amber,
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
                            .background(ObsidianColors.Emerald)
                    )
                }
            } else if (isPreviewing && (activeSprite != null || activeLive != null)) {
                val frac = if (activeSprite != null) {
                    (previewIdx + 1).toFloat() / activeSprite.frameCount.toFloat()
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
                            .background(ObsidianColors.Amber)
                    )
                }
            }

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

            AnimatedContent(
                targetState = Triple(cryptoPct, isPreviewing, activeSprite != null),
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
                label = "vaultPreviewTag"
            ) { (pct, preview, hasSprite) ->
                DarkPillTag(
                    text = when {
                        pct != null -> "解密中 $pct%"
                        preview && hasSprite -> "密文巡览"
                        preview -> "密文实时帧"
                        else -> video.resolutionLabel
                    },
                    accent = if (pct != null) ObsidianColors.Emerald else ObsidianColors.Amber
                )
            }

            val shownSec = when {
                isPreviewing && activeSprite != null -> activeSprite.timestampForIndex(previewIdx) / 1000L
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
                        contentDescription = "更多操作",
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
                                text = if (cryptoPct != null) "正在解密还原 ($cryptoPct%)…" else "解密还原至相册",
                                color = if (cryptoPct != null) ObsidianColors.TextMuted else ObsidianColors.Emerald,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        },
                        enabled = cryptoPct == null,
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.LockOpen,
                                null,
                                tint = if (cryptoPct != null) ObsidianColors.TextMuted else ObsidianColors.Emerald,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onUnhide()
                        }
                    )
                    HorizontalDivider(color = ObsidianColors.BorderHairline, modifier = Modifier.padding(vertical = 2.dp))
                    DropdownMenuItem(
                        text = { Text("彻底销毁密文", color = ObsidianColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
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
