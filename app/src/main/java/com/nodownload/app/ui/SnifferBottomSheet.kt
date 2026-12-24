package com.nodownload.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Brush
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
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassSheetSurface
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianDragHandle
import com.nodownload.app.ui.components.ObsidianEmptyState
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.ObsidianPrimaryButton
import com.nodownload.app.ui.components.ObsidianSecondaryButton
import com.nodownload.app.ui.components.ObsidianSheetHeader
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType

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
    onPreview: (media: DetectedMedia, variant: Variant?, isPrivate: Boolean, sendToRemote: Boolean) -> Unit,
    onStartDownload: (media: DetectedMedia, variant: Variant?, isPrivate: Boolean) -> Unit,
    remoteConfigured: Boolean = false,
    defaultRemoteDownload: Boolean = false,
    onStartRemoteDownload: ((media: DetectedMedia, variant: Variant?, isPrivate: Boolean) -> Unit)? = null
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
        LiquidGlassSheetSurface(
            accent = if (defaultPrivateDownload) ObsidianColors.Amber else ObsidianColors.Cyan
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                ObsidianDragHandle()
            }
            SnifferSheetContent(
                snifferState = snifferState,
                defaultPrivateDownload = defaultPrivateDownload,
                onDismiss = onDismiss,
                onClearAll = onClearAll,
                onPreview = onPreview,
                onStartDownload = onStartDownload,
                remoteConfigured = remoteConfigured,
                defaultRemoteDownload = defaultRemoteDownload,
                onStartRemoteDownload = onStartRemoteDownload
            )
        }
    }
}

@Composable
internal fun SnifferSheetContent(
    snifferState: SnifferUiState,
    defaultPrivateDownload: Boolean,
    onDismiss: () -> Unit,
    onClearAll: () -> Unit,
    onPreview: (media: DetectedMedia, variant: Variant?, isPrivate: Boolean, sendToRemote: Boolean) -> Unit,
    onStartDownload: (media: DetectedMedia, variant: Variant?, isPrivate: Boolean) -> Unit,
    remoteConfigured: Boolean = false,
    defaultRemoteDownload: Boolean = false,
    onStartRemoteDownload: ((media: DetectedMedia, variant: Variant?, isPrivate: Boolean) -> Unit)? = null
) {
    var filter by remember { mutableStateOf(SnifferFilter.ALL) }
    var isPrivateDownload by remember(defaultPrivateDownload) { mutableStateOf(defaultPrivateDownload) }
    var sendToRemote by remember(remoteConfigured, defaultRemoteDownload, defaultPrivateDownload) {
        mutableStateOf(remoteConfigured && defaultRemoteDownload && !defaultPrivateDownload)
    }
    val effectiveSendToRemote = sendToRemote && remoteConfigured && onStartRemoteDownload != null

    val m3u8Count = remember(snifferState.items) { snifferState.items.count { it.type == MediaType.M3U8 } }
    val mp4Count = remember(snifferState.items) { snifferState.items.count { it.type == MediaType.MP4 } }

    val filteredItems = remember(snifferState.items, filter) {
        when (filter) {
            SnifferFilter.ALL -> snifferState.items
            SnifferFilter.M3U8 -> snifferState.items.filter { it.type == MediaType.M3U8 }
            SnifferFilter.MP4 -> snifferState.items.filter { it.type == MediaType.MP4 }
        }
    }

    val privateBg by animateColorAsState(
        targetValue = if (isPrivateDownload) ObsidianColors.Amber.copy(alpha = 0.12f) else ObsidianColors.ElevatedCard,
        animationSpec = tween(200),
        label = "privateToggleBg"
    )
    val privateBorder by animateColorAsState(
        targetValue = if (isPrivateDownload) ObsidianColors.Amber.copy(alpha = 0.42f) else ObsidianColors.BorderHairline,
        animationSpec = tween(200),
        label = "privateToggleBorder"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        ObsidianSheetHeader(
            title = "已嗅探 ${snifferState.items.size} 个视频流",
            subtitle = if (snifferState.filteredAdCount > 0) {
                "已自动过滤 ${snifferState.filteredAdCount} 个贴片广告或短片"
            } else {
                "支持在线试播确认后再并发下载"
            },
            onClose = onDismiss,
            trailing = {
                if (snifferState.items.isNotEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(34.dp)
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(999.dp),
                                tier = LiquidGlassTier.DROPLET,
                                tint = ObsidianColors.Danger.copy(alpha = 0.16f),
                                accent = ObsidianColors.Danger,
                                borderWidth = 1.dp,
                                cornerRadiusHint = 17.dp
                            )
                            .tactileClickable(pressedScale = 0.94f, onClick = onClearAll)
                            .padding(horizontal = 13.dp)
                    ) {
                        Text(
                            text = "清空",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = ObsidianColors.Danger
                        )
                    }
                }
            }
        )

        // Optional Local vs Remote Router target switcher
        if (remoteConfigured && onStartRemoteDownload != null) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val localSelected = !sendToRemote
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (localSelected) ObsidianColors.Cyan.copy(alpha = 0.16f)
                            else ObsidianColors.ElevatedCard
                        )
                        .border(
                            1.dp,
                            if (localSelected) ObsidianColors.Cyan.copy(alpha = 0.45f)
                            else ObsidianColors.BorderHairline,
                            RoundedCornerShape(12.dp)
                        )
                        .tactileClickable(pressedScale = 0.96f) { sendToRemote = false }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Smartphone,
                        contentDescription = null,
                        tint = if (localSelected) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "本机下载",
                        color = if (localSelected) ObsidianColors.Cyan else ObsidianColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (localSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }

                val remoteSelected = sendToRemote
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            if (remoteSelected) ObsidianColors.Emerald.copy(alpha = 0.16f)
                            else ObsidianColors.ElevatedCard
                        )
                        .border(
                            1.dp,
                            if (remoteSelected) ObsidianColors.Emerald.copy(alpha = 0.48f)
                            else ObsidianColors.BorderHairline,
                            RoundedCornerShape(12.dp)
                        )
                        .tactileClickable(pressedScale = 0.96f) {
                            sendToRemote = true
                        }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Router,
                        contentDescription = null,
                        tint = if (remoteSelected) ObsidianColors.Emerald else ObsidianColors.TextSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "推给软路由",
                        color = if (remoteSelected) ObsidianColors.Emerald else ObsidianColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (remoteSelected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }

        // Private Vault direct-download toggle (recessed smoked well inside sheet)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlassSurface(
                    shape = RoundedCornerShape(16.dp),
                    tier = LiquidGlassTier.RECESSED,
                    tint = if (isPrivateDownload) Color(0x662B1D08) else ObsidianColors.GlassRecessedBody,
                    accent = if (isPrivateDownload) ObsidianColors.Amber else null,
                    borderWidth = 0.75.dp,
                    cornerRadiusHint = 16.dp
                )
                .clickable { isPrivateDownload = !isPrivateDownload }
                .padding(horizontal = 12.dp, vertical = 7.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            if (isPrivateDownload) ObsidianColors.Amber.copy(alpha = 0.18f)
                            else ObsidianColors.InteractiveSurface
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = if (isPrivateDownload) ObsidianColors.Amber else ObsidianColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = if (sendToRemote) "软路由私密加密下载" else "私密加密下载",
                        color = if (isPrivateDownload) ObsidianColors.Amber else ObsidianColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            sendToRemote && isPrivateDownload -> "AES-256-CTR 加密存软路由 · 零明文零密钥落盘"
                            sendToRemote -> "普通推给软路由 · 保存至共享目录"
                            isPrivateDownload -> "AES-256 加密存入本机保险箱 · 不入相册"
                            else -> "普通下载 · 自动同步系统相册"
                        },
                        color = ObsidianColors.TextMuted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                    uncheckedTrackColor = ObsidianColors.InteractiveSurface,
                    uncheckedBorderColor = ObsidianColors.BorderBright
                )
            )
        }

        // Filter Pills (harmonized accent with smooth color morph)
        val filterAccent by animateColorAsState(
            targetValue = when {
                isPrivateDownload -> ObsidianColors.Amber
                sendToRemote -> ObsidianColors.Emerald
                else -> ObsidianColors.Cyan
            },
            animationSpec = tween(220),
            label = "snifferFilterAccent"
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChipPill(
                label = "全部 (${snifferState.items.size})",
                selected = filter == SnifferFilter.ALL,
                accent = filterAccent,
                onClick = { filter = SnifferFilter.ALL }
            )
            FilterChipPill(
                label = "M3U8 ($m3u8Count)",
                selected = filter == SnifferFilter.M3U8,
                accent = filterAccent,
                onClick = { filter = SnifferFilter.M3U8 }
            )
            FilterChipPill(
                label = "MP4 ($mp4Count)",
                selected = filter == SnifferFilter.MP4,
                accent = filterAccent,
                onClick = { filter = SnifferFilter.MP4 }
            )
        }

        AnimatedContent(
            targetState = filter,
            transitionSpec = {
                (fadeIn(tween(190)) + slideInVertically(tween(200, easing = FastOutSlowInEasing)) { it / 18 }) togetherWith
                    fadeOut(tween(130))
            },
            label = "snifferFilterList"
        ) { activeFilter ->
            val shownItems = when (activeFilter) {
                SnifferFilter.ALL -> snifferState.items
                SnifferFilter.M3U8 -> snifferState.items.filter { it.type == MediaType.M3U8 }
                SnifferFilter.MP4 -> snifferState.items.filter { it.type == MediaType.MP4 }
            }
            if (shownItems.isEmpty()) {
                ObsidianEmptyState(
                    icon = Icons.Rounded.Radar,
                    title = "尚未捕获可下载视频流",
                    subtitle = "在网页中点击播放视频后，MP4 与 M3U8 地址会自动出现在此列表",
                    accent = ObsidianColors.Cyan,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 430.dp)
                        .nestedScroll(ConsumeVerticalSheetDragConnection)
                ) {
                    items(shownItems, key = { it.id }) { item ->
                        if (item.variants.isNotEmpty()) {
                            MasterM3u8HeroCard(
                                media = item,
                                isPrivate = isPrivateDownload,
                                onPreview = { variant ->
                                    onPreview(item, variant, isPrivateDownload, effectiveSendToRemote)
                                },
                                onDownload = { variant ->
                                    if (effectiveSendToRemote) {
                                        onStartRemoteDownload(item, variant, isPrivateDownload)
                                    } else {
                                        onStartDownload(item, variant, isPrivateDownload)
                                    }
                                    onDismiss()
                                },
                                modifier = Modifier.animateItem()
                            )
                        } else {
                            CompactMediaCard(
                                media = item,
                                isPrivate = isPrivateDownload,
                                onPreview = {
                                    onPreview(item, null, isPrivateDownload, effectiveSendToRemote)
                                },
                                onDownload = {
                                    if (effectiveSendToRemote) {
                                        onStartRemoteDownload(item, null, isPrivateDownload)
                                    } else {
                                        onStartDownload(item, null, isPrivateDownload)
                                    }
                                    onDismiss()
                                },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }
                }
            }
        }

        // Quiet borderless header-snapshot trust note (eliminates extra bordered box clutter)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = ObsidianColors.Emerald,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "已快照 Referer · Cookie 与 M3U8 索引防失效",
                color = ObsidianColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FilterChipPill(label: String, selected: Boolean, accent: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(999.dp)
    val bgColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.22f) else ObsidianColors.GlassDropletBody,
        animationSpec = tween(200),
        label = "filterChipBg"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) accent else ObsidianColors.TextSecondary,
        animationSpec = tween(200),
        label = "filterChipText"
    )
    Box(
        modifier = Modifier
            .liquidGlassSurface(
                shape = shape,
                tier = LiquidGlassTier.DROPLET,
                tint = bgColor,
                accent = if (selected) accent else null,
                borderWidth = 1.dp,
                cornerRadiusHint = 16.dp
            )
            .tactileClickable(pressedScale = 0.93f, haptic = true, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.5.dp)
    ) {
        Text(
            text = label,
            style = ObsidianType.TelemetrySmall,
            color = textColor,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MasterM3u8HeroCard(
    media: DetectedMedia,
    isPrivate: Boolean,
    onPreview: (Variant) -> Unit,
    onDownload: (Variant) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedIdx by remember(media.id) { mutableIntStateOf(0) }
    val variants = media.variants
    val activeVariant = variants.getOrNull(selectedIdx) ?: variants.first()
    val themeAccent by animateColorAsState(
        targetValue = if (isPrivate) ObsidianColors.Amber else ObsidianColors.Cyan,
        animationSpec = tween(220),
        label = "masterCardAccent"
    )

    val metaLine = remember(media, activeVariant) {
        buildList {
            add(if (media.fromPreviousPage) "历史页" else "当前页")
            add("M3U8")
            if (media.isAesEncrypted) add("AES-128")
            add("${variants.size} 档画质")
        }.joinToString(" · ")
    }

    ObsidianCard(
        shape = RoundedCornerShape(18.dp),
        containerColor = ObsidianColors.GlassRecessedBody,
        accentBorder = themeAccent,
        borderWidth = 0.8.dp,
        tier = LiquidGlassTier.RECESSED,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(themeAccent.copy(alpha = 0.14f))
                        .border(1.dp, themeAccent.copy(alpha = 0.36f), RoundedCornerShape(12.dp))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.HighQuality,
                        contentDescription = null,
                        tint = themeAccent,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = media.displayTitle,
                        style = ObsidianType.CardTitle,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = metaLine,
                            style = ObsidianType.TelemetrySmall,
                            color = ObsidianColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (activeVariant.hasSeparateAudio) {
                            ObsidianBadge("音视频合流", ObsidianColors.Emerald)
                        }
                    }
                }
            }

            Text(
                text = "选择清晰度",
                fontSize = 11.sp,
                color = ObsidianColors.TextSecondary,
                fontWeight = FontWeight.Medium
            )

            // Uniform-width resolution rail: equal-weight row when <=4, horizontal scroll with soft right-edge fade scrim when >4
            if (variants.size <= 4) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    variants.forEachIndexed { idx, variant ->
                        VariantOptionTile(
                            variant = variant,
                            selected = idx == selectedIdx,
                            accent = themeAccent,
                            onClick = { selectedIdx = idx },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            } else {
                // Sized so 3 chips + ~75% of the 4th chip peek cleanly on 360dp viewports without mid-digit slicing
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(end = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    variants.forEachIndexed { idx, variant ->
                        VariantOptionTile(
                            variant = variant,
                            selected = idx == selectedIdx,
                            accent = themeAccent,
                            onClick = { selectedIdx = idx },
                            modifier = Modifier.width(74.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ObsidianSecondaryButton(
                    text = "试播",
                    icon = Icons.Rounded.PlayArrow,
                    accent = themeAccent,
                    onClick = { onPreview(activeVariant) }
                )

                ObsidianPrimaryButton(
                    text = if (activeVariant.hasSeparateAudio) {
                        "下载 ${activeVariant.displayQuality} (合流)"
                    } else {
                        "下载 ${activeVariant.displayQuality}"
                    },
                    icon = if (isPrivate) Icons.Rounded.Lock else Icons.Rounded.Download,
                    brush = if (isPrivate) ObsidianColors.AmberGradient else ObsidianColors.PrimaryGradient,
                    modifier = Modifier.weight(1f),
                    onClick = { onDownload(activeVariant) }
                )
            }
        }
    }
}

@Composable
private fun VariantOptionTile(
    variant: Variant,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(14.dp)
    val bgColor by animateColorAsState(
        targetValue = if (selected) accent.copy(alpha = 0.22f) else ObsidianColors.GlassDropletBody,
        animationSpec = tween(180),
        label = "variantBg"
    )
    val titleColor by animateColorAsState(
        targetValue = if (selected) accent else ObsidianColors.TextPrimary,
        animationSpec = tween(180),
        label = "variantTitle"
    )
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .liquidGlassSurface(
                shape = shape,
                tier = LiquidGlassTier.DROPLET,
                tint = bgColor,
                accent = if (selected) accent else null,
                borderWidth = if (selected) 1.25.dp else 1.dp,
                cornerRadiusHint = 14.dp
            )
            .tactileClickable(pressedScale = 0.93f, haptic = true, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp)
    ) {
        Text(
            text = variant.displayQuality,
            style = ObsidianType.Telemetry,
            fontSize = 12.sp,
            color = titleColor,
            maxLines = 1
        )
        val bitrate = if (variant.bandwidth > 0L) {
            "${(variant.bandwidth / 1000)} kbps"
        } else {
            variant.resolution ?: "HLS"
        }
        Text(
            text = bitrate,
            style = ObsidianType.TelemetrySmall,
            fontSize = 9.5.sp,
            color = ObsidianColors.TextSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun CompactMediaCard(
    media: DetectedMedia,
    isPrivate: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    modifier: Modifier = Modifier
) {
    val actionAccent by animateColorAsState(
        targetValue = if (isPrivate) ObsidianColors.Amber else ObsidianColors.Cyan,
        animationSpec = tween(220),
        label = "compactAccent"
    )
    val iconTint = when {
        media.isLiveStream -> ObsidianColors.Amber
        media.type == MediaType.MP4 -> ObsidianColors.Emerald
        else -> actionAccent
    }

    val metaText = remember(media) {
        buildList {
            add(if (media.fromPreviousPage) "历史页" else "当前页")
            add(
                when {
                    media.type == MediaType.MP4 -> "MP4 直链"
                    media.isLiveStream -> "M3U8 直播"
                    media.isFmp4 -> "M3U8 · fMP4"
                    else -> "M3U8"
                }
            )
            if (media.isAesEncrypted) add("AES-128")
            when {
                media.contentLength != null -> add(Formatters.formatBytes(media.contentLength))
                media.segmentCount != null -> add("${media.segmentCount} 分片")
                else -> add("Header 已捕获")
            }
        }.joinToString(" · ")
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        containerColor = ObsidianColors.GlassRecessedBody,
        borderWidth = 0.7.dp,
        tier = LiquidGlassTier.RECESSED,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(iconTint.copy(alpha = 0.13f))
                    .border(1.dp, iconTint.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
            ) {
                Icon(
                    imageVector = if (media.isLiveStream) Icons.Rounded.LiveTv else Icons.Rounded.Movie,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp)
                )
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = media.displayTitle,
                    style = ObsidianType.CardTitle,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (media.isLiveStream) {
                        ObsidianBadge("直播", ObsidianColors.Amber)
                    }
                    Text(
                        text = metaText,
                        style = ObsidianType.TelemetrySmall,
                        color = ObsidianColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (media.isLiveStream) {
                    Text(
                        text = "实时直播下载仅截取当前窗口切片",
                        fontSize = 10.5.sp,
                        color = ObsidianColors.Amber
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ObsidianIconButton(
                    icon = Icons.Rounded.PlayArrow,
                    contentDescription = "试播预览",
                    size = 36.dp,
                    iconSize = 19.dp,
                    tint = actionAccent,
                    borderColor = actionAccent.copy(alpha = 0.34f),
                    onClick = onPreview
                )
                ObsidianIconButton(
                    icon = if (isPrivate) Icons.Rounded.Lock else Icons.Rounded.Download,
                    contentDescription = "立即下载",
                    size = 36.dp,
                    iconSize = 18.dp,
                    tint = Color.White,
                    containerColor = actionAccent.copy(alpha = 0.24f),
                    borderColor = actionAccent.copy(alpha = 0.50f),
                    onClick = onDownload
                )
            }
        }
    }
}
