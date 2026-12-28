package com.nodownload.app.sniffer

import com.nodownload.app.download.m3u8.M3u8Parser
import com.nodownload.app.download.m3u8.M3u8Playlist
import com.nodownload.app.download.m3u8.Variant
import java.net.URI
import java.util.UUID

enum class MediaType {
    MP4,
    M3U8,
    COMIC
}

data class DetectedMedia(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val type: MediaType,
    val pageUrl: String,
    val pageTitle: String,
    val headers: Map<String, String>,
    val contentLength: Long? = null,
    val rawM3u8Text: String? = null,
    val variants: List<Variant> = emptyList(),
    val referencedChildUrls: Set<String> = emptySet(),
    val segmentCount: Int? = null,
    val durationSec: Double? = null,
    val isAesEncrypted: Boolean = false,
    val isFmp4: Boolean = false,
    val isLiveStream: Boolean = false,
    val fromPreviousPage: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
) {
    val hasSeparatedAudioTracks: Boolean
        get() = variants.any { it.hasSeparateAudio }

    val displayTitle: String
        get() = pageTitle.ifBlank {
            runCatching {
                URI(url).path
                    ?.substringAfterLast('/')
                    ?.substringBeforeLast('.')
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull() ?: "未命名视频"
        }

    fun canonicalKey(): String = canonicalizeUrl(type, url)

    companion object {
        fun canonicalizeUrl(type: MediaType, url: String): String {
            return runCatching {
                val uri = URI(url)
                val host = uri.host?.lowercase().orEmpty()
                val path = uri.path.orEmpty()
                val hasExplicitExt = path.endsWith(".mp4", true) || path.endsWith(".m3u8", true)
                if (hasExplicitExt) "$type:$host$path" else "$type:$host$path?${uri.query.orEmpty()}"
            }.getOrElse { "$type:$url" }
        }

        fun enrich(raw: DetectedMedia): DetectedMedia {
            if (raw.type != MediaType.M3U8 || raw.rawM3u8Text.isNullOrBlank()) return raw
            return runCatching {
                when (val parsed = M3u8Parser.parse(raw.url, raw.rawM3u8Text)) {
                    is M3u8Playlist.Master -> raw.copy(
                        variants = parsed.variants,
                        referencedChildUrls = parsed.referencedChildUrls
                    )
                    is M3u8Playlist.Media -> raw.copy(
                        segmentCount = parsed.segments.size,
                        durationSec = parsed.totalDurationSec,
                        isAesEncrypted = parsed.hasAesEncryption,
                        isFmp4 = parsed.isFmp4,
                        isLiveStream = parsed.isLiveStream
                    )
                }
            }.getOrDefault(raw)
        }
    }
}
