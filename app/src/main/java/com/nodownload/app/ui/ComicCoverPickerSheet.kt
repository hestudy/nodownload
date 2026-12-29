package com.nodownload.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.comic.CbzPageSource
import com.nodownload.app.comic.CoverImageEncoder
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComicCoverPickerSheet(
    title: String,
    isEncryptedVault: Boolean,
    pageSourceFactory: suspend () -> CbzPageSource,
    onApplyCoverBytes: suspend (ByteArray) -> Result<Unit>,
    onResetDefaultCover: (suspend () -> Result<Unit>)? = null,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val galleryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busyMessage = if (isEncryptedVault) "正在加密写入新封面..." else "正在保存新封面..."
            errorMessage = null
            val bytesRes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("无法读取所选图片")
                }
            }
            val res = bytesRes.fold(
                onSuccess = { raw -> onApplyCoverBytes(raw) },
                onFailure = { Result.failure(it) }
            )
            busyMessage = null
            res.onSuccess { onDismiss() }
                .onFailure { errorMessage = it.message ?: "设置封面失败" }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (busyMessage == null) onDismiss() },
        sheetState = sheetState,
        containerColor = ObsidianColors.SheetSurface,
        dragHandle = null
    ) {
        ComicCoverPickerSheetContent(
            title = title,
            isEncryptedVault = isEncryptedVault,
            pageSourceFactory = pageSourceFactory,
            busyMessage = busyMessage,
            errorMessage = errorMessage,
            onPickFromGallery = { galleryPicker.launch("image/*") },
            onSelectPage = { source, pageIdx ->
                scope.launch {
                    busyMessage = if (isEncryptedVault) {
                        "正在加密第 ${pageIdx + 1} 页为封面..."
                    } else {
                        "正在将第 ${pageIdx + 1} 页设为封面..."
                    }
                    errorMessage = null
                    val res = withContext(Dispatchers.IO) {
                        runCatching { source.readPageBytes(pageIdx) }
                    }.fold(
                        onSuccess = { bytes -> onApplyCoverBytes(bytes) },
                        onFailure = { Result.failure(it) }
                    )
                    busyMessage = null
                    res.onSuccess { onDismiss() }
                        .onFailure { errorMessage = it.message ?: "设置封面失败" }
                }
            },
            onResetDefault = if (onResetDefaultCover != null) {
                {
                    scope.launch {
                        busyMessage = "正在恢复默认封面（第 1 页）..."
                        errorMessage = null
                        val res = onResetDefaultCover()
                        busyMessage = null
                        res.onSuccess { onDismiss() }
                            .onFailure { errorMessage = it.message ?: "恢复封面失败" }
                    }
                }
            } else null,
            onDismiss = { if (busyMessage == null) onDismiss() }
        )
    }
}

@Composable
internal fun ComicCoverPickerSheetContent(
    title: String,
    isEncryptedVault: Boolean,
    pageSourceFactory: suspend () -> CbzPageSource,
    busyMessage: String? = null,
    errorMessage: String? = null,
    onPickFromGallery: (() -> Unit)? = null,
    onSelectPage: (CbzPageSource, Int) -> Unit,
    onResetDefault: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val accent = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.VioletSoft
    var pageSource by remember { mutableStateOf<CbzPageSource?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val thumbCache = remember(title, isEncryptedVault) {
        object : LruCache<Int, Bitmap>(8 * 1024) {
            override fun sizeOf(key: Int, value: Bitmap): Int =
                (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    }

    LaunchedEffect(pageSourceFactory) {
        loadError = null
        val res = withContext(Dispatchers.IO) {
            runCatching { pageSourceFactory() }
        }
        res.onSuccess { pageSource = it }
            .onFailure { loadError = it.message ?: "无法读取漫画页面列表" }
    }

    DisposableEffect(pageSource) {
        val current = pageSource
        onDispose {
            current?.close()
            if (current != null) thumbCache.evictAll()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "更换漫画封面",
                        color = ObsidianColors.TextPrimary,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (isEncryptedVault) {
                        ObsidianBadge("AES-256 加密", ObsidianColors.Amber, icon = Icons.Rounded.Lock)
                    }
                }
                Text(
                    text = title,
                    color = ObsidianColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ObsidianIconButton(
                icon = Icons.Rounded.Close,
                contentDescription = "关闭封面选择器",
                size = 32.dp,
                iconSize = 17.dp,
                tint = ObsidianColors.TextSecondary,
                onClick = onDismiss
            )
        }

        // Gallery pick & Reset actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (onPickFromGallery != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(12.dp),
                            tier = LiquidGlassTier.DROPLET,
                            tint = accent.copy(alpha = 0.18f),
                            accent = accent,
                            borderWidth = 1.dp,
                            cornerRadiusHint = 12.dp
                        )
                        .tactileClickable(pressedScale = 0.96f, enabled = busyMessage == null, onClick = onPickFromGallery)
                        .padding(horizontal = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PhotoLibrary,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "从相册选图",
                        color = ObsidianColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (onResetDefault != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(12.dp),
                            tier = LiquidGlassTier.DROPLET,
                            tint = ObsidianColors.GlassDropletBody,
                            borderWidth = 1.dp,
                            cornerRadiusHint = 12.dp
                        )
                        .tactileClickable(pressedScale = 0.96f, enabled = busyMessage == null, onClick = onResetDefault)
                        .padding(horizontal = 12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = null,
                        tint = ObsidianColors.TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "恢复第 1 页",
                        color = ObsidianColors.TextSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (!busyMessage.isNullOrBlank()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(accent.copy(alpha = 0.12f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                CircularProgressIndicator(color = accent, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                Text(text = busyMessage, color = accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        val err = errorMessage ?: loadError
        if (!err.isNullOrBlank()) {
            Text(
                text = err,
                color = ObsidianColors.Danger,
                fontSize = 12.sp
            )
        }

        Text(
            text = if (pageSource != null) {
                "或直接点选漫画内页面（共 ${pageSource!!.pageCount} 页）"
            } else {
                "正在读取漫画页面..."
            },
            color = ObsidianColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )

        val src = pageSource
        if (src == null && loadError == null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
            ) {
                CircularProgressIndicator(color = accent, strokeWidth = 2.2.dp)
            }
        } else if (src != null && src.pageCount > 0) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 380.dp)
            ) {
                items(count = src.pageCount, key = { it }) { pageIdx ->
                    CoverCandidatePageTile(
                        source = src,
                        pageIndex = pageIdx,
                        cache = thumbCache,
                        accent = accent,
                        enabled = busyMessage == null,
                        onSelect = { onSelectPage(src, pageIdx) }
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun CoverCandidatePageTile(
    source: CbzPageSource,
    pageIndex: Int,
    cache: LruCache<Int, Bitmap>,
    accent: Color,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    val thumb by produceState<Bitmap?>(initialValue = cache.get(pageIndex), source, pageIndex) {
        cache.get(pageIndex)?.let {
            value = it
            return@produceState
        }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val raw = source.readPageBytes(pageIndex)
                CoverImageEncoder.decodeBoundedBitmap(raw, maxWidth = 240, maxHeight = 320)
            }.getOrNull()
        }
        if (decoded != null) {
            cache.put(pageIndex, decoded)
            value = decoded
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 4f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF121A2B))
            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(10.dp))
            .tactileClickable(pressedScale = 0.95f, enabled = enabled, onClick = onSelect)
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb!!.asImageBitmap(),
                contentDescription = "选第 ${pageIndex + 1} 页作封面",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            CircularProgressIndicator(
                color = accent.copy(alpha = 0.7f),
                strokeWidth = 1.8.dp,
                modifier = Modifier
                    .size(18.dp)
                    .align(Alignment.Center)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(5.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xC2050811))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = "P${pageIndex + 1}",
                style = ObsidianType.TelemetrySmall,
                color = Color.White,
                fontSize = 10.sp
            )
        }
    }
}
