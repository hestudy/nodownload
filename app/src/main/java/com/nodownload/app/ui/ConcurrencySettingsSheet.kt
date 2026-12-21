package com.nodownload.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.download.ConcurrencyRecommendation
import com.nodownload.app.download.DownloadSettings
import com.nodownload.app.ui.theme.ObsidianColors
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
    val effectiveM3u8 = if (settings.autoRecommend) recommendation.m3u8Concurrency else settings.customM3u8Concurrency
    val effectiveMp4 = if (settings.autoRecommend) recommendation.mp4Threads else settings.customMp4Threads

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ObsidianColors.SheetSurface,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.22f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "下载并发数设置",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = ObsidianColors.TextPrimary
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.06f))
                        .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(999.dp))
                        .clickable(onClick = onRefreshRecommendation)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "重新评估",
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(14.dp)
                    )
                    Text("重新评估", color = ObsidianColors.Cyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            // Smart Hardware + Network Telemetry Card
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = ObsidianColors.Cyan.copy(alpha = 0.09f),
                border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.28f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = ObsidianColors.Cyan,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = recommendation.headline,
                            color = ObsidianColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = recommendation.reason,
                        color = ObsidianColors.TextSecondary,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val snap = recommendation.snapshot
                        EnvChip(
                            icon = Icons.Rounded.Wifi,
                            text = snap.networkTier.displayName,
                            color = ObsidianColors.Emerald
                        )
                        EnvChip(
                            icon = Icons.Rounded.Memory,
                            text = "${snap.cpuCores} 核 · ${String.format(Locale.US, "%.1fG", snap.totalRamGb)}",
                            color = ObsidianColors.Amber
                        )
                    }
                }
            }

            // Auto-Recommend Toggle
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ObsidianColors.ElevatedCard,
                border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "按网络与设备性能自动推荐",
                            color = ObsidianColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (settings.autoRecommend) "每次下载自动应用最佳并发数" else "已切换为手动自定义模式",
                            color = ObsidianColors.TextSecondary,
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
                            uncheckedTrackColor = ObsidianColors.InteractiveSurface
                        )
                    )
                }
            }

            // Custom Sliders (dragging any slider smoothly switches to custom mode)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ObsidianColors.ElevatedCard,
                border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ConcurrencySliderRow(
                        title = "M3U8 分片并发协程数",
                        subtitle = "同时拉取的 TS / fMP4 分片数（过高易触发站点限流）",
                        value = effectiveM3u8,
                        recommendedValue = recommendation.m3u8Concurrency,
                        range = 1..12,
                        accent = ObsidianColors.Cyan,
                        onValueChange = onChangeM3u8
                    )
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

            // Action CTA
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(13.dp))
                    .background(ObsidianColors.PrimaryGradient)
                    .clickable {
                        if (!settings.autoRecommend) {
                            onDismiss()
                        } else {
                            onApplyRecommended()
                            onDismiss()
                        }
                    }
                    .padding(vertical = 12.dp)
            ) {
                Text(
                    text = if (settings.autoRecommend) {
                        "已启用智能推荐（M3U8 $effectiveM3u8 / MP4 $effectiveMp4）"
                    } else {
                        "保存自定义并发（M3U8 $effectiveM3u8 / MP4 $effectiveMp4）"
                    },
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun EnvChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    color: Color
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
        Text(text, color = color, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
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
                if (value == recommendedValue) {
                    InfoBadge("推荐", accent)
                }
                Text(
                    text = "$value",
                    color = accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }
        Text(subtitle, color = ObsidianColors.TextMuted, fontSize = 11.sp)
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color.White.copy(alpha = 0.12f)
            )
        )
    }
}
