package com.nodownload.app.ui

import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.m3u8.Variant
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.ui.theme.ObsidianColors
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

/**
 * Pure helper to strip per-request / hop-by-hop headers (Host, Range, Accept-Encoding, etc.)
 * while preserving Cookie, Referer, Origin, Authorization, and custom auth headers for ExoPlayer preview.
 */
object StreamPreviewHeaders {
    private val STRIPPED_HEADERS = setOf(
        "host",
        "range",
        "content-length",
        "connection",
        "keep-alive",
        "accept-encoding",
        "if-range",
        "if-modified-since",
        "if-none-match",
        "transfer-encoding",
        "te",
        "upgrade",
        "user-agent"
    )

    data class SanitizedHeaders(
        val userAgent: String?,
        val requestHeaders: Map<String, String>
    )

    fun sanitize(rawHeaders: Map<String, String>): SanitizedHeaders {
        var ua: String? = null
        val filtered = LinkedHashMap<String, String>()
        for ((k, v) in rawHeaders) {
            val trimmedKey = k.trim()
            if (trimmedKey.isEmpty() || trimmedKey.startsWith(":")) continue
            val lower = trimmedKey.lowercase()
            if (lower == "user-agent") {
                if (v.isNotBlank()) ua = v
                continue
            }
            if (lower in STRIPPED_HEADERS) continue
            if (v.isNotEmpty()) {
                filtered[trimmedKey] = v
            }
        }
        return SanitizedHeaders(userAgent = ua, requestHeaders = filtered)
    }
}

data class StreamPreviewRequest(
    val media: DetectedMedia,
    val variant: Variant?,
    val isPrivateDownload: Boolean
) {
    val streamUrl: String
        get() = when {
            // For Master Playlists with separated audio tracks, stream the master URL so ExoPlayer plays audio+video
            variant != null && variant.hasSeparateAudio -> media.url
            variant != null -> variant.url
            else -> media.url
        }

    val qualityBadge: String?
        get() = variant?.displayQuality
}

@OptIn(UnstableApi::class)
@Composable
fun StreamPreviewDialog(
    request: StreamPreviewRequest,
    okHttpClient: OkHttpClient,
    onConfirmDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val media = request.media
    val sanitized = remember(media.headers) { StreamPreviewHeaders.sanitize(media.headers) }

    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubPosMs by remember { mutableLongStateOf(0L) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val player = remember(request.streamUrl, media.type, sanitized) {
        val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient).apply {
            sanitized.userAgent?.let { setUserAgent(it) }
            if (sanitized.requestHeaders.isNotEmpty()) {
                setDefaultRequestProperties(sanitized.requestHeaders)
            }
        }
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val mediaItemBuilder = MediaItem.Builder().setUri(request.streamUrl)
        if (media.type == MediaType.M3U8) {
            // Force HLS extractor even for extensionless obfuscated playlist URLs
            mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(audioAttrs, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                setMediaItem(mediaItemBuilder.build())
                prepare()
                playWhenReady = true
            }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) {
                    errorMessage = null
                    val dur = player.duration
                    if (dur > 0L && dur != C.TIME_UNSET) {
                        durationMs = dur
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlayerError(error: PlaybackException) {
                isBuffering = false
                errorMessage = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                        "预览流返回鉴权错误（可能是一次性 Token 链接），可直接点击下方按钮尝试下载"
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ->
                        "该流可能含防盗链伪装文件头，不支持在线直连预览；直接下载时会自动剥离伪装头并转为标准 MP4"
                    else ->
                        "在线预览失败（${error.errorCodeName}），可重试或直接下载验证"
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player, isScrubbing) {
        while (true) {
            if (!isScrubbing) {
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration
                if (dur > 0L && dur != C.TIME_UNSET) {
                    durationMs = dur
                }
            }
            delay(250L)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = ObsidianColors.SheetSurface,
            border = BorderStroke(1.dp, ObsidianColors.BorderBright),
            shadowElevation = 24.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = media.displayTitle,
                            color = ObsidianColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            InfoBadge("在线试播", ObsidianColors.Cyan)
                            InfoBadge(
                                text = if (media.type == MediaType.M3U8) "M3U8" else "MP4",
                                color = if (media.type == MediaType.M3U8) ObsidianColors.Cyan else ObsidianColors.Emerald
                            )
                            request.qualityBadge?.let { InfoBadge(it, ObsidianColors.Emerald) }
                            if (media.isLiveStream) InfoBadge("直播流", ObsidianColors.Amber)
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭预览",
                            tint = ObsidianColors.TextSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                // 16:9 Live Preview Viewport
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black)
                        .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(16.dp))
                ) {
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

                    if (isBuffering && errorMessage == null) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.35f))
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = ObsidianColors.Cyan,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(28.dp)
                                )
                                Text(
                                    text = "正在加载预览流…",
                                    color = ObsidianColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    errorMessage?.let { err ->
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.84f))
                                .padding(16.dp)
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = ObsidianColors.Amber,
                                    modifier = Modifier.size(28.dp)
                                )
                                Text(
                                    text = err,
                                    color = ObsidianColors.TextPrimary,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                )
                            }
                        }
                    }

                    // Mute toggle overlay at top-right of video
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .border(1.dp, ObsidianColors.BorderBright, CircleShape)
                            .clickable {
                                isMuted = !isMuted
                                player.volume = if (isMuted) 0f else 1f
                            }
                    ) {
                        Icon(
                            imageVector = if (isMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = if (isMuted) "取消静音" else "静音",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // Transport & Seekbar
                if (errorMessage == null) {
                    val displayedPos = if (isScrubbing) scrubPosMs else currentPosMs
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (!media.isLiveStream && durationMs > 0L) {
                            Slider(
                                value = displayedPos.toFloat().coerceIn(0f, durationMs.toFloat()),
                                onValueChange = {
                                    isScrubbing = true
                                    scrubPosMs = it.toLong()
                                },
                                onValueChangeFinished = {
                                    player.seekTo(scrubPosMs)
                                    currentPosMs = scrubPosMs
                                    isScrubbing = false
                                },
                                valueRange = 0f..durationMs.toFloat(),
                                colors = SliderDefaults.colors(
                                    thumbColor = ObsidianColors.Cyan,
                                    activeTrackColor = ObsidianColors.Cyan,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.16f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(26.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(Formatters.formatDurationSeconds(displayedPos / 1000L), color = ObsidianColors.TextSecondary, fontSize = 11.sp)
                                Text(Formatters.formatDurationSeconds(durationMs / 1000L), color = ObsidianColors.TextMuted, fontSize = 11.sp)
                            }
                        } else if (media.isLiveStream) {
                            Text(
                                text = "正在预览实时直播流（拖动进度不可用）",
                                color = ObsidianColors.Amber,
                                fontSize = 11.sp
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                    player.seekTo(target)
                                    currentPosMs = target
                                },
                                enabled = !media.isLiveStream
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Replay10,
                                    contentDescription = "快退 10 秒",
                                    tint = if (media.isLiveStream) ObsidianColors.TextMuted else ObsidianColors.TextPrimary
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianColors.Cyan.copy(alpha = 0.2f))
                                    .border(1.dp, ObsidianColors.Cyan.copy(alpha = 0.55f), CircleShape)
                                    .clickable {
                                        if (player.isPlaying) player.pause() else player.play()
                                    }
                            ) {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (isPlaying) "暂停" else "播放",
                                    tint = Color.White,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            IconButton(
                                onClick = {
                                    val maxPos = if (durationMs > 0L) durationMs else player.currentPosition + 10_000L
                                    val target = (player.currentPosition + 10_000L).coerceAtMost(maxPos)
                                    player.seekTo(target)
                                    currentPosMs = target
                                },
                                enabled = !media.isLiveStream
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Forward10,
                                    contentDescription = "快进 10 秒",
                                    tint = if (media.isLiveStream) ObsidianColors.TextMuted else ObsidianColors.TextPrimary
                                )
                            }
                        }
                    }
                }

                // Bottom Action Buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(13.dp))
                            .background(ObsidianColors.InteractiveSurface)
                            .border(1.dp, ObsidianColors.BorderHairline, RoundedCornerShape(13.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 11.dp)
                    ) {
                        Text(
                            text = "返回列表",
                            color = ObsidianColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .weight(1.4f)
                            .clip(RoundedCornerShape(13.dp))
                            .background(
                                if (request.isPrivateDownload) ObsidianColors.AmberGradient
                                else ObsidianColors.PrimaryGradient
                            )
                            .clickable {
                                onConfirmDownload()
                                onDismiss()
                            }
                            .padding(vertical = 11.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (request.isPrivateDownload) "确认私密下载" else "确认下载此视频",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}
