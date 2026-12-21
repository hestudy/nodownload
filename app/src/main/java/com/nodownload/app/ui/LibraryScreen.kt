package com.nodownload.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.ui.theme.ObsidianColors

private val CoverGradients = listOf(
    Brush.linearGradient(listOf(Color(0xFF1D4ED8), Color(0xFF06B6D4))),
    Brush.linearGradient(listOf(Color(0xFF7C3AED), Color(0xFFEC4899))),
    Brush.linearGradient(listOf(Color(0xFF047857), Color(0xFF14B8A6))),
    Brush.linearGradient(listOf(Color(0xFFB45309), Color(0xFFF97316)))
)

@Composable
fun LibraryScreen(
    videos: List<LibraryVideo>,
    thumbnailCache: VideoThumbnailCache,
    lastPlayedVideo: LibraryVideo?,
    onPlay: (LibraryVideo) -> Unit,
    onShare: (LibraryVideo) -> Unit,
    onDelete: (LibraryVideo) -> Unit
) {
    val totalBytes = videos.sumOf { it.sizeBytes }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianColors.Canvas)
            .statusBarsPadding()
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
            Text(
                text = "离线视频库",
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = ObsidianColors.TextPrimary
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(999.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text("排序：最新", fontSize = 11.sp, color = ObsidianColors.TextSecondary)
            }
        }

        // Storage Summary Card
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            ObsidianColors.Cyan.copy(alpha = 0.13f),
                            ObsidianColors.Emerald.copy(alpha = 0.09f)
                        )
                    )
                )
                .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.22f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${videos.size} 个视频 · ${Formatters.formatBytes(totalBytes)}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianColors.TextPrimary
                )
                Text(
                    text = "Movies/noDownload/",
                    fontSize = 11.sp,
                    color = ObsidianColors.TextSecondary
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(ObsidianColors.Emerald.copy(alpha = 0.16f))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text(
                    text = "相册已同步",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = ObsidianColors.Emerald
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
                Text(
                    text = "下载完成的 MP4 视频会自动归档到这里并同步至系统相册",
                    color = ObsidianColors.TextMuted,
                    fontSize = 13.sp
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.weight(1f)
            ) {
                itemsIndexed(videos, key = { _, v -> v.id }) { idx, video ->
                    LibraryVideoCard(
                        video = video,
                        thumbnailCache = thumbnailCache,
                        coverBrush = CoverGradients[idx % CoverGradients.size],
                        onPlay = { onPlay(video) },
                        onShare = { onShare(video) },
                        onDelete = { onDelete(video) }
                    )
                }
            }
        }

        // Mini-Player Resume Bar (with real extracted cover thumbnail)
        val resumeItem = lastPlayedVideo ?: videos.firstOrNull()
        if (resumeItem != null) {
            val miniThumb by produceState<Bitmap?>(initialValue = null, resumeItem.filePath) {
                value = thumbnailCache.getOrExtract(resumeItem.filePath, resumeItem.durationMs)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 78.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(ObsidianColors.InteractiveSurface)
                    .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(16.dp))
                    .clickable { onPlay(resumeItem) }
                    .padding(horizontal = 10.dp, vertical = 9.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(width = 52.dp, height = 38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianColors.PrimaryGradient)
                ) {
                    if (miniThumb != null) {
                        Image(
                            bitmap = miniThumb!!.asImageBitmap(),
                            contentDescription = resumeItem.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = resumeItem.title,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ObsidianColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "点击离线播放 · ${Formatters.formatDurationSeconds(resumeItem.durationMs / 1000L)}",
                        fontSize = 11.sp,
                        color = ObsidianColors.Cyan
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(ObsidianColors.Cyan.copy(alpha = 0.18f))
                        .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
                        tint = ObsidianColors.Cyan,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        } else {
            Spacer(Modifier.navigationBarsPadding().height(78.dp))
        }
    }
}

@Composable
private fun LibraryVideoCard(
    video: LibraryVideo,
    thumbnailCache: VideoThumbnailCache,
    coverBrush: Brush,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val thumbnail by produceState<Bitmap?>(initialValue = null, video.filePath) {
        value = thumbnailCache.getOrExtract(video.filePath, video.durationMs)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianColors.ElevatedCard,
        border = BorderStroke(1.dp, ObsidianColors.BorderHairline),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(104.dp)
                    .background(coverBrush)
            ) {
                if (thumbnail != null) {
                    Image(
                        bitmap = thumbnail!!.asImageBitmap(),
                        contentDescription = video.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Subtle scrim so pills and play button stay crisp over bright frames
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Black.copy(alpha = 0.35f),
                                        Color.Black.copy(alpha = 0.12f),
                                        Color.Black.copy(alpha = 0.42f)
                                    )
                                )
                            )
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    DarkPillTag(video.resolutionLabel)
                    DarkPillTag(Formatters.formatDurationSeconds(video.durationMs / 1000L))
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "播放",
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = "分享",
                            tint = ObsidianColors.TextSecondary,
                            modifier = Modifier
                                .size(15.dp)
                                .clickable(onClick = onShare)
                        )
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "删除",
                            tint = ObsidianColors.TextMuted,
                            modifier = Modifier
                                .size(15.dp)
                                .clickable(onClick = onDelete)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DarkPillTag(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
