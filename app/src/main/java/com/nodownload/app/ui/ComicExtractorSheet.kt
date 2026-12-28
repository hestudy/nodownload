package com.nodownload.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.comic.ComicExtractionMode
import com.nodownload.app.comic.ComicScanResult
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassSheetSurface
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianDragHandle
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.ObsidianPrimaryButton
import com.nodownload.app.ui.components.ObsidianSecondaryButton
import com.nodownload.app.ui.components.ObsidianSegmentedControl
import com.nodownload.app.ui.components.ObsidianSheetHeader
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComicExtractorSheet(
    activeTabId: String,
    defaultPrivateDownload: Boolean,
    onScanPage: suspend () -> Result<ComicScanResult>,
    onStartComicDownload: (title: String, spec: ComicDownloadSpec, headers: Map<String, String>, isPrivate: Boolean) -> Unit,
    onDismiss: () -> Unit,
    remoteConfigured: Boolean = false,
    defaultRemoteDownload: Boolean = false,
    onStartRemoteComicDownload: ((title: String, spec: ComicDownloadSpec, headers: Map<String, String>, isPrivate: Boolean) -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var isScanning by remember { mutableStateOf(true) }
    var scanResult by remember { mutableStateOf<ComicScanResult?>(null) }
    var scanError by remember { mutableStateOf<String?>(null) }

    fun triggerScan() {
        isScanning = true
        scanError = null
        scope.launch {
            onScanPage()
                .onSuccess { res ->
                    scanResult = res
                    isScanning = false
                }
                .onFailure { err ->
                    scanError = err.message ?: "扫描页面失败"
                    isScanning = false
                }
        }
    }

    LaunchedEffect(activeTabId) {
        triggerScan()
    }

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
            accent = if (defaultPrivateDownload) ObsidianColors.Amber else ObsidianColors.VioletSoft
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth()
            ) {
                ObsidianDragHandle()
            }
            ComicExtractorSheetContent(
                activeTabId = activeTabId,
                isScanning = isScanning,
                scanResult = scanResult,
                scanError = scanError,
                defaultPrivateDownload = defaultPrivateDownload,
                onRescan = ::triggerScan,
                onStartComicDownload = { title, spec, headers, isPrivate ->
                    onStartComicDownload(title, spec, headers, isPrivate)
                    onDismiss()
                },
                onDismiss = onDismiss,
                remoteConfigured = remoteConfigured,
                defaultRemoteDownload = defaultRemoteDownload,
                onStartRemoteComicDownload = onStartRemoteComicDownload?.let { cb ->
                    { title, spec, headers, isPrivate ->
                        cb(title, spec, headers, isPrivate)
                        onDismiss()
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComicExtractorSheetContent(
    activeTabId: String,
    isScanning: Boolean,
    scanResult: ComicScanResult?,
    scanError: String?,
    defaultPrivateDownload: Boolean,
    onRescan: () -> Unit,
    onStartComicDownload: (title: String, spec: ComicDownloadSpec, headers: Map<String, String>, isPrivate: Boolean) -> Unit,
    onDismiss: () -> Unit,
    remoteConfigured: Boolean = false,
    defaultRemoteDownload: Boolean = false,
    onStartRemoteComicDownload: ((title: String, spec: ComicDownloadSpec, headers: Map<String, String>, isPrivate: Boolean) -> Unit)? = null
) {
    var titleInput by remember(scanResult) { mutableStateOf(scanResult?.title.orEmpty()) }
    var selectedMode by remember(scanResult) {
        mutableStateOf(scanResult?.recommendedMode ?: ComicExtractionMode.WEBTOON)
    }
    var privateDownload by remember(defaultPrivateDownload) { mutableStateOf(defaultPrivateDownload) }
    var sendToRemote by remember(remoteConfigured, defaultRemoteDownload) {
        mutableStateOf(remoteConfigured && defaultRemoteDownload)
    }
    var startPageText by remember(scanResult, selectedMode) { mutableStateOf("1") }
    var endPageText by remember(scanResult, selectedMode) {
        val defaultEnd = when (selectedMode) {
            ComicExtractionMode.WEBTOON -> scanResult?.webtoonImages?.size ?: 0
            ComicExtractionMode.CANVAS -> scanResult?.effectiveCanvasCount ?: 0
            ComicExtractionMode.GALLERY_INDEX -> scanResult?.galleryIndex?.totalPagesHint
                ?: scanResult?.galleryIndex?.viewerUrls?.size ?: 100
            ComicExtractionMode.GALLERY_SINGLE -> scanResult?.gallerySingle?.totalPagesHint ?: 120
        }
        mutableStateOf(defaultEnd.coerceAtLeast(1).toString())
    }
    var requestDelayMs by remember { mutableLongStateOf(1500L) }
    var preferOriginalImage by remember { mutableStateOf(false) }
    var canvasFormat by remember { mutableStateOf("jpeg") }
    var canvasQuality by remember { mutableDoubleStateOf(0.95) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .heightIn(max = 640.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ObsidianSheetHeader(
            title = "漫画 / 图集抓取",
            subtitle = "支持条漫直采、Canvas 拼图还原、画廊逐页限速 · 打包 CBZ",
            onClose = onDismiss,
            trailing = {
                ObsidianIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "重新扫描",
                    size = 34.dp,
                    iconSize = 17.dp,
                    tint = ObsidianColors.Cyan,
                    onClick = onRescan
                )
            }
        )

        when {
            isScanning -> {
                ObsidianCard(
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(18.dp)
                    ) {
                        CircularProgressIndicator(
                            color = ObsidianColors.VioletSoft,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "正在分析当前漫画页面结构...",
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "自动识别条漫图片、Canvas 拼图画板与画廊分页链接",
                                color = ObsidianColors.TextSecondary,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }
            }

            scanError != null -> {
                ObsidianCard(
                    shape = RoundedCornerShape(18.dp),
                    accentBorder = ObsidianColors.Danger,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "未能扫描到漫画页面",
                            color = ObsidianColors.Danger,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = scanError,
                            color = ObsidianColors.TextSecondary,
                            fontSize = 12.sp
                        )
                        ObsidianSecondaryButton(
                            text = "重新扫描",
                            onClick = onRescan,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            scanResult != null -> {
                // 1. Editable comic title
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "保存标题（CBZ 文件名）",
                        color = ObsidianColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlassSurface(
                                shape = RoundedCornerShape(14.dp),
                                tier = LiquidGlassTier.RECESSED,
                                tint = ObsidianColors.GlassRecessedBody,
                                borderWidth = 0.8.dp,
                                cornerRadiusHint = 14.dp
                            )
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        if (titleInput.isEmpty()) {
                            Text("输入漫画标题...", color = ObsidianColors.TextMuted, fontSize = 13.sp)
                        }
                        BasicTextField(
                            value = titleInput,
                            onValueChange = { titleInput = it.replace("\n", "") },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            cursorBrush = SolidColor(ObsidianColors.Cyan),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // 2. Mode selector cards (3 primary strategies)
                val galleryModeVariant = if (scanResult.galleryIndex != null) {
                    ComicExtractionMode.GALLERY_INDEX
                } else {
                    ComicExtractionMode.GALLERY_SINGLE
                }
                val isGallerySelected = selectedMode == ComicExtractionMode.GALLERY_INDEX ||
                    selectedMode == ComicExtractionMode.GALLERY_SINGLE

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "提取模式",
                            color = ObsidianColors.TextSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        ObsidianBadge(
                            text = "推荐：${scanResult.recommendedMode.displayLabel}",
                            color = ObsidianColors.Cyan
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ModeOptionTile(
                            title = "条漫直采",
                            subtitle = "${scanResult.webtoonImages.size} 张图",
                            icon = Icons.Rounded.PhotoLibrary,
                            selected = selectedMode == ComicExtractionMode.WEBTOON,
                            accent = ObsidianColors.Cyan,
                            onClick = { selectedMode = ComicExtractionMode.WEBTOON },
                            modifier = Modifier.weight(1f)
                        )
                        ModeOptionTile(
                            title = "Canvas 捕获",
                            subtitle = if (scanResult.hasCanvas) "${scanResult.effectiveCanvasCount} 画板" else "强力还原",
                            icon = Icons.Rounded.Brush,
                            selected = selectedMode == ComicExtractionMode.CANVAS,
                            accent = ObsidianColors.VioletSoft,
                            onClick = { selectedMode = ComicExtractionMode.CANVAS },
                            modifier = Modifier.weight(1f)
                        )
                        ModeOptionTile(
                            title = "画廊逐页",
                            subtitle = when {
                                scanResult.galleryIndex != null -> "${scanResult.galleryIndex.totalPagesHint ?: scanResult.galleryIndex.viewerUrls.size}P 目录"
                                scanResult.gallerySingle != null -> "单页翻页"
                                else -> "未检测到"
                            },
                            icon = Icons.Rounded.Collections,
                            selected = isGallerySelected,
                            accent = ObsidianColors.Emerald,
                            onClick = { selectedMode = galleryModeVariant },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // 3. Mode-specific configuration card
                ObsidianCard(
                    shape = RoundedCornerShape(16.dp),
                    containerColor = ObsidianColors.ElevatedCard,
                    accentBorder = when (selectedMode) {
                        ComicExtractionMode.WEBTOON -> ObsidianColors.Cyan
                        ComicExtractionMode.CANVAS -> ObsidianColors.VioletSoft
                        ComicExtractionMode.GALLERY_INDEX, ComicExtractionMode.GALLERY_SINGLE -> ObsidianColors.Emerald
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        when (selectedMode) {
                            ComicExtractionMode.WEBTOON -> {
                                Text(
                                    text = if (scanResult.webtoonImages.isNotEmpty()) {
                                        "按正文顺序识别到 ${scanResult.webtoonImages.size} 张漫画图片（已自动过滤小图标与广告条，复用 Cookie / Referer 并发下载）。"
                                    } else {
                                        "当前页面未检测到足够大的正文 <img> 图片，可尝试切换为「Canvas 捕获」或「画廊逐页」。"
                                    },
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 12.sp
                                )
                                if (scanResult.webtoonImages.size > 1) {
                                    PageRangeRow(
                                        label = "页码范围（可剔除首尾广告页）",
                                        startText = startPageText,
                                        endText = endPageText,
                                        onStartChange = { startPageText = it.filter(Char::isDigit) },
                                        onEndChange = { endPageText = it.filter(Char::isDigit) }
                                    )
                                }
                            }

                            ComicExtractionMode.CANVAS -> {
                                Text(
                                    text = "适用于服务端切片混淆、前端用 <canvas> 还原的漫画站（如禁漫等）。点击开始后将自动滚屏等待每张画板渲染并导出无损拼接图，捕获期间请保持该网页在前台。",
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 12.sp
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SmallChoiceChip(
                                        label = "无损 PNG",
                                        selected = canvasFormat == "png",
                                        accent = ObsidianColors.VioletSoft,
                                        onClick = {
                                            canvasFormat = "png"
                                            canvasQuality = 1.0
                                        }
                                    )
                                    SmallChoiceChip(
                                        label = "超清 95%",
                                        selected = canvasFormat == "jpeg" && canvasQuality >= 0.90,
                                        accent = ObsidianColors.VioletSoft,
                                        onClick = {
                                            canvasFormat = "jpeg"
                                            canvasQuality = 0.95
                                        }
                                    )
                                    SmallChoiceChip(
                                        label = "体积均衡 85%",
                                        selected = canvasFormat == "jpeg" && canvasQuality < 0.90,
                                        accent = ObsidianColors.VioletSoft,
                                        onClick = {
                                            canvasFormat = "jpeg"
                                            canvasQuality = 0.85
                                        }
                                    )
                                }
                                if (scanResult.effectiveCanvasCount > 1) {
                                    PageRangeRow(
                                        label = "捕获范围",
                                        startText = startPageText,
                                        endText = endPageText,
                                        onStartChange = { startPageText = it.filter(Char::isDigit) },
                                        onEndChange = { endPageText = it.filter(Char::isDigit) }
                                    )
                                }
                            }

                            ComicExtractionMode.GALLERY_INDEX, ComicExtractionMode.GALLERY_SINGLE -> {
                                val gallerySummary = when {
                                    selectedMode == ComicExtractionMode.GALLERY_INDEX && scanResult.galleryIndex != null -> {
                                        val gi = scanResult.galleryIndex
                                        "已识别画廊目录：当前页 ${gi.viewerUrls.size} 个单页链接" +
                                            if (gi.paginationUrls.isNotEmpty()) " + ${gi.paginationUrls.size} 个后续分页" else "" +
                                            "（单线程限速抓取 + 复用登录 Cookie + 失败自动切换节点）。"
                                    }
                                    scanResult.gallerySingle != null -> {
                                        "已识别单页阅读模式：将从当前页开始沿「下一页」链逐页低速拉取原图并自动断点保存。"
                                    }
                                    else -> {
                                        "未在此页识别到标准画廊目录或「下一页」链接。请进入画廊详情页或第一页阅读页后再扫描。"
                                    }
                                }
                                Text(
                                    text = gallerySummary,
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 12.sp
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Speed,
                                        contentDescription = null,
                                        tint = ObsidianColors.Emerald,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "单页抓取间隔（防限流 / 保护配额）",
                                        color = ObsidianColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SmallChoiceChip(
                                        label = "0.8s 较快",
                                        selected = requestDelayMs == 800L,
                                        accent = ObsidianColors.Emerald,
                                        onClick = { requestDelayMs = 800L }
                                    )
                                    SmallChoiceChip(
                                        label = "1.5s 推荐",
                                        selected = requestDelayMs == 1500L,
                                        accent = ObsidianColors.Emerald,
                                        onClick = { requestDelayMs = 1500L }
                                    )
                                    SmallChoiceChip(
                                        label = "2.5s 防封稳妥",
                                        selected = requestDelayMs == 2500L,
                                        accent = ObsidianColors.Emerald,
                                        onClick = { requestDelayMs = 2500L }
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SmallChoiceChip(
                                        label = "标准展示图",
                                        selected = !preferOriginalImage,
                                        accent = ObsidianColors.Emerald,
                                        onClick = { preferOriginalImage = false }
                                    )
                                    SmallChoiceChip(
                                        label = "原图优先（失败回退）",
                                        selected = preferOriginalImage,
                                        accent = ObsidianColors.Emerald,
                                        onClick = { preferOriginalImage = true }
                                    )
                                }
                                PageRangeRow(
                                    label = "抓取上限（页数）",
                                    startText = "1",
                                    endText = endPageText,
                                    startReadOnly = true,
                                    onStartChange = {},
                                    onEndChange = { endPageText = it.filter(Char::isDigit) }
                                )
                            }
                        }
                    }
                }

                // 4. Local vs Remote Router target switcher
                if (remoteConfigured && onStartRemoteComicDownload != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ObsidianSegmentedControl(
                            items = listOf("本机下载", "推给软路由"),
                            selectedIndex = if (sendToRemote) 1 else 0,
                            onSelect = { sendToRemote = it == 1 }
                        )
                        if (sendToRemote && selectedMode == ComicExtractionMode.CANVAS) {
                            Text(
                                text = "Canvas 拼图将由本机浏览器自动还原打包后直接上传至软路由，并自动清理本机临时文件。",
                                color = ObsidianColors.Emerald,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                // 5. Private Vault encryption toggle
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(16.dp),
                            tier = LiquidGlassTier.CARD,
                            tint = if (privateDownload) ObsidianColors.Amber.copy(alpha = 0.14f) else ObsidianColors.GlassCardBody,
                            accent = if (privateDownload) ObsidianColors.Amber else null,
                            borderWidth = 1.dp,
                            cornerRadiusHint = 16.dp
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = if (privateDownload) ObsidianColors.Amber else ObsidianColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = if (sendToRemote) "软路由私密加密下载" else "加密存入私密空间",
                                color = ObsidianColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when {
                                    sendToRemote && privateDownload -> "PIN 派生 AES-256-CTR 零明文落软路由 · 手机内存按页解密阅读"
                                    sendToRemote -> "存至软路由共享目录 · 支持经 Mesh 按页远程阅读"
                                    privateDownload -> "AES-256 整包加密 · 不导出至公共下载目录"
                                    else -> "打包为标准 .cbz 并同步至 Downloads/noDownload/"
                                },
                                color = ObsidianColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }
                    Switch(
                        checked = privateDownload,
                        onCheckedChange = { privateDownload = it },
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = Color.White,
                            checkedTrackColor = ObsidianColors.Amber
                        )
                    )
                }

                // 6. Action buttons
                val canStart = when (selectedMode) {
                    ComicExtractionMode.WEBTOON -> scanResult.webtoonImages.isNotEmpty()
                    ComicExtractionMode.CANVAS -> scanResult.effectiveCanvasCount > 0
                    ComicExtractionMode.GALLERY_INDEX -> scanResult.galleryIndex != null
                    ComicExtractionMode.GALLERY_SINGLE -> scanResult.gallerySingle != null
                }

                val primaryLabel = when {
                    sendToRemote && selectedMode == ComicExtractionMode.CANVAS && privateDownload -> "捕获还原并加密上传软路由"
                    sendToRemote && selectedMode == ComicExtractionMode.CANVAS -> "捕获还原并上传至软路由"
                    sendToRemote && privateDownload -> "推给软路由私密加密下载"
                    sendToRemote -> "推给软路由后台抓取 CBZ"
                    privateDownload -> "私密加密下载并打包 CBZ"
                    else -> "开始下载并打包 CBZ"
                }

                ObsidianPrimaryButton(
                    text = primaryLabel,
                    icon = Icons.Rounded.Download,
                    enabled = canStart,
                    brush = when {
                        privateDownload -> ObsidianColors.AmberGradient
                        sendToRemote -> ObsidianColors.EmeraldGradient
                        else -> ObsidianColors.PrimaryGradient
                    },
                    onClick = {
                        val finalTitle = titleInput.trim().ifBlank { scanResult.title }
                        val startIdx = ((startPageText.toIntOrNull() ?: 1) - 1).coerceAtLeast(0)
                        val endInclusive = (endPageText.toIntOrNull() ?: 500).coerceAtLeast(startIdx + 1)

                        val spec = when (selectedMode) {
                            ComicExtractionMode.WEBTOON -> {
                                val sliced = scanResult.webtoonImages
                                    .drop(startIdx)
                                    .take((endInclusive - startIdx).coerceAtLeast(1))
                                    .map { it.url }
                                ComicDownloadSpec(
                                    mode = ComicExtractionMode.WEBTOON,
                                    pageUrl = scanResult.pageUrl,
                                    imageUrls = sliced,
                                    sourceTabId = activeTabId
                                )
                            }
                            ComicExtractionMode.CANVAS -> {
                                val total = scanResult.effectiveCanvasCount
                                val clampedEnd = minOf(endInclusive, total)
                                val indices = if (startIdx > 0 || clampedEnd < total) {
                                    (startIdx until clampedEnd).toList()
                                } else emptyList()
                                ComicDownloadSpec(
                                    mode = ComicExtractionMode.CANVAS,
                                    pageUrl = scanResult.pageUrl,
                                    canvasQuality = canvasQuality,
                                    canvasFormat = canvasFormat,
                                    canvasSelectedIndices = indices,
                                    sourceTabId = activeTabId,
                                    uploadToRemoteAfterPack = sendToRemote
                                )
                            }
                            ComicExtractionMode.GALLERY_INDEX -> {
                                val gi = scanResult.galleryIndex!!
                                ComicDownloadSpec(
                                    mode = ComicExtractionMode.GALLERY_INDEX,
                                    pageUrl = scanResult.pageUrl,
                                    viewerUrls = gi.viewerUrls,
                                    paginationUrls = gi.paginationUrls,
                                    maxPages = endInclusive.coerceIn(1, 2000),
                                    requestDelayMs = requestDelayMs,
                                    preferOriginalImage = preferOriginalImage,
                                    sourceTabId = activeTabId
                                )
                            }
                            ComicExtractionMode.GALLERY_SINGLE -> {
                                val gs = scanResult.gallerySingle!!
                                ComicDownloadSpec(
                                    mode = ComicExtractionMode.GALLERY_SINGLE,
                                    pageUrl = scanResult.pageUrl,
                                    singleStartPageUrl = scanResult.pageUrl,
                                    singleFirstImageUrl = gs.currentImageUrl,
                                    singleFirstOriginalImageUrl = gs.currentOriginalImageUrl,
                                    singleNextPageUrl = gs.nextPageUrl,
                                    maxPages = endInclusive.coerceIn(1, 2000),
                                    requestDelayMs = requestDelayMs,
                                    preferOriginalImage = preferOriginalImage,
                                    sourceTabId = activeTabId
                                )
                            }
                        }
                        if (sendToRemote && selectedMode != ComicExtractionMode.CANVAS && onStartRemoteComicDownload != null) {
                            onStartRemoteComicDownload(finalTitle, spec, scanResult.headers, privateDownload)
                        } else {
                            onStartComicDownload(finalTitle, spec, scanResult.headers, privateDownload)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun ModeOptionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .liquidGlassSurface(
                shape = RoundedCornerShape(14.dp),
                tier = if (selected) LiquidGlassTier.DROPLET else LiquidGlassTier.RECESSED,
                tint = if (selected) accent.copy(alpha = 0.20f) else ObsidianColors.GlassRecessedBody,
                accent = if (selected) accent else null,
                borderWidth = if (selected) 1.2.dp else 0.7.dp,
                cornerRadiusHint = 14.dp
            )
            .tactileClickable(pressedScale = 0.96f, haptic = true, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 6.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) accent else ObsidianColors.TextMuted,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = title,
            color = if (selected) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = subtitle,
            color = if (selected) accent else ObsidianColors.TextMuted,
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmallChoiceChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else ObsidianColors.GlassRecessedBody)
            .border(
                width = if (selected) 1.1.dp else 0.7.dp,
                color = if (selected) accent else ObsidianColors.BorderHairline,
                shape = RoundedCornerShape(999.dp)
            )
            .tactileClickable(pressedScale = 0.95f, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) accent else ObsidianColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun PageRangeRow(
    label: String,
    startText: String,
    endText: String,
    startReadOnly: Boolean = false,
    onStartChange: (String) -> Unit,
    onEndChange: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = ObsidianColors.TextSecondary,
            fontSize = 11.5.sp,
            modifier = Modifier.weight(1f)
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            MiniNumberField(
                value = startText,
                readOnly = startReadOnly,
                onValueChange = onStartChange
            )
            Text("~", color = ObsidianColors.TextMuted, fontSize = 12.sp)
            MiniNumberField(
                value = endText,
                readOnly = false,
                onValueChange = onEndChange
            )
            Text("页", color = ObsidianColors.TextMuted, fontSize = 11.5.sp)
        }
    }
}

@Composable
private fun MiniNumberField(
    value: String,
    readOnly: Boolean,
    onValueChange: (String) -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .width(52.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(ObsidianColors.GlassRecessedBody)
            .border(0.8.dp, ObsidianColors.BorderHairline, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            readOnly = readOnly,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = ObsidianType.TelemetrySmall.copy(
                color = if (readOnly) ObsidianColors.TextMuted else ObsidianColors.TextPrimary,
                fontSize = 12.sp
            ),
            cursorBrush = SolidColor(ObsidianColors.Cyan)
        )
    }
}
