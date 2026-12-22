package com.nodownload.app.ui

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.m3u8.Variant
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.sniffer.SnifferUiState
import com.nodownload.app.ui.theme.ObsidianColors

private enum class SnifferFilter { ALL, M3U8, MP4 }

/**
 * Consumes leftover vertical scroll/fling inside the scrollable sheet list so
 * scrolling up/down in the list never leaks into ModalBottomSheet swipe-to-dismiss.
 */
internal val ConsumeVerticalSheetDragConnection = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource
    ): Offset = available.copy(x = 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        available.copy(x = 0f)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SnifferBottomSheet(
    snifferState: SnifferUiState,
    defaultPrivateDownload: Boolean,
    onDismiss: () -> Unit,
    onClearAll: () -> Unit,
    onPreview: (media: DetectedMedia, variant: Variant?, isPrivate: Boolean) -> Unit,
    onStartDownload: (media: DetectedMedia, variant: Variant?, isPrivate: Boolean) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var filter by remember { mutableStateOf(SnifferFilter.ALL) }
    var isPrivateDownload by remember(defaultPrivateDownload) { mutableStateOf(defaultPrivateDownload) }

    val m3u8Count = snifferState.items.count { it.type == MediaType.M3U8 }
    val mp4Count = snifferState.items.count { it.type == MediaType.MP4 }

    val filteredItems = remember(snifferState.items, filter) {
        when (filter) {
            SnifferFilter.ALL -> snifferState.items
            SnifferFilter.M3U8 -> snifferState.items.filter { it.type == MediaType.M3U8 }
            SnifferFilter.MP4 -> snifferState.items.filter { it.type == MediaType.MP4 }
        }
    }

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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "已嗅探 ${snifferState.items.size} 个可下载视频",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianColors.TextPrimary
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (snifferState.filteredAdCount > 0) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.06f))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "已滤除 ${snifferState.filteredAdCount} 个广告",
                                fontSize = 10.sp,
                                color = ObsidianColors.TextMuted
                            )
                        }
                    }
                    if (snifferState.items.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(ObsidianColors.Danger.copy(alpha = 0.14f))
                                .border(1.dp, ObsidianColors.Danger.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                                .clickable(onClick = onClearAll)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "清空",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = ObsidianColors.Danger
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭列表",
                            tint = ObsidianColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // Private Vault direct-download toggle (auto-enabled in Private Browsing mode)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (isPrivateDownload) ObsidianColors.Amber.copy(alpha = 0.12f)
                        else Color.White.copy(alpha = 0.04f)
                    )
                    .border(
                        width = 1.dp,
                        color = if (isPrivateDownload) ObsidianColors.Amber.copy(alpha = 0.4f) else ObsidianColors.BorderHairline,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable { isPrivateDownload = !isPrivateDownload }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = if (isPrivateDownload) ObsidianColors.Amber else ObsidianColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Column {
                        Text(
                            text = "私密下载（AES-256 加密 · 不入相册）",
                            color = if (isPrivateDownload) ObsidianColors.Amber else ObsidianColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isPrivateDownload) "完成后直接加密入私密空间，通知栏与历史脱敏" else "普通下载将同步至系统相册 Movies/noDownload/",
                            color = ObsidianColors.TextMuted,
                            fontSize = 10.sp
                        )
                    }
                }
                Switch(
                    checked = isPrivateDownload,
                    onCheckedChange = { isPrivateDownload = it },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White,
                        checkedTrackColor = ObsidianColors.Amber,
                        uncheckedThumbColor = ObsidianColors.TextSecondary,
                        uncheckedTrackColor = ObsidianColors.InteractiveSurface
                    )
                )
            }

            // Filter Pills
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChipPill(
                    label = "全部 (${snifferState.items.size})",
                    selected = filter == SnifferFilter.ALL,
                    onClick = { filter = SnifferFilter.ALL }
                )
                FilterChipPill(
                    label = "M3U8 ($m3u8Count)",
                    selected = filter == SnifferFilter.M3U8,
                    onClick = { filter = SnifferFilter.M3U8 }
                )
                FilterChipPill(
                    label = "MP4 ($mp4Count)",
                    selected = filter == SnifferFilter.MP4,
                    onClick = { filter = SnifferFilter.MP4 }
                )
            }

            if (filteredItems.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp)
                ) {
                    Text(
                        text = "播放页面中的视频后，流媒体地址会自动出现在这里",
                        color = ObsidianColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(380.dp)
                        .nestedScroll(ConsumeVerticalSheetDragConnection)
                ) {
                    items(filteredItems, key = { it.id }) { item ->
                        if (item.variants.isNotEmpty()) {
                            MasterM3u8HeroCard(
                                media = item,
                                onPreview = { variant ->
                                    onPreview(item, variant, isPrivateDownload)
                                },
                                onDownload = { variant ->
                                    onStartDownload(item, variant, isPrivateDownload)
                                    onDismiss()
                                }
                            )
                        } else {
                            CompactMediaCard(
                                media = item,
                                onPreview = {
                                    onPreview(item, null, isPrivateDownload)
                                },
                                onDownload = {
                                    onStartDownload(item, null, isPrivateDownload)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }

            // Header Snapshot Trust Strip
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(ObsidianColors.Emerald.copy(alpha = 0.09f))
                    .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = ObsidianColors.Emerald,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "已自动快照 Referer、Cookie 与 M3U8 正文防失效",
                    color = Color(0xFFA7F3D0),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun FilterChipPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(
                if (selected) ObsidianColors.Cyan.copy(alpha = 0.18f)
                else Color.White.copy(alpha = 0.06f)
            )
            .border(
                width = 1.dp,
                color = if (selected) ObsidianColors.Cyan.copy(alpha = 0.45f) else Color.Transparent,
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (selected) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun MasterM3u8HeroCard(
    media: DetectedMedia,
    onPreview: (Variant) -> Unit,
    onDownload: (Variant) -> Unit
) {
    var selectedIdx by remember(media.id) { mutableIntStateOf(0) }
    val variants = media.variants.take(4)
    val activeVariant = variants.getOrNull(selectedIdx) ?: variants.first()

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color.White.copy(alpha = 0.045f),
        border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.3f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 74.dp, height = 48.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(ObsidianColors.PrimaryGradient)
                        .clickable { onPreview(activeVariant) }
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "预览播放",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "试播",
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = media.displayTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = ObsidianColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        if (media.fromPreviousPage) {
                            InfoBadge("历史页", ObsidianColors.TextMuted)
                        } else {
                            InfoBadge("当前页", ObsidianColors.Emerald)
                        }
                        InfoBadge("M3U8", ObsidianColors.Cyan)
                        if (activeVariant.hasSeparateAudio) InfoBadge("音视频合流", ObsidianColors.Emerald)
                        if (media.isAesEncrypted) InfoBadge("AES-128", ObsidianColors.Amber)
                        InfoBadge("${media.variants.size} 档", ObsidianColors.TextSecondary)
                    }
                }
            }

            Text(
                text = "选择清晰度（Master Playlist）",
                fontSize = 11.sp,
                color = ObsidianColors.TextSecondary
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                variants.forEachIndexed { idx, variant ->
                    val isSel = idx == selectedIdx
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isSel) ObsidianColors.Cyan.copy(alpha = 0.16f)
                                else Color.White.copy(alpha = 0.04f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (isSel) ObsidianColors.Cyan else ObsidianColors.BorderHairline,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { selectedIdx = idx }
                            .padding(vertical = 8.dp, horizontal = 4.dp)
                    ) {
                        Text(
                            text = variant.displayQuality,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isSel) ObsidianColors.Cyan else ObsidianColors.TextPrimary
                        )
                        val bitrate = if (variant.bandwidth > 0L) {
                            "${(variant.bandwidth / 1000)} kbps"
                        } else {
                            variant.resolution ?: "HLS"
                        }
                        Text(
                            text = bitrate,
                            fontSize = 9.5.sp,
                            color = ObsidianColors.TextSecondary,
                            maxLines = 1
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(13.dp))
                        .background(ObsidianColors.InteractiveSurface)
                        .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.4f), RoundedCornerShape(13.dp))
                        .clickable { onPreview(activeVariant) }
                        .padding(horizontal = 14.dp, vertical = 11.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "预览",
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "预览",
                        color = ObsidianColors.Cyan,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(13.dp))
                        .background(ObsidianColors.PrimaryGradient)
                        .clickable { onDownload(activeVariant) }
                        .padding(vertical = 11.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (activeVariant.hasSeparateAudio) {
                                "下载 ${activeVariant.displayQuality} (音视频合流)"
                            } else {
                                "立即下载 ${activeVariant.displayQuality} (MP4)"
                            },
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactMediaCard(
    media: DetectedMedia,
    onPreview: () -> Unit,
    onDownload: () -> Unit
) {
    val accent = if (media.type == MediaType.MP4) ObsidianColors.Emerald else ObsidianColors.Cyan
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.035f),
        border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = media.displayTitle,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (media.fromPreviousPage) {
                        InfoBadge("历史页", ObsidianColors.TextMuted)
                    } else {
                        InfoBadge("当前页", ObsidianColors.Emerald)
                    }
                    InfoBadge(
                        text = when {
                            media.type == MediaType.MP4 -> "MP4 直链"
                            media.isLiveStream -> "直播流"
                            media.isFmp4 -> "M3U8 · fMP4"
                            else -> "M3U8"
                        },
                        color = if (media.isLiveStream) ObsidianColors.Amber else accent
                    )
                    if (media.isAesEncrypted) {
                        InfoBadge("AES-128", ObsidianColors.Amber)
                    }
                    val metaText = when {
                        media.contentLength != null -> Formatters.formatBytes(media.contentLength)
                        media.segmentCount != null -> "${media.segmentCount} 分片"
                        else -> "已捕获 Header"
                    }
                    InfoBadge(metaText, ObsidianColors.TextSecondary)
                }
                if (media.isLiveStream) {
                    Text(
                        text = "提示：实时直播 M3U8 下载仅会截取当前窗口切片",
                        fontSize = 10.sp,
                        color = ObsidianColors.Amber
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(ObsidianColors.InteractiveSurface)
                        .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.4f), RoundedCornerShape(11.dp))
                        .clickable(onClick = onPreview)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "预览播放",
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(11.dp))
                        .clickable(onClick = onDownload)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "下载",
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
