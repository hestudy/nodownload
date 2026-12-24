package com.nodownload.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.ObsidianPrimaryButton
import com.nodownload.app.ui.components.ObsidianProgressTrack
import com.nodownload.app.ui.components.ObsidianSecondaryButton
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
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
        EnableLiquidWindowBlur()
        UpdateDialogContent(
            state = state,
            currentVersion = currentVersion,
            canInstallNow = canInstallNow,
            onStartDownload = { updateManager.startDownload(it) },
            onCancelDownload = { updateManager.cancelDownload() },
            onSkipVersion = { updateManager.skipVersion(it) },
            onRetryCheck = { updateManager.checkForUpdates(silent = false) },
            onTriggerInstall = { triggerInstall(it) },
            onOpenExternalUrl = { openExternalUrl(it) },
            onDismiss = onDismiss
        )
    }
}

@Composable
internal fun UpdateDialogContent(
    state: UpdateUiState,
    currentVersion: String,
    canInstallNow: Boolean,
    onStartDownload: (ReleaseInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onSkipVersion: (String) -> Unit,
    onRetryCheck: () -> Unit,
    onTriggerInstall: (File) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val accent = when (state) {
        is UpdateUiState.UpToDate, is UpdateUiState.ReadyToInstall -> ObsidianColors.Emerald
        is UpdateUiState.Error -> ObsidianColors.Danger
        else -> ObsidianColors.Cyan
    }

    ObsidianCard(
        shape = RoundedCornerShape(28.dp),
        containerColor = ObsidianColors.GlassElevatedBody,
        accentBorder = accent,
        borderWidth = 1.2.dp,
        tier = LiquidGlassTier.ELEVATED,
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
                            .clip(RoundedCornerShape(12.dp))
                            .background(accent.copy(alpha = 0.15f))
                            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
                            style = ObsidianType.TelemetrySmall,
                            color = ObsidianColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }

                if (state !is UpdateUiState.Verifying) {
                    ObsidianIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        size = 32.dp,
                        iconSize = 17.dp,
                        tint = ObsidianColors.TextSecondary,
                        onClick = onDismiss
                    )
                }
            }

            // Body by state (smooth crossfade transition across update lifecycle states)
            AnimatedContent(
                targetState = state::class,
                transitionSpec = {
                    (fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                        scaleIn(tween(200), initialScale = 0.98f)) togetherWith
                        fadeOut(tween(130))
                },
                label = "updateStateBody"
            ) { _ ->
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    when (state) {
                is UpdateUiState.Idle, is UpdateUiState.Checking -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianColors.ElevatedCard)
                            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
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
                            .background(ObsidianColors.Emerald.copy(alpha = 0.11f))
                            .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.30f), RoundedCornerShape(14.dp))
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
                                style = ObsidianType.TelemetrySmall,
                                color = ObsidianColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ObsidianSecondaryButton(
                            text = "打开发布页",
                            modifier = Modifier.weight(1f),
                            onClick = { onOpenExternalUrl(AppUpdateManager.GITHUB_RELEASES_PAGE) }
                        )
                        ObsidianPrimaryButton(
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

                    ObsidianPrimaryButton(
                        text = "立即内置更新",
                        icon = Icons.Rounded.Download,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onStartDownload(state.release) }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "跳过此版本",
                            color = ObsidianColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onSkipVersion(state.release.tagName) }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenExternalUrl(state.release.htmlUrl) }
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
                        verticalArrangement = Arrangement.spacedBy(9.dp),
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
                                style = ObsidianType.TelemetrySmall,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.sp
                            )
                            Text(
                                text = if (state.speedBytesPerSec > 0L) {
                                    "↓ ${Formatters.formatSpeed(state.speedBytesPerSec)} · $percent%"
                                } else {
                                    "$percent%"
                                },
                                style = ObsidianType.Telemetry,
                                color = ObsidianColors.Cyan,
                                fontSize = 12.sp
                            )
                        }

                        ObsidianProgressTrack(
                            progress = state.progressFraction,
                            brush = ObsidianColors.PrimaryGradient,
                            height = 7.dp
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        ObsidianSecondaryButton(
                            text = "取消下载",
                            modifier = Modifier.weight(1f),
                            onClick = onCancelDownload
                        )
                        ObsidianPrimaryButton(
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
                            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(14.dp))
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
                            .background(ObsidianColors.Emerald.copy(alpha = 0.11f))
                            .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.34f), RoundedCornerShape(14.dp))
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

                    ObsidianPrimaryButton(
                        text = if (canInstallNow) "立即安装 v${state.release.versionName}" else "前往授权并安装",
                        icon = Icons.Rounded.SystemUpdate,
                        brush = ObsidianColors.EmeraldGradient,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { onTriggerInstall(state.apkFile) }
                    )
                }

                is UpdateUiState.Error -> {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(ObsidianColors.Danger.copy(alpha = 0.11f))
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
                        ObsidianSecondaryButton(
                            text = "打开发布页",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                onOpenExternalUrl(state.release?.htmlUrl ?: AppUpdateManager.GITHUB_RELEASES_PAGE)
                            }
                        )
                        ObsidianPrimaryButton(
                            text = "重试",
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val rel = state.release
                                if (rel != null) onStartDownload(rel) else onRetryCheck()
                            }
                        )
                    }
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
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = RoundedCornerShape(14.dp),
                tier = LiquidGlassTier.RECESSED,
                tint = ObsidianColors.GlassRecessedBody,
                borderWidth = 0.65.dp,
                cornerRadiusHint = 14.dp
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ObsidianBadge("v$currentVersion", ObsidianColors.TextSecondary)
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = ObsidianColors.TextSecondary,
                    modifier = Modifier.size(13.dp)
                )
                ObsidianBadge("v${release.versionName}", ObsidianColors.Emerald, filled = true)
            }
            if (release.apkSizeBytes > 0L) {
                Text(
                    text = Formatters.formatBytes(release.apkSizeBytes),
                    style = ObsidianType.Telemetry,
                    color = ObsidianColors.Cyan,
                    fontSize = 12.sp
                )
            }
        }
        Text(
            text = release.apkName,
            color = ObsidianColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ReleaseNotesBox(notes: String) {
    val items = remember(notes) {
        notes.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .filterNot { it.matches(Regex("""^#{1,6}\s*(本次更新|更新日志|更新内容|Release Notes|What's Changed)\s*$""", RegexOption.IGNORE_CASE)) }
            .map { line ->
                line.replace(Regex("""^#{1,6}\s+"""), "")
                    .replace(Regex("""^[-*•]\s+"""), "")
                    .replace("**", "")
                    .replace("`", "")
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .toList()
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 200.dp)
            .liquidGlassSurface(
                shape = RoundedCornerShape(14.dp),
                tier = LiquidGlassTier.RECESSED,
                tint = androidx.compose.ui.graphics.Color(0x6B060B16),
                borderWidth = 0.65.dp,
                cornerRadiusHint = 14.dp
            )
            .verticalScroll(rememberScrollState())
            .padding(13.dp)
    ) {
        Text(
            text = "更新日志",
            color = ObsidianColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        items.forEach { bullet ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = "•",
                    color = ObsidianColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 18.sp
                )
                Text(
                    text = bullet,
                    color = ObsidianColors.TextPrimary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}
