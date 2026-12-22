package com.nodownload.app.download.m3u8

import java.net.URI

object M3u8Parser {
    private val ATTR_REGEX = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")

    fun parse(baseUrl: String, content: String): M3u8Playlist {
        val baseUri = URI(baseUrl)
        val lines = content
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        // 1. Master Playlist (multi-bitrate / multi-resolution + optional separated AUDIO groups)
        if (lines.any { it.startsWith("#EXT-X-STREAM-INF:") }) {
            val audioRenditions = mutableListOf<AudioRendition>()
            for (line in lines) {
                if (line.startsWith("#EXT-X-MEDIA:")) {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    val type = attrs["TYPE"]?.uppercase()
                    val groupId = attrs["GROUP-ID"]
                    val uri = attrs["URI"]
                    if (type == "AUDIO" && !groupId.isNullOrBlank() && !uri.isNullOrBlank()) {
                        audioRenditions += AudioRendition(
                            groupId = groupId,
                            name = attrs["NAME"] ?: "Audio",
                            language = attrs["LANGUAGE"],
                            url = resolveUrl(baseUri, uri),
                            isDefault = attrs["DEFAULT"].equals("YES", true),
                            isAutoSelect = attrs["AUTOSELECT"].equals("YES", true)
                        )
                    }
                }
            }

            // Pick best audio rendition per GROUP-ID (DEFAULT > AUTOSELECT > first)
            val bestAudioByGroup: Map<String, AudioRendition> = audioRenditions
                .groupBy { it.groupId }
                .mapValues { (_, list) ->
                    list.firstOrNull { it.isDefault }
                        ?: list.firstOrNull { it.isAutoSelect }
                        ?: list.first()
                }
            val fallbackAudioUrl = audioRenditions.firstOrNull { it.isDefault }?.url
                ?: audioRenditions.firstOrNull()?.url

            val variants = mutableListOf<Variant>()
            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    var nextIndex = i + 1
                    while (nextIndex < lines.size && lines[nextIndex].startsWith("#")) {
                        nextIndex++
                    }
                    val nextUrl = lines.getOrNull(nextIndex)
                    if (!nextUrl.isNullOrBlank()) {
                        val audioGroup = attrs["AUDIO"]
                        val matchedAudioUrl = when {
                            !audioGroup.isNullOrBlank() -> bestAudioByGroup[audioGroup]?.url
                            else -> null
                        } ?: if (audioGroup != null) fallbackAudioUrl else null

                        variants += Variant(
                            url = resolveUrl(baseUri, nextUrl),
                            bandwidth = attrs["BANDWIDTH"]?.toLongOrNull() ?: 0L,
                            resolution = attrs["RESOLUTION"],
                            name = attrs["NAME"],
                            audioGroupId = audioGroup,
                            audioUrl = matchedAudioUrl
                        )
                        i = nextIndex
                    }
                }
                i++
            }
            return M3u8Playlist.Master(
                variants = variants
                    .distinctBy { it.url }
                    .sortedByDescending { it.bandwidth },
                audioRenditions = audioRenditions
            )
        }

        // 2. Media Playlist
        var mediaSequence = 0L
        var discontinuityGroup = 0
        var currentKey: KeyInfo? = null
        var initMapUrl: String? = null
        var pendingDuration = 0.0
        var hasEndList = false
        val segments = mutableListOf<Segment>()

        for (line in lines) {
            when {
                line == "#EXT-X-ENDLIST" || line.equals("#EXT-X-PLAYLIST-TYPE:VOD", ignoreCase = true) -> {
                    hasEndList = true
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                }
                line == "#EXT-X-DISCONTINUITY" -> {
                    if (segments.isNotEmpty()) {
                        discontinuityGroup++
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uri = parseAttributes(line.substringAfter(":"))["URI"]
                    if (!uri.isNullOrBlank()) {
                        initMapUrl = resolveUrl(baseUri, uri)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    val method = attrs["METHOD"]?.uppercase() ?: "NONE"
                    currentKey = if (method == "AES-128" && !attrs["URI"].isNullOrBlank()) {
                        KeyInfo(
                            method = method,
                            uri = resolveUrl(baseUri, attrs["URI"]!!),
                            ivHex = attrs["IV"]
                        )
                    } else {
                        null
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    pendingDuration = line
                        .substringAfter(":")
                        .substringBefore(",")
                        .trim()
                        .toDoubleOrNull() ?: 0.0
                }
                !line.startsWith("#") -> {
                    val idx = segments.size
                    segments += Segment(
                        index = idx,
                        sequence = mediaSequence + idx,
                        url = resolveUrl(baseUri, line),
                        durationSec = pendingDuration,
                        key = currentKey,
                        discontinuityGroup = discontinuityGroup
                    )
                    pendingDuration = 0.0
                }
            }
        }

        return M3u8Playlist.Media(
            segments = segments,
            initMapUrl = initMapUrl,
            isLiveStream = segments.isNotEmpty() && !hasEndList
        )
    }

    private fun resolveUrl(baseUri: URI, raw: String): String {
        return runCatching { baseUri.resolve(raw.trim()).toString() }.getOrElse { raw.trim() }
    }

    internal fun parseAttributes(raw: String): Map<String, String> =
        ATTR_REGEX.findAll(raw).associate { match ->
            val key = match.groupValues[1]
            val value = match.groupValues[3].ifEmpty { match.groupValues[4] }
            key to value.trim()
        }
}
