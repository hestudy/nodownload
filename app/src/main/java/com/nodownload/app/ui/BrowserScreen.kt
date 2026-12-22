package com.nodownload.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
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
import com.nodownload.app.ui.components.AnimatedCounterText
import com.nodownload.app.ui.components.AnimatedMorphIcon
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianStatusDot
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import org.mozilla.geckoview.GeckoView
import java.net.URI

@Composable
fun BrowserScreen(
    controller: BrowserController,
    browserState: BrowserUiState,
    history: List<VisitedPage>,
    snifferState: SnifferUiState,
    isForeground: Boolean,
    activeDownloadCount: Int,
    libraryCount: Int = 0,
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
    val urlFocusRequester = remember { FocusRequester() }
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
    val animatedProgress by animateFloatAsState(
        targetValue = if (browserState.isLoading && browserState.progress in 1..99) {
            browserState.progress / 100f
        } else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "geckoLoadProgress"
    )

    val dockBackground by animateColorAsState(
        targetValue = if (browserState.isPrivateMode) ObsidianColors.PrivateDock else ObsidianColors.SheetSurface,
        animationSpec = tween(220),
        label = "dockBg"
    )
    val omniboxBorderColor by animateColorAsState(
        targetValue = when {
            isUrlFocused && browserState.isPrivateMode -> ObsidianColors.Violet.copy(alpha = 0.72f)
            isUrlFocused -> ObsidianColors.Cyan.copy(alpha = 0.65f)
            browserState.isPrivateMode -> ObsidianColors.Violet.copy(alpha = 0.28f)
            else -> ObsidianColors.BorderHairline
        },
        animationSpec = tween(180),
        label = "omniboxBorder"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (browserState.isPrivateMode) ObsidianColors.PrivateCanvas else ObsidianColors.Canvas)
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
                        .background(Color.White.copy(alpha = 0.03f))
                ) {
                    if (animatedProgress > 0.01f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedProgress)
                                .height(2.5.dp)
                                .background(
                                    if (browserState.isPrivateMode) ObsidianColors.VioletGradient
                                    else ObsidianColors.PrimaryGradient
                                )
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
                            coverUntilFirstPaint(0xFF080A0F.toInt())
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
                            view.coverUntilFirstPaint(0xFF080A0F.toInt())
                        }
                        view.visibility = targetVis
                        if (view.session != controller.activeSession) {
                            view.coverUntilFirstPaint(0xFF080A0F.toInt())
                            view.releaseSession()
                            view.setSession(controller.activeSession)
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )

                // Smooth overlay crossfade when transitioning Start Hub <-> Loaded Webpage
                androidx.compose.animation.AnimatedVisibility(
                    visible = !browserState.hasLoadedPage,
                    enter = fadeIn(tween(200)),
                    exit = fadeOut(tween(160))
                ) {
                    StartPageOverlay(
                        useChromeUa = browserState.useChromeUa,
                        isPrivateMode = browserState.isPrivateMode,
                        libraryCount = libraryCount,
                        currentVersion = currentVersion,
                        updateVersionBadge = updateVersionBadge,
                        updateDownloadPercent = updateDownloadPercent,
                        history = history,
                        onFocusUrlBar = {
                            runCatching { urlFocusRequester.requestFocus() }
                        },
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
            AnimatedVisibility(
                visible = showBottomDock && suggestions.isNotEmpty(),
                enter = fadeIn(tween(150)) + expandVertically(tween(180)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(150))
            ) {
                Surface(
                    color = ObsidianColors.SheetSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(color = ObsidianColors.BorderBright, thickness = 1.dp)
                        suggestions.forEachIndexed { idx, item ->
                            val host = extractHost(item.url)
                            val accent = siteMonogramAccent(host)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .tactileClickable(pressedScale = 0.985f) {
                                        focusManager.clearFocus()
                                        urlInput = item.url
                                        controller.loadInput(item.url)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                SiteMonogramBadge(host = host, accent = accent, size = 28)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayTitle,
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = item.url,
                                        color = ObsidianColors.TextMuted,
                                        fontSize = 11.sp,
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
                            if (idx < suggestions.lastIndex) {
                                HorizontalDivider(
                                    color = ObsidianColors.BorderHairline,
                                    modifier = Modifier.padding(start = 52.dp)
                                )
                            }
                        }
                    }
                }
            }

            // 3. Docked Bottom Omnibox Bar (smooth slide/expand animation; never overlays page content)
            AnimatedVisibility(
                visible = showBottomDock,
                enter = slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(180)),
                exit = slideOutVertically(tween(180, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(140))
            ) {
                Surface(
                    color = dockBackground,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(
                                    if (browserState.isPrivateMode) {
                                        ObsidianColors.Violet.copy(alpha = 0.42f)
                                    } else {
                                        ObsidianColors.BorderBright
                                    }
                                )
                        )
                        Column(
                            modifier = Modifier.padding(
                                start = 10.dp,
                                end = 10.dp,
                                top = 8.dp,
                                bottom = if (compactForUrlEditing) 8.dp else 4.dp
                            ),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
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
                                        .height(40.dp)
                                        .clip(RoundedCornerShape(13.dp))
                                        .background(
                                            if (isUrlFocused) ObsidianColors.InteractiveSurface
                                            else ObsidianColors.Canvas.copy(alpha = 0.65f)
                                        )
                                        .border(1.dp, omniboxBorderColor, RoundedCornerShape(13.dp))
                                        .padding(start = 11.dp, end = 4.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            browserState.isPrivateMode -> Icons.Rounded.VisibilityOff
                                            browserState.currentUrl.startsWith("https://") -> Icons.Rounded.Lock
                                            else -> Icons.Rounded.Public
                                        },
                                        contentDescription = null,
                                        tint = when {
                                            browserState.isPrivateMode -> ObsidianColors.VioletSoft
                                            browserState.currentUrl.startsWith("https://") -> ObsidianColors.Emerald
                                            else -> ObsidianColors.TextMuted
                                        },
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Box(modifier = Modifier.weight(1f)) {
                                        if (urlInput.isEmpty()) {
                                            Text(
                                                text = if (browserState.isPrivateMode) {
                                                    "无痕搜索或输入视频网址..."
                                                } else {
                                                    "输入视频网址或搜索关键词..."
                                                },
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
                                            cursorBrush = SolidColor(
                                                if (browserState.isPrivateMode) ObsidianColors.VioletSoft else ObsidianColors.Cyan
                                            ),
                                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                            keyboardActions = KeyboardActions(
                                                onGo = {
                                                    focusManager.clearFocus()
                                                    controller.loadInput(urlInput)
                                                }
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .focusRequester(urlFocusRequester)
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
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "清空网址",
                                                tint = ObsidianColors.TextSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else if (browserState.hasLoadedPage) {
                                        IconButton(
                                            onClick = { controller.reloadOrStop() },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            AnimatedMorphIcon(
                                                icon = if (browserState.isLoading) {
                                                    Icons.Rounded.Close
                                                } else {
                                                    Icons.Rounded.Refresh
                                                },
                                                contentDescription = if (browserState.isLoading) "停止" else "刷新",
                                                tint = ObsidianColors.TextSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }

                                // Integrated glowing download pill inside the bottom bar (spring bounce + rolling counter)
                                AnimatedVisibility(
                                    visible = snifferState.items.isNotEmpty() && !compactForUrlEditing,
                                    enter = fadeIn(tween(180)) + scaleIn(
                                        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 500f),
                                        initialScale = 0.75f
                                    ),
                                    exit = fadeOut(tween(140)) + scaleOut(tween(140), targetScale = 0.80f)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier
                                            .height(40.dp)
                                            .clip(RoundedCornerShape(13.dp))
                                            .background(ObsidianColors.PrimaryGradient)
                                            .border(
                                                width = 1.dp,
                                                color = Color.White.copy(alpha = 0.28f),
                                                shape = RoundedCornerShape(13.dp)
                                            )
                                            .tactileClickable(pressedScale = 0.92f, haptic = true, onClick = onOpenSnifferSheet)
                                            .padding(horizontal = 12.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Download,
                                            contentDescription = "发现视频",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        AnimatedCounterText(
                                            count = snifferState.items.size,
                                            style = ObsidianType.Telemetry,
                                            color = Color.White,
                                            fontSize = 12.5.sp
                                        )
                                    }
                                }
                            }

                            // Evenly Distributed 6-Slot Navigation Action Row (smooth collapse while editing URL)
                            AnimatedVisibility(
                                visible = !compactForUrlEditing,
                                enter = expandVertically(tween(200, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                                exit = shrinkVertically(tween(150, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(42.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    DockActionSlot(
                                        enabled = browserState.canGoBack,
                                        onClick = { controller.goBack() },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                            contentDescription = "后退",
                                            tint = if (browserState.canGoBack) {
                                                ObsidianColors.TextPrimary
                                            } else {
                                                ObsidianColors.TextMuted.copy(alpha = 0.35f)
                                            },
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    DockActionSlot(
                                        enabled = browserState.canGoForward,
                                        onClick = { controller.goForward() },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                            contentDescription = "前进",
                                            tint = if (browserState.canGoForward) {
                                                ObsidianColors.TextPrimary
                                            } else {
                                                ObsidianColors.TextMuted.copy(alpha = 0.35f)
                                            },
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    DockActionSlot(
                                        onClick = onOpenDownloads,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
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
                                                ObsidianStatusDot(
                                                    color = ObsidianColors.Cyan,
                                                    pulsing = true,
                                                    size = 6.dp,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .padding(start = 14.dp)
                                                )
                                            }
                                        }
                                    }

                                    DockActionSlot(
                                        onClick = onOpenLibrary,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.VideoLibrary,
                                            contentDescription = "视频库",
                                            tint = ObsidianColors.TextSecondary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }

                                    DockActionSlot(
                                        onClick = onOpenTabSwitcher,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(22.dp)
                                                .clip(RoundedCornerShape(6.dp))
                                                .border(
                                                    width = 1.6.dp,
                                                    color = if (browserState.isPrivateMode) {
                                                        ObsidianColors.VioletSoft
                                                    } else {
                                                        ObsidianColors.TextSecondary
                                                    },
                                                    shape = RoundedCornerShape(6.dp)
                                                )
                                        ) {
                                            AnimatedCounterText(
                                                count = browserState.tabCount,
                                                style = ObsidianType.TelemetrySmall,
                                                color = if (browserState.isPrivateMode) {
                                                    ObsidianColors.VioletSoft
                                                } else {
                                                    ObsidianColors.TextPrimary
                                                },
                                                fontSize = 11.sp
                                            )
                                        }
                                    }

                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        DockActionSlot(
                                            onClick = { menuExpanded = true },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Rounded.MoreHoriz,
                                                    contentDescription = "更多",
                                                    tint = ObsidianColors.TextSecondary,
                                                    modifier = Modifier.size(21.dp)
                                                )
                                                if (updateVersionBadge != null || updateDownloadPercent != null) {
                                                    ObsidianStatusDot(
                                                        color = ObsidianColors.Emerald,
                                                        pulsing = true,
                                                        size = 6.dp,
                                                        modifier = Modifier
                                                            .align(Alignment.TopEnd)
                                                            .padding(start = 14.dp)
                                                    )
                                                }
                                            }
                                        }

                                        DropdownMenu(
                                            expanded = menuExpanded,
                                            onDismissRequest = { menuExpanded = false },
                                            shape = RoundedCornerShape(16.dp),
                                            containerColor = ObsidianColors.SheetSurface,
                                            border = BorderStroke(1.dp, ObsidianColors.BorderBright)
                                        ) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = when {
                                                            updateDownloadPercent != null -> "正在下载更新 ($updateDownloadPercent%)"
                                                            updateVersionBadge != null -> "发现新版本 v$updateVersionBadge"
                                                            else -> "检查更新 (v$currentVersion)"
                                                        },
                                                        color = if (updateVersionBadge != null || updateDownloadPercent != null) {
                                                            ObsidianColors.Emerald
                                                        } else {
                                                            ObsidianColors.TextPrimary
                                                        },
                                                        fontSize = 13.sp,
                                                        fontWeight = if (updateVersionBadge != null) FontWeight.Bold else FontWeight.Medium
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
                                                        modifier = Modifier.size(17.dp)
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
                                                        text = "已嗅探资源 (${snifferState.items.size})",
                                                        color = if (snifferState.items.isNotEmpty()) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                                        fontSize = 13.sp,
                                                        fontWeight = if (snifferState.items.isNotEmpty()) FontWeight.Bold else FontWeight.Medium
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Rounded.Radar,
                                                        null,
                                                        tint = ObsidianColors.Cyan,
                                                        modifier = Modifier.size(17.dp)
                                                    )
                                                },
                                                onClick = {
                                                    menuExpanded = false
                                                    onOpenSnifferSheet()
                                                }
                                            )
                                            HorizontalDivider(
                                                color = ObsidianColors.BorderHairline,
                                                modifier = Modifier.padding(vertical = 4.dp)
                                            )
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (browserState.isPrivateMode) "退出无痕模式" else "开启无痕浏览",
                                                        color = if (browserState.isPrivateMode) ObsidianColors.Amber else ObsidianColors.VioletSoft,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Medium
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Rounded.VisibilityOff,
                                                        null,
                                                        tint = if (browserState.isPrivateMode) ObsidianColors.Amber else ObsidianColors.VioletSoft,
                                                        modifier = Modifier.size(17.dp)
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
                                                        text = if (browserState.useChromeUa) "切换至 Gecko UA" else "切换至 Chrome UA",
                                                        color = ObsidianColors.TextPrimary,
                                                        fontSize = 13.sp
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Rounded.Language,
                                                        null,
                                                        tint = ObsidianColors.TextSecondary,
                                                        modifier = Modifier.size(17.dp)
                                                    )
                                                },
                                                onClick = {
                                                    menuExpanded = false
                                                    controller.toggleChromeUa()
                                                }
                                            )
                                            if (browserState.hasLoadedPage && browserState.currentUrl.isNotBlank()) {
                                                HorizontalDivider(
                                                    color = ObsidianColors.BorderHairline,
                                                    modifier = Modifier.padding(vertical = 4.dp)
                                                )
                                                DropdownMenuItem(
                                                    text = {
                                                        Text("复制当前网址", color = ObsidianColors.TextPrimary, fontSize = 13.sp)
                                                    },
                                                    leadingIcon = {
                                                        Icon(Icons.Rounded.ContentCopy, null, tint = ObsidianColors.Cyan, modifier = Modifier.size(17.dp))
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
                                                    leadingIcon = {
                                                        Icon(Icons.Rounded.ExpandMore, null, tint = ObsidianColors.TextSecondary, modifier = Modifier.size(17.dp))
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
                                                    Icon(Icons.Rounded.Home, null, tint = ObsidianColors.TextSecondary, modifier = Modifier.size(17.dp))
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
                .padding(end = 12.dp, bottom = 12.dp)
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (snifferState.items.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = ObsidianColors.Blue.copy(alpha = 0.90f),
                        border = BorderStroke(1.dp, ObsidianColors.Cyan.copy(alpha = 0.6f)),
                        shadowElevation = 10.dp,
                        modifier = Modifier.tactileClickable(pressedScale = 0.94f, onClick = onOpenSnifferSheet)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = "发现视频",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "${snifferState.items.size}",
                                style = ObsidianType.Telemetry,
                                color = Color.White,
                                fontSize = 12.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = ObsidianColors.SheetSurface.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright),
                    shadowElevation = 10.dp,
                    modifier = Modifier
                        .size(38.dp)
                        .tactileClickable(pressedScale = 0.92f) { controller.setBottomBarCollapsed(false) }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "展开地址栏",
                            tint = ObsidianColors.TextPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DockActionSlot(
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .tactileClickable(enabled = enabled, pressedScale = 0.90f, onClick = onClick)
    ) {
        content()
    }
}

private data class QuickSampleItem(
    val title: String,
    val subtitle: String,
    val tag: String,
    val tagColor: Color,
    val url: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StartPageOverlay(
    useChromeUa: Boolean,
    isPrivateMode: Boolean,
    libraryCount: Int,
    currentVersion: String,
    updateVersionBadge: String?,
    updateDownloadPercent: Int?,
    history: List<VisitedPage>,
    onFocusUrlBar: () -> Unit,
    onClearHistory: () -> Unit,
    onRemoveHistoryItem: (String) -> Unit,
    onToggleUa: () -> Unit,
    onTogglePrivate: () -> Unit,
    onCheckUpdate: () -> Unit,
    onNavigate: (String) -> Unit,
    onOpenLibrary: () -> Unit
) {
    val quickSamples = remember {
        listOf(
            QuickSampleItem(
                title = "Bilibili 移动版",
                subtitle = "m.bilibili.com · 防盗链 MP4",
                tag = "MP4",
                tagColor = ObsidianColors.Emerald,
                url = "https://m.bilibili.com"
            ),
            QuickSampleItem(
                title = "TED Talks 演讲",
                subtitle = "ted.com · 音视频分轨无损合流",
                tag = "HLS 分轨",
                tagColor = ObsidianColors.Cyan,
                url = "https://www.ted.com/talks/sir_ken_robinson_do_schools_kill_creativity"
            ),
            QuickSampleItem(
                title = "HLS.js 官方播放器",
                subtitle = "hlsjs.video-dev.org · 多清晰度流",
                tag = "M3U8",
                tagColor = ObsidianColors.Amber,
                url = "https://hlsjs.video-dev.org/demo/"
            )
        )
    }

    val canvasBg by animateColorAsState(
        targetValue = if (isPrivateMode) ObsidianColors.PrivateCanvas else ObsidianColors.Canvas,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "startCanvasBg"
    )
    val ambientGlowColor by animateColorAsState(
        targetValue = if (isPrivateMode) ObsidianColors.Violet else ObsidianColors.Cyan,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "startAmbientGlow"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(canvasBg)
    ) {
        // Subtle top ambient darkroom wash
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            ambientGlowColor.copy(alpha = 0.10f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Brand Header + Version Capsule
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        // Brand Emblem
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isPrivateMode) ObsidianColors.VioletGradient
                                    else ObsidianColors.PrimaryGradient
                                )
                                .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                        ) {
                            AnimatedMorphIcon(
                                icon = if (isPrivateMode) Icons.Rounded.VisibilityOff else Icons.Rounded.Download,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = "noDownload",
                                style = ObsidianType.Display,
                                fontSize = 23.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isPrivateMode) {
                                    "无痕会话 · 自动加密存入私密空间"
                                } else {
                                    "视频嗅探与离线下载浏览器"
                                },
                                fontSize = 11.5.sp,
                                color = if (isPrivateMode) ObsidianColors.VioletSoft else ObsidianColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Spacer(Modifier.width(10.dp))

                    val hasUpdate = updateVersionBadge != null || updateDownloadPercent != null
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (hasUpdate) ObsidianColors.Emerald.copy(alpha = 0.16f) else ObsidianColors.ElevatedCard,
                        border = BorderStroke(
                            1.dp,
                            if (hasUpdate) ObsidianColors.Emerald.copy(alpha = 0.5f) else ObsidianColors.BorderBright
                        ),
                        modifier = Modifier.tactileClickable(pressedScale = 0.95f, onClick = onCheckUpdate)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            if (hasUpdate) {
                                ObsidianStatusDot(color = ObsidianColors.Emerald, pulsing = true, size = 6.dp)
                            }
                            Text(
                                text = when {
                                    updateDownloadPercent != null -> "更新 $updateDownloadPercent%"
                                    updateVersionBadge != null -> "v$updateVersionBadge"
                                    else -> "v$currentVersion"
                                },
                                style = ObsidianType.TelemetrySmall,
                                color = if (hasUpdate) ObsidianColors.Emerald else ObsidianColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Direct Quick-Input Launch Card (focuses bottom omnibox cleanly)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(ObsidianColors.ElevatedCard)
                        .border(
                            width = 1.dp,
                            brush = if (isPrivateMode) ObsidianColors.accentBorderBrush(ObsidianColors.Violet)
                            else ObsidianColors.TopLitBorderBrush,
                            shape = RoundedCornerShape(15.dp)
                        )
                        .tactileClickable(pressedScale = 0.985f, onClick = onFocusUrlBar)
                        .padding(horizontal = 14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = if (isPrivateMode) ObsidianColors.VioletSoft else ObsidianColors.Cyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (isPrivateMode) "无痕搜索或粘贴视频页面链接..." else "搜索或粘贴视频页面链接...",
                        color = ObsidianColors.TextMuted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = null,
                        tint = ObsidianColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }

                // Quick Mode Controls Row (strictly genuine interactive toggles, harmonized palette in private mode)
                val uaAccent = if (isPrivateMode) ObsidianColors.VioletSoft else ObsidianColors.Cyan
                val uaBg = if (isPrivateMode) ObsidianColors.VioletDark.copy(alpha = 0.20f) else ObsidianColors.Cyan.copy(alpha = 0.11f)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ModeControlPill(
                        icon = Icons.Rounded.VisibilityOff,
                        label = if (isPrivateMode) "无痕浏览中" else "无痕模式",
                        active = isPrivateMode,
                        activeColor = ObsidianColors.VioletSoft,
                        activeBg = ObsidianColors.VioletDark.copy(alpha = 0.24f),
                        onClick = onTogglePrivate
                    )
                    ModeControlPill(
                        icon = Icons.Rounded.Language,
                        label = if (useChromeUa) "UA：Chrome" else "UA：Gecko",
                        active = true,
                        activeColor = uaAccent,
                        activeBg = uaBg,
                        onClick = onToggleUa
                    )
                }
            }

            // Recent Visited History (smooth collapse/expand when cleared)
            AnimatedVisibility(
                visible = history.isNotEmpty(),
                enter = fadeIn(tween(200)) + expandVertically(tween(220)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(200))
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                tint = ObsidianColors.TextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "最近访问 (${history.size})",
                                style = ObsidianType.SectionTitle
                            )
                        }
                        Text(
                            text = "清空",
                            color = ObsidianColors.TextMuted,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(onClick = onClearHistory)
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    ObsidianCard(shape = RoundedCornerShape(18.dp)) {
                        history.take(5).forEachIndexed { idx, page ->
                            val host = extractHost(page.url)
                            val accent = siteMonogramAccent(host)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(11.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .tactileClickable(pressedScale = 0.985f) { onNavigate(page.url) }
                                    .padding(start = 13.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)
                            ) {
                                SiteMonogramBadge(host = host, accent = accent, size = 32)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Text(
                                        text = page.displayTitle,
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = host.ifBlank { page.url },
                                        color = ObsidianColors.TextMuted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveHistoryItem(page.url) },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "删除记录",
                                        tint = ObsidianColors.TextMuted,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                            if (idx < history.take(5).lastIndex) {
                                HorizontalDivider(
                                    color = ObsidianColors.BorderHairline,
                                    modifier = Modifier.padding(start = 56.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Quick Launch / Stream Verification Deck (unified grouped list grammar matching Recent History)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "快速访问",
                    style = ObsidianType.SectionTitle
                )
                ObsidianCard(shape = RoundedCornerShape(18.dp)) {
                    quickSamples.forEachIndexed { idx, sample ->
                        val host = extractHost(sample.url)
                        val accent = siteMonogramAccent(host)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .tactileClickable(pressedScale = 0.985f) { onNavigate(sample.url) }
                                .padding(horizontal = 13.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SiteMonogramBadge(host = host, accent = accent, size = 34)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = sample.title,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = ObsidianColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    ObsidianBadge(text = sample.tag, color = sample.tagColor)
                                }
                                Text(
                                    text = sample.subtitle,
                                    fontSize = 11.sp,
                                    color = ObsidianColors.TextMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = ObsidianColors.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (idx < quickSamples.lastIndex) {
                            HorizontalDivider(
                                color = ObsidianColors.BorderHairline,
                                modifier = Modifier.padding(start = 59.dp)
                            )
                        }
                    }
                }
            }

            // Local Storage Section (clearly separated from web bookmarks)
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                Text(
                    text = "本地存储",
                    style = ObsidianType.SectionTitle
                )
                val libAccent = if (isPrivateMode) ObsidianColors.VioletSoft else ObsidianColors.Emerald
                ObsidianCard(
                    shape = RoundedCornerShape(16.dp),
                    containerColor = ObsidianColors.ElevatedCard,
                    modifier = Modifier
                        .fillMaxWidth()
                        .tactileClickable(pressedScale = 0.98f, onClick = onOpenLibrary)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 13.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(libAccent.copy(alpha = 0.14f))
                                .border(1.dp, libAccent.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VideoLibrary,
                                contentDescription = null,
                                tint = libAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (libraryCount > 0) "离线视频库 · $libraryCount 个视频" else "离线视频库",
                                style = ObsidianType.CardTitle,
                                fontSize = 13.5.sp
                            )
                            Text(
                                text = "Movies/noDownload/ · 自动同步系统相册",
                                color = ObsidianColors.TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = ObsidianColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeControlPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    activeColor: Color,
    activeBg: Color,
    showStatusDot: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(999.dp)
    val bgColor by animateColorAsState(
        targetValue = if (active) activeBg else ObsidianColors.ElevatedCard,
        animationSpec = tween(200),
        label = "modePillBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (active) activeColor.copy(alpha = 0.45f) else ObsidianColors.BorderHairline,
        animationSpec = tween(200),
        label = "modePillBorder"
    )
    val fgColor by animateColorAsState(
        targetValue = if (active) activeColor else ObsidianColors.TextSecondary,
        animationSpec = tween(200),
        label = "modePillFg"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .clip(shape)
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = shape)
            .tactileClickable(pressedScale = 0.93f, haptic = true, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.5.dp)
    ) {
        if (showStatusDot) {
            ObsidianStatusDot(color = activeColor, pulsing = false, size = 6.dp)
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(13.5.dp)
            )
        }
        Text(
            text = label,
            color = fgColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
internal fun SiteMonogramBadge(host: String, accent: Color, size: Int = 32) {
    val letter = host.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "W"
    val shape = RoundedCornerShape((size * 0.30f).dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.dp)
            .clip(shape)
            .background(accent.copy(alpha = 0.16f))
            .border(1.dp, accent.copy(alpha = 0.34f), shape)
    ) {
        Text(
            text = letter,
            color = accent,
            fontSize = (size * 0.40f).sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

internal fun extractHost(url: String): String =
    runCatching { URI(url).host?.removePrefix("www.")?.removePrefix("m.") }.getOrNull().orEmpty()

internal fun siteMonogramAccent(host: String): Color = when {
    host.contains("bilibili", true) -> Color(0xFFFB7299)
    host.contains("ted.com", true) -> Color(0xFFEF4444)
    host.contains("hlsjs", true) || host.contains("mux", true) -> ObsidianColors.Cyan
    host.contains("vimeo", true) -> Color(0xFF38BDF8)
    host.contains("youtube", true) -> Color(0xFFF87171)
    host.isBlank() -> ObsidianColors.Cyan
    else -> ObsidianColors.Emerald
}

@Composable
internal fun InfoBadge(text: String, color: Color) {
    ObsidianBadge(text = text, color = color)
}
