package com.nodownload.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.SpriteSheet
import com.nodownload.app.download.TileRect
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.vault.EncryptedFileDataSource
import kotlinx.coroutines.delay
import java.io.File

private val PLAYBACK_SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@Composable
internal fun SpriteTileCanvas(
    sprite: SpriteSheet,
    tile: TileRect,
    modifier: Modifier = Modifier
) {
    val imageBitmap = remember(sprite.bitmap) { sprite.bitmap.asImageBitmap() }
    Canvas(modifier = modifier) {
        drawImage(
            image = imageBitmap,
            srcOffset = IntOffset(tile.x, tile.y),
            srcSize = IntSize(tile.width, tile.height),
            dstSize = IntSize(
                size.width.toInt().coerceAtLeast(1),
                size.height.toInt().coerceAtLeast(1)
            )
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
fun VideoPlayerDialog(
    title: String,
    filePath: String,
    durationHintMs: Long,
    previewEngine: VideoFramePreviewEngine,
    isEncryptedVault: Boolean = false,
    vaultKeyBytes: ByteArray? = null,
    vaultVideoId: String? = null,
    isLandscape: Boolean = false,
    onToggleLandscape: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val player = remember(filePath, isEncryptedVault) {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val builder = ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
        if (isEncryptedVault && vaultKeyBytes != null) {
            builder.setMediaSourceFactory(
                DefaultMediaSourceFactory(EncryptedFileDataSource.Factory(vaultKeyBytes))
            )
        }
        builder.build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(filePath))))
            prepare()
            playWhenReady = true
        }
    }

    // Plan A: persistent single-threaded fallback frame extractor while Sprite Sheet builds
    val realtimeExtractor = remember(filePath, isEncryptedVault) {
        previewEngine.openRealtimeExtractor(filePath, isEncryptedVault, vaultKeyBytes)
    }

    var isPlaying by remember { mutableStateOf(true) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(durationHintMs.coerceAtLeast(1L)) }
    var speedIndex by remember { mutableStateOf(1) } // 1.0x
    var showControls by remember { mutableStateOf(true) }
    var showStoryboard by remember { mutableStateOf(false) }

    // Scrubbing state
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var spriteSheet by remember { mutableStateOf<SpriteSheet?>(null) }
    var realtimeFrame by remember { mutableStateOf<Bitmap?>(null) }

    // Plan B: silently generate / load 24-frame Sprite Sheet in background
    LaunchedEffect(filePath, isEncryptedVault, vaultVideoId) {
        spriteSheet = previewEngine.getOrGenerateSprite(
            filePath = filePath,
            durationMs = durationHintMs,
            isEncryptedVault = isEncryptedVault,
            vaultKeyBytes = vaultKeyBytes,
            vaultVideoId = vaultVideoId
        )
    }

    // Plan A fallback: extract on-demand frame while scrubbing if Sprite Sheet isn't ready yet
    LaunchedEffect(isScrubbing, scrubPosMs, spriteSheet) {
        if (isScrubbing && spriteSheet == null) {
            delay(50L) // collectLatest-style throttle
            realtimeFrame = realtimeExtractor.extractFrameAt(scrubPosMs)
        }
    }

    // Poll ExoPlayer playback position
    LaunchedEffect(player) {
        while (true) {
            isPlaying = player.isPlaying
            val dur = player.duration
            if (dur > 0L) durationMs = dur
            if (!isScrubbing) {
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
            }
            delay(250L)
        }
    }

    DisposableEffect(player, realtimeExtractor) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            realtimeExtractor.close()
        }
    }

    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (!showStoryboard) {
                    showControls = !showControls
                }
            }
    ) {
            // 1. ExoPlayer Surface (native controller disabled in favor of Obsidian HUD)
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        this.player = player
                        useController = false
                        keepScreenOn = true
                    }
                },
                update = { view ->
                    view.keepScreenOn = isPlaying
                },
                modifier = Modifier.fillMaxSize()
            )

            // 2. Obsidian Dark Custom Controls HUD
            AnimatedVisibility(
                visible = showControls || isScrubbing || showStoryboard,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    Color.Black.copy(alpha = 0.72f),
                                    Color.Black.copy(alpha = 0.12f),
                                    Color.Black.copy(alpha = 0.12f),
                                    Color.Black.copy(alpha = 0.84f)
                                )
                            )
                        )
                ) {
                    // Top Bar: Title + Vault badge + Storyboard + Speed + Close
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isEncryptedVault) {
                                InfoBadge("AES-256", ObsidianColors.Amber)
                            }
                            Text(
                                text = title,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // Speed Cycle Pill
                            val speed = PLAYBACK_SPEEDS[speedIndex]
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(999.dp))
                                    .clickable {
                                        speedIndex = (speedIndex + 1) % PLAYBACK_SPEEDS.size
                                        player.setPlaybackSpeed(PLAYBACK_SPEEDS[speedIndex])
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = "${speed}x",
                                    color = ObsidianColors.Cyan,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            // Storyboard Grid Button
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (showStoryboard) ObsidianColors.Cyan.copy(alpha = 0.24f)
                                        else Color.White.copy(alpha = 0.12f)
                                    )
                                    .border(
                                        1.dp,
                                        if (showStoryboard) ObsidianColors.Cyan else ObsidianColors.BorderBright,
                                        RoundedCornerShape(999.dp)
                                    )
                                    .clickable { showStoryboard = !showStoryboard }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GridView,
                                        contentDescription = "故事板帧预览",
                                        tint = if (showStoryboard) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = "故事板",
                                        color = if (showStoryboard) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }

                            // Rotate / Landscape Fullscreen Toggle
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isLandscape) ObsidianColors.Cyan.copy(alpha = 0.24f)
                                        else Color.White.copy(alpha = 0.12f)
                                    )
                                    .border(
                                        1.dp,
                                        if (isLandscape) ObsidianColors.Cyan else ObsidianColors.BorderBright,
                                        CircleShape
                                    )
                                    .clickable(onClick = onToggleLandscape)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ScreenRotation,
                                    contentDescription = if (isLandscape) "切换竖屏" else "横屏全屏",
                                    tint = if (isLandscape) ObsidianColors.Cyan else ObsidianColors.TextPrimary,
                                    modifier = Modifier.size(15.dp)
                                )
                            }

                            IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "关闭播放器",
                                    tint = ObsidianColors.TextPrimary
                                )
                            }
                        }
                    }

                    // Center Transport Controls
                    if (!showStoryboard) {
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalArrangement = Arrangement.spacedBy(28.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.48f))
                                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                                    .clickable {
                                        val next = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                        player.seekTo(next)
                                        currentPosMs = next
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Replay10,
                                    contentDescription = "后退10秒",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianColors.PrimaryGradient)
                                    .clickable {
                                        if (player.isPlaying) player.pause() else player.play()
                                    }
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "暂停" else "播放",
                                    tint = Color.White,
                                    modifier = Modifier.size(34.dp)
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(Color.Black.copy(alpha = 0.48f))
                                    .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                                    .clickable {
                                        val next = (player.currentPosition + 10_000L).coerceAtMost(durationMs)
                                        player.seekTo(next)
                                        currentPosMs = next
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Forward10,
                                    contentDescription = "前进10秒",
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }

                    // Bottom Scrubbing Bar + Floating Frame Preview Bubble
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val activePos = if (isScrubbing) scrubPosMs else currentPosMs
                        val fraction = (activePos.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)

                        // Floating Thumbnail Preview Bubble tracking the user's thumb
                        AnimatedVisibility(
                            visible = isScrubbing,
                            enter = fadeIn(),
                            exit = fadeOut()
                        ) {
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val bubbleWidth = 164.dp
                                val maxOffset = (maxWidth - bubbleWidth).coerceAtLeast(0.dp)
                                val bubbleOffset = (maxWidth * fraction - bubbleWidth / 2).coerceIn(0.dp, maxOffset)

                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = ObsidianColors.ElevatedCard,
                                    border = BorderStroke(
                                        1.5.dp,
                                        if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan
                                    ),
                                    shadowElevation = 14.dp,
                                    modifier = Modifier
                                        .offset(x = bubbleOffset)
                                        .width(bubbleWidth)
                                        .height(94.dp)
                                ) {
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        val readySprite = spriteSheet
                                        when {
                                            readySprite != null -> {
                                                SpriteTileCanvas(
                                                    sprite = readySprite,
                                                    tile = readySprite.tileForPosition(scrubPosMs),
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            realtimeFrame != null -> {
                                                Image(
                                                    bitmap = realtimeFrame!!.asImageBitmap(),
                                                    contentDescription = null,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            }
                                            else -> {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier.fillMaxSize()
                                                ) {
                                                    CircularProgressIndicator(
                                                        color = ObsidianColors.Cyan,
                                                        strokeWidth = 2.dp,
                                                        modifier = Modifier.size(22.dp)
                                                    )
                                                }
                                            }
                                        }

                                        // Timestamp & Mode Pill inside bubble
                                        Row(
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth()
                                                .background(
                                                    Brush.verticalGradient(
                                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                                                    )
                                                )
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = Formatters.formatDurationSeconds(scrubPosMs / 1000L),
                                                color = Color.White,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                            Text(
                                                text = if (readySprite != null) "雪碧图" else "实时帧",
                                                color = if (readySprite != null) ObsidianColors.Emerald else ObsidianColors.Cyan,
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Slider(
                            value = fraction,
                            onValueChange = { newFrac ->
                                isScrubbing = true
                                scrubPosMs = (newFrac * durationMs).toLong().coerceIn(0L, durationMs)
                            },
                            onValueChangeFinished = {
                                player.seekTo(scrubPosMs)
                                currentPosMs = scrubPosMs
                                isScrubbing = false
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan,
                                activeTrackColor = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Cyan,
                                inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = Formatters.formatDurationSeconds(activePos / 1000L),
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (spriteSheet != null) "拖动进度条实时预览帧 · 24 帧雪碧图已就绪" else "拖动进度条实时预览帧...",
                                color = ObsidianColors.TextMuted,
                                fontSize = 10.5.sp
                            )
                            Text(
                                text = Formatters.formatDurationSeconds(durationMs / 1000L),
                                color = ObsidianColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }

            // 3. Interactive 24-Frame Storyboard Overlay (Tap any frame to jump immediately)
            AnimatedVisibility(
                visible = showStoryboard,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = ObsidianColors.SheetSurface.copy(alpha = 0.97f),
                    border = BorderStroke(1.dp, ObsidianColors.BorderBright),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = "全片故事板（24 关键帧）",
                                    color = ObsidianColors.TextPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (isEncryptedVault) "内存流式解密雪碧图 · 点击任意画面空降播放" else "点击任意画面立即跳转播放",
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            Text(
                                text = "收起",
                                color = ObsidianColors.Cyan,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { showStoryboard = false }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }

                        val ready = spriteSheet
                        if (ready == null) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxSize()
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(color = ObsidianColors.Cyan, strokeWidth = 2.5.dp)
                                    Text("正在抽取 24 帧雪碧图...", color = ObsidianColors.TextSecondary, fontSize = 12.sp)
                                }
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(4),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                contentPadding = PaddingValues(bottom = 10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                items(ready.frameCount) { idx ->
                                    val tsMs = ready.timestampForIndex(idx)
                                    val tile = ready.tileForIndex(idx)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(16f / 9f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(8.dp))
                                            .clickable {
                                                player.seekTo(tsMs)
                                                currentPosMs = tsMs
                                                showStoryboard = false
                                            }
                                    ) {
                                        SpriteTileCanvas(
                                            sprite = ready,
                                            tile = tile,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(3.dp)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(Color.Black.copy(alpha = 0.7f))
                                                .padding(horizontal = 4.dp, vertical = 1.dp)
                                        ) {
                                            Text(
                                                text = Formatters.formatDurationSeconds(tsMs / 1000L),
                                                color = Color.White,
                                                fontSize = 8.5.sp,
                                                fontWeight = FontWeight.Bold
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
    }