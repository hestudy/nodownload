package com.nodownload.app.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicLong
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.SpriteSheet
import com.nodownload.app.download.TileRect
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.ui.components.AnimatedMorphIcon
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianSlider
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import com.nodownload.app.vault.EncryptedFileDataSource
import com.nodownload.app.vault.EncryptedRemoteHttpDataSource
import kotlinx.coroutines.delay
import java.io.File
import kotlin.math.abs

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
    remoteStreamUrl: String? = null,
    remoteHeaders: Map<String, String> = emptyMap(),
    okHttpClient: OkHttpClient? = null,
    isLandscape: Boolean = false,
    onToggleLandscape: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isRemoteStream = !remoteStreamUrl.isNullOrBlank()
    val accent = when {
        isEncryptedVault -> ObsidianColors.Amber
        isRemoteStream -> ObsidianColors.Emerald
        else -> ObsidianColors.Cyan
    }

    val transferredBytesCounter = remember(filePath, isEncryptedVault, remoteStreamUrl) { AtomicLong(0L) }

    val player = remember(filePath, isEncryptedVault, remoteStreamUrl) {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        val transferListener = if (isRemoteStream) {
            object : TransferListener {
                override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                override fun onBytesTransferred(
                    source: DataSource,
                    dataSpec: DataSpec,
                    isNetwork: Boolean,
                    bytesTransferred: Int
                ) {
                    if (bytesTransferred > 0) {
                        transferredBytesCounter.addAndGet(bytesTransferred.toLong())
                    }
                }
                override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
            }
        } else null

        val builder = ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
        if (isRemoteStream) {
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 20_000,
                    /* maxBufferMs = */ 90_000,
                    /* bufferForPlaybackMs = */ 1_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 3_000
                )
                .setBackBuffer(/* backBufferDurationMs = */ 15_000, /* retainBackBufferFromKeyframe = */ true)
                .build()
            builder.setLoadControl(loadControl)
        }
        when {
            isEncryptedVault && isRemoteStream && vaultKeyBytes != null && okHttpClient != null -> {
                builder.setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        EncryptedRemoteHttpDataSource.Factory(
                            okHttpClient = okHttpClient,
                            authHeaders = remoteHeaders,
                            keyBytes = vaultKeyBytes,
                            transferListener = transferListener
                        )
                    )
                )
            }
            isRemoteStream && okHttpClient != null -> {
                val factory = OkHttpDataSource.Factory(okHttpClient)
                if (remoteHeaders.isNotEmpty()) {
                    factory.setDefaultRequestProperties(remoteHeaders)
                }
                transferListener?.let { factory.setTransferListener(it) }
                builder.setMediaSourceFactory(DefaultMediaSourceFactory(factory))
            }
            isEncryptedVault && vaultKeyBytes != null -> {
                builder.setMediaSourceFactory(
                    DefaultMediaSourceFactory(EncryptedFileDataSource.Factory(vaultKeyBytes))
                )
            }
        }
        builder.build().apply {
            val uri = if (isRemoteStream) Uri.parse(remoteStreamUrl) else Uri.fromFile(File(filePath))
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
    }

    // Plan A: persistent single-threaded fallback frame extractor while Sprite Sheet builds (local files only)
    val realtimeExtractor = remember(filePath, isEncryptedVault, isRemoteStream) {
        if (isRemoteStream) null else previewEngine.openRealtimeExtractor(filePath, isEncryptedVault, vaultKeyBytes)
    }

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(isRemoteStream) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var bufferedAheadMs by remember { mutableLongStateOf(0L) }
    var remoteSpeedBytesPerSec by remember { mutableLongStateOf(0L) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(durationHintMs.coerceAtLeast(1L)) }
    var speedIndex by remember { mutableIntStateOf(1) } // 1.0x
    var showControls by remember { mutableStateOf(true) }
    var showStoryboard by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    // Double-tap seek feedback indicator (-10 or +10)
    var doubleTapSeekDelta by remember { mutableStateOf<Int?>(null) }

    // Scrubbing state
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var spriteSheet by remember { mutableStateOf<SpriteSheet?>(null) }
    var realtimeFrame by remember { mutableStateOf<Bitmap?>(null) }

    // Auto-hide HUD after 3.5s while playing cleanly
    LaunchedEffect(showControls, isPlaying, isScrubbing, showStoryboard, interactionTick) {
        if (showControls && isPlaying && !isScrubbing && !showStoryboard) {
            delay(3500L)
            showControls = false
        }
    }

    // Auto-dismiss double-tap seek indicator
    LaunchedEffect(doubleTapSeekDelta, interactionTick) {
        if (doubleTapSeekDelta != null) {
            delay(650L)
            doubleTapSeekDelta = null
        }
    }

    // Plan B: load already-cached Sprite Sheet immediately (zero hardware decoder contention),
    // and only generate a fresh 24-frame Sprite Sheet on demand when the user opens Storyboard or scrubs.
    LaunchedEffect(filePath, isEncryptedVault, vaultVideoId, isRemoteStream) {
        if (!isRemoteStream) {
            spriteSheet = previewEngine.getCachedSprite(
                filePath = filePath,
                durationMs = durationHintMs,
                isEncryptedVault = isEncryptedVault,
                vaultKeyBytes = vaultKeyBytes,
                vaultVideoId = vaultVideoId
            )
        }
    }

    LaunchedEffect(filePath, isEncryptedVault, vaultVideoId, isRemoteStream, showStoryboard, isScrubbing) {
        if (!isRemoteStream && spriteSheet == null && (showStoryboard || isScrubbing)) {
            spriteSheet = previewEngine.getOrGenerateSprite(
                filePath = filePath,
                durationMs = durationHintMs,
                isEncryptedVault = isEncryptedVault,
                vaultKeyBytes = vaultKeyBytes,
                vaultVideoId = vaultVideoId
            )
        }
    }

    // Plan A fallback: extract on-demand frame while scrubbing if Sprite Sheet isn't ready yet
    LaunchedEffect(isScrubbing, scrubPosMs, spriteSheet, isRemoteStream) {
        if (!isRemoteStream && isScrubbing && spriteSheet == null && realtimeExtractor != null) {
            delay(50L)
            realtimeFrame = realtimeExtractor.extractFrameAt(scrubPosMs)
        }
    }

    // Poll ExoPlayer playback position & remote streaming throughput
    LaunchedEffect(player, isRemoteStream) {
        var lastBytes = transferredBytesCounter.get()
        var lastSampleMs = System.currentTimeMillis()
        while (true) {
            isPlaying = player.isPlaying
            val dur = player.duration
            if (dur > 0L) durationMs = dur
            if (!isScrubbing) {
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
            }
            if (isRemoteStream) {
                bufferedAheadMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
                val now = System.currentTimeMillis()
                val elapsedMs = now - lastSampleMs
                if (elapsedMs >= 500L) {
                    val curBytes = transferredBytesCounter.get()
                    val delta = (curBytes - lastBytes).coerceAtLeast(0L)
                    remoteSpeedBytesPerSec = (delta * 1000L) / elapsedMs
                    lastBytes = curBytes
                    lastSampleMs = now
                }
            }
            delay(250L)
        }
    }

    DisposableEffect(player, realtimeExtractor) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    playbackError = null
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                playbackError = "播放中断：${error.errorCodeName}"
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
            realtimeExtractor?.close()
        }
    }

    BackHandler {
        if (showStoryboard) {
            showStoryboard = false
        } else {
            onDismiss()
        }
    }

    fun seekBy(deltaMs: Long) {
        val next = (player.currentPosition + deltaMs).coerceIn(0L, durationMs)
        player.seekTo(next)
        currentPosMs = next
        interactionTick++
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(showStoryboard, durationMs) {
                detectTapGestures(
                    onTap = {
                        if (showStoryboard) {
                            showStoryboard = false
                        } else {
                            showControls = !showControls
                            interactionTick++
                        }
                    },
                    onDoubleTap = { offset ->
                        if (!showStoryboard) {
                            val half = size.width / 2f
                            if (offset.x < half) {
                                seekBy(-10_000L)
                                doubleTapSeekDelta = -10
                            } else {
                                seekBy(10_000L)
                                doubleTapSeekDelta = 10
                            }
                        }
                    }
                )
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

        // 1.4 Remote Streaming Buffering & Error Indicator
        AnimatedVisibility(
            visible = isRemoteStream && (isBuffering || playbackError != null),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .border(
                        1.dp,
                        if (playbackError != null) ObsidianColors.Danger.copy(alpha = 0.6f) else accent.copy(alpha = 0.5f),
                        RoundedCornerShape(999.dp)
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                if (playbackError == null) {
                    CircularProgressIndicator(
                        color = accent,
                        strokeWidth = 2.2.dp,
                        modifier = Modifier.size(16.dp)
                    )
                }
                val statusText = playbackError ?: buildList {
                    add("缓冲中")
                    if (remoteSpeedBytesPerSec > 0L) {
                        add(Formatters.formatSpeed(remoteSpeedBytesPerSec))
                    }
                    add("已缓冲 ${bufferedAheadMs / 1000L}s")
                }.joinToString(" · ")
                Text(
                    text = statusText,
                    style = ObsidianType.TelemetrySmall,
                    color = if (playbackError != null) ObsidianColors.Danger else Color.White,
                    fontSize = 12.sp
                )
            }
        }

        // 1.5 Double-tap ±10s Seek Feedback Overlay
        AnimatedVisibility(
            visible = doubleTapSeekDelta != null,
            enter = fadeIn() + scaleIn(initialScale = 0.85f),
            exit = fadeOut() + scaleOut(targetScale = 0.9f),
            modifier = Modifier
                .align(if ((doubleTapSeekDelta ?: 0) < 0) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = 36.dp)
        ) {
            val delta = doubleTapSeekDelta ?: 10
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = if (delta < 0) Icons.Rounded.Replay10 else Icons.Rounded.Forward10,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = if (delta < 0) "-10s" else "+10s",
                    style = ObsidianType.Telemetry,
                    color = Color.White,
                    fontSize = 13.sp
                )
            }
        }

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
                                Color.Black.copy(alpha = 0.78f),
                                Color.Black.copy(alpha = 0.10f),
                                Color.Black.copy(alpha = 0.10f),
                                Color.Black.copy(alpha = 0.88f)
                            )
                        )
                    )
            ) {
                // Clean, Uncrowded Top Bar: Back + Optional Vault Badge + Title + Rotate
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .tactileClickable(pressedScale = 0.90f, onClick = onDismiss)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = Color.White,
                                modifier = Modifier.size(19.dp)
                            )
                        }

                        if (isEncryptedVault) {
                            ObsidianBadge("AES-256", ObsidianColors.Amber, filled = true)
                        }
                        if (isRemoteStream) {
                            val telemetryLabel = if (remoteSpeedBytesPerSec > 0L) {
                                "${Formatters.formatSpeed(remoteSpeedBytesPerSec)} · ${bufferedAheadMs / 1000L}s"
                            } else {
                                "缓冲 ${bufferedAheadMs / 1000L}s"
                            }
                            ObsidianBadge(telemetryLabel, accent)
                        }

                        Text(
                            text = title,
                            color = ObsidianColors.TextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(start = 10.dp)
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                if (isLandscape) accent.copy(alpha = 0.25f)
                                else Color.Black.copy(alpha = 0.45f)
                            )
                            .border(
                                1.dp,
                                if (isLandscape) accent else Color.White.copy(alpha = 0.22f),
                                CircleShape
                            )
                            .tactileClickable(pressedScale = 0.90f) {
                                interactionTick++
                                onToggleLandscape()
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ScreenRotation,
                            contentDescription = if (isLandscape) "切换竖屏" else "横屏全屏",
                            tint = if (isLandscape) accent else Color.White,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                // Center Transport Controls
                if (!showStoryboard) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .tactileClickable(pressedScale = 0.90f) { seekBy(-10_000L) }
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
                                .size(66.dp)
                                .clip(CircleShape)
                                .background(if (isEncryptedVault) ObsidianColors.AmberGradient else ObsidianColors.PrimaryGradient)
                                .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape)
                                .tactileClickable(pressedScale = 0.92f, haptic = true) {
                                    interactionTick++
                                    if (player.isPlaying) player.pause() else player.play()
                                }
                        ) {
                            AnimatedMorphIcon(
                                icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "暂停" else "播放",
                                tint = Color.White,
                                modifier = Modifier.size(36.dp)
                            )
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .tactileClickable(pressedScale = 0.90f) { seekBy(10_000L) }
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

                // Bottom Scrubbing Bar + Floating Frame Preview Bubble + Tool Deck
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

                    // Floating Thumbnail Preview Bubble tracking the user's thumb (spring pop)
                    AnimatedVisibility(
                        visible = isScrubbing,
                        enter = fadeIn(tween(150)) + scaleIn(tween(170, easing = FastOutSlowInEasing), initialScale = 0.88f),
                        exit = fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.90f)
                    ) {
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val bubbleWidth = 168.dp
                            val maxOffset = (maxWidth - bubbleWidth).coerceAtLeast(0.dp)
                            val bubbleOffset = (maxWidth * fraction - bubbleWidth / 2).coerceIn(0.dp, maxOffset)

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ObsidianColors.ElevatedCard,
                                border = BorderStroke(1.5.dp, accent),
                                shadowElevation = 16.dp,
                                modifier = Modifier
                                    .offset(x = bubbleOffset)
                                    .width(bubbleWidth)
                                    .height(96.dp)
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
                                                    color = accent,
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
                                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                                                )
                                            )
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = Formatters.formatDurationSeconds(scrubPosMs / 1000L),
                                            style = ObsidianType.Telemetry,
                                            color = Color.White,
                                            fontSize = 11.5.sp
                                        )
                                        Text(
                                            text = if (readySprite != null) "雪碧图" else "实时帧",
                                            color = if (readySprite != null) ObsidianColors.Emerald else accent,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    ObsidianSlider(
                        value = fraction,
                        onValueChange = { newFrac ->
                            isScrubbing = true
                            scrubPosMs = (newFrac * durationMs).toLong().coerceIn(0L, durationMs)
                        },
                        onValueChangeFinished = {
                            player.seekTo(scrubPosMs)
                            currentPosMs = scrubPosMs
                            isScrubbing = false
                            interactionTick++
                        },
                        accent = accent,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Bottom Control Bar: Timecode on left, Speed & 24-Frame Storyboard pills on right
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = Formatters.formatDurationSeconds(activePos / 1000L),
                                style = ObsidianType.Telemetry,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 12.sp
                            )
                            Text(
                                text = "/",
                                color = ObsidianColors.TextMuted,
                                fontSize = 11.sp
                            )
                            Text(
                                text = Formatters.formatDurationSeconds(durationMs / 1000L),
                                style = ObsidianType.TelemetrySmall,
                                color = ObsidianColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val speed = PLAYBACK_SPEEDS[speedIndex]
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(999.dp))
                                    .tactileClickable(pressedScale = 0.94f) {
                                        interactionTick++
                                        speedIndex = (speedIndex + 1) % PLAYBACK_SPEEDS.size
                                        player.setPlaybackSpeed(PLAYBACK_SPEEDS[speedIndex])
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Speed,
                                    contentDescription = "倍速",
                                    tint = accent,
                                    modifier = Modifier.size(13.dp)
                                )
                                AnimatedContent(
                                    targetState = speed,
                                    transitionSpec = {
                                        (slideInVertically(tween(170, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(150))) togetherWith
                                            (slideOutVertically(tween(130)) { -it / 2 } + fadeOut(tween(110)))
                                    },
                                    label = "playerSpeedMorph"
                                ) { targetSpeed ->
                                    Text(
                                        text = "${targetSpeed}x",
                                        style = ObsidianType.TelemetrySmall,
                                        color = accent,
                                        fontSize = 11.5.sp
                                    )
                                }
                            }

                            if (!isRemoteStream) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(
                                            if (showStoryboard) accent.copy(alpha = 0.24f)
                                            else Color.White.copy(alpha = 0.12f)
                                        )
                                        .border(
                                            1.dp,
                                            if (showStoryboard) accent else ObsidianColors.BorderBright,
                                            RoundedCornerShape(999.dp)
                                        )
                                        .tactileClickable(pressedScale = 0.94f) {
                                            interactionTick++
                                            showStoryboard = !showStoryboard
                                        }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.GridView,
                                        contentDescription = "24帧故事板",
                                        tint = if (showStoryboard) accent else ObsidianColors.TextPrimary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Text(
                                        text = if (spriteSheet != null) "故事板 (24帧)" else "故事板",
                                        color = if (showStoryboard) accent else ObsidianColors.TextPrimary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            } else {
                                ObsidianBadge(
                                    text = if (isEncryptedVault) "软路由密文串流" else "软路由串流",
                                    color = if (isEncryptedVault) ObsidianColors.Amber else ObsidianColors.Emerald
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Interactive 24-Frame Storyboard Overlay (highlights active keyframe)
        AnimatedVisibility(
            visible = showStoryboard,
            enter = fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut() + slideOutVertically { it / 3 },
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                color = ObsidianColors.SheetSurface.copy(alpha = 0.97f),
                border = BorderStroke(1.dp, ObsidianColors.TopLitBorderBrush),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "全片故事板（24 关键帧）",
                                color = ObsidianColors.TextPrimary,
                                fontSize = 15.5.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = if (isEncryptedVault) "内存流式解密雪碧图 · 点击任意画面空降播放" else "当前进度已高亮标注 · 点击任意画面精准跳转",
                                color = ObsidianColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = "收起",
                            color = accent,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(9.dp))
                                .background(accent.copy(alpha = 0.14f))
                                .clickable { showStoryboard = false }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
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
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(color = accent, strokeWidth = 2.5.dp)
                                Text("正在抽取 24 帧雪碧图...", color = ObsidianColors.TextSecondary, fontSize = 12.sp)
                            }
                        }
                    } else {
                        val activeFrameIdx = remember(currentPosMs, ready) {
                            (0 until ready.frameCount).minByOrNull { idx ->
                                abs(ready.timestampForIndex(idx) - currentPosMs)
                            } ?: 0
                        }

                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                            contentPadding = PaddingValues(bottom = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(ready.frameCount) { idx ->
                                val tsMs = ready.timestampForIndex(idx)
                                val tile = ready.tileForIndex(idx)
                                val isCurrentFrame = idx == activeFrameIdx
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(9.dp))
                                        .border(
                                            width = if (isCurrentFrame) 2.dp else 1.dp,
                                            color = if (isCurrentFrame) accent else ObsidianColors.BorderHairline,
                                            shape = RoundedCornerShape(9.dp)
                                        )
                                        .tactileClickable(pressedScale = 0.94f) {
                                            player.seekTo(tsMs)
                                            currentPosMs = tsMs
                                            showStoryboard = false
                                            interactionTick++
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
                                            .background(if (isCurrentFrame) accent else Color.Black.copy(alpha = 0.74f))
                                            .padding(horizontal = 4.dp, vertical = 1.dp)
                                    ) {
                                        Text(
                                            text = Formatters.formatDurationSeconds(tsMs / 1000L),
                                            style = ObsidianType.TelemetrySmall,
                                            color = if (isCurrentFrame) Color.Black else Color.White,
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
