package com.nodownload.app.download.m3u8

sealed interface M3u8Playlist {
    data class Master(
        val variants: List<Variant>,
        val audioRenditions: List<AudioRendition> = emptyList()
    ) : M3u8Playlist {
        val referencedChildUrls: Set<String>
            get() = buildSet {
                variants.forEach { v ->
                    add(v.url)
                    v.audioUrl?.let(::add)
                }
                audioRenditions.forEach { add(it.url) }
            }
    }

    data class Media(
        val segments: List<Segment>,
        val initMapUrl: String? = null,
        val totalDurationSec: Double = segments.sumOf { it.durationSec },
        val isLiveStream: Boolean = false
    ) : M3u8Playlist {
        val isFmp4: Boolean get() = initMapUrl != null
        val hasAesEncryption: Boolean get() = segments.any { it.key != null }
    }
}

data class AudioRendition(
    val groupId: String,
    val name: String,
    val language: String?,
    val url: String,
    val isDefault: Boolean,
    val isAutoSelect: Boolean
)

data class Variant(
    val url: String,
    val bandwidth: Long,
    val resolution: String?,
    val name: String? = null,
    val audioGroupId: String? = null,
    val audioUrl: String? = null
) {
    val hasSeparateAudio: Boolean get() = !audioUrl.isNullOrBlank()

    val displayQuality: String
        get() {
            val height = resolution?.substringAfter("x", "")?.toIntOrNull()
            return when {
                height != null && height >= 2160 -> "4K"
                height != null && height >= 1440 -> "1440P"
                height != null && height >= 1080 -> "1080P"
                height != null && height >= 720 -> "720P"
                height != null && height >= 480 -> "480P"
                height != null && height > 0 -> "${height}P"
                bandwidth > 0 -> "${(bandwidth / 1000)}K"
                else -> "默认"
            }
        }
}

data class KeyInfo(
    val method: String,
    val uri: String,
    val ivHex: String?
)

data class Segment(
    val index: Int,
    val sequence: Long,
    val url: String,
    val durationSec: Double,
    val key: KeyInfo?,
    val discontinuityGroup: Int = 0
)
