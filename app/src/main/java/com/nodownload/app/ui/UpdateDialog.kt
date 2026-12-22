package com.nodownload.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nodownload.app.download.Formatters
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.update.AppUpdateManager
import com.nodownload.app.update.InstallLaunchResult
import com.nodownload.app.update.ReleaseInfo
import com.nodownload.app.update.UpdateUiState
import java.io.File

@Composable
fun UpdateDialog(
    state: UpdateUiState,
    currentVersion: String,
    updateManager: AppUpdateManager,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var waitingForInstallPermission by remember { mutableStateOf(false) }
    var canInstallNow by remember { mutableStateOf(updateManager.canInstallPackages()) }

    fun triggerInstall(apkFile: File) {
        when (updateManager.installApk(context, apkFile)) {
            InstallLaunchResult.LAUNCHED -> {
                waitingForInstallPermission = false
            }
            InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION -> {
                waitingForInstallPermission = true
                canInstallNow = false
                val opened = updateManager.openUnknownSourcesSettings(context)
                if (opened) {
                    Toast.makeText(
                        context,
                        "请开启「允许来自此来源的应用」，返回后将自动继续安装",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(context, "请在系统设置中允许安装未知应用", Toast.LENGTH_LONG).show()
                }
            }
            InstallLaunchResult.FAILED -> {
                Toast.makeText(context, "无法拉起系统安装器，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openExternalUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }.onFailure {
            Toast.makeText(context, "无法打开链接：${it.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // Resume install automatically when returning from "Install unknown apps" system settings
    DisposableEffect(lifecycleOwner, state, waitingForInstallPermission) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canInstallNow = updateManager.canInstallPackages()
                if (waitingForInstallPermission && canInstallNow && state is UpdateUiState.ReadyToInstall) {
                    waitingForInstallPermission = false
                    triggerInstall(state.apkFile)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = {
            if (state !is UpdateUiState.Verifying) onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = state !is UpdateUiState.Verifying,
            dismissOnClickOutside = state !is UpdateUiState.Downloading && state !is UpdateUiState.Verifying
        )
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = ObsidianColors.SheetSurface,
            border = BorderStroke(1.dp, ObsidianColors.BorderBright),
            shadowElevation = 24.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(ObsidianColors.Cyan.copy(alpha = 0.16f))
                                .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.35f), CircleShape)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = ObsidianColors.Cyan,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = when (state) {
                                    is UpdateUiState.UpdateAvailable -> "发现新版本"
                                    is UpdateUiState.Downloading -> "正在下载更新包"
                                    is UpdateUiState.Verifying -> "正在校验完整性"
                                    is UpdateUiState.ReadyToInstall -> "更新包已就绪"
                                    is UpdateUiState.UpToDate -> "已是最新版本"
                                    is UpdateUiState.Error -> "更新检查异常"
                                    else -> "检查应用更新"
                                },
                                color = ObsidianColors.TextPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "当前版本 v$currentVersion",
                                color = ObsidianColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }

                    if (state !is UpdateUiState.Verifying) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = ObsidianColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Body by state
                when (state) {
                    is UpdateUiState.Idle, is UpdateUiState.Checking -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.ElevatedCard)
                                .padding(16.dp)
                        ) {
                            CircularProgressIndicator(
                                color = ObsidianColors.Cyan,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = "正在从 GitHub Releases 获取最新版本信息…",
                                color = ObsidianColors.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }

                    is UpdateUiState.UpToDate -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.Emerald.copy(alpha = 0.12f))
                                .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.3f), RoundedCornerShape(14.dp))
                                .padding(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = ObsidianColors.Emerald,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "当前 v${state.currentVersion} 已是最新正式版",
                                    color = ObsidianColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "远端最新版本：v${state.latestVersion}",
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SecondaryDialogButton(
                                text = "打开发布页",
                                modifier = Modifier.weight(1f),
                                onClick = { openExternalUrl(AppUpdateManager.GITHUB_RELEASES_PAGE) }
                            )
                            PrimaryDialogButton(
                                text = "知道了",
                                modifier = Modifier.weight(1f),
                                onClick = onDismiss
                            )
                        }
                    }

                    is UpdateUiState.UpdateAvailable -> {
                        ReleaseMetadataCard(
                            currentVersion = state.currentVersion,
                            release = state.release
                        )
                        ReleaseNotesBox(notes = state.release.releaseNotes)

                        PrimaryDialogButton(
                            text = "立即内置更新",
                            icon = Icons.Rounded.Download,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { updateManager.startDownload(state.release) }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "跳过此版本",
                                color = ObsidianColors.TextMuted,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { updateManager.skipVersion(state.release.tagName) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { openExternalUrl(state.release.htmlUrl) }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "浏览器打开 Release",
                                    color = ObsidianColors.Cyan,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = null,
                                    tint = ObsidianColors.Cyan,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }

                    is UpdateUiState.Downloading -> {
                        val percent = (state.progressFraction * 100f).toInt()
                        ReleaseMetadataCard(
                            currentVersion = currentVersion,
                            release = state.release
                        )

                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.ElevatedCard)
                                .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
                                .padding(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${Formatters.formatBytes(state.downloadedBytes)} / ${
                                        if (state.totalBytes > 0L) Formatters.formatBytes(state.totalBytes) else "未知大小"
                                    }",
                                    color = ObsidianColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (state.speedBytesPerSec > 0L) {
                                        "↓ ${Formatters.formatSpeed(state.speedBytesPerSec)} · $percent%"
                                    } else {
                                        "$percent%"
                                    },
                                    color = ObsidianColors.Cyan,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White.copy(alpha = 0.08f))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(state.progressFraction.coerceAtLeast(0.02f))
                                        .height(7.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(ObsidianColors.PrimaryGradient)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SecondaryDialogButton(
                                text = "取消下载",
                                modifier = Modifier.weight(1f),
                                onClick = { updateManager.cancelDownload() }
                            )
                            PrimaryDialogButton(
                                text = "后台下载",
                                modifier = Modifier.weight(1f),
                                onClick = onDismiss
                            )
                        }
                    }

                    is UpdateUiState.Verifying -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.ElevatedCard)
                                .padding(16.dp)
                        ) {
                            CircularProgressIndicator(
                                color = ObsidianColors.Emerald,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = "下载完成，正在核对 APK 的 SHA-256 签名摘要…",
                                color = ObsidianColors.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }

                    is UpdateUiState.ReadyToInstall -> {
                        ReleaseMetadataCard(
                            currentVersion = currentVersion,
                            release = state.release
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.Emerald.copy(alpha = 0.12f))
                                .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = null,
                                tint = ObsidianColors.Emerald,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = if (state.sha256Verified) {
                                        "SHA-256 完整性校验已通过"
                                    } else {
                                        "更新包已下载完成"
                                    },
                                    color = ObsidianColors.Emerald,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (canInstallNow) {
                                        "点击下方按钮拉起系统安装器完成覆盖升级（本地视频与保险箱数据保留）"
                                    } else {
                                        "首次内置安装需在系统设置中开启「允许来自此来源的应用」"
                                    },
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }

                        PrimaryDialogButton(
                            text = if (canInstallNow) "立即安装 v${state.release.versionName}" else "前往授权并安装",
                            icon = Icons.Rounded.SystemUpdate,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { triggerInstall(state.apkFile) }
                        )
                    }

                    is UpdateUiState.Error -> {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.Danger.copy(alpha = 0.12f))
                                .border(1.dp, ObsidianColors.Danger.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                                .padding(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = ObsidianColors.Danger,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = state.message,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.sp,
                                lineHeight = 18.sp
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SecondaryDialogButton(
                                text = "打开发布页",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    openExternalUrl(state.release?.htmlUrl ?: AppUpdateManager.GITHUB_RELEASES_PAGE)
                                }
                            )
                            PrimaryDialogButton(
                                text = "重试",
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val rel = state.release
                                    if (rel != null) {
                                        updateManager.startDownload(rel)
                                    } else {
                                        updateManager.checkForUpdates(silent = false)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReleaseMetadataCard(
    currentVersion: String,
    release: ReleaseInfo
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianColors.ElevatedCard)
            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InfoBadge("v$currentVersion", ObsidianColors.TextSecondary)
                Text("→", color = ObsidianColors.TextMuted, fontSize = 12.sp)
                InfoBadge("v${release.versionName}", ObsidianColors.Emerald)
            }
            Text(
                text = release.apkName,
                color = ObsidianColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (release.apkSizeBytes > 0L) {
            Text(
                text = Formatters.formatBytes(release.apkSizeBytes),
                color = ObsidianColors.Cyan,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun ReleaseNotesBox(notes: String) {
    val cleanNotes = remember(notes) {
        notes.lineSequence()
            .map { line ->
                line.replace(Regex("""^#{1,6}\s+"""), "• ")
                    .replace("**", "")
                    .replace("`", "")
            }
            .joinToString("\n")
            .trim()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 200.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianColors.Canvas.copy(alpha = 0.65f))
            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
            .verticalScroll(rememberScrollState())
            .padding(12.dp)
    ) {
        Text(
            text = "更新日志",
            color = ObsidianColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = cleanNotes,
            color = ObsidianColors.TextPrimary,
            fontSize = 12.sp,
            lineHeight = 18.sp
        )
    }
}

@Composable
private fun PrimaryDialogButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianColors.PrimaryGradient)
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 14.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun SecondaryDialogButton(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(ObsidianColors.InteractiveSurface)
            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 14.dp)
    ) {
        Text(
            text = text,
            color = ObsidianColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
