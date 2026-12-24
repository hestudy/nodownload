package com.nodownload.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.browser.BrowserTabInfo
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassSheetSurface
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianConfirmDialog
import com.nodownload.app.ui.components.ObsidianDragHandle
import com.nodownload.app.ui.components.ObsidianPrimaryButton
import com.nodownload.app.ui.components.ObsidianSheetHeader
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabSwitcherSheet(
    tabs: List<BrowserTabInfo>,
    tabSniffedCounts: Map<String, Int>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onCloseAll: () -> Unit,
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
        LiquidGlassSheetSurface {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                ObsidianDragHandle()
            }
            TabSwitcherSheetContent(
                tabs = tabs,
                tabSniffedCounts = tabSniffedCounts,
                onSelectTab = onSelectTab,
                onCloseTab = onCloseTab,
                onNewTab = onNewTab,
                onNewPrivateTab = onNewPrivateTab,
                onCloseAll = onCloseAll,
                onDismiss = onDismiss
            )
        }
    }
}

@Composable
internal fun TabSwitcherSheetContent(
    tabs: List<BrowserTabInfo>,
    tabSniffedCounts: Map<String, Int>,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onCloseAll: () -> Unit,
    onDismiss: () -> Unit
) {
    var confirmCloseAll by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ObsidianSheetHeader(
            title = "标签页管理 (${tabs.size})",
            subtitle = "各标签页独立保活并保留嗅探记录",
            onClose = onDismiss,
            trailing = {
                if (tabs.size > 1) {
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
                            .tactileClickable(pressedScale = 0.94f) { confirmCloseAll = true }
                            .padding(horizontal = 12.dp)
                    ) {
                        Text(
                            text = "全部关闭",
                            color = ObsidianColors.Danger,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        )

        // 2-Column Tab Preview Card Grid
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 4.dp),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp, max = 420.dp)
                .nestedScroll(ConsumeVerticalSheetDragConnection)
        ) {
            items(tabs, key = { it.id }) { tab ->
                TabPreviewCard(
                    tab = tab,
                    sniffedCount = tabSniffedCounts[tab.id] ?: 0,
                    onSelect = {
                        onSelectTab(tab.id)
                        onDismiss()
                    },
                    onClose = { onCloseTab(tab.id) },
                    modifier = Modifier.animateItem()
                )
            }
        }

        // Bottom Action Bar: + Private Tab & + New Tab
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(45.dp)
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        tier = LiquidGlassTier.DROPLET,
                        tint = ObsidianColors.VioletDark.copy(alpha = 0.28f),
                        accent = ObsidianColors.VioletSoft,
                        borderWidth = 1.dp,
                        cornerRadiusHint = 22.dp
                    )
                    .tactileClickable(pressedScale = 0.97f) {
                        onNewPrivateTab()
                        onDismiss()
                    }
                    .padding(horizontal = 12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.VisibilityOff,
                    contentDescription = null,
                    tint = ObsidianColors.VioletSoft,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = " 无痕标签",
                    color = ObsidianColors.VioletSoft,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            ObsidianPrimaryButton(
                text = "新建标签页",
                icon = Icons.Rounded.Add,
                modifier = Modifier.weight(1.3f),
                onClick = {
                    onNewTab()
                    onDismiss()
                }
            )
        }
    }

    if (confirmCloseAll) {
        ObsidianConfirmDialog(
            title = "关闭全部 ${tabs.size} 个标签页？",
            message = "将关闭所有打开的网页并清空其临时嗅探队列，返回全新起始页。",
            confirmText = "全部关闭",
            onConfirm = {
                onCloseAll()
                onDismiss()
            },
            onDismiss = { confirmCloseAll = false }
        )
    }
}

@Composable
private fun TabPreviewCard(
    tab: BrowserTabInfo,
    sniffedCount: Int,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cleanHost = extractHost(tab.url).ifBlank { tab.hostName }
    val accent = if (tab.isPrivate) ObsidianColors.VioletSoft else siteMonogramAccent(cleanHost)
    val activeAccent = if (tab.isPrivate) ObsidianColors.Violet else ObsidianColors.Cyan

    ObsidianCard(
        shape = RoundedCornerShape(18.dp),
        containerColor = if (tab.isPrivate) ObsidianColors.PrivateDock else ObsidianColors.GlassRecessedBody,
        accentBorder = if (tab.isActive) activeAccent else if (tab.isPrivate) ObsidianColors.Violet.copy(alpha = 0.45f) else null,
        borderWidth = if (tab.isActive) 1.25.dp else 0.7.dp,
        tier = if (tab.isActive) LiquidGlassTier.CARD else LiquidGlassTier.RECESSED,
        modifier = modifier
            .fillMaxWidth()
            .tactileClickable(pressedScale = 0.965f, onClick = onSelect)
    ) {
        // Card Top Bar: Site Badge + Domain/Source + Accessible Close Button
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White.copy(alpha = 0.035f))
                .padding(start = 10.dp, end = 6.dp, top = 7.dp, bottom = 7.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.18f))
            ) {
                when {
                    tab.isPrivate -> Icon(
                        imageVector = Icons.Rounded.VisibilityOff,
                        contentDescription = null,
                        tint = ObsidianColors.VioletSoft,
                        modifier = Modifier.size(12.dp)
                    )
                    !tab.hasLoadedPage -> Icon(
                        imageVector = Icons.Rounded.Home,
                        contentDescription = null,
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(12.dp)
                    )
                    else -> Text(
                        text = cleanHost.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "W",
                        color = accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Text(
                text = if (tab.hasLoadedPage) cleanHost.ifBlank { tab.displayTitle } else "起始页",
                color = ObsidianColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .tactileClickable(pressedScale = 0.86f, onClick = onClose)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "关闭标签",
                    tint = ObsidianColors.TextMuted,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        // Visual Mini Preview Body (consistent title vertical baseline across all cards)
        Column(
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .height(102.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            accent.copy(alpha = 0.12f),
                            if (tab.isPrivate) ObsidianColors.PrivateCanvas else ObsidianColors.Canvas.copy(alpha = 0.94f)
                        )
                    )
                )
                .padding(10.dp)
        ) {
            Text(
                text = if (tab.hasLoadedPage) tab.displayTitle else "noDownload 起始页",
                color = ObsidianColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 17.sp
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (sniffedCount > 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(ObsidianColors.Emerald.copy(alpha = 0.16f))
                            .border(1.dp, ObsidianColors.Emerald.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideoFile,
                            contentDescription = null,
                            tint = ObsidianColors.Emerald,
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = "已嗅探 $sniffedCount",
                            style = ObsidianType.TelemetrySmall,
                            color = ObsidianColors.Emerald,
                            fontSize = 9.5.sp
                        )
                    }
                } else {
                    Text(
                        text = if (tab.hasLoadedPage) "等待嗅探视频" else "新建会话",
                        color = ObsidianColors.TextMuted,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (tab.isPrivate) {
                        ObsidianBadge("无痕", ObsidianColors.VioletSoft)
                    }
                    if (tab.isActive) {
                        ObsidianBadge("当前", activeAccent, filled = true)
                    }
                }
            }
        }
    }
}
