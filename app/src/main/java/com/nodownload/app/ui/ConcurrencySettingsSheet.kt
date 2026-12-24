package com.nodownload.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.download.ConcurrencyRecommendation
import com.nodownload.app.download.DownloadSettings
import com.nodownload.app.ui.components.AnimatedCounterText
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassSheetSurface
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianDragHandle
import com.nodownload.app.ui.components.ObsidianPrimaryButton
import com.nodownload.app.ui.components.ObsidianSecondaryButton
import com.nodownload.app.ui.components.ObsidianSheetHeader
import com.nodownload.app.ui.components.ObsidianSlider
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConcurrencySettingsSheet(
    settings: DownloadSettings,
    recommendation: ConcurrencyRecommendation,
    onRefreshRecommendation: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
    onChangeM3u8: (Int) -> Unit,
    onChangeMp4: (Int) -> Unit,
    onApplyRecommended: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.Transparent,
        scrimColor = ObsidianColors.GlassScrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = null
    ) {
        EnableLiquidWindowBlur()
        LiquidGlassSheetSurface(accent = ObsidianColors.Cyan) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                ObsidianDragHandle()
            }
            ConcurrencySettingsContent(
                settings = settings,
                recommendation = recommendation,
                onRefreshRecommendation = onRefreshRecommendation,
                onToggleAuto = onToggleAuto,
                onChangeM3u8 = onChangeM3u8,
                onChangeMp4 = onChangeMp4,
                onApplyRecommended = onApplyRecommended,
                onDismiss = onDismiss
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConcurrencySettingsContent(
    settings: DownloadSettings,
    recommendation: ConcurrencyRecommendation,
    onRefreshRecommendation: () -> Unit,
    onToggleAuto: (Boolean) -> Unit,
    onChangeM3u8: (Int) -> Unit,
    onChangeMp4: (Int) -> Unit,
    onApplyRecommended: () -> Unit,
    onDismiss: () -> Unit
) {
    val effectiveM3u8 = if (settings.autoRecommend) recommendation.m3u8Concurrency else settings.customM3u8Concurrency
    val effectiveMp4 = if (settings.autoRecommend) recommendation.mp4Threads else settings.customMp4Threads
    var refreshSpinCount by remember { mutableIntStateOf(0) }
    val refreshAngle by animateFloatAsState(
        targetValue = refreshSpinCount * 360f,
        animationSpec = tween(520, easing = FastOutSlowInEasing),
        label = "refreshSpin"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ObsidianSheetHeader(
            title = "下载并发调优",
            subtitle = "动态平衡网络吞吐与 CDN 防限流阈值",
            onClose = onDismiss,
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .height(34.dp)
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(999.dp),
                            tier = LiquidGlassTier.DROPLET,
                            tint = ObsidianColors.Cyan.copy(alpha = 0.16f),
                            accent = ObsidianColors.Cyan,
                            borderWidth = 1.dp,
                            cornerRadiusHint = 17.dp
                        )
                        .tactileClickable(pressedScale = 0.93f, haptic = true) {
                            refreshSpinCount++
                            onRefreshRecommendation()
                        }
                        .padding(horizontal = 11.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "重新评估",
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier
                            .size(14.dp)
                            .graphicsLayer { rotationZ = refreshAngle }
                    )
                    Text("重测", color = ObsidianColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        )

        // Smart Hardware + Network Telemetry Card (recessed smoked well inside sheet)
        ObsidianCard(
            shape = RoundedCornerShape(18.dp),
            containerColor = Color(0x660A1E33),
            accentBorder = ObsidianColors.Cyan,
            borderWidth = 0.75.dp,
            tier = LiquidGlassTier.RECESSED,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = recommendation.headline,
                        style = ObsidianType.Telemetry,
                        fontSize = 13.5.sp
                    )
                }
                val snap = recommendation.snapshot
                val conciseSummary = when {
                    snap.isPowerSaveMode -> "检测到省电模式，已适当降低并发以保障续航"
                    snap.isLowRamDevice -> "轻内存设备策略，保守并发防止后台回收"
                    snap.networkTier == com.nodownload.app.download.NetworkTier.CELLULAR -> "移动网络下控制连接数，降低断流概率"
                    else -> "兼顾高吞吐速率与防 CDN 限流阈值"
                }
                Text(
                    text = conciseSummary,
                    color = ObsidianColors.TextSecondary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.5.sp
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val bwSuffix = if (snap.downstreamMbps > 0) " · ${snap.downstreamMbps} Mbps" else ""
                    ObsidianBadge(
                        text = "${snap.networkTier.displayName}$bwSuffix",
                        color = ObsidianColors.Emerald,
                        icon = Icons.Rounded.Wifi
                    )
                    ObsidianBadge(
                        text = "${snap.cpuCores} 核 · ${String.format(Locale.US, "%.1fG RAM", snap.totalRamGb)}",
                        color = ObsidianColors.Amber,
                        icon = Icons.Rounded.Memory
                    )
                }
            }
        }

        // Auto-Recommend Toggle (recessed inside sheet)
        ObsidianCard(
            shape = RoundedCornerShape(16.dp),
            containerColor = ObsidianColors.GlassRecessedBody,
            borderWidth = 0.7.dp,
            tier = LiquidGlassTier.RECESSED,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "自动应用智能推荐",
                        color = ObsidianColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (settings.autoRecommend) "每次任务启动按当前网络实时匹配" else "已切换为手动指定并发参数",
                        color = ObsidianColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = settings.autoRecommend,
                    onCheckedChange = onToggleAuto,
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

        // Custom Sliders (recessed inside sheet)
        ObsidianCard(
            shape = RoundedCornerShape(16.dp),
            containerColor = ObsidianColors.GlassRecessedBody,
            borderWidth = 0.7.dp,
            tier = LiquidGlassTier.RECESSED,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ConcurrencySliderRow(
                    title = "M3U8 分片并发协程",
                    subtitle = "同时拉取的 TS / fMP4 分片数（过高易触发站点限流）",
                    value = effectiveM3u8,
                    recommendedValue = recommendation.m3u8Concurrency,
                    range = 1..12,
                    accent = ObsidianColors.Cyan,
                    onValueChange = onChangeM3u8
                )
                HorizontalDivider(color = ObsidianColors.BorderHairline)
                ConcurrencySliderRow(
                    title = "MP4 Range 多线程数",
                    subtitle = "单个大 MP4 文件拆分的并发下载连接数",
                    value = effectiveMp4,
                    recommendedValue = recommendation.mp4Threads,
                    range = 1..8,
                    accent = ObsidianColors.Emerald,
                    onValueChange = onChangeMp4
                )
            }
        }

        // Honest Action CTA with smooth state morph between Auto <-> Custom
        AnimatedContent(
            targetState = settings.autoRecommend,
            transitionSpec = {
                fadeIn(tween(180)) togetherWith fadeOut(tween(130))
            },
            label = "concurrencyCtaMorph"
        ) { isAuto ->
            if (isAuto) {
                ObsidianSecondaryButton(
                    text = "已启用智能推荐 · 完成",
                    accent = ObsidianColors.Cyan,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onDismiss
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ObsidianSecondaryButton(
                        text = "恢复推荐",
                        modifier = Modifier.weight(0.9f),
                        onClick = { onApplyRecommended() }
                    )
                    ObsidianPrimaryButton(
                        text = "保存 (M3U8 $effectiveM3u8 / MP4 $effectiveMp4)",
                        modifier = Modifier.weight(1.4f),
                        onClick = onDismiss
                    )
                }
            }
        }
    }
}

@Composable
private fun ConcurrencySliderRow(
    title: String,
    subtitle: String,
    value: Int,
    recommendedValue: Int,
    range: IntRange,
    accent: Color,
    onValueChange: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, color = ObsidianColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(
                    visible = value == recommendedValue,
                    enter = fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.85f),
                    exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.85f)
                ) {
                    ObsidianBadge("推荐值", accent)
                }
                AnimatedCounterText(
                    count = value,
                    style = ObsidianType.Telemetry,
                    color = accent,
                    fontSize = 16.sp
                )
            }
        }
        Text(subtitle, color = ObsidianColors.TextMuted, fontSize = 11.sp)
        val span = (range.last - range.first).coerceAtLeast(1).toFloat()
        val recFraction = ((recommendedValue - range.first) / span).coerceIn(0f, 1f)
        ObsidianSlider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0),
            recommendedFraction = recFraction,
            accent = accent,
            modifier = Modifier.fillMaxWidth()
        )
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp)
        ) {
            val labelW = 46.dp
            val recCenterX = maxWidth * recFraction
            val clampedX = (recCenterX - labelW / 2).coerceIn(22.dp, (maxWidth - labelW - 22.dp).coerceAtLeast(22.dp))
            Text(
                text = "${range.first}",
                style = ObsidianType.TelemetrySmall,
                color = ObsidianColors.TextMuted,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterStart)
            )
            Text(
                text = "推荐 $recommendedValue",
                style = ObsidianType.TelemetrySmall,
                color = accent.copy(alpha = 0.88f),
                fontSize = 10.sp,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = clampedX)
            )
            Text(
                text = "${range.last}",
                style = ObsidianType.TelemetrySmall,
                color = ObsidianColors.TextMuted,
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.CenterEnd)
            )
        }
    }
}
