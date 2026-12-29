package com.nodownload.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.Log
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.ViewDay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.CbzPageSource
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

enum class ComicReadingMode(val label: String) {
    WEBTOON("条漫竖滑"),
    PAGER_LTR("左→右翻页"),
    PAGER_RTL("右→左日漫")
}

@Composable
fun ComicReaderDialog(
    title: String,
    filePath: String,
    isEncryptedVault: Boolean,
    vaultKeyBytes: ByteArray? = null,
    subtitleHint: String? = null,
    customPageSourceFactory: (suspend () -> CbzPageSource)? = null,
    smoothMode: Boolean = false,
    onToggleSmoothMode: (() -> Unit)? = null,
    onSetPageAsCover: ((pageIndex: Int, pageBytes: ByteArray) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    BackHandler(onBack = onDismiss)
    ComicReaderContent(
        title = title,
        filePath = filePath,
        isEncryptedVault = isEncryptedVault,
        vaultKeyBytes = vaultKeyBytes,
        subtitleHint = subtitleHint,
        customPageSourceFactory = customPageSourceFactory,
        smoothMode = smoothMode,
        onToggleSmoothMode = onToggleSmoothMode,
        onSetPageAsCover = onSetPageAsCover,
        onDismiss = onDismiss
    )
}

@Composable
internal fun ComicReaderContent(
    title: String,
    filePath: String,
    isEncryptedVault: Boolean,
    vaultKeyBytes: ByteArray? = null,
    subtitleHint: String? = null,
    customPageSourceFactory: (suspend () -> CbzPageSource)? = null,
    smoothMode: Boolean = false,
    onToggleSmoothMode: (() -> Unit)? = null,
    onSetPageAsCover: ((pageIndex: Int, pageBytes: ByteArray) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var readingMode by remember { mutableStateOf(ComicReadingMode.WEBTOON) }
    var showHud by remember { mutableStateOf(true) }
    var currentPageIndex by remember { mutableIntStateOf(0) }
    var openError by remember { mutableStateOf<String?>(null) }
    var pageSource by remember { mutableStateOf<CbzPageSource?>(null) }

    // Memory-bounded bitmap cache (KB-sized) so high-resolution / tiled comic pages stay crisp without OOM
    val bitmapCache = remember(filePath, title, smoothMode) {
        val maxCacheKb = (Runtime.getRuntime().maxMemory() / 1024L / 6L).toInt().coerceIn(24 * 1024, 96 * 1024)
        object : LruCache<Int, DecodedComicPage>(maxCacheKb) {
            override fun sizeOf(key: Int, value: DecodedComicPage): Int =
                (value.totalByteCount / 1024).coerceAtLeast(1)
        }
    }
    val pageAspectRatios = remember(filePath, title) { mutableStateMapOf<Int, Float>() }

    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val screenWidthPx = with(density) { configuration.screenWidthDp.dp.roundToPx() }.coerceAtLeast(1080)
    // Webtoon mode has no pinch-zoom: match physical display width (~1.15x) to halve RAM & double cache capacity
    val webtoonMaxDecodeWidth = (screenWidthPx * 1.15f).roundToInt().coerceIn(1080, 1800)
    val pagerMaxDecodeWidth = maxOf(screenWidthPx * 2, 2560).coerceAtMost(3840)

    LaunchedEffect(filePath, isEncryptedVault, customPageSourceFactory, smoothMode) {
        openError = null
        val res = withContext(Dispatchers.IO) {
            runCatching {
                if (customPageSourceFactory != null) {
                    customPageSourceFactory()
                } else {
                    val file = File(filePath)
                    if (isEncryptedVault) {
                        val key = requireNotNull(vaultKeyBytes) { "缺少保险箱解密密钥" }
                        CbzArchive.openEncrypted(file, key)
                    } else {
                        CbzArchive.openPlain(file)
                    }
                }
            }
        }
        res.onSuccess { src ->
            pageSource = src
        }.onFailure { err ->
            openError = err.message ?: "无法打开漫画归档"
        }
    }

    // Sliding-window lookahead prefetch + async pre-decode for zero-stall remote reading
    val activeDecodeWidth = if (readingMode == ComicReadingMode.WEBTOON) webtoonMaxDecodeWidth else pagerMaxDecodeWidth
    LaunchedEffect(pageSource, currentPageIndex, readingMode, activeDecodeWidth) {
        val src = pageSource ?: return@LaunchedEffect
        val total = src.pageCount
        if (total <= 1) return@LaunchedEffect

        val lookaheadCount = if (readingMode == ComicReadingMode.WEBTOON) 5 else 3
        val prefetchIndices = buildList {
            for (d in 1..lookaheadCount) {
                val next = currentPageIndex + d
                if (next < total) add(next)
            }
            val prev = currentPageIndex - 1
            if (prev >= 0) add(prev)
        }
        if (prefetchIndices.isEmpty()) return@LaunchedEffect

        withContext(Dispatchers.IO) {
            // 1. Trigger source-level byte prefetch (coalesced Range batch for remote vault / parallel for public)
            runCatching { src.prefetchPages(prefetchIndices) }
            // 2. Pre-decode immediate next 2 pages into L1 bitmapCache so scroll/swipe renders in 0ms
            val preDecodeTargets = prefetchIndices.take(2)
            for (idx in preDecodeTargets) {
                if (!isActive) break
                val existing = bitmapCache.get(idx)
                if (existing != null && existing.decodedWidth >= minOf(existing.sourceWidth, activeDecodeWidth)) {
                    continue
                }
                val decoded = runCatching {
                    val raw = src.readPageBytes(idx)
                    decodeComicPage(raw, maxWidth = activeDecodeWidth)
                }.getOrNull()
                if (decoded != null && isActive) {
                    bitmapCache.put(idx, decoded)
                    val ratio = (decoded.decodedWidth.toFloat() / decoded.decodedHeight.coerceAtLeast(1).toFloat())
                        .coerceIn(0.15f, 3f)
                    pageAspectRatios[idx] = ratio
                }
            }
        }
    }

    DisposableEffect(pageSource) {
        val current = pageSource
        onDispose {
            current?.close()
            if (current != null) {
                bitmapCache.evictAll()
            }
        }
    }

    val totalPages = pageSource?.pageCount ?: 0
    val webtoonListState = rememberLazyListState()
    val pagerState = rememberPagerState(initialPage = currentPageIndex.coerceAtLeast(0)) {
        totalPages.coerceAtLeast(1)
    }

    // Sync visible page index for Webtoon scrolling
    val visibleWebtoonIndex by remember {
        derivedStateOf { webtoonListState.firstVisibleItemIndex }
    }
    LaunchedEffect(visibleWebtoonIndex, readingMode) {
        if (readingMode == ComicReadingMode.WEBTOON && totalPages > 0) {
            currentPageIndex = visibleWebtoonIndex.coerceIn(0, totalPages - 1)
        }
    }
    LaunchedEffect(pagerState.currentPage, readingMode) {
        if (readingMode != ComicReadingMode.WEBTOON && totalPages > 0) {
            currentPageIndex = pagerState.currentPage.coerceIn(0, totalPages - 1)
        }
    }

    fun jumpToPage(target: Int) {
        if (totalPages <= 0) return
        val clamped = target.coerceIn(0, totalPages - 1)
        currentPageIndex = clamped
        scope.launch {
            if (readingMode == ComicReadingMode.WEBTOON) {
                webtoonListState.scrollToItem(clamped)
            } else {
                pagerState.scrollToPage(clamped)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF03050A))
    ) {
        when {
            openError != null -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp)
                ) {
                    Text(
                        text = "漫画打开失败",
                        color = ObsidianColors.Danger,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = openError!!,
                        color = ObsidianColors.TextSecondary,
                        fontSize = 12.5.sp
                    )
                }
            }

            pageSource == null -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    CircularProgressIndicator(color = ObsidianColors.Cyan, strokeWidth = 2.5.dp)
                    Text(
                        text = if (isEncryptedVault) "正在内存流式解密 CBZ..." else "正在加载漫画...",
                        color = ObsidianColors.TextSecondary,
                        fontSize = 12.5.sp
                    )
                }
            }

            totalPages == 0 -> {
                Text(
                    text = "该 CBZ 归档中未找到图片页面",
                    color = ObsidianColors.TextSecondary,
                    fontSize = 13.5.sp,
                    modifier = Modifier.align(Alignment.Center)
                )
            }

            readingMode == ComicReadingMode.WEBTOON -> {
                LazyColumn(
                    state = webtoonListState,
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { showHud = !showHud })
                        }
                ) {
                    items(count = totalPages, key = { it }) { pageIdx ->
                        ComicPageBitmapView(
                            pageSource = pageSource!!,
                            pageIndex = pageIdx,
                            cache = bitmapCache,
                            aspectRatios = pageAspectRatios,
                            maxDecodeWidth = webtoonMaxDecodeWidth,
                            contentScale = ContentScale.FillWidth,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            else -> {
                val isRtl = readingMode == ComicReadingMode.PAGER_RTL
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    reverseLayout = isRtl,
                    modifier = Modifier.fillMaxSize()
                ) { pageIdx ->
                    ZoomablePagerPage(
                        pageSource = pageSource!!,
                        pageIndex = pageIdx,
                        cache = bitmapCache,
                        aspectRatios = pageAspectRatios,
                        maxDecodeWidth = pagerMaxDecodeWidth,
                        onTapZone = { zone ->
                            when (zone) {
                                TapZone.CENTER -> showHud = !showHud
                                TapZone.LEFT -> jumpToPage(if (isRtl) pageIdx + 1 else pageIdx - 1)
                                TapZone.RIGHT -> jumpToPage(if (isRtl) pageIdx - 1 else pageIdx + 1)
                            }
                        }
                    )
                }
            }
        }

        // Top HUD bar
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xD6060B16))
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                ObsidianIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    size = 36.dp,
                    iconSize = 19.dp,
                    tint = ObsidianColors.TextPrimary,
                    onClick = onDismiss
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = ObsidianColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isEncryptedVault || !subtitleHint.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isEncryptedVault) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = null,
                                    tint = ObsidianColors.Amber,
                                    modifier = Modifier.size(11.dp)
                                )
                            }
                            Text(
                                text = subtitleHint ?: "零明文内存解密阅读 · 防截屏已开启",
                                color = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Emerald,
                                fontSize = 10.5.sp
                            )
                        }
                    }
                }

                if (onToggleSmoothMode != null && !isEncryptedVault) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(999.dp),
                                tier = LiquidGlassTier.DROPLET,
                                tint = if (smoothMode) ObsidianColors.Emerald.copy(alpha = 0.22f) else ObsidianColors.GlassDropletBody,
                                accent = if (smoothMode) ObsidianColors.Emerald else null,
                                borderWidth = 1.dp,
                                cornerRadiusHint = 16.dp
                            )
                            .tactileClickable(pressedScale = 0.94f, haptic = true, onClick = onToggleSmoothMode)
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = if (smoothMode) "流畅省流" else "原图",
                            color = if (smoothMode) ObsidianColors.Emerald else ObsidianColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Reading mode cycle pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(999.dp),
                            tier = LiquidGlassTier.DROPLET,
                            tint = ObsidianColors.Cyan.copy(alpha = 0.18f),
                            accent = ObsidianColors.Cyan,
                            borderWidth = 1.dp,
                            cornerRadiusHint = 16.dp
                        )
                        .tactileClickable(pressedScale = 0.94f, haptic = true) {
                            val entries = ComicReadingMode.entries
                            val next = entries[(readingMode.ordinal + 1) % entries.size]
                            readingMode = next
                            jumpToPage(currentPageIndex)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = if (readingMode == ComicReadingMode.WEBTOON) {
                            Icons.Rounded.ViewDay
                        } else {
                            Icons.Rounded.SwapHoriz
                        },
                        contentDescription = "切换阅读模式",
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = readingMode.label,
                        color = ObsidianColors.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Bottom HUD page scrubber
        AnimatedVisibility(
            visible = showHud && totalPages > 0,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xD6060B16))
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ObsidianIconButton(
                        icon = Icons.Rounded.ChevronLeft,
                        contentDescription = "上一页",
                        size = 34.dp,
                        iconSize = 19.dp,
                        tint = if (currentPageIndex > 0) ObsidianColors.TextPrimary else ObsidianColors.TextMuted,
                        onClick = { jumpToPage(currentPageIndex - 1) }
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ObsidianBadge(
                            text = "${currentPageIndex + 1} / $totalPages 页",
                            color = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan
                        )
                        if (onSetPageAsCover != null) {
                            val coverAccent = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.VioletSoft
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .liquidGlassSurface(
                                        shape = RoundedCornerShape(999.dp),
                                        tier = LiquidGlassTier.DROPLET,
                                        tint = coverAccent.copy(alpha = 0.18f),
                                        accent = coverAccent,
                                        borderWidth = 0.9.dp,
                                        cornerRadiusHint = 14.dp
                                    )
                                    .tactileClickable(pressedScale = 0.94f, haptic = true) {
                                        val src = pageSource ?: return@tactileClickable
                                        val idx = currentPageIndex
                                        scope.launch {
                                            val bytes = withContext(Dispatchers.IO) {
                                                runCatching { src.readPageBytes(idx) }.getOrNull()
                                            }
                                            if (bytes != null) {
                                                onSetPageAsCover(idx, bytes)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = "设为封面",
                                    tint = coverAccent,
                                    modifier = Modifier.size(13.dp)
                                )
                                Text(
                                    text = "设为封面",
                                    color = ObsidianColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    ObsidianIconButton(
                        icon = Icons.Rounded.ChevronRight,
                        contentDescription = "下一页",
                        size = 34.dp,
                        iconSize = 19.dp,
                        tint = if (currentPageIndex < totalPages - 1) ObsidianColors.TextPrimary else ObsidianColors.TextMuted,
                        onClick = { jumpToPage(currentPageIndex + 1) }
                    )
                }

                if (totalPages > 1) {
                    Slider(
                        value = currentPageIndex.toFloat(),
                        onValueChange = { v -> jumpToPage(v.roundToInt()) },
                        valueRange = 0f..(totalPages - 1).toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan,
                            activeTrackColor = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan,
                            inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

private enum class TapZone { LEFT, CENTER, RIGHT }

@Composable
private fun ZoomablePagerPage(
    pageSource: CbzPageSource,
    pageIndex: Int,
    cache: LruCache<Int, DecodedComicPage>,
    aspectRatios: SnapshotStateMap<Int, Float>,
    maxDecodeWidth: Int,
    onTapZone: (TapZone) -> Unit
) {
    var scale by remember(pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(pageIndex) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        val nextScale = (scale * zoomChange).coerceIn(1f, 3.5f)
        scale = nextScale
        offset = if (nextScale > 1.01f) offset + panChange else Offset.Zero
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (scale > 1.01f) Modifier.transformable(state = transformState) else Modifier
            )
            .pointerInput(pageIndex) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.2f
                        }
                    },
                    onTap = { tapOffset ->
                        val width = size.width.toFloat().coerceAtLeast(1f)
                        when {
                            tapOffset.x < width * 0.28f -> onTapZone(TapZone.LEFT)
                            tapOffset.x > width * 0.72f -> onTapZone(TapZone.RIGHT)
                            else -> onTapZone(TapZone.CENTER)
                        }
                    }
                )
            }
    ) {
        ComicPageBitmapView(
            pageSource = pageSource,
            pageIndex = pageIndex,
            cache = cache,
            aspectRatios = aspectRatios,
            maxDecodeWidth = maxDecodeWidth,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
        )
    }
}

@Composable
private fun ComicPageBitmapView(
    pageSource: CbzPageSource,
    pageIndex: Int,
    cache: LruCache<Int, DecodedComicPage>,
    aspectRatios: SnapshotStateMap<Int, Float>,
    maxDecodeWidth: Int,
    contentScale: ContentScale,
    modifier: Modifier = Modifier
) {
    val decodedPage by produceState<DecodedComicPage?>(
        initialValue = cache.get(pageIndex),
        pageSource,
        pageIndex,
        maxDecodeWidth
    ) {
        val cached = cache.get(pageIndex)
        if (cached != null && cached.decodedWidth >= minOf(cached.sourceWidth, maxDecodeWidth)) {
            value = cached
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val raw = pageSource.readPageBytes(pageIndex)
                decodeComicPage(raw, maxWidth = maxDecodeWidth)
            }.onFailure { err ->
                Log.e("ComicReader", "Failed to decode page $pageIndex", err)
            }.getOrNull()
        }
        if (decoded != null) {
            cache.put(pageIndex, decoded)
            val ratio = (decoded.decodedWidth.toFloat() / decoded.decodedHeight.coerceAtLeast(1).toFloat())
                .coerceIn(0.15f, 3f)
            aspectRatios[pageIndex] = ratio
            value = decoded
        }
    }

    val page = decodedPage
    if (page != null && page.tiles.isNotEmpty()) {
        if (page.tiles.size == 1) {
            Image(
                bitmap = page.primaryBitmap.asImageBitmap(),
                contentDescription = "第 ${pageIndex + 1} 页",
                contentScale = contentScale,
                filterQuality = FilterQuality.High,
                modifier = modifier
            )
        } else if (contentScale == ContentScale.FillWidth) {
            Column(
                modifier = modifier.semantics {
                    contentDescription = "第 ${pageIndex + 1} 页"
                }
            ) {
                page.tiles.forEach { tile ->
                    Image(
                        bitmap = tile.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        } else {
            val ratio = (page.decodedWidth.toFloat() / page.decodedHeight.coerceAtLeast(1).toFloat())
                .coerceIn(0.05f, 20f)
            Box(
                contentAlignment = Alignment.Center,
                modifier = modifier.semantics {
                    contentDescription = "第 ${pageIndex + 1} 页"
                }
            ) {
                Column(modifier = Modifier.aspectRatio(ratio)) {
                    page.tiles.forEach { tile ->
                        Image(
                            bitmap = tile.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.FillWidth,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    } else {
        val knownRatio = aspectRatios[pageIndex]
        val placeholderModifier = if (contentScale == ContentScale.FillWidth && knownRatio != null) {
            modifier.fillMaxWidth().aspectRatio(knownRatio)
        } else {
            modifier.fillMaxWidth().height(480.dp)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = placeholderModifier
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    color = ObsidianColors.Cyan.copy(alpha = 0.7f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "第 ${pageIndex + 1} 页",
                    style = ObsidianType.TelemetrySmall,
                    color = ObsidianColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }
    }
}

internal data class DecodedComicPage(
    val tiles: List<Bitmap>,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val decodedWidth: Int,
    val decodedHeight: Int
) {
    val totalByteCount: Int = tiles.sumOf { it.allocationByteCount }
    val primaryBitmap: Bitmap get() = tiles.first()
}

internal fun decodeComicPage(
    bytes: ByteArray,
    maxWidth: Int = 2560,
    maxTileHeight: Int = 2048,
    maxTextureHeight: Int = 4096
): DecodedComicPage? {
    val safeMaxWidth = maxWidth.coerceAtLeast(256)
    val safeTileHeight = maxTileHeight.coerceIn(512, maxTextureHeight)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val srcW = bounds.outWidth
    val srcH = bounds.outHeight
    if (srcW <= 0 || srcH <= 0) {
        val fallback = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return DecodedComicPage(
            tiles = listOf(fallback),
            sourceWidth = fallback.width,
            sourceHeight = fallback.height,
            decodedWidth = fallback.width,
            decodedHeight = fallback.height
        )
    }

    // Tall webtoon/strip images: slice vertically with BitmapRegionDecoder so width stays 100% sharp
    // instead of collapsing to 1/2 or 1/4 width due to height exceeding GPU texture limits.
    if (srcH > safeTileHeight && (srcH > maxTextureHeight || srcH >= srcW * 2)) {
        val tiled = decodeVerticalTiles(bytes, srcW, srcH, safeMaxWidth, safeTileHeight)
        if (tiled != null) {
            return tiled
        }
    }

    val bmp = decodeSampledBitmap(bytes, maxWidth = safeMaxWidth, maxHeight = maxTextureHeight) ?: return null
    return DecodedComicPage(
        tiles = listOf(bmp),
        sourceWidth = srcW,
        sourceHeight = srcH,
        decodedWidth = bmp.width,
        decodedHeight = bmp.height
    )
}

private fun decodeVerticalTiles(
    bytes: ByteArray,
    srcW: Int,
    srcH: Int,
    maxWidth: Int,
    maxTileHeight: Int
): DecodedComicPage? {
    val decoder = runCatching {
        @Suppress("DEPRECATION")
        BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
    }.getOrNull() ?: return null

    val tiles = ArrayList<Bitmap>()
    return try {
        var sample = 1
        while ((srcW / (sample * 2)) >= maxWidth) {
            sample *= 2
        }
        val sliceSrcHeight = (maxTileHeight * sample).coerceAtLeast(1024)
        var top = 0
        var totalDecodedH = 0
        var decodedW = 0

        while (top < srcH) {
            val bottom = minOf(top + sliceSrcHeight, srcH)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val rawTile = decoder.decodeRegion(Rect(0, top, srcW, bottom), opts)
                ?: throw IllegalStateException("Region decode returned null for rect 0..$srcW, $top..$bottom")
            val finalTile = if (rawTile.width > maxWidth) {
                val targetH = ((rawTile.height.toLong() * maxWidth.toLong()) / rawTile.width.coerceAtLeast(1))
                    .toInt()
                    .coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(rawTile, maxWidth, targetH, true)
                if (scaled !== rawTile) rawTile.recycle()
                scaled
            } else {
                rawTile
            }
            tiles.add(finalTile)
            decodedW = maxOf(decodedW, finalTile.width)
            totalDecodedH += finalTile.height
            top = bottom
        }
        if (tiles.isEmpty()) return null
        DecodedComicPage(
            tiles = tiles,
            sourceWidth = srcW,
            sourceHeight = srcH,
            decodedWidth = decodedW,
            decodedHeight = totalDecodedH
        )
    } catch (_: Throwable) {
        tiles.forEach { if (!it.isRecycled) it.recycle() }
        null
    } finally {
        runCatching { decoder.recycle() }
    }
}

internal fun decodeSampledBitmap(bytes: ByteArray, maxWidth: Int, maxHeight: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
    // Conservative power-of-2 sampling: never drop below maxWidth/maxHeight via coarse inSampleSize;
    // perform exact bilinear-filtered downscaling only if the decoded bitmap still exceeds bounds.
    var sample = 1
    while ((bounds.outWidth / (sample * 2)) >= maxWidth && (bounds.outHeight / (sample * 2)) >= maxHeight) {
        sample *= 2
    }
    while ((bounds.outWidth / (sample * 2)) >= maxWidth * 2 || (bounds.outHeight / (sample * 2)) >= maxHeight * 2) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
    if (decoded.width <= maxWidth && decoded.height <= maxHeight) {
        return decoded
    }
    val scale = minOf(
        maxWidth.toFloat() / decoded.width.coerceAtLeast(1).toFloat(),
        maxHeight.toFloat() / decoded.height.coerceAtLeast(1).toFloat()
    )
    val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
    val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
    if (scaled !== decoded) {
        decoded.recycle()
    }
    return scaled
}
