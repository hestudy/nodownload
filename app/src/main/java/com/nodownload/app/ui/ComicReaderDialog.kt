package com.nodownload.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var readingMode by remember { mutableStateOf(ComicReadingMode.WEBTOON) }
    var showHud by remember { mutableStateOf(true) }
    var currentPageIndex by remember { mutableIntStateOf(0) }
    var openError by remember { mutableStateOf<String?>(null) }
    var pageSource by remember { mutableStateOf<CbzPageSource?>(null) }

    // Memory-bounded bitmap cache (~10 decoded comic pages max)
    val bitmapCache = remember(filePath, title) {
        object : LruCache<Int, Bitmap>(10) {}
    }

    LaunchedEffect(filePath, isEncryptedVault, customPageSourceFactory) {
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
                    reverseLayout = isRtl,
                    modifier = Modifier.fillMaxSize()
                ) { pageIdx ->
                    ZoomablePagerPage(
                        pageSource = pageSource!!,
                        pageIndex = pageIdx,
                        cache = bitmapCache,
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
                    ObsidianBadge(
                        text = "${currentPageIndex + 1} / $totalPages 页",
                        color = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan
                    )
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
    cache: LruCache<Int, Bitmap>,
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
    cache: LruCache<Int, Bitmap>,
    contentScale: ContentScale,
    modifier: Modifier = Modifier
) {
    val bitmap by produceState<Bitmap?>(initialValue = cache.get(pageIndex), pageSource, pageIndex) {
        val cached = cache.get(pageIndex)
        if (cached != null) {
            value = cached
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val raw = pageSource.readPageBytes(pageIndex)
                decodeSampledBitmap(raw, maxWidth = 1600, maxHeight = 3200)
            }.onFailure { err ->
                Log.e("ComicReader", "Failed to decode page $pageIndex", err)
            }.getOrNull()
        }
        if (decoded != null) {
            cache.put(pageIndex, decoded)
            value = decoded
        }
    }

    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = "第 ${pageIndex + 1} 页",
            contentScale = contentScale,
            modifier = modifier
        )
    } else {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .fillMaxWidth()
                .height(360.dp)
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

internal fun decodeSampledBitmap(bytes: ByteArray, maxWidth: Int, maxHeight: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }
    var sample = 1
    while ((bounds.outWidth / sample) > maxWidth || (bounds.outHeight / sample) > maxHeight) {
        sample *= 2
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}
