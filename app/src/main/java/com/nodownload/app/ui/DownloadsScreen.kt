package com.nodownload.app.ui

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.download.DownloadTask
import com.nodownload.app.download.Formatters
import com.nodownload.app.remote.RemoteTask
import com.nodownload.app.sniffer.MediaType
import kotlinx.coroutines.delay
import com.nodownload.app.ui.components.LiquidAtmosphereMode
import com.nodownload.app.ui.components.LiquidGlassBackdrop
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.LocalLiquidBackdropState
import com.nodownload.app.ui.components.ObserveBackdropListScroll
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianConfirmDialog
import com.nodownload.app.ui.components.ObsidianEmptyState
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.ObsidianProgressTrack
import com.nodownload.app.ui.components.ObsidianSegmentedControl
import com.nodownload.app.ui.components.ObsidianStatusDot
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType

@Composable
fun DownloadsScreen(
    tasks: List<DownloadTask>,
    concurrencyLabel: String,
    onOpenConcurrencySettings: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onPlayCompleted: (String) -> Unit,
    onNavigateToBrowser: (() -> Unit)? = null,
    remoteConfigured: Boolean = false,
    remoteTasks: List<RemoteTask> = emptyList(),
    remoteError: String? = null,
    onOpenRemoteSettings: (() -> Unit)? = null,
    onRefreshRemoteTasks: (() -> Unit)? = null,
    onPauseRemote: ((String) -> Unit)? = null,
    onResumeRemote: ((String) -> Unit)? = null,
    onDeleteRemote: ((String) -> Unit)? = null,
    onPlayRemoteFile: ((fileId: String, title: String) -> Unit)? = null,
    onFallbackRemoteToLocal: ((RemoteTask) -> Unit)? = null,
    onSaveFailedComicLocally: ((String) -> Unit)? = null,
    isVideoPlaying: Boolean = false
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var tabIndex by remember { mutableIntStateOf(0) }
    var dismissedBatteryTip by remember { mutableStateOf(false) }
    var pendingDeleteTask by remember { mutableStateOf<DownloadTask?>(null) }
    var pendingDeleteRemoteTask by remember { mutableStateOf<RemoteTask?>(null) }
    var ignoringBatteryOpt by remember {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true)
    }

    LaunchedEffect(remoteConfigured) {
        if (!remoteConfigured && tabIndex > 1) {
            tabIndex = 0
        }
    }

    LaunchedEffect(tabIndex, remoteConfigured, isVideoPlaying) {
        if (remoteConfigured && tabIndex == 2 && !isVideoPlaying && onRefreshRemoteTasks != null) {
            while (true) {
                onRefreshRemoteTasks()
                delay(2000L)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ignoringBatteryOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val activeTasks = remember(tasks) { tasks.filter { it.status != DownloadStatus.COMPLETED } }
    val completedTasks = remember(tasks) { tasks.filter { it.status == DownloadStatus.COMPLETED } }
    val totalSpeed = remember(activeTasks) { activeTasks.sumOf { it.speedBytesPerSec } }
    val hasLiveDownload = remember(activeTasks) { activeTasks.any { it.isActive } }
    val displayList = if (tabIndex == 0) activeTasks else completedTasks

    val navBackdrop = LocalLiquidBackdropState.current
    val localListState = rememberLazyListState()
    val remoteListState = rememberLazyListState()
    ObserveBackdropListScroll(localListState, navBackdrop)
    ObserveBackdropListScroll(remoteListState, navBackdrop)
    LaunchedEffect(tabIndex, activeTasks.size, completedTasks.size, remoteTasks.size) {
        navBackdrop?.invalidate()
    }

    LiquidGlassBackdrop(
        mode = LiquidAtmosphereMode.STANDARD,
        modifier = Modifier.fillMaxSize()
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
                .padding(top = 14.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "下载任务",
                style = ObsidianType.ScreenTitle
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Live Speed Telemetry Capsule (animated entrance/exit when queue activates)
                AnimatedVisibility(
                    visible = totalSpeed > 0L || activeTasks.isNotEmpty(),
                    enter = fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.88f),
                    exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.88f)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(999.dp),
                                tier = LiquidGlassTier.DROPLET,
                                tint = if (totalSpeed > 0L) ObsidianColors.Cyan.copy(alpha = 0.18f) else ObsidianColors.GlassDropletBody,
                                accent = if (totalSpeed > 0L) ObsidianColors.Cyan else null,
                                borderWidth = 1.dp,
                                cornerRadiusHint = 16.dp
                            )
                            .padding(horizontal = 12.dp, vertical = 6.5.dp)
                    ) {
                        ObsidianStatusDot(
                            color = if (totalSpeed > 0L) ObsidianColors.Cyan else ObsidianColors.TextMuted,
                            pulsing = totalSpeed > 0L,
                            size = 6.dp
                        )
                        Text(
                            text = "↓ ${Formatters.formatSpeed(totalSpeed)}",
                            style = ObsidianType.Telemetry,
                            color = if (totalSpeed > 0L) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }

                if (onOpenRemoteSettings != null) {
                    ObsidianIconButton(
                        icon = Icons.Rounded.Router,
                        contentDescription = "软路由设置",
                        size = 36.dp,
                        iconSize = 18.dp,
                        tint = if (remoteConfigured) ObsidianColors.Emerald else ObsidianColors.TextSecondary,
                        containerColor = if (remoteConfigured) ObsidianColors.Emerald.copy(alpha = 0.14f) else ObsidianColors.ElevatedCard,
                        borderColor = if (remoteConfigured) ObsidianColors.Emerald.copy(alpha = 0.42f) else ObsidianColors.BorderBright,
                        onClick = onOpenRemoteSettings
                    )
                }

                ObsidianIconButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "并发设置",
                    size = 36.dp,
                    iconSize = 18.dp,
                    containerColor = ObsidianColors.ElevatedCard,
                    borderColor = ObsidianColors.BorderBright,
                    onClick = onOpenConcurrencySettings
                )
            }
        }

        // Animated Sliding Segmented Control
        val segments = if (remoteConfigured) {
            listOf("进行中 (${activeTasks.size})", "已完成 (${completedTasks.size})", "软路由 (${remoteTasks.size})")
        } else {
            listOf("进行中 (${activeTasks.size})", "已完成 (${completedTasks.size})")
        }
        ObsidianSegmentedControl(
            items = segments,
            selectedIndex = tabIndex.coerceIn(0, segments.lastIndex),
            onSelect = { tabIndex = it }
        )

        Spacer(Modifier.height(12.dp))

        // Battery Optimization Guidance Banner (deferred until tasks exist so empty state stays clean)
        AnimatedVisibility(
            visible = !ignoringBatteryOpt && !dismissedBatteryTip && tasks.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(16.dp),
                            tier = LiquidGlassTier.CARD,
                            tint = ObsidianColors.Amber.copy(alpha = 0.12f),
                            accent = ObsidianColors.Amber,
                            borderWidth = 1.dp,
                            cornerRadiusHint = 16.dp
                        )
                        .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BatterySaver,
                        contentDescription = null,
                        tint = ObsidianColors.Amber,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "息屏下载若被限流，建议关闭电池优化",
                        color = ObsidianColors.TextPrimary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "去设置",
                        color = Color(0xFFFEF3C7),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(999.dp),
                                tier = LiquidGlassTier.DROPLET,
                                tint = Color(0xD43B2406),
                                accent = ObsidianColors.Amber,
                                borderWidth = 0.9.dp,
                                cornerRadiusHint = 14.dp
                            )
                            .tactileClickable(pressedScale = 0.94f) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                    )
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { dismissedBatteryTip = true }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭提示",
                            tint = ObsidianColors.TextMuted,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }

        // Directional horizontal slide between 进行中 <-> 已完成
        AnimatedContent(
            targetState = tabIndex,
            transitionSpec = {
                if (targetState > initialState) {
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 5 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(160)) { -it / 6 } + fadeOut(tween(140)))
                } else {
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 5 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(160)) { it / 6 } + fadeOut(tween(140)))
                }
            },
            modifier = Modifier.weight(1f),
            label = "downloadsTabContent"
        ) { activeTab ->
            if (activeTab == 2 && remoteConfigured) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (!remoteError.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianColors.Danger.copy(alpha = 0.12f))
                                .border(1.dp, ObsidianColors.Danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = remoteError,
                                color = ObsidianColors.Danger,
                                fontSize = 11.5.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (onRefreshRemoteTasks != null) {
                                Text(
                                    text = "重试",
                                    color = ObsidianColors.Cyan,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .clickable { onRefreshRemoteTasks() }
                                )
                            }
                        }
                    }

                    if (remoteTasks.isEmpty()) {
                        ObsidianEmptyState(
                            icon = Icons.Rounded.Router,
                            title = "软路由暂无下载任务",
                            subtitle = "在浏览器嗅探视频后选择「推给软路由」，即可在此实时监控下载进度与无损合流",
                            accent = ObsidianColors.Emerald,
                            actionLabel = if (onNavigateToBrowser != null) "返回浏览视频" else null,
                            onAction = onNavigateToBrowser,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        LazyColumn(
                            state = remoteListState,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(bottom = 112.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(remoteTasks, key = { it.id }) { rTask ->
                                RemoteTaskCard(
                                    task = rTask,
                                    onPause = { onPauseRemote?.invoke(rTask.id) },
                                    onResume = { onResumeRemote?.invoke(rTask.id) },
                                    onRequestDelete = { pendingDeleteRemoteTask = rTask },
                                    onPlay = {
                                        val fid = rTask.outputFileId
                                        if (!fid.isNullOrBlank()) {
                                            onPlayRemoteFile?.invoke(fid, rTask.title)
                                        }
                                    },
                                    onFallbackToLocal = onFallbackRemoteToLocal?.let { cb ->
                                        { cb(rTask) }
                                    },
                                    modifier = Modifier.animateItem()
                                )
                            }
                            item(key = "remote_footer") {
                                DownloadsTelemetryFooter(
                                    hasLiveDownload = hasLiveDownload,
                                    concurrencyLabel = concurrencyLabel,
                                    onOpenConcurrencySettings = onOpenConcurrencySettings,
                                    modifier = Modifier.navigationBarsPadding()
                                )
                            }
                        }
                    }
                }
            } else {
                val tabList = if (activeTab == 0) activeTasks else completedTasks
                if (tabList.isEmpty()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        ObsidianEmptyState(
                            icon = if (activeTab == 0) Icons.Rounded.Downloading else Icons.Rounded.DownloadDone,
                            title = if (activeTab == 0) "暂无进行中的下载任务" else "暂无已完成记录",
                            subtitle = if (activeTab == 0) {
                                "在浏览器播放视频后，点击底部高亮按钮即可并发下载 MP4 或 M3U8"
                            } else {
                                "下载并无损封装后的视频会显示在这里，并自动同步至系统相册"
                            },
                            accent = if (activeTab == 0) ObsidianColors.Cyan else ObsidianColors.Emerald,
                            actionLabel = if (activeTab == 0 && onNavigateToBrowser != null) "返回浏览视频" else null,
                            onAction = onNavigateToBrowser,
                            modifier = Modifier.weight(1f)
                        )
                        DownloadsTelemetryFooter(
                            hasLiveDownload = hasLiveDownload,
                            concurrencyLabel = concurrencyLabel,
                            onOpenConcurrencySettings = onOpenConcurrencySettings,
                            modifier = Modifier
                                .navigationBarsPadding()
                                .padding(bottom = 86.dp)
                        )
                    }
                } else {
                    LazyColumn(
                        state = localListState,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(bottom = 112.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(tabList, key = { it.id }) { task ->
                            DownloadTaskCard(
                                task = task,
                                onPause = { onPause(task.id) },
                                onResume = { onResume(task.id) },
                                onRequestDelete = { pendingDeleteTask = task },
                                onPlay = { task.outputFilePath?.let(onPlayCompleted) },
                                onSaveFailedComicLocally = if (
                                    task.status == DownloadStatus.FAILED &&
                                    task.isRemoteComicUpload &&
                                    onSaveFailedComicLocally != null
                                ) {
                                    { onSaveFailedComicLocally(task.id) }
                                } else null,
                                modifier = Modifier.animateItem()
                            )
                        }
                        item(key = "local_footer") {
                            DownloadsTelemetryFooter(
                                hasLiveDownload = hasLiveDownload,
                                concurrencyLabel = concurrencyLabel,
                                onOpenConcurrencySettings = onOpenConcurrencySettings,
                                modifier = Modifier.navigationBarsPadding()
                            )
                        }
                    }
                }
            }
        }
    }
    }

    pendingDeleteTask?.let { target ->
        ObsidianConfirmDialog(
            title = if (target.status == DownloadStatus.COMPLETED) "移除下载记录？" else "取消并删除任务？",
            message = if (target.status == DownloadStatus.COMPLETED) {
                "将从下载列表中移除「${target.title}」（已同步到相册的视频文件不受影响）。"
            } else {
                "将立即终止「${target.title}」的下载并清理已缓存的临时分片。"
            },
            confirmText = "确认删除",
            onConfirm = { onDelete(target.id) },
            onDismiss = { pendingDeleteTask = null }
        )
    }

    pendingDeleteRemoteTask?.let { target ->
        ObsidianConfirmDialog(
            title = "删除软路由任务？",
            message = "将从软路由任务队列中移除「${target.title}」并清理其临时分片（已完成的成品视频请在视频库删除）。",
            confirmText = "确认删除",
            onConfirm = { onDeleteRemote?.invoke(target.id) },
            onDismiss = { pendingDeleteRemoteTask = null }
        )
    }
}

@Composable
private fun DownloadsTelemetryFooter(
    hasLiveDownload: Boolean,
    concurrencyLabel: String,
    onOpenConcurrencySettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenConcurrencySettings)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier.weight(1f)
        ) {
            ObsidianStatusDot(
                color = if (hasLiveDownload) ObsidianColors.Emerald else ObsidianColors.TextMuted,
                pulsing = hasLiveDownload,
                size = 6.dp
            )
            Text(
                text = if (hasLiveDownload) "前台保活服务运行中" else "保活服务待命",
                color = ObsidianColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = concurrencyLabel,
                style = ObsidianType.TelemetrySmall,
                color = ObsidianColors.Emerald,
                fontSize = 11.sp
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = ObsidianColors.TextMuted,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteTaskCard(
    task: RemoteTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRequestDelete: () -> Unit,
    onPlay: () -> Unit,
    onFallbackToLocal: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val progressBrush = when {
        task.status == DownloadStatus.REMUXING -> ObsidianColors.AmberGradient
        task.status == DownloadStatus.FAILED -> ObsidianColors.DangerGradient
        task.status == DownloadStatus.COMPLETED -> ObsidianColors.EmeraldGradient
        task.status == DownloadStatus.PAUSED -> Brush.linearGradient(listOf(Color(0xFF64748B), Color(0xFF64748B)))
        task.type == MediaType.COMIC -> ObsidianColors.VioletGradient
        else -> ObsidianColors.PrimaryGradient
    }
    val accentBorder = when (task.status) {
        DownloadStatus.FAILED -> ObsidianColors.Danger
        DownloadStatus.REMUXING -> ObsidianColors.Amber
        DownloadStatus.COMPLETED -> ObsidianColors.Emerald
        DownloadStatus.DOWNLOADING -> ObsidianColors.Emerald.copy(alpha = 0.65f)
        else -> null
    }
    val pct = (task.progress * 100f).toInt().coerceIn(0, 100)

    ObsidianCard(
        accentBorder = accentBorder,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 46.dp, height = 34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(progressBrush)
                ) {
                    Text(
                        text = when {
                            task.status == DownloadStatus.REMUXING -> if (task.type == MediaType.COMIC) "CBZ" else "MUX"
                            task.status == DownloadStatus.FAILED -> "失败"
                            task.type == MediaType.COMIC -> "CBZ"
                            task.type == MediaType.M3U8 -> "M3U8"
                            else -> "MP4"
                        },
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = task.title,
                        color = ObsidianColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = task.errorMessage?.takeIf { task.status == DownloadStatus.FAILED }
                            ?: task.statusDetail.ifBlank { "软路由处理中" },
                        color = if (task.status == DownloadStatus.FAILED) ObsidianColors.Danger else ObsidianColors.TextSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (task.status) {
                        DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                            ObsidianIconButton(
                                icon = Icons.Rounded.Pause,
                                contentDescription = "暂停",
                                size = 34.dp,
                                iconSize = 17.dp,
                                tint = ObsidianColors.Amber,
                                onClick = onPause
                            )
                        }
                        DownloadStatus.PAUSED, DownloadStatus.FAILED -> {
                            ObsidianIconButton(
                                icon = Icons.Rounded.Refresh,
                                contentDescription = "恢复/重试",
                                size = 34.dp,
                                iconSize = 17.dp,
                                tint = ObsidianColors.Cyan,
                                onClick = onResume
                            )
                        }
                        DownloadStatus.COMPLETED -> {
                            if (!task.outputFileId.isNullOrBlank()) {
                                ObsidianIconButton(
                                    icon = Icons.Rounded.PlayArrow,
                                    contentDescription = "远程播放",
                                    size = 34.dp,
                                    iconSize = 18.dp,
                                    tint = ObsidianColors.Emerald,
                                    onClick = onPlay
                                )
                            }
                        }
                        DownloadStatus.REMUXING -> {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(34.dp)
                                    .liquidGlassSurface(
                                        shape = CircleShape,
                                        tier = LiquidGlassTier.DROPLET,
                                        tint = ObsidianColors.Amber.copy(alpha = 0.14f),
                                        accent = ObsidianColors.Amber,
                                        borderWidth = 0.9.dp,
                                        cornerRadiusHint = 17.dp
                                    )
                            ) {
                                CircularProgressIndicator(
                                    progress = { task.progress.coerceIn(0.08f, 1f) },
                                    strokeWidth = 2.2.dp,
                                    color = ObsidianColors.Amber,
                                    trackColor = ObsidianColors.Amber.copy(alpha = 0.24f),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    ObsidianIconButton(
                        icon = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除任务",
                        size = 34.dp,
                        iconSize = 17.dp,
                        tint = ObsidianColors.TextMuted,
                        onClick = onRequestDelete
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ObsidianBadge("软路由", ObsidianColors.Emerald, icon = Icons.Rounded.Router)
                task.qualityLabel?.let { q ->
                    ObsidianBadge(q, ObsidianColors.Cyan, filled = true)
                }
                if (task.isAesEncrypted) {
                    ObsidianBadge("AES-128", ObsidianColors.Amber)
                }
                if (task.isFmp4) {
                    ObsidianBadge("fMP4", ObsidianColors.Cyan)
                }
                if (task.totalSegments > 0 && task.status != DownloadStatus.COMPLETED) {
                    val unit = if (task.type == MediaType.COMIC) "页" else "分片"
                    ObsidianBadge("${task.completedSegments}/${task.totalSegments} $unit", ObsidianColors.TextSecondary)
                }
            }

            ObsidianProgressTrack(
                progress = if (task.status == DownloadStatus.COMPLETED) 1f else task.progress,
                brush = progressBrush,
                height = 6.dp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val sizeLabel = if (task.totalBytes > 0L) {
                    "${Formatters.formatBytes(task.downloadedBytes)} / ${Formatters.formatBytes(task.totalBytes)}"
                } else {
                    Formatters.formatBytes(task.downloadedBytes)
                }
                Text(
                    text = sizeLabel,
                    style = ObsidianType.TelemetrySmall,
                    color = ObsidianColors.TextSecondary,
                    fontSize = 11.sp
                )
                Text(
                    text = when (task.status) {
                        DownloadStatus.DOWNLOADING -> "${Formatters.formatSpeed(task.speedBytesPerSec)} · $pct%"
                        DownloadStatus.REMUXING -> "纯Go无损合流 · $pct%"
                        DownloadStatus.COMPLETED -> task.outputFileName ?: "已存至软路由"
                        DownloadStatus.PAUSED -> "已暂停 · $pct%"
                        DownloadStatus.FAILED -> if (task.isAuthOrIpBlocked) "源站拒绝 (403)" else "下载失败"
                        DownloadStatus.QUEUED -> "软路由排队中"
                    },
                    style = ObsidianType.TelemetrySmall,
                    color = when (task.status) {
                        DownloadStatus.DOWNLOADING -> ObsidianColors.Cyan
                        DownloadStatus.COMPLETED -> ObsidianColors.Emerald
                        DownloadStatus.FAILED -> ObsidianColors.Danger
                        else -> ObsidianColors.TextSecondary
                    },
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // One-tap local fallback when router fails (especially 403 IP-bound CDN)
            if (task.status == DownloadStatus.FAILED && onFallbackToLocal != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (task.isAuthOrIpBlocked) ObsidianColors.Amber.copy(alpha = 0.16f)
                            else ObsidianColors.Cyan.copy(alpha = 0.12f)
                        )
                        .border(
                            1.dp,
                            if (task.isAuthOrIpBlocked) ObsidianColors.Amber.copy(alpha = 0.45f)
                            else ObsidianColors.Cyan.copy(alpha = 0.35f),
                            RoundedCornerShape(10.dp)
                        )
                        .tactileClickable(pressedScale = 0.96f, onClick = onFallbackToLocal)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Smartphone,
                        contentDescription = null,
                        tint = if (task.isAuthOrIpBlocked) ObsidianColors.Amber else ObsidianColors.Cyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (task.isAuthOrIpBlocked) "  源站限 IP · 一键改用本机下载" else "  改用本机下载",
                        color = if (task.isAuthOrIpBlocked) ObsidianColors.Amber else ObsidianColors.Cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRequestDelete: () -> Unit,
    onPlay: () -> Unit,
    onSaveFailedComicLocally: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val badgeBrush: Brush
    val badgeLabel: String
    val progressBrush: Brush
    val accentBorder: Color?

    when {
        task.status == DownloadStatus.REMUXING -> {
            badgeBrush = ObsidianColors.AmberGradient
            badgeLabel = if (task.type == MediaType.COMIC) "CBZ" else "MUX"
            progressBrush = ObsidianColors.AmberGradient
            accentBorder = ObsidianColors.Amber
        }
        task.status == DownloadStatus.FAILED -> {
            badgeBrush = ObsidianColors.DangerGradient
            badgeLabel = "失败"
            progressBrush = ObsidianColors.DangerGradient
            accentBorder = ObsidianColors.Danger
        }
        task.status == DownloadStatus.PAUSED -> {
            badgeBrush = Brush.linearGradient(listOf(Color(0xFF334155), Color(0xFF475569)))
            badgeLabel = when (task.type) {
                MediaType.M3U8 -> "M3U8"
                MediaType.COMIC -> "CBZ"
                MediaType.MP4 -> "MP4"
            }
            progressBrush = Brush.linearGradient(listOf(Color(0xFF64748B), Color(0xFF64748B)))
            accentBorder = null
        }
        task.type == MediaType.COMIC -> {
            badgeBrush = ObsidianColors.VioletGradient
            badgeLabel = "CBZ"
            progressBrush = ObsidianColors.VioletGradient
            accentBorder = if (task.status == DownloadStatus.DOWNLOADING) ObsidianColors.VioletSoft else null
        }
        task.type == MediaType.MP4 -> {
            badgeBrush = ObsidianColors.EmeraldGradient
            badgeLabel = "MP4"
            progressBrush = ObsidianColors.EmeraldGradient
            accentBorder = if (task.status == DownloadStatus.DOWNLOADING) ObsidianColors.Emerald else null
        }
        else -> {
            badgeBrush = ObsidianColors.PrimaryGradient
            badgeLabel = "M3U8"
            progressBrush = ObsidianColors.PrimaryGradient
            accentBorder = if (task.status == DownloadStatus.DOWNLOADING) ObsidianColors.Cyan else null
        }
    }

    val pct = (task.progress.coerceIn(0f, 1f) * 100f).toInt()

    ObsidianCard(
        shape = RoundedCornerShape(18.dp),
        accentBorder = accentBorder,
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (task.status == DownloadStatus.COMPLETED) {
                    Modifier.tactileClickable(pressedScale = 0.985f, onClick = onPlay)
                } else Modifier
            )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 48.dp, height = 38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(badgeBrush)
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(11.dp))
                ) {
                    Text(
                        text = badgeLabel,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.4.sp
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = task.title,
                        style = ObsidianType.CardTitle,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = task.statusDetail,
                        fontSize = 11.5.sp,
                        color = when (task.status) {
                            DownloadStatus.REMUXING -> ObsidianColors.Amber
                            DownloadStatus.FAILED -> ObsidianColors.Danger
                            DownloadStatus.COMPLETED -> ObsidianColors.Emerald
                            else -> ObsidianColors.TextSecondary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Action Buttons (36dp ergonomic targets with smooth status morph)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AnimatedContent(
                        targetState = task.status,
                        transitionSpec = {
                            (fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.78f)) togetherWith
                                (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.78f))
                        },
                        label = "taskActionMorph"
                    ) { status ->
                        when (status) {
                            DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                                ObsidianIconButton(
                                    icon = Icons.Rounded.Pause,
                                    contentDescription = "暂停",
                                    size = 36.dp,
                                    onClick = onPause
                                )
                            }
                            DownloadStatus.PAUSED -> {
                                ObsidianIconButton(
                                    icon = Icons.Rounded.PlayArrow,
                                    contentDescription = "继续",
                                    size = 36.dp,
                                    tint = ObsidianColors.Cyan,
                                    borderColor = ObsidianColors.Cyan.copy(alpha = 0.35f),
                                    onClick = onResume
                                )
                            }
                            DownloadStatus.FAILED -> {
                                ObsidianIconButton(
                                    icon = Icons.Rounded.Refresh,
                                    contentDescription = "重试",
                                    size = 36.dp,
                                    tint = ObsidianColors.Amber,
                                    borderColor = ObsidianColors.Amber.copy(alpha = 0.35f),
                                    onClick = onResume
                                )
                            }
                            DownloadStatus.COMPLETED -> {
                                ObsidianIconButton(
                                    icon = Icons.Rounded.PlayArrow,
                                    contentDescription = "播放",
                                    size = 36.dp,
                                    tint = ObsidianColors.Cyan,
                                    containerColor = ObsidianColors.Cyan.copy(alpha = 0.14f),
                                    borderColor = ObsidianColors.Cyan.copy(alpha = 0.35f),
                                    onClick = onPlay
                                )
                            }
                            DownloadStatus.REMUXING -> {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .liquidGlassSurface(
                                            shape = CircleShape,
                                            tier = LiquidGlassTier.DROPLET,
                                            tint = ObsidianColors.Amber.copy(alpha = 0.14f),
                                            accent = ObsidianColors.Amber,
                                            borderWidth = 0.9.dp,
                                            cornerRadiusHint = 18.dp
                                        )
                                ) {
                                    CircularProgressIndicator(
                                        progress = { task.progress.coerceIn(0.08f, 1f) },
                                        color = ObsidianColors.Amber,
                                        trackColor = ObsidianColors.Amber.copy(alpha = 0.24f),
                                        strokeWidth = 2.2.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }

                    ObsidianIconButton(
                        icon = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除",
                        size = 36.dp,
                        tint = ObsidianColors.TextMuted,
                        onClick = onRequestDelete
                    )
                }
            }

            // Optional metadata tags row (quality always visible even on long titles)
            if (task.qualityLabel != null || task.isPrivate || task.isAesEncrypted || task.isFmp4 || task.totalSegments > 0) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    task.qualityLabel?.let { q ->
                        ObsidianBadge(q, ObsidianColors.Cyan, filled = true)
                    }
                    if (task.isPrivate) {
                        ObsidianBadge("私密加密", ObsidianColors.Amber, icon = Icons.Rounded.Lock)
                    }
                    if (task.isAesEncrypted) {
                        ObsidianBadge("AES-128", ObsidianColors.Amber)
                    }
                    if (task.isFmp4) {
                        ObsidianBadge("fMP4", ObsidianColors.Cyan)
                    }
                    if (task.totalSegments > 0 && task.status != DownloadStatus.COMPLETED) {
                        ObsidianBadge(
                            text = "${task.completedSegments}/${task.totalSegments} 分片",
                            color = ObsidianColors.TextSecondary
                        )
                    }
                }
            }

            // Smooth Animated Gradient Progress Track
            ObsidianProgressTrack(
                progress = if (task.status == DownloadStatus.COMPLETED) 1f else task.progress,
                brush = progressBrush,
                height = 6.dp
            )

            // Footer Tabular Telemetry Metrics
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val sizeLabel = if (task.totalBytes > 0L) {
                    "${Formatters.formatBytes(task.downloadedBytes)} / ${Formatters.formatBytes(task.totalBytes)}"
                } else {
                    Formatters.formatBytes(task.downloadedBytes)
                }
                Text(
                    text = sizeLabel,
                    style = ObsidianType.TelemetrySmall,
                    color = ObsidianColors.TextSecondary,
                    fontSize = 11.sp
                )

                val rightLabel = when (task.status) {
                    DownloadStatus.DOWNLOADING -> {
                        val eta = task.etaSeconds?.let { " · 剩 ${Formatters.formatDurationSeconds(it)}" }.orEmpty()
                        "${Formatters.formatSpeed(task.speedBytesPerSec)}$eta · $pct%"
                    }
                    DownloadStatus.REMUXING -> "正在无损封装 MP4 · $pct%"
                    DownloadStatus.COMPLETED -> if (task.isPrivate) "已加密存入私密空间" else "Movies/noDownload/"
                    DownloadStatus.PAUSED -> "已暂停 · $pct%"
                    DownloadStatus.FAILED -> "点击右侧图标重试"
                    DownloadStatus.QUEUED -> "等待调度中"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (task.status == DownloadStatus.COMPLETED) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircleOutline,
                            contentDescription = null,
                            tint = ObsidianColors.Emerald,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Text(
                        text = rightLabel,
                        style = ObsidianType.TelemetrySmall,
                        color = when (task.status) {
                            DownloadStatus.DOWNLOADING -> ObsidianColors.Cyan
                            DownloadStatus.COMPLETED -> ObsidianColors.Emerald
                            DownloadStatus.FAILED -> ObsidianColors.Danger
                            else -> ObsidianColors.TextSecondary
                        },
                        fontSize = 11.sp,
                        fontWeight = if (task.status == DownloadStatus.DOWNLOADING) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }

            if (task.status == DownloadStatus.FAILED && onSaveFailedComicLocally != null) {
                val accent = if (task.isPrivate) ObsidianColors.Amber else ObsidianColors.Cyan
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .border(1.dp, accent.copy(alpha = 0.42f), RoundedCornerShape(10.dp))
                        .tactileClickable(pressedScale = 0.96f, onClick = onSaveFailedComicLocally)
                ) {
                    Icon(
                        imageVector = if (task.isPrivate) Icons.Rounded.Lock else Icons.Rounded.Smartphone,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = if (task.isPrivate) "  上传失败 · 加密保存到本机私密空间" else "  上传失败 · 保存到本机漫画库",
                        color = accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
