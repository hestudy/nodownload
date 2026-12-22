package com.nodownload.app.ui

import android.graphics.Bitmap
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.vault.VaultRepository
import com.nodownload.app.vault.VaultVideo
import kotlinx.coroutines.delay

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
    val totalBytes = videos.sumOf { it.sizeBytes }
    var previewingId by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Canvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = ObsidianColors.Amber,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "私密空间",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = ObsidianColors.TextPrimary
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                    .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
                    .clickable(onClick = onLock)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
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
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Security Banner Card
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            ObsidianColors.Amber.copy(alpha = 0.14f),
                            Color(0xFF7C3AED).copy(alpha = 0.14f)
                        )
                    )
                )
                .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.28f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${videos.size} 个加密视频 · ${Formatters.formatBytes(totalBytes)}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianColors.TextPrimary
                )
                Text(
                    text = "AES-256-CTR 全文件加密 · 已开启防截屏 · 退后台自动落锁",
                    fontSize = 10.5.sp,
                    color = ObsidianColors.TextSecondary
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (videos.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = ObsidianColors.TextMuted,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = "暂无加密视频",
                        color = ObsidianColors.TextSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "在嗅探抽屉勾选「私密下载」或在视频库点击锁图标即可加密移入",
                        color = ObsidianColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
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
                        onDelete = { onDelete(video) }
                    )
                }
            }
        }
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
    onDelete: () -> Unit
) {
    val thumb by produceState<Bitmap?>(initialValue = null, video.id) {
        value = vaultRepository.loadDecryptedThumbnail(video)
    }

    var sprite by remember(video.id) { mutableStateOf<SpriteSheet?>(null) }
    var previewIdx by remember(video.id) { mutableIntStateOf(0) }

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

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianColors.ElevatedCard,
        border = BorderStroke(
            width = if (isPreviewing) 1.5.dp else 1.dp,
            color = if (isPreviewing) ObsidianColors.Amber else ObsidianColors.Amber.copy(alpha = 0.22f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onPlay,
                onLongClick = onTogglePreview
            )
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .background(Brush.linearGradient(listOf(Color(0xFF312E81), Color(0xFF1E1B4B))))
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
                            .background(Color.Black.copy(alpha = 0.5f))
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
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.24f))
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    InfoBadge(if (isPreviewing) "密文巡览" else video.resolutionLabel, ObsidianColors.Amber)
                    val shownSec = if (isPreviewing && activeSprite != null) {
                        activeSprite.timestampForIndex(previewIdx) / 1000L
                    } else {
                        video.durationMs / 1000L
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = Formatters.formatDurationSeconds(shownSec),
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f))
                        .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.5f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "流式解密播放",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = video.title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ObsidianColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = Formatters.formatBytes(video.sizeBytes),
                        fontSize = 10.5.sp,
                        color = ObsidianColors.TextMuted
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = "还原到相册",
                            tint = ObsidianColors.Emerald,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onUnhide)
                        )
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "彻底删除",
                            tint = ObsidianColors.TextMuted,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onDelete)
                        )
                    }
                }
            }
        }
    }
}
