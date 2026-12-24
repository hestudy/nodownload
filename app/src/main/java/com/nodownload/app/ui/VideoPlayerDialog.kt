package com.nodownload.app.ui

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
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
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.SpriteSheet
import com.nodownload.app.download.TileRect
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.ui.components.AnimatedMorphIcon
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianSlider
import com.nodownload.app.ui.components.ObsidianStatusDot
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import com.nodownload.app.vault.EncryptedFileDataSource
import com.nodownload.app.vault.EncryptedRemoteHttpDataSource
import com.nodownload.app.vault.RemotePrefixCache
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot

internal val PLAYBACK_SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)
private const val DEFAULT_SPEED_INDEX = 2 // 1.0x
private const val REMOTE_WARMUP_MIN_BUFFERED_MS = 10_000L

internal fun shouldAutoWarmUpRemoteExtractor(
    hasCachedPrefix: Boolean,
    bufferedAheadMs: Long
): Boolean = hasCachedPrefix && bufferedAheadMs >= REMOTE_WARMUP_MIN_BUFFERED_MS

/**
 * Resolves the temporary playback rate applied during press-and-hold speed boost.
 * Standard boost is 2.0x; if the user is already watching at >= 2.0x, bumps to 3.0x.
 */
internal fun resolveLongPressBoostSpeed(currentSpeed: Float): Float =
    if (currentSpeed < 2.0f) 2.0f else 3.0f

/**
 * Maps a horizontal drag delta across the player viewport into a target seek position.
 * A full-width swipe spans 28% of the video duration clamped to [90s, 180s] (or the full
 * video duration for clips shorter than 90s), keeping scrubbing accurate on both short and long videos.
 */
internal fun computeGestureSeekTargetMs(
    startPosMs: Long,
    deltaPx: Float,
    viewportWidthPx: Float,
    durationMs: Long
): Long {
    if (durationMs <= 0L || viewportWidthPx <= 0f) return startPosMs.coerceAtLeast(0L)
    val fullSwipeSpanMs = minOf(
        durationMs,
        (durationMs * 0.28).toLong().coerceIn(90_000L, 180_000L)
    )
    val deltaMs = ((deltaPx / viewportWidthPx) * fullSwipeSpanMs).toLong()
    return (startPosMs + deltaMs).coerceIn(0L, durationMs)
}

internal fun formatSignedSeekDelta(deltaMs: Long): String {
    val sign = if (deltaMs >= 0L) "+" else "-"
    val absSec = abs(deltaMs) / 1000L
    return if (absSec < 60L) {
        "${sign}${absSec}s"
    } else {
        "${sign}${Formatters.formatDurationSeconds(absSec)}"
    }
}

internal fun formatSpeedLabel(speed: Float): String {
    val rounded = (speed * 100f).toInt()
    return when {
        rounded % 100 == 0 -> "${rounded / 100}.0x"
        rounded % 10 == 0 -> "${rounded / 100}.${(rounded % 100) / 10}x"
        else -> "${speed}x"
    }
}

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
    val hapticFeedback = LocalHapticFeedback.current
    val isRemoteStream = !remoteStreamUrl.isNullOrBlank()
    val accent = when {
        isEncryptedVault -> ObsidianColors.Amber
        isRemoteStream -> ObsidianColors.Emerald
        else -> ObsidianColors.Cyan
    }

    val transferredBytesCounter = remember(filePath, isEncryptedVault, remoteStreamUrl) { AtomicLong(0L) }
    val vaultKeyHash = vaultKeyBytes?.contentHashCode() ?: 0

    val player = remember(filePath, isEncryptedVault, vaultKeyHash, remoteStreamUrl, remoteHeaders, okHttpClient) {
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
                    /* minBufferMs = */ 15_000,
                    /* maxBufferMs = */ 45_000,
                    /* bufferForPlaybackMs = */ 1_500,
                    /* bufferForPlaybackAfterRebufferMs = */ 2_500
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

    // Plan A: persistent single-threaded live frame extractor for both local files AND remote HTTP Range streams
    val realtimeExtractor = remember(filePath, isEncryptedVault, vaultKeyHash, isRemoteStream, remoteStreamUrl, remoteHeaders, okHttpClient) {
        when {
            isRemoteStream && !remoteStreamUrl.isNullOrBlank() && okHttpClient != null &&
                (!isEncryptedVault || vaultKeyBytes != null) -> {
                previewEngine.openRemoteRealtimeExtractor(
                    streamUrl = remoteStreamUrl,
                    headers = remoteHeaders,
                    okHttpClient = okHttpClient,
                    isEncryptedVault = isEncryptedVault,
                    vaultKeyBytes = vaultKeyBytes
                )
            }
            !isRemoteStream && filePath.isNotBlank() -> {
                previewEngine.openRealtimeExtractor(filePath, isEncryptedVault, vaultKeyBytes)
            }
            else -> null
        }
    }

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(isRemoteStream) }
    var isPlayerReady by remember { mutableStateOf(false) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var bufferedPosMs by remember { mutableLongStateOf(0L) }
    var bufferedAheadMs by remember { mutableLongStateOf(0L) }
    var remoteSpeedBytesPerSec by remember { mutableLongStateOf(0L) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(durationHintMs.coerceAtLeast(1L)) }
    var speedIndex by remember { mutableIntStateOf(DEFAULT_SPEED_INDEX) }
    var showControls by remember { mutableStateOf(true) }
    var showStoryboard by remember { mutableStateOf(false) }
    var showSpeedPicker by remember { mutableStateOf(false) }
    var isFillScreen by remember { mutableStateOf(false) }
    var isScreenLocked by remember { mutableStateOf(false) }
    var showLockPrompt by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }

    // Double-tap cumulative ±10s seek indicator
    var doubleTapSeekDelta by remember { mutableStateOf<Int?>(null) }

    // Slider scrubbing state
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var spriteSheet by remember { mutableStateOf<SpriteSheet?>(null) }
    var realtimeFrame by remember { mutableStateOf<Bitmap?>(null) }
    var isLoadingRealtimeFrame by remember { mutableStateOf(false) }
    var realtimeFrameFailed by remember { mutableStateOf(false) }

    // Horizontal gesture seek state
    var isGestureSeeking by remember { mutableStateOf(false) }
    var gestureSeekStartPosMs by remember { mutableLongStateOf(0L) }
    var gestureSeekTargetPosMs by remember { mutableLongStateOf(0L) }

    // Long-press temporary speed boost state
    var isSpeedBoosting by remember { mutableStateOf(false) }
    var activeBoostSpeed by remember { mutableFloatStateOf(2.0f) }

    val activePreviewScrubbing = isScrubbing || isGestureSeeking

    // Auto-hide HUD after 3.5s while playing cleanly
    LaunchedEffect(
        showControls,
        isPlaying,
        isScrubbing,
        isGestureSeeking,
        showStoryboard,
        showSpeedPicker,
        isSpeedBoosting,
        isScreenLocked,
        interactionTick
    ) {
        if (
            showControls &&
            isPlaying &&
            !isScrubbing &&
            !isGestureSeeking &&
            !showStoryboard &&
            !showSpeedPicker &&
            !isSpeedBoosting &&
            !isScreenLocked
        ) {
            delay(3500L)
            showControls = false
        }
    }

    // Auto-hide lock unlock prompt after 2.5s
    LaunchedEffect(isScreenLocked, showLockPrompt, interactionTick) {
        if (isScreenLocked && showLockPrompt) {
            delay(2500L)
            showLockPrompt = false
        }
    }

    // Auto-dismiss cumulative double-tap seek indicator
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

    LaunchedEffect(filePath, isEncryptedVault, vaultVideoId, isRemoteStream, showStoryboard, activePreviewScrubbing) {
        if (!isRemoteStream && spriteSheet == null && (showStoryboard || activePreviewScrubbing)) {
            spriteSheet = previewEngine.getOrGenerateSprite(
                filePath = filePath,
                durationMs = durationHintMs,
                isEncryptedVault = isEncryptedVault,
                vaultKeyBytes = vaultKeyBytes,
                vaultVideoId = vaultVideoId
            )
        }
    }

    // Only warm up remote MediaMetadataRetriever when the prefix cache is already populated
    // AND playback has a healthy buffer ahead (>=10s), so slow links or uncached plaintext streams
    // never lose playback bandwidth to unsolicited preview probes.
    LaunchedEffect(isRemoteStream, isPlayerReady, realtimeExtractor, remoteStreamUrl) {
        val url = remoteStreamUrl
        if (isRemoteStream && isPlayerReady && realtimeExtractor != null && !url.isNullOrBlank()) {
            delay(1000L)
            val aheadMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
            if (shouldAutoWarmUpRemoteExtractor(RemotePrefixCache.get(url) != null, aheadMs)) {
                realtimeExtractor.warmUp()
            }
        }
    }

    // Plan A fallback: extract on-demand live frames while slider-scrubbing OR horizontal gesture-seeking
    val latestScrubPosMs by rememberUpdatedState(scrubPosMs)
    LaunchedEffect(activePreviewScrubbing, spriteSheet, realtimeExtractor) {
        if (!activePreviewScrubbing) {
            isLoadingRealtimeFrame = false
            return@LaunchedEffect
        }
        if (spriteSheet != null) {
            isLoadingRealtimeFrame = false
            realtimeFrameFailed = false
            return@LaunchedEffect
        }
        val extractor = realtimeExtractor
        if (extractor == null) {
            isLoadingRealtimeFrame = false
            realtimeFrameFailed = true
            return@LaunchedEffect
        }
        val bucketMs = 1000L
        var lastFetchedBucket = Long.MIN_VALUE
        var consecutiveFailures = 0
        realtimeFrameFailed = false

        while (activePreviewScrubbing) {
            val targetPos = latestScrubPosMs.coerceAtLeast(0L)
            val targetBucket = targetPos / bucketMs
            if (targetBucket == lastFetchedBucket) {
                delay(45L)
                continue
            }
            isLoadingRealtimeFrame = true
            lastFetchedBucket = targetBucket
            val bmp = extractor.extractFrameAt(targetPos, bucketMs = bucketMs)
            isLoadingRealtimeFrame = false
            if (bmp != null) {
                realtimeFrame = bmp
                realtimeFrameFailed = false
                consecutiveFailures = 0
            } else {
                val movedBucket = latestScrubPosMs.coerceAtLeast(0L) / bucketMs
                if (movedBucket == targetBucket) {
                    consecutiveFailures++
                    if (realtimeFrame == null && consecutiveFailures >= 2) {
                        realtimeFrameFailed = true
                    }
                    delay(180L)
                }
            }
        }
    }

    // Poll ExoPlayer playback position, buffered track, & remote streaming throughput
    LaunchedEffect(player, isRemoteStream) {
        var lastBytes = transferredBytesCounter.get()
        var lastSampleMs = System.currentTimeMillis()
        while (true) {
            isPlaying = player.isPlaying
            val dur = player.duration
            if (dur > 0L) durationMs = dur
            if (!isScrubbing && !isGestureSeeking) {
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
            }
            if (isRemoteStream) {
                val bufPos = player.bufferedPosition.coerceAtLeast(0L)
                bufferedPosMs = bufPos
                bufferedAheadMs = (bufPos - player.currentPosition).coerceAtLeast(0L)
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
                    isPlayerReady = true
                    playbackError = null
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w("VideoPlayerDialog", "Playback error (${error.errorCodeName}): ${error.message}", error)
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
        when {
            isScreenLocked -> {
                showLockPrompt = true
                interactionTick++
            }
            showSpeedPicker -> showSpeedPicker = false
            showStoryboard -> showStoryboard = false
            else -> onDismiss()
        }
    }

    fun seekBy(deltaMs: Long) {
        val safeDur = player.duration.takeIf { it > 0L } ?: durationMs
        if (safeDur > durationMs) durationMs = safeDur
        val next = (player.currentPosition + deltaMs).coerceIn(0L, safeDur.coerceAtLeast(1L))
        player.seekTo(next)
        currentPosMs = next
        interactionTick++
    }

    fun triggerDoubleTapSeek(deltaSec: Int) {
        seekBy(deltaSec * 1000L)
        val prev = doubleTapSeekDelta
        doubleTapSeekDelta = if (prev != null && ((prev < 0 && deltaSec < 0) || (prev > 0 && deltaSec > 0))) {
            prev + deltaSec
        } else {
            deltaSec
        }
    }

    // Updated references for the unified gesture recognizer so pointerInput never restarts mid-gesture
    val latestShowStoryboard by rememberUpdatedState(showStoryboard)
    val latestShowSpeedPicker by rememberUpdatedState(showSpeedPicker)
    val latestIsLocked by rememberUpdatedState(isScreenLocked)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestBaseSpeed by rememberUpdatedState(PLAYBACK_SPEEDS[speedIndex])

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // 1. ExoPlayer Surface (native controller disabled in favor of Obsidian HUD)
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    keepScreenOn = true
                    resizeMode = if (isFillScreen) {
                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    } else {
                        AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                }
            },
            update = { view ->
                view.keepScreenOn = isPlaying
                val desiredMode = if (isFillScreen) {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                if (view.resizeMode != desiredMode) {
                    view.resizeMode = desiredMode
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 1.1 Dedicated Gesture Layer (placed below HUD buttons/slider so controls never fight video gestures)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(player) {
                    val edgeGuardPx = 24.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        val touchSlop = viewConfiguration.touchSlop
                        val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis.coerceIn(280L, 450L)
                        val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis.coerceIn(200L, 280L)

                        // Screen-locked mode: only reveal the unlock pill on quick tap
                        if (latestIsLocked) {
                            var moved = false
                            var consumedByChild = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) {
                                    consumedByChild = true
                                    break
                                }
                                if (!change.pressed) break
                                if (hypot(change.position.x - down.position.x, change.position.y - down.position.y) > touchSlop) {
                                    moved = true
                                }
                            }
                            if (!moved && !consumedByChild) {
                                showLockPrompt = !showLockPrompt
                                interactionTick++
                            }
                            return@awaitEachGesture
                        }

                        // Overlay dismissal mode when Storyboard or Speed Picker is open
                        if (latestShowStoryboard || latestShowSpeedPicker) {
                            var moved = false
                            var consumedByChild = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) {
                                    consumedByChild = true
                                    break
                                }
                                if (!change.pressed) break
                                if (hypot(change.position.x - down.position.x, change.position.y - down.position.y) > touchSlop) {
                                    moved = true
                                }
                            }
                            if (!moved && !consumedByChild) {
                                showSpeedPicker = false
                                showStoryboard = false
                                interactionTick++
                            }
                            return@awaitEachGesture
                        }

                        // Phase 1: Distinguish quick tap vs drag vs long-press speed boost
                        var outcome = 0 // 0 = long-press timeout, 1 = quick up (tap), 2 = horizontal drag, 3 = ignored/consumed
                        var dragStartDx = 0f

                        val phase1Result = withTimeoutOrNull(longPressTimeoutMs) {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null) {
                                    outcome = 3
                                    return@withTimeoutOrNull true
                                }
                                if (change.isConsumed) {
                                    outcome = 3
                                    return@withTimeoutOrNull true
                                }
                                if (!change.pressed) {
                                    outcome = 1
                                    return@withTimeoutOrNull true
                                }
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (hypot(dx, dy) > touchSlop) {
                                    val inSafeHorizontalBand = down.position.x in edgeGuardPx..(size.width - edgeGuardPx)
                                    if (inSafeHorizontalBand && abs(dx) > abs(dy) * 1.15f) {
                                        dragStartDx = dx
                                        change.consume()
                                        outcome = 2
                                    } else {
                                        outcome = 3
                                    }
                                    return@withTimeoutOrNull true
                                }
                            }
                        }

                        if (phase1Result == null) {
                            // Long-press held still -> temporary 2.0x / 3.0x speed boost until finger releases
                            val restoreSpeed = latestBaseSpeed
                            val boost = resolveLongPressBoostSpeed(restoreSpeed)
                            val wasPlaying = player.isPlaying
                            activeBoostSpeed = boost
                            isSpeedBoosting = true
                            showSpeedPicker = false
                            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                            runCatching {
                                player.setPlaybackSpeed(boost)
                                if (!wasPlaying) player.play()
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val stillPressed = event.changes.any { it.pressed }
                                    event.changes.forEach { it.consume() }
                                    if (!stillPressed) break
                                }
                            } finally {
                                isSpeedBoosting = false
                                runCatching {
                                    player.setPlaybackSpeed(restoreSpeed)
                                    if (!wasPlaying) player.pause()
                                }
                            }
                            return@awaitEachGesture
                        }

                        when (outcome) {
                            1 -> {
                                // Quick tap: wait briefly for a second tap to distinguish single tap vs double-tap ±10s
                                val secondDown = withTimeoutOrNull(doubleTapTimeoutMs) {
                                    awaitFirstDown(requireUnconsumed = true)
                                }
                                if (secondDown == null) {
                                    showControls = !showControls
                                    interactionTick++
                                } else {
                                    val nearFirstTap = hypot(
                                        secondDown.position.x - down.position.x,
                                        secondDown.position.y - down.position.y
                                    ) <= touchSlop * 5f
                                    var secondMoved = false
                                    var secondConsumed = false
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == secondDown.id } ?: break
                                        if (change.isConsumed) {
                                            secondConsumed = true
                                            break
                                        }
                                        if (!change.pressed) break
                                        if (hypot(change.position.x - secondDown.position.x, change.position.y - secondDown.position.y) > touchSlop) {
                                            secondMoved = true
                                        }
                                    }
                                    if (!secondConsumed && !secondMoved && nearFirstTap) {
                                        val isLeftHalf = secondDown.position.x < (size.width / 2f)
                                        triggerDoubleTapSeek(if (isLeftHalf) -10 else 10)
                                    } else if (!secondConsumed && !secondMoved) {
                                        showControls = !showControls
                                        interactionTick++
                                    }
                                }
                            }
                            2 -> {
                                // Horizontal drag anywhere -> Gesture Seek with live frame preview
                                val liveDur = player.duration.takeIf { it > 0L } ?: latestDurationMs
                                if (liveDur > durationMs) durationMs = liveDur
                                val startPos = player.currentPosition.coerceAtLeast(0L)
                                val initialTarget = computeGestureSeekTargetMs(
                                    startPosMs = startPos,
                                    deltaPx = dragStartDx,
                                    viewportWidthPx = size.width.toFloat(),
                                    durationMs = liveDur
                                )
                                gestureSeekStartPosMs = startPos
                                gestureSeekTargetPosMs = initialTarget
                                scrubPosMs = initialTarget
                                isGestureSeeking = true
                                showSpeedPicker = false

                                var committed = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id }
                                        if (change == null) break
                                        if (!change.pressed) {
                                            committed = !change.isConsumed
                                            break
                                        }
                                        change.consume()
                                        val totalDx = change.position.x - down.position.x
                                        val target = computeGestureSeekTargetMs(
                                            startPosMs = startPos,
                                            deltaPx = totalDx,
                                            viewportWidthPx = size.width.toFloat(),
                                            durationMs = liveDur
                                        )
                                        gestureSeekTargetPosMs = target
                                        scrubPosMs = target
                                    }
                                } finally {
                                    val finalTarget = gestureSeekTargetPosMs
                                    isGestureSeeking = false
                                    if (committed) {
                                        runCatching {
                                            player.seekTo(finalTarget)
                                            currentPosMs = finalTarget
                                            interactionTick++
                                        }
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
        )

        // 1.2 Long-Press Speed Boost Floating Pill (top-center, unobstructed video)
        AnimatedVisibility(
            visible = isSpeedBoosting,
            enter = fadeIn(tween(120)) + scaleIn(tween(140, easing = FastOutSlowInEasing), initialScale = 0.90f),
            exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        tier = LiquidGlassTier.HUD_PILL,
                        tint = ObsidianColors.GlassHudPillBody,
                        accent = accent,
                        borderWidth = 1.1.dp,
                        cornerRadiusHint = 20.dp
                    )
                    .padding(horizontal = 15.dp, vertical = 8.dp)
            ) {
                ObsidianStatusDot(color = accent, pulsing = true, size = 7.dp)
                Icon(
                    imageVector = Icons.Rounded.FastForward,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${formatSpeedLabel(activeBoostSpeed)} 倍速播放中",
                    style = ObsidianType.Telemetry,
                    color = Color.White,
                    fontSize = 12.5.sp
                )
                Text(
                    text = "· 松手恢复",
                    color = ObsidianColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        }

        // 1.3 Horizontal Gesture Seek Center HUD Card (with live frame preview when available)
        AnimatedVisibility(
            visible = isGestureSeeking,
            enter = fadeIn(tween(110)) + scaleIn(tween(130, easing = FastOutSlowInEasing), initialScale = 0.92f),
            exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.94f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            val seekDeltaMs = gestureSeekTargetPosMs - gestureSeekStartPosMs
            val targetFraction = (gestureSeekTargetPosMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            val readySprite = spriteSheet

            Box(
                modifier = Modifier
                    .width(200.dp)
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(22.dp),
                        tier = LiquidGlassTier.HUD_PILL,
                        tint = ObsidianColors.GlassHudPillBody,
                        accent = accent,
                        borderWidth = 1.15.dp,
                        cornerRadiusHint = 22.dp
                    )
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(10.dp)
                ) {
                    if (readySprite != null || realtimeFrame != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ObsidianColors.ElevatedCard)
                        ) {
                            if (readySprite != null) {
                                SpriteTileCanvas(
                                    sprite = readySprite,
                                    tile = readySprite.tileForPosition(gestureSeekTargetPosMs),
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else if (realtimeFrame != null) {
                                Image(
                                    bitmap = realtimeFrame!!.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            if (readySprite == null && isLoadingRealtimeFrame) {
                                CircularProgressIndicator(
                                    color = accent,
                                    strokeWidth = 1.8.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(13.dp)
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (seekDeltaMs >= 0L) Icons.Rounded.FastForward else Icons.Rounded.FastRewind,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = formatSignedSeekDelta(seekDeltaMs),
                            style = ObsidianType.Telemetry,
                            color = accent,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        text = "${Formatters.formatDurationSeconds(gestureSeekTargetPosMs / 1000L)} / ${Formatters.formatDurationSeconds(durationMs / 1000L)}",
                        style = ObsidianType.TelemetrySmall,
                        color = Color.White,
                        fontSize = 12.sp
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.20f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(targetFraction.coerceAtLeast(0.02f))
                                .height(4.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(accent)
                        )
                    }
                }
            }
        }

        // 1.4 Remote Streaming Buffering (when HUD is hidden) & Playback Error Pill (tap to retry)
        val hudVisible = !isSpeedBoosting &&
            !isGestureSeeking &&
            !isScreenLocked &&
            (showControls || isScrubbing || showStoryboard || showSpeedPicker)

        AnimatedVisibility(
            visible = !isSpeedBoosting &&
                !isGestureSeeking &&
                (playbackError != null || (isRemoteStream && isBuffering && !hudVisible)),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        tier = LiquidGlassTier.HUD_PILL,
                        tint = ObsidianColors.GlassHudPillBody,
                        accent = if (playbackError != null) ObsidianColors.Danger else accent,
                        borderWidth = 1.1.dp,
                        cornerRadiusHint = 20.dp
                    )
                    .then(
                        if (playbackError != null) {
                            Modifier.clickable {
                                playbackError = null
                                isBuffering = true
                                val resumePos = currentPosMs.coerceAtLeast(0L)
                                player.seekTo(resumePos)
                                player.prepare()
                                player.playWhenReady = true
                            }
                        } else Modifier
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
                val statusText = playbackError?.let { "$it · 点击重试" } ?: buildList {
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

        // 1.5 Cumulative Double-tap ±10s Seek Feedback Overlay
        AnimatedVisibility(
            visible = doubleTapSeekDelta != null && !isGestureSeeking && !isSpeedBoosting,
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
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        tier = LiquidGlassTier.HUD_PILL,
                        tint = ObsidianColors.GlassHudPillBody,
                        accent = accent,
                        borderWidth = 1.1.dp,
                        cornerRadiusHint = 20.dp
                    )
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = if (delta < 0) Icons.Rounded.Replay10 else Icons.Rounded.Forward10,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = if (delta < 0) "${delta}s" else "+${delta}s",
                    style = ObsidianType.Telemetry,
                    color = Color.White,
                    fontSize = 13.5.sp
                )
            }
        }

        // 1.6 Screen Lock Floating Unlock Pill
        AnimatedVisibility(
            visible = isScreenLocked && showLockPrompt,
            enter = fadeIn(tween(150)) + scaleIn(initialScale = 0.9f),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .displayCutoutPadding()
                .padding(start = 20.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(999.dp),
                        tier = LiquidGlassTier.HUD_PILL,
                        tint = ObsidianColors.GlassHudPillBody,
                        accent = accent,
                        borderWidth = 1.1.dp,
                        cornerRadiusHint = 20.dp
                    )
                    .tactileClickable(pressedScale = 0.93f, haptic = true) {
                        isScreenLocked = false
                        showLockPrompt = false
                        showControls = true
                        interactionTick++
                    }
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "解锁屏幕",
                    tint = accent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "屏幕已锁定 · 点击解锁",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // 2. Obsidian Dark Custom Controls HUD
        AnimatedVisibility(
            visible = hudVisible,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.82f),
                                Color.Black.copy(alpha = 0.12f),
                                Color.Black.copy(alpha = 0.12f),
                                Color.Black.copy(alpha = 0.90f)
                            )
                        )
                    )
            ) {
                // Clean, Two-Line Top Bar: Back + Full-Width Title / Telemetry Subtitle + Fit / Lock / Rotate
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        PlayerTopIconButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            active = false,
                            accent = accent,
                            onClick = onDismiss
                        )

                        Column(
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = title,
                                color = ObsidianColors.TextPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (isEncryptedVault) {
                                    ObsidianBadge("AES-256", ObsidianColors.Amber, filled = true)
                                }
                                val subtitleText = when {
                                    isRemoteStream && isBuffering -> buildList {
                                        add("缓冲中")
                                        if (remoteSpeedBytesPerSec > 0L) add(Formatters.formatSpeed(remoteSpeedBytesPerSec))
                                        add("已缓冲 ${bufferedAheadMs / 1000L}s")
                                    }.joinToString(" · ")
                                    isRemoteStream -> buildList {
                                        add(if (isEncryptedVault) "软路由密文串流" else "软路由串流")
                                        if (remoteSpeedBytesPerSec > 0L) add(Formatters.formatSpeed(remoteSpeedBytesPerSec))
                                        add("缓冲 ${bufferedAheadMs / 1000L}s")
                                    }.joinToString(" · ")
                                    isEncryptedVault -> "私密保险箱 · 零明文播放"
                                    else -> "本地离线播放"
                                }
                                Text(
                                    text = subtitleText,
                                    style = ObsidianType.TelemetrySmall,
                                    color = if (isRemoteStream && isBuffering) accent else ObsidianColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 10.dp)
                    ) {
                        PlayerTopIconButton(
                            icon = Icons.Rounded.AspectRatio,
                            contentDescription = if (isFillScreen) "切换适应画面" else "切换铺满画面",
                            active = isFillScreen,
                            accent = accent,
                            onClick = {
                                interactionTick++
                                isFillScreen = !isFillScreen
                            }
                        )
                        PlayerTopIconButton(
                            icon = Icons.Rounded.LockOpen,
                            contentDescription = "锁定屏幕",
                            active = false,
                            accent = accent,
                            onClick = {
                                isScreenLocked = true
                                showLockPrompt = true
                                showControls = false
                                showSpeedPicker = false
                                showStoryboard = false
                                interactionTick++
                            }
                        )
                        PlayerTopIconButton(
                            icon = Icons.Rounded.ScreenRotation,
                            contentDescription = if (isLandscape) "切换竖屏" else "横屏全屏",
                            active = isLandscape,
                            accent = accent,
                            onClick = {
                                interactionTick++
                                onToggleLandscape()
                            }
                        )
                    }
                }

                // Center Transport Controls (hidden while storyboard or error pill is shown)
                if (!showStoryboard && playbackError == null) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(32.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .tactileClickable(pressedScale = 0.90f) { seekBy(-10_000L) }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Replay10,
                                contentDescription = "后退10秒",
                                tint = Color.White,
                                modifier = Modifier.size(25.dp)
                            )
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(72.dp)
                        ) {
                            if (isBuffering) {
                                CircularProgressIndicator(
                                    color = accent,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(72.dp)
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(62.dp)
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
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.50f))
                                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .tactileClickable(pressedScale = 0.90f) { seekBy(10_000L) }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Forward10,
                                contentDescription = "前进10秒",
                                tint = Color.White,
                                modifier = Modifier.size(25.dp)
                            )
                        }
                    }
                }

                // Bottom Scrubbing Bar + Inline Speed Picker + Floating Frame Preview Bubble + Tool Deck
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val activePos = if (isScrubbing) scrubPosMs else currentPosMs
                    val fraction = (activePos.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                    val bufferedFraction = if (isRemoteStream) {
                        (bufferedPosMs.toFloat() / durationMs.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
                    } else null

                    // Inline Speed Selector Strip (direct one-tap speed selection)
                    AnimatedVisibility(
                        visible = showSpeedPicker && !isScrubbing && !showStoryboard,
                        enter = fadeIn(tween(140)) + slideInVertically(tween(160, easing = FastOutSlowInEasing)) { it / 3 },
                        exit = fadeOut(tween(110)) + slideOutVertically(tween(120)) { it / 3 }
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 4.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(ObsidianColors.SheetSurface.copy(alpha = 0.94f))
                                .border(1.dp, ObsidianColors.BorderBright, RoundedCornerShape(14.dp))
                                .padding(horizontal = 8.dp, vertical = 7.dp)
                        ) {
                            PLAYBACK_SPEEDS.forEachIndexed { idx, candidate ->
                                val selected = idx == speedIndex
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (selected) accent.copy(alpha = 0.24f) else Color.Transparent)
                                        .border(
                                            1.dp,
                                            if (selected) accent.copy(alpha = 0.72f) else Color.Transparent,
                                            RoundedCornerShape(9.dp)
                                        )
                                        .tactileClickable(pressedScale = 0.94f) {
                                            speedIndex = idx
                                            player.setPlaybackSpeed(candidate)
                                            showSpeedPicker = false
                                            interactionTick++
                                        }
                                        .padding(vertical = 6.dp)
                                ) {
                                    Text(
                                        text = formatSpeedLabel(candidate),
                                        style = ObsidianType.TelemetrySmall,
                                        color = if (selected) accent else ObsidianColors.TextSecondary,
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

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
                                            if (isLoadingRealtimeFrame) {
                                                CircularProgressIndicator(
                                                    color = accent,
                                                    strokeWidth = 1.8.dp,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .padding(6.dp)
                                                        .size(14.dp)
                                                )
                                            }
                                        }
                                        realtimeFrameFailed -> {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.fillMaxSize()
                                            ) {
                                                Text(
                                                    text = "暂无预览帧",
                                                    color = ObsidianColors.TextMuted,
                                                    fontSize = 11.sp
                                                )
                                            }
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
                        bufferedFraction = bufferedFraction,
                        onValueChange = { newFrac ->
                            showSpeedPicker = false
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

                    // Bottom Control Bar: Timecode on left, Speed Picker & Storyboard / Fit status on right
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
                            val speedActive = showSpeedPicker || speed != 1.0f
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(
                                        if (speedActive) accent.copy(alpha = 0.22f)
                                        else Color.White.copy(alpha = 0.12f)
                                    )
                                    .border(
                                        1.dp,
                                        if (speedActive) accent.copy(alpha = 0.72f) else ObsidianColors.BorderBright,
                                        RoundedCornerShape(999.dp)
                                    )
                                    .tactileClickable(pressedScale = 0.94f) {
                                        interactionTick++
                                        showSpeedPicker = !showSpeedPicker
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Speed,
                                    contentDescription = "倍速选择",
                                    tint = if (speedActive) accent else ObsidianColors.TextPrimary,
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
                                        text = formatSpeedLabel(targetSpeed),
                                        style = ObsidianType.TelemetrySmall,
                                        color = if (speedActive) accent else ObsidianColors.TextPrimary,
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
                                            showSpeedPicker = false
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
                                Text(
                                    text = "滑动快进 · 长按倍速",
                                    color = ObsidianColors.TextMuted,
                                    fontSize = 10.5.sp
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .liquidGlassSurface(
                        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 0.dp, bottomEnd = 0.dp),
                        tier = LiquidGlassTier.ELEVATED,
                        tint = ObsidianColors.GlassSheetBody,
                        accent = accent,
                        borderWidth = 1.0.dp,
                        cornerRadiusHint = 28.dp,
                        openBottom = true
                    )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .navigationBarsPadding()
                        .displayCutoutPadding()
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

@Composable
private fun PlayerTopIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(38.dp)
            .liquidGlassSurface(
                shape = CircleShape,
                tier = LiquidGlassTier.HUD_PILL,
                tint = if (active) accent.copy(alpha = 0.28f) else ObsidianColors.GlassHudPillBody,
                accent = if (active) accent else null,
                borderWidth = 1.dp,
                cornerRadiusHint = 19.dp
            )
            .tactileClickable(pressedScale = 0.90f, onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) accent else Color.White,
            modifier = Modifier.size(17.dp)
        )
    }
}
