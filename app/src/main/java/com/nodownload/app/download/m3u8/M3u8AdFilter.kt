package com.nodownload.app.download.m3u8

import java.net.URI

data class AdFilterResult(
    val playlist: M3u8Playlist.Media,
    val removedSegmentCount: Int
)

/**
 * Filters mid-roll ad splices delimited by #EXT-X-DISCONTINUITY while preserving
 * legitimate multi-part streams (such as TED intro bumpers on the same host).
 */
object M3u8AdFilter {
    private val AD_PATH_REGEX = Regex("""/(ad|ads|adv|advert|promo|commercial|sponsor)(/|[._-])""", RegexOption.IGNORE_CASE)

    fun filterDiscontinuityAds(playlist: M3u8Playlist.Media): AdFilterResult {
        val groups = playlist.segments.groupBy { it.discontinuityGroup }
        if (groups.size < 2) {
            return AdFilterResult(playlist, 0)
        }

        val totalDuration = playlist.segments.sumOf { it.durationSec }.coerceAtLeast(1.0)
        val durationByHost = playlist.segments
            .groupBy { hostOf(it.url).orEmpty() }
            .mapValues { (_, segs) -> segs.sumOf { it.durationSec } }
        val dominantHostEntry = durationByHost.maxByOrNull { it.value }
        val dominantHost = dominantHostEntry?.key?.takeIf { it.isNotBlank() }
        val dominantHostRatio = (dominantHostEntry?.value ?: 0.0) / totalDuration

        val adGroupIds = groups.entries
            .filter { (_, segs) ->
                val groupDur = segs.sumOf { it.durationSec }
                val hasExplicitAdPath = segs.any { AD_PATH_REGEX.containsMatchIn(it.url) }
                val onForeignHost = dominantHost != null &&
                    dominantHostRatio >= 0.65 &&
                    segs.all { hostOf(it.url) != null && hostOf(it.url) != dominantHost }

                hasExplicitAdPath || (groups.size >= 3 && onForeignHost && groupDur <= 45.0)
            }
            .map { it.key }
            .toSet()

        if (adGroupIds.isEmpty()) {
            return AdFilterResult(playlist, 0)
        }

        val kept = playlist.segments
            .filterNot { it.discontinuityGroup in adGroupIds }
            .mapIndexed { newIdx, seg -> seg.copy(index = newIdx) }

        val removed = playlist.segments.size - kept.size
        return if (kept.isNotEmpty() && removed > 0) {
            AdFilterResult(
                playlist = playlist.copy(
                    segments = kept,
                    totalDurationSec = kept.sumOf { it.durationSec }
                ),
                removedSegmentCount = removed
            )
        } else {
            AdFilterResult(playlist, 0)
        }
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url).host?.lowercase() }.getOrNull()
}
