package com.nodownload.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.download.Formatters
import com.nodownload.app.remote.RemoteHealth
import com.nodownload.app.remote.RemoteWorkerSettings
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassSheetSurface
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianDragHandle
import com.nodownload.app.ui.components.ObsidianPrimaryButton
import com.nodownload.app.ui.components.ObsidianSecondaryButton
import com.nodownload.app.ui.components.ObsidianSheetHeader
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RemoteSettingsSheet(
    settings: RemoteWorkerSettings,
    initialHealth: RemoteHealth?,
    onTestConnection: suspend (baseUrl: String, token: String) -> Result<RemoteHealth>,
    onSave: (enabled: Boolean, baseUrl: String, token: String, defaultTargetRemote: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var enabled by remember(settings) { mutableStateOf(settings.enabled) }
    var baseUrl by remember(settings) { mutableStateOf(settings.baseUrl) }
    var token by remember(settings) { mutableStateOf(settings.token) }
    var defaultRemote by remember(settings) { mutableStateOf(settings.defaultTargetRemote) }
    var showToken by remember { mutableStateOf(false) }

    var testing by remember { mutableStateOf(false) }
    var healthResult by remember { mutableStateOf(initialHealth) }
    var errorText by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        scrimColor = ObsidianColors.GlassScrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = null
    ) {
        EnableLiquidWindowBlur()
        LiquidGlassSheetSurface(accent = ObsidianColors.Emerald) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                ObsidianDragHandle()
            }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ObsidianSheetHeader(
                title = "软路由远端下载",
                subtitle = "本机嗅探抓取，经 Mesh 推送至软路由并发下载与远程播放",
                onClose = onDismiss
            )

            // Enable toggle card
            ObsidianCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                                .background(
                                    if (enabled) ObsidianColors.Emerald.copy(alpha = 0.16f)
                                    else ObsidianColors.InteractiveSurface
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Router,
                                contentDescription = null,
                                tint = if (enabled) ObsidianColors.Emerald else ObsidianColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "启用远端下载节点",
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "开启后可在嗅探、下载页与视频库直连软路由",
                                color = ObsidianColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = ObsidianColors.Emerald,
                            uncheckedThumbColor = ObsidianColors.TextSecondary,
                            uncheckedTrackColor = ObsidianColors.InteractiveSurface,
                            uncheckedBorderColor = ObsidianColors.BorderBright
                        )
                    )
                }
            }

            // Endpoint + Token inputs
            ObsidianCard(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "软路由 Mesh / 局域网地址",
                            color = ObsidianColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianColors.Canvas)
                                .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Dns,
                                contentDescription = null,
                                tint = ObsidianColors.Cyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (baseUrl.isEmpty()) {
                                    Text(
                                        text = "例如 http://100.127.244.12:9830",
                                        color = ObsidianColors.TextMuted,
                                        fontSize = 13.sp
                                    )
                                }
                                BasicTextField(
                                    value = baseUrl,
                                    onValueChange = { baseUrl = it },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 13.sp
                                    ),
                                    cursorBrush = SolidColor(ObsidianColors.Cyan),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Bearer Token 鉴权密钥",
                            color = ObsidianColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(ObsidianColors.Canvas)
                                .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = ObsidianColors.Amber,
                                modifier = Modifier.size(16.dp)
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                if (token.isEmpty()) {
                                    Text(
                                        text = "填写 /etc/nodownload-worker.conf 中的 TOKEN",
                                        color = ObsidianColors.TextMuted,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = token,
                                    onValueChange = { token = it },
                                    singleLine = true,
                                    visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                                    textStyle = TextStyle(
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 13.sp
                                    ),
                                    cursorBrush = SolidColor(ObsidianColors.Amber),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Icon(
                                imageVector = if (showToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "显示/隐藏密钥",
                                tint = ObsidianColors.TextSecondary,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clickable { showToken = !showToken }
                            )
                        }
                    }

                    // Default target toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "嗅探默认推给软路由",
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "无痕标签页仍默认本机私密加密下载，防误发共享盘",
                                color = ObsidianColors.TextMuted,
                                fontSize = 10.5.sp
                            )
                        }
                        Switch(
                            checked = defaultRemote,
                            onCheckedChange = { defaultRemote = it },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = ObsidianColors.Cyan,
                                uncheckedThumbColor = ObsidianColors.TextSecondary,
                                uncheckedTrackColor = ObsidianColors.InteractiveSurface,
                                uncheckedBorderColor = ObsidianColors.BorderBright
                            )
                        )
                    }
                }
            }

            // Live health status card
            AnimatedVisibility(visible = healthResult != null || errorText != null) {
                val h = healthResult
                val isOk = errorText == null && h != null && h.mountHealthy
                val accent = if (isOk) ObsidianColors.Emerald else ObsidianColors.Danger
                ObsidianCard(
                    shape = RoundedCornerShape(16.dp),
                    containerColor = accent.copy(alpha = 0.08f),
                    accentBorder = accent,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(13.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Icon(
                                imageVector = if (isOk) Icons.Rounded.CheckCircleOutline else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = when {
                                    errorText != null -> errorText!!
                                    h != null && !h.mountHealthy -> h.mountError ?: "外接存储挂载异常"
                                    h != null -> "连接成功 · ${h.arch} (v${h.version})"
                                    else -> ""
                                },
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (h != null && errorText == null) {
                            Text(
                                text = "目录：${h.outputDir}",
                                color = ObsidianColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ObsidianBadge(
                                    text = "可用 ${Formatters.formatBytes(h.freeSpaceBytes)}",
                                    color = ObsidianColors.Emerald,
                                    icon = Icons.Rounded.Storage
                                )
                                ObsidianBadge(
                                    text = if (h.ffmpegAvailable) "纯Go + FFmpeg" else "纯Go无损合流",
                                    color = ObsidianColors.Cyan
                                )
                                ObsidianBadge(
                                    text = "已存 ${h.libraryCount} 部",
                                    color = ObsidianColors.Amber
                                )
                            }
                        }
                    }
                }
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(modifier = Modifier.weight(0.95f)) {
                    if (testing) {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.ElevatedCard)
                                .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = ObsidianColors.Cyan,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    } else {
                        ObsidianSecondaryButton(
                            text = "测试连接",
                            accent = ObsidianColors.Cyan,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (baseUrl.isBlank()) {
                                    errorText = "请先输入软路由地址"
                                    return@ObsidianSecondaryButton
                                }
                                testing = true
                                errorText = null
                                scope.launch {
                                    val res = onTestConnection(baseUrl.trim(), token.trim())
                                    res.onSuccess {
                                        healthResult = it
                                        errorText = null
                                        if (!enabled) enabled = true
                                    }.onFailure { err ->
                                        healthResult = null
                                        errorText = err.message ?: "无法连接软路由"
                                    }
                                    testing = false
                                }
                            }
                        )
                    }
                }

                ObsidianPrimaryButton(
                    text = "保存配置",
                    modifier = Modifier.weight(1.3f),
                    onClick = {
                        onSave(enabled, baseUrl.trim(), token.trim(), defaultRemote)
                        onDismiss()
                    }
                )
            }
        }
        }
    }
}
