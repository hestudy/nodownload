package com.nodownload.app.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.SpriteSheet
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianConfirmDialog
import com.nodownload.app.ui.components.ObsidianEmptyState
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.components.tactileCombinedClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import com.nodownload.app.vault.VaultRepository
import com.nodownload.app.vault.VaultVideo
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VaultScreen(
    videos: List<VaultVideo>,
    vaultRepository: VaultRepository,
    previewEngine: VideoFramePreviewEngine,
    onPlay: (VaultVideo) -> Unit,
    onUnhideToGallery: (VaultVideo) -> Unit,
    onDelete: (VaultVideo) -> Unit,
    onLock: () -> Unit
) {
    val totalBytes = remember(videos) { videos.sumOf { it.sizeBytes } }
    var previewingId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteVideo by remember { mutableStateOf<VaultVideo?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Canvas)
    ) {
        // Subtle top amber security atmosphere wash
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            ObsidianColors.Amber.copy(alpha = 0.10f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                            .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Shield,
                            contentDescription = null,
                            tint = ObsidianColors.Amber,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Text(
                        text = "私密空间",
                        style = ObsidianType.ScreenTitle
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                        .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.40f), RoundedCornerShape(999.dp))
                        .tactileClickable(pressedScale = 0.94f, haptic = true, onClick = onLock)
                        .padding(horizontal = 13.dp, vertical = 7.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "立即锁定",
                        tint = ObsidianColors.Amber,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "立即锁定",
                        color = ObsidianColors.Amber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Security Telemetry Banner
            ObsidianCard(
                shape = RoundedCornerShape(18.dp),
                containerColor = ObsidianColors.ElevatedCard,
                accentBorder = ObsidianColors.Amber,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${videos.size} 个加密视频 · ${Formatters.formatBytes(totalBytes)}",
                            style = ObsidianType.Telemetry,
                            fontSize = 14.sp
                        )
                        Icon(
                            imageVector = Icons.Rounded.EnhancedEncryption,
                            contentDescription = null,
                            tint = ObsidianColors.Amber,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ObsidianBadge("AES-256-CTR", ObsidianColors.Amber)
                        ObsidianBadge("已防截屏", ObsidianColors.Emerald)
                        ObsidianBadge("退后台自动落锁", ObsidianColors.TextSecondary)
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            if (videos.isEmpty()) {
                ObsidianEmptyState(
                    icon = Icons.Rounded.Lock,
                    title = "私密空间暂无加密视频",
                    subtitle = "在嗅探列表开启「私密加密下载」，或在离线视频库的更多菜单中选择隐藏入库",
                    accent = ObsidianColors.Amber,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(videos, key = { it.id }) { video ->
                        VaultVideoCard(
                            video = video,
                            vaultRepository = vaultRepository,
                            previewEngine = previewEngine,
                            isPreviewing = previewingId == video.id,
                            onTogglePreview = {
                                previewingId = if (previewingId == video.id) null else video.id
                            },
                            onPlay = {
                                previewingId = null
                                onPlay(video)
                            },
                            onUnhide = { onUnhideToGallery(video) },
                            onRequestDelete = { pendingDeleteVideo = video },
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        }
    }

    pendingDeleteVideo?.let { target ->
        ObsidianConfirmDialog(
            title = "彻底删除加密视频？",
            message = "将永久销毁密文视频「${target.title}」(${Formatters.formatBytes(target.sizeBytes)}) 与加密缩略图，无法恢复。",
            confirmText = "彻底删除",
            onConfirm = { onDelete(target) },
            onDismiss = { pendingDeleteVideo = null }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultVideoCard(
    video: VaultVideo,
    vaultRepository: VaultRepository,
    previewEngine: VideoFramePreviewEngine,
    isPreviewing: Boolean,
    onTogglePreview: () -> Unit,
    onPlay: () -> Unit,
    onUnhide: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumb by produceState<Bitmap?>(initialValue = null, video.id) {
        value = vaultRepository.loadDecryptedThumbnail(video)
    }

    var sprite by remember(video.id) { mutableStateOf<SpriteSheet?>(null) }
    var previewIdx by remember(video.id) { mutableIntStateOf(0) }
    var menuExpanded by remember(video.id) { mutableStateOf(false) }

    LaunchedEffect(isPreviewing, video.id) {
        if (!isPreviewing) {
            previewIdx = 0
            return@LaunchedEffect
        }
        val ready = sprite ?: previewEngine.getOrGenerateSprite(
            filePath = video.encryptedFilePath,
            durationMs = video.durationMs,
            isEncryptedVault = true,
            vaultKeyBytes = vaultRepository.dataKey(),
            vaultVideoId = video.id
        ).also { sprite = it } ?: return@LaunchedEffect

        while (isPreviewing) {
            for (i in 0 until ready.frameCount) {
                previewIdx = i
                delay(520L)
            }
        }
    }

    ObsidianCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = if (isPreviewing) ObsidianColors.Amber else ObsidianColors.Amber.copy(alpha = 0.45f),
        borderWidth = if (isPreviewing) 1.5.dp else 1.dp,
        modifier = modifier
            .fillMaxWidth()
            .tactileCombinedClickable(
                pressedScale = 0.965f,
                rippleColor = ObsidianColors.Amber,
                onClick = onPlay,
                onLongClick = onTogglePreview
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .background(Brush.linearGradient(listOf(Color(0xFF2D225A), Color(0xFF1A1438))))
        ) {
            val activeSprite = sprite
            if (isPreviewing && activeSprite != null) {
                SpriteTileCanvas(
                    sprite = activeSprite,
                    tile = activeSprite.tileForIndex(previewIdx),
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((previewIdx + 1).toFloat() / activeSprite.frameCount.toFloat())
                            .height(3.dp)
                            .background(ObsidianColors.Amber)
                    )
                }
            } else if (thumb != null) {
                Image(
                    bitmap = thumb!!.asImageBitmap(),
                    contentDescription = video.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.36f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.52f)
                            )
                        )
                    )
            )

            AnimatedContent(
                targetState = isPreviewing,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp),
                label = "vaultPreviewTag"
            ) { preview ->
                DarkPillTag(
                    text = if (preview) "密文巡览" else video.resolutionLabel,
                    accent = ObsidianColors.Amber
                )
            }

            val shownSec = if (isPreviewing && activeSprite != null) {
                activeSprite.timestampForIndex(previewIdx) / 1000L
            } else {
                video.durationMs / 1000L
            }
            DarkPillTag(
                text = Formatters.formatDurationSeconds(shownSec),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(7.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 9.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = video.title,
                    fontSize = 12.5.sp,
                    lineHeight = 16.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 2,
                    minLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = Formatters.formatBytes(video.sizeBytes),
                    style = ObsidianType.TelemetrySmall,
                    fontSize = 11.sp,
                    color = ObsidianColors.TextSecondary
                )
            }

            Box {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .tactileClickable(pressedScale = 0.88f) { menuExpanded = true }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多操作",
                        tint = ObsidianColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    shape = RoundedCornerShape(14.dp),
                    containerColor = ObsidianColors.SheetSurface,
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright)
                ) {
                    DropdownMenuItem(
                        text = { Text("解密还原至相册", color = ObsidianColors.Emerald, fontSize = 13.sp, fontWeight = FontWeight.Medium) },
                        leadingIcon = { Icon(Icons.Rounded.LockOpen, null, tint = ObsidianColors.Emerald, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onUnhide()
                        }
                    )
                    HorizontalDivider(color = ObsidianColors.BorderHairline, modifier = Modifier.padding(vertical = 2.dp))
                    DropdownMenuItem(
                        text = { Text("彻底销毁密文", color = ObsidianColors.Danger, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                        leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = ObsidianColors.Danger, modifier = Modifier.size(16.dp)) },
                        onClick = {
                            menuExpanded = false
                            onRequestDelete()
                        }
                    )
                }
            }
        }
    }
}
