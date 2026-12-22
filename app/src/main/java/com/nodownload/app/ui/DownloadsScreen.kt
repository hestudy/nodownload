package com.nodownload.app.ui

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.ui.theme.ObsidianColors

@Composable
fun DownloadsScreen(
    tasks: List<DownloadTask>,
    concurrencyLabel: String,
    onOpenConcurrencySettings: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onPlayCompleted: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var tabIndex by remember { mutableIntStateOf(0) }
    var dismissedBatteryTip by remember { mutableStateOf(false) }
    var ignoringBatteryOpt by remember {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true)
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
    val displayList = if (tabIndex == 0) activeTasks else completedTasks

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Canvas)
            .statusBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "下载任务",
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = ObsidianColors.TextPrimary
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(ObsidianColors.Cyan.copy(alpha = 0.14f))
                        .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.28f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "↓ ${Formatters.formatSpeed(totalSpeed)}",
                        color = ObsidianColors.Cyan,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianColors.ElevatedCard)
                        .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(10.dp))
                        .clickable(onClick = onOpenConcurrencySettings)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "并发设置",
                        tint = ObsidianColors.TextPrimary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        // Segmented Switch
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF141A26))
                .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
                .padding(3.dp)
        ) {
            SegmentTab(
                text = "进行中 (${activeTasks.size})",
                selected = tabIndex == 0,
                modifier = Modifier.weight(1f),
                onClick = { tabIndex = 0 }
            )
            SegmentTab(
                text = "已完成 (${completedTasks.size})",
                selected = tabIndex == 1,
                modifier = Modifier.weight(1f),
                onClick = { tabIndex = 1 }
            )
        }

        Spacer(Modifier.height(10.dp))

        if (!ignoringBatteryOpt && !dismissedBatteryTip) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ObsidianColors.Amber.copy(alpha = 0.11f))
                    .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.BatterySaver,
                    contentDescription = null,
                    tint = ObsidianColors.Amber,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "息屏下大视频若被系统限流断流，可关闭本应用电池优化",
                    color = ObsidianColors.TextPrimary,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "去设置",
                    color = ObsidianColors.Amber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                        .clickable {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭提示",
                    tint = ObsidianColors.TextMuted,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { dismissedBatteryTip = true }
                )
            }
            Spacer(Modifier.height(10.dp))
        }

        if (displayList.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Text(
                    text = if (tabIndex == 0) "暂无进行中的下载任务" else "暂无已完成记录",
                    color = ObsidianColors.TextMuted,
                    fontSize = 13.sp
                )
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(displayList, key = { it.id }) { task ->
                    DownloadTaskCard(
                        task = task,
                        onPause = { onPause(task.id) },
                        onResume = { onResume(task.id) },
                        onDelete = { onDelete(task.id) },
                        onPlay = {
                            task.outputFilePath?.let(onPlayCompleted)
                        }
                    )
                }
            }
        }

        // Foreground service & concurrency settings status strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(top = 10.dp, bottom = 78.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.035f))
                .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
                .clickable(onClick = onOpenConcurrencySettings)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (activeTasks.any { it.isActive }) {
                    "前台保活服务运行中 (dataSync)"
                } else {
                    "前台保活服务待命 (点此调并发)"
                },
                color = ObsidianColors.TextSecondary,
                fontSize = 11.sp
            )
            Text(
                text = concurrencyLabel,
                color = ObsidianColors.Emerald,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun SegmentTab(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) Color(0xFF212B3F) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
    ) {
        Text(
            text = text,
            color = if (selected) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
    onPlay: () -> Unit
) {
    val badgeBrush: Brush
    val badgeLabel: String
    val progressBrush: Brush

    when {
        task.status == DownloadStatus.REMUXING -> {
            badgeBrush = ObsidianColors.AmberGradient
            badgeLabel = "MUX"
            progressBrush = ObsidianColors.AmberGradient
        }
        task.status == DownloadStatus.PAUSED -> {
            badgeBrush = Brush.linearGradient(listOf(Color(0xFF475569), Color(0xFF64748B)))
            badgeLabel = if (task.type == MediaType.M3U8) "M3U8" else "MP4"
            progressBrush = Brush.linearGradient(listOf(Color(0xFF64748B), Color(0xFF64748B)))
        }
        task.type == MediaType.MP4 -> {
            badgeBrush = ObsidianColors.EmeraldGradient
            badgeLabel = "MP4"
            progressBrush = ObsidianColors.EmeraldGradient
        }
        else -> {
            badgeBrush = ObsidianColors.PrimaryGradient
            badgeLabel = "M3U8"
            progressBrush = ObsidianColors.PrimaryGradient
        }
    }

    val borderColor = if (task.status == DownloadStatus.DOWNLOADING) {
        ObsidianColors.Cyan.copy(alpha = 0.28f)
    } else {
        ObsidianColors.BorderHairline
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ObsidianColors.ElevatedCard,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = task.status == DownloadStatus.COMPLETED, onClick = onPlay)
    ) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 52.dp, height = 38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(badgeBrush)
                ) {
                    Text(
                        text = badgeLabel,
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (task.qualityLabel != null) "${task.title} ${task.qualityLabel}" else task.title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = task.statusDetail,
                        fontSize = 11.sp,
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

                // Primary Control Button
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    when (task.status) {
                        DownloadStatus.DOWNLOADING, DownloadStatus.QUEUED -> {
                            ControlIconButton(Icons.Rounded.Pause, "暂停", onClick = onPause)
                        }
                        DownloadStatus.PAUSED -> {
                            ControlIconButton(Icons.Rounded.PlayArrow, "继续", onClick = onResume)
                        }
                        DownloadStatus.FAILED -> {
                            ControlIconButton(Icons.Rounded.Refresh, "重试", onClick = onResume)
                        }
                        DownloadStatus.COMPLETED -> {
                            ControlIconButton(Icons.Rounded.PlayArrow, "播放", tint = ObsidianColors.Cyan, onClick = onPlay)
                        }
                        DownloadStatus.REMUXING -> {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(ObsidianColors.Amber.copy(alpha = 0.14f))
                            ) {
                                Text(
                                    text = "${(task.progress * 100).toInt()}%",
                                    color = ObsidianColors.Amber,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    ControlIconButton(
                        Icons.Rounded.DeleteOutline,
                        "删除",
                        tint = ObsidianColors.TextMuted,
                        onClick = onDelete
                    )
                }
            }

            // Smooth Gradient Progress Track
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.08f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(task.progress.coerceIn(0.02f, 1f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(progressBrush)
                )
            }

            // Footer metrics
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val sizeLabel = if (task.totalBytes > 0L) {
                    "${Formatters.formatBytes(task.downloadedBytes)} / ${Formatters.formatBytes(task.totalBytes)}"
                } else {
                    Formatters.formatBytes(task.downloadedBytes)
                }
                Text(text = sizeLabel, color = ObsidianColors.TextSecondary, fontSize = 11.sp)

                val rightLabel = when (task.status) {
                    DownloadStatus.DOWNLOADING -> {
                        val eta = task.etaSeconds?.let { " · 剩 ${Formatters.formatDurationSeconds(it)}" }.orEmpty()
                        "${Formatters.formatSpeed(task.speedBytesPerSec)}$eta"
                    }
                    DownloadStatus.REMUXING -> "即将写入系统相册"
                    DownloadStatus.COMPLETED -> "Movies/noDownload/"
                    DownloadStatus.PAUSED -> "已暂停"
                    DownloadStatus.FAILED -> "点击重试"
                    DownloadStatus.QUEUED -> "队列中"
                }
                Text(
                    text = rightLabel,
                    color = if (task.status == DownloadStatus.DOWNLOADING) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (task.status == DownloadStatus.DOWNLOADING) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun ControlIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color = ObsidianColors.TextPrimary,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(17.dp)
        )
    }
}
