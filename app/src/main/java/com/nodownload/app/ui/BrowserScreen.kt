package com.nodownload.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nodownload.app.browser.BrowserController
import com.nodownload.app.browser.BrowserUiState
import com.nodownload.app.browser.VisitedPage
import com.nodownload.app.sniffer.SnifferUiState
import com.nodownload.app.ui.theme.ObsidianColors
import org.mozilla.geckoview.GeckoView

@Composable
fun BrowserScreen(
    controller: BrowserController,
    browserState: BrowserUiState,
    history: List<VisitedPage>,
    snifferState: SnifferUiState,
    isForeground: Boolean,
    activeDownloadCount: Int,
    currentVersion: String,
    updateVersionBadge: String?,
    updateDownloadPercent: Int?,
    onCheckUpdate: () -> Unit,
    onCopyCurrentUrl: (String) -> Unit,
    onOpenSnifferSheet: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenLibrary: () -> Unit
) {
    var urlInput by remember { mutableStateOf(browserState.currentUrl) }
    var isUrlFocused by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    LaunchedEffect(browserState.currentUrl) {
        if (!isUrlFocused) {
            urlInput = browserState.currentUrl
        }
    }

    val showBottomDock = !browserState.isWebFullscreen &&
        !browserState.isBottomBarCollapsed &&
        (!isImeVisible || isUrlFocused)
    val compactForUrlEditing = isUrlFocused && isImeVisible

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Canvas)
            .then(
                if (browserState.isWebFullscreen) {
                    Modifier
                } else {
                    Modifier
                        .statusBarsPadding()
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
                }
            )
    ) {
        // Vertical layout: Viewport strictly ABOVE the docked bottom bar (0px webpage obstruction)
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Top hairline Gecko loading indicator
            if (!browserState.isWebFullscreen) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .background(Color.White.copy(alpha = 0.04f))
                ) {
                    if (browserState.isLoading && browserState.progress in 1..99) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(browserState.progress / 100f)
                                .height(2.5.dp)
                                .background(ObsidianColors.PrimaryGradient)
                        )
                    }
                }
            }

            // 2. Viewport: GeckoView when a page is loaded, or Obsidian Start Hub when idle
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                // Keep GeckoView mounted so active playback & WebExtension sessions persist
                AndroidView(
                    factory = { ctx ->
                        GeckoView(ctx).apply {
                            coverUntilFirstPaint(0xFF0B0E14.toInt())
                            setSession(controller.activeSession)
                        }
                    },
                    update = { view ->
                        val wasGone = view.visibility == android.view.View.GONE
                        val targetVis = when {
                            !browserState.hasLoadedPage -> android.view.View.GONE
                            !isForeground -> android.view.View.INVISIBLE
                            else -> android.view.View.VISIBLE
                        }
                        if (wasGone && targetVis == android.view.View.VISIBLE) {
                            view.coverUntilFirstPaint(0xFF0B0E14.toInt())
                        }
                        view.visibility = targetVis
                        if (view.session != controller.activeSession) {
                            view.coverUntilFirstPaint(0xFF0B0E14.toInt())
                            view.releaseSession()
                            view.setSession(controller.activeSession)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                if (!browserState.hasLoadedPage) {
                    StartPageOverlay(
                        useChromeUa = browserState.useChromeUa,
                        isPrivateMode = browserState.isPrivateMode,
                        currentVersion = currentVersion,
                        updateVersionBadge = updateVersionBadge,
                        updateDownloadPercent = updateDownloadPercent,
                        history = history,
                        onClearHistory = { controller.clearHistory() },
                        onRemoveHistoryItem = { controller.removeHistoryItem(it) },
                        onToggleUa = { controller.toggleChromeUa() },
                        onTogglePrivate = { controller.togglePrivateMode() },
                        onCheckUpdate = onCheckUpdate,
                        onNavigate = { target ->
                            urlInput = target
                            controller.loadInput(target)
                        },
                        onOpenLibrary = onOpenLibrary
                    )
                }
            }

            // 2.5 History Autocomplete Suggestions while typing URL
            val suggestions = remember(urlInput, isUrlFocused, history) {
                if (isUrlFocused && urlInput.isNotBlank()) controller.suggestHistory(urlInput, limit = 4) else emptyList()
            }
            if (showBottomDock && suggestions.isNotEmpty()) {
                Surface(
                    color = ObsidianColors.SheetSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(ObsidianColors.BorderBright)
                        )
                        suggestions.forEach { item ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        focusManager.clearFocus()
                                        urlInput = item.url
                                        controller.loadInput(item.url)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 9.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayTitle,
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = item.url,
                                        color = ObsidianColors.TextMuted,
                                        fontSize = 10.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                    contentDescription = null,
                                    tint = ObsidianColors.Cyan,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Docked Bottom Omnibox Bar (sits cleanly below GeckoView; never overlays page content)
            if (showBottomDock) {
                Surface(
                    color = if (browserState.isPrivateMode) Color(0xFF1B1528) else ObsidianColors.ElevatedCard,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(
                                    if (browserState.isPrivateMode) {
                                        Color(0xFF9333EA).copy(alpha = 0.45f)
                                    } else {
                                        ObsidianColors.BorderBright
                                    }
                                )
                        )
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            // URL Pill Input + Integrated Sniffer Download Pill (zero overlap on webpage)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(38.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White.copy(alpha = 0.06f))
                                        .padding(horizontal = 10.dp)
                                ) {
                    Icon(
                        imageVector = if (browserState.currentUrl.startsWith("https://")) {
                            Icons.Rounded.Lock
                        } else {
                            Icons.Rounded.Public
                        },
                        contentDescription = null,
                        tint = if (browserState.currentUrl.startsWith("https://")) {
                            ObsidianColors.Emerald
                        } else {
                            ObsidianColors.TextSecondary
                        },
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (urlInput.isEmpty()) {
                            Text(
                                text = "输入视频网址或搜索关键词...",
                                color = ObsidianColors.TextMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it.replace("\n", "") },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.sp
                            ),
                            cursorBrush = SolidColor(ObsidianColors.Cyan),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    focusManager.clearFocus()
                                    controller.loadInput(urlInput)
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { focusState ->
                                    isUrlFocused = focusState.isFocused
                                }
                                .onPreviewKeyEvent { keyEvent ->
                                    if (keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter) {
                                        if (keyEvent.type == KeyEventType.KeyUp) {
                                            focusManager.clearFocus()
                                            controller.loadInput(urlInput)
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                        )
                    }
                    if (isUrlFocused && urlInput.isNotEmpty()) {
                        IconButton(
                            onClick = { urlInput = "" },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清空网址",
                                tint = ObsidianColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { controller.reloadOrStop() },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = if (browserState.isLoading) {
                                    Icons.Rounded.Close
                                } else {
                                    Icons.Rounded.Refresh
                                },
                                contentDescription = "刷新",
                                tint = ObsidianColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                                }

                                // Integrated glowing download pill inside the bottom bar (never floats over webpage)
                                AnimatedVisibility(
                                    visible = snifferState.items.isNotEmpty() && !compactForUrlEditing,
                                    enter = fadeIn() + scaleIn(initialScale = 0.85f),
                                    exit = fadeOut() + scaleOut(targetScale = 0.85f)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .height(38.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(ObsidianColors.PrimaryGradient)
                                            .border(
                                                width = 1.dp,
                                                color = ObsidianColors.Cyan.copy(alpha = 0.55f),
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            .clickable(onClick = onOpenSnifferSheet)
                                            .padding(horizontal = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = "发现视频",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "${snifferState.items.size}",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }

                            // Bottom Navigation Action Row (hidden while typing URL so input stays compact above keyboard)
                            if (!compactForUrlEditing) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceAround,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { controller.goBack() },
                        enabled = browserState.canGoBack,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "后退",
                            tint = if (browserState.canGoBack) {
                                ObsidianColors.TextPrimary
                            } else {
                                ObsidianColors.TextMuted.copy(alpha = 0.4f)
                            },
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    IconButton(
                        onClick = { controller.goForward() },
                        enabled = browserState.canGoForward,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "前进",
                            tint = if (browserState.canGoForward) {
                                ObsidianColors.TextPrimary
                            } else {
                                ObsidianColors.TextMuted.copy(alpha = 0.4f)
                            },
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    // Downloads Icon with Live Dot
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onOpenDownloads)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = "下载队列",
                            tint = if (activeDownloadCount > 0) {
                                ObsidianColors.Cyan
                            } else {
                                ObsidianColors.TextSecondary
                            },
                            modifier = Modifier.size(20.dp)
                        )
                        if (activeDownloadCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(top = 5.dp, end = 5.dp)
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianColors.Cyan)
                            )
                        }
                    }

                    // Library Icon
                    IconButton(
                        onClick = onOpenLibrary,
                        modifier = Modifier.size(34.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideoLibrary,
                            contentDescription = "视频库",
                            tint = ObsidianColors.TextSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    // Tab Counter / Menu
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .border(1.5.dp, ObsidianColors.TextSecondary, RoundedCornerShape(6.dp))
                                    .clickable(onClick = onOpenTabSwitcher)
                            ) {
                                Text(
                                    text = "${browserState.tabCount}",
                                    color = ObsidianColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Box(contentAlignment = Alignment.Center) {
                                IconButton(
                                    onClick = { menuExpanded = true },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.MoreHoriz,
                                        contentDescription = "更多",
                                        tint = ObsidianColors.TextSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                if (updateVersionBadge != null || updateDownloadPercent != null) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 4.dp, end = 4.dp)
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(ObsidianColors.Emerald)
                                    )
                                }
                            }
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            modifier = Modifier.background(ObsidianColors.SheetSurface)
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = when {
                                            updateDownloadPercent != null -> "正在下载更新 ($updateDownloadPercent%)"
                                            updateVersionBadge != null -> "发现新版本 v$updateVersionBadge · 立即更新"
                                            else -> "检查更新 (v$currentVersion)"
                                        },
                                        color = if (updateVersionBadge != null || updateDownloadPercent != null) {
                                            ObsidianColors.Emerald
                                        } else {
                                            ObsidianColors.TextPrimary
                                        },
                                        fontSize = 13.sp,
                                        fontWeight = if (updateVersionBadge != null) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.SystemUpdate,
                                        null,
                                        tint = if (updateVersionBadge != null || updateDownloadPercent != null) {
                                            ObsidianColors.Emerald
                                        } else {
                                            ObsidianColors.Cyan
                                        },
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onCheckUpdate()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (browserState.isPrivateMode) "退出无痕模式" else "开启无痕浏览（自动私密下载）",
                                        color = if (browserState.isPrivateMode) ObsidianColors.Amber else Color(0xFFC084FC),
                                        fontSize = 13.sp
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    controller.togglePrivateMode()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (browserState.useChromeUa) "当前 UA：Chrome (点击切 Gecko)" else "当前 UA：Gecko (点击切 Chrome)",
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 13.sp
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    controller.toggleChromeUa()
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text("查看已嗅探 (${snifferState.items.size})", color = ObsidianColors.Cyan, fontSize = 13.sp)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onOpenSnifferSheet()
                                }
                            )
                            if (browserState.hasLoadedPage && browserState.currentUrl.isNotBlank()) {
                                DropdownMenuItem(
                                    text = {
                                        Text("复制当前网址", color = ObsidianColors.TextPrimary, fontSize = 13.sp)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.ContentCopy, null, tint = ObsidianColors.Cyan, modifier = Modifier.size(16.dp))
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onCopyCurrentUrl(browserState.currentUrl)
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text("收起底部地址栏", color = ObsidianColors.TextSecondary, fontSize = 13.sp)
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        controller.setBottomBarCollapsed(true)
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text("返回起始页", color = ObsidianColors.TextSecondary, fontSize = 13.sp)
                                },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Home, null, tint = ObsidianColors.TextSecondary, modifier = Modifier.size(16.dp))
                                },
                                onClick = {
                                    menuExpanded = false
                                    controller.goHome()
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
        }

        // 4. Compact translucent corner handle ONLY when Bottom Bar is collapsed during fullscreen scroll
        AnimatedVisibility(
            visible = !browserState.isWebFullscreen && browserState.isBottomBarCollapsed && !isImeVisible,
            enter = fadeIn() + scaleIn(initialScale = 0.85f),
            exit = fadeOut() + scaleOut(targetScale = 0.85f),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 10.dp, bottom = 10.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (snifferState.items.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = ObsidianColors.Blue.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.55f)),
                        modifier = Modifier.clickable(onClick = onOpenSnifferSheet)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = "发现视频",
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "${snifferState.items.size}",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = ObsidianColors.ElevatedCard.copy(alpha = 0.82f),
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright),
                    modifier = Modifier
                        .size(34.dp)
                        .clickable { controller.setBottomBarCollapsed(false) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "展开地址栏",
                            tint = ObsidianColors.TextPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StartPageOverlay(
    useChromeUa: Boolean,
    isPrivateMode: Boolean,
    currentVersion: String,
    updateVersionBadge: String?,
    updateDownloadPercent: Int?,
    history: List<VisitedPage>,
    onClearHistory: () -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onToggleUa: () -> Unit,
    onTogglePrivate: () -> Unit,
    onCheckUpdate: () -> Unit,
    onNavigate: (String) -> Unit,
    onOpenLibrary: () -> Unit
) {
    val quickSamples = listOf(
        "Bilibili 移动版 (防盗链 MP4)" to "https://m.bilibili.com",
        "TED Talks 演讲 (音视频分轨 HLS)" to "https://www.ted.com/talks/sir_ken_robinson_do_schools_kill_creativity",
        "HLS.js 官方播放器 (多清晰度 M3U8)" to "https://hlsjs.video-dev.org/demo/"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Canvas)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "noDownload",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(10.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (updateVersionBadge != null || updateDownloadPercent != null) {
                        ObsidianColors.Emerald.copy(alpha = 0.18f)
                    } else {
                        ObsidianColors.InteractiveSurface
                    },
                    border = BorderStroke(
                        1.dp,
                        if (updateVersionBadge != null || updateDownloadPercent != null) {
                            ObsidianColors.Emerald.copy(alpha = 0.55f)
                        } else {
                            ObsidianColors.BorderHairline
                        }
                    ),
                    modifier = Modifier.clickable(onClick = onCheckUpdate)
                ) {
                    Text(
                        text = when {
                            updateDownloadPercent != null -> "更新 $updateDownloadPercent%"
                            updateVersionBadge != null -> "新版本 v$updateVersionBadge"
                            else -> "v$currentVersion"
                        },
                        color = if (updateVersionBadge != null || updateDownloadPercent != null) {
                            ObsidianColors.Emerald
                        } else {
                            ObsidianColors.TextSecondary
                        },
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = "GeckoView 内核 · MP4 & M3U8 实时嗅探",
                fontSize = 12.sp,
                color = ObsidianColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Quick Mode Pills Row (dedicated row prevents wrapping/misalignment on narrow screens)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isPrivateMode) Color(0xFF7C3AED).copy(alpha = 0.25f) else ObsidianColors.InteractiveSurface,
                    border = BorderStroke(
                        1.dp,
                        if (isPrivateMode) Color(0xFFC084FC).copy(alpha = 0.6f) else ObsidianColors.BorderHairline
                    ),
                    modifier = Modifier.clickable(onClick = onTogglePrivate)
                ) {
                    Text(
                        text = if (isPrivateMode) "无痕浏览中" else "无痕模式",
                        color = if (isPrivateMode) Color(0xFFD8B4FE) else ObsidianColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = ObsidianColors.InteractiveSurface,
                    border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.28f)),
                    modifier = Modifier.clickable(onClick = onToggleUa)
                ) {
                    Text(
                        text = if (useChromeUa) "UA：Chrome" else "UA：Gecko",
                        color = ObsidianColors.Cyan,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // Capability Highlights Card
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = ObsidianColors.ElevatedCard,
            border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "浏览即可自动捕获视频流",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianColors.TextPrimary
                )
                Text(
                    text = "内置 WebExtension 自动记录 Cookie/Referer 并被动截获 M3U8 正文；支持 Master 多清晰度选择、AES-128 解密、TS 伪装头剥离与无损转 MP4 入相册。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = ObsidianColors.TextSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    InfoBadge("M3U8 / fMP4", ObsidianColors.Cyan)
                    InfoBadge("MP4 多线程", ObsidianColors.Emerald)
                    InfoBadge("AES-128", ObsidianColors.Amber)
                }
            }
        }

        // Recent Visited History (non-private pages persisted locally)
        if (history.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "最近访问 (${history.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianColors.TextSecondary
                )
                Text(
                    text = "清空记录",
                    fontSize = 11.sp,
                    color = ObsidianColors.TextMuted,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClearHistory)
                        .padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                history.take(6).forEach { page ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = ObsidianColors.ElevatedCard,
                        border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onNavigate(page.url) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = page.displayTitle,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ObsidianColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = page.url,
                                    fontSize = 11.sp,
                                    color = ObsidianColors.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { onRemoveHistoryItem(page.url) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "删除记录",
                                    tint = ObsidianColors.TextMuted,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Quick Launch / Verification Samples
        Text(
            text = "快速访问与联调测试",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = ObsidianColors.TextSecondary
        )
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            quickSamples.forEach { (label, url) ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = ObsidianColors.ElevatedCard,
                    border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onNavigate(url) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = ObsidianColors.TextPrimary
                            )
                            Text(
                                text = url,
                                fontSize = 11.sp,
                                color = ObsidianColors.TextMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = null,
                            tint = ObsidianColors.Cyan,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(4.dp))

        Surface(
            shape = RoundedCornerShape(14.dp),
            color = ObsidianColors.InteractiveSurface,
            border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp)
                .clickable(onClick = onOpenLibrary)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("查看已下载的离线视频库", color = ObsidianColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                Text("Movies/noDownload/", color = ObsidianColors.Emerald, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun InfoBadge(text: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
