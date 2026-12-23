package com.nodownload.app.download

import com.nodownload.app.download.m3u8.M3u8AdFilter
import com.nodownload.app.download.m3u8.M3u8Parser
import com.nodownload.app.download.m3u8.M3u8Playlist
import com.nodownload.app.download.m3u8.Segment
import com.nodownload.app.download.remux.AndroidMediaMuxerRemuxer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MediaAlgorithmFuzzTest {

    @Test
    fun trackPtsNormalizerGuaranteesStrictMonotonicityAcross100kAdversarialSamples() {
        val rng = Random(31415926L)

        // Targeted overflow & negative & discontinuity stress sequence
        val edgeNormalizer = AndroidMediaMuxerRemuxer.TrackPtsNormalizer(33_333L)
        val edgeSamples = listOf(
            Long.MIN_VALUE,
            -1_000_000L,
            0L,
            0L,
            33_333L,
            66_666L,
            10_000_000L,
            0L, // discontinuity jump back to 0
            33_333L,
            Long.MAX_VALUE / 4,
            0L, // huge backward jump without Long overflow
            100L,
            100L
        )
        var prev = -1L
        for (raw in edgeSamples) {
            val out = edgeNormalizer.normalize(raw)
            assertTrue("PTS must be non-negative: $out", out >= 0L)
            assertTrue("PTS must strictly increase: prev=$prev out=$out raw=$raw", out > prev)
            prev = out
        }

        // 500 randomized sequences x 200 samples = 100,000 samples
        repeat(500) {
            val norm = AndroidMediaMuxerRemuxer.TrackPtsNormalizer(
                defaultStepUs = if (rng.nextBoolean()) 33_333L else 21_333L
            )
            var lastOut = -1L
            var curRaw = rng.nextLong(0L, 5_000_000L)
            repeat(200) {
                curRaw = when (rng.nextInt(10)) {
                    0 -> 0L // discontinuity reset
                    1 -> rng.nextLong(-50_000L, 50_000L) // negative / jitter
                    2 -> curRaw // duplicate PTS
                    3 -> (curRaw - rng.nextLong(600_000L, 5_000_000L)).coerceAtLeast(0L) // backward jump
                    else -> curRaw + rng.nextLong(1_000L, 100_000L)
                }
                val out = norm.normalize(curRaw)
                assertTrue("Negative PTS output: $out", out >= 0L)
                assertTrue("Non-monotonic PTS: prev=$lastOut out=$out", out > lastOut)
                lastOut = out
            }
        }
    }

    @Test
    fun trackPtsNormalizerPreservesVideoBFrameReorderingAndHandlesDiscontinuity() {
        val videoNorm = AndroidMediaMuxerRemuxer.TrackPtsNormalizer(
            defaultStepUs = 40_000L,
            allowBFrameReordering = true
        )
        // Two 25fps B-frame GOPs followed by an #EXT-X-DISCONTINUITY reset back to 0
        val inputPts = listOf(
            0L, 120_000L, 40_000L, 80_000L,
            240_000L, 160_000L, 200_000L,
            // Discontinuity jump back to 0 (> 0.5s after a 1s clip)
            1_000_000L, 1_120_000L, 1_040_000L, 1_080_000L,
            0L, 120_000L, 40_000L, 80_000L
        )
        val out = inputPts.map { videoNorm.normalize(it) }
        // First GOP must keep exact B-frame presentation timestamps (not clamped to 120_001 / 120_002!)
        assertEquals(listOf(0L, 120_000L, 40_000L, 80_000L, 240_000L, 160_000L, 200_000L), out.subList(0, 7))
        // After discontinuity (maxOutPts was 1_120_000, step 40_000 -> shifted base 1_160_000)
        assertEquals(listOf(1_160_000L, 1_280_000L, 1_200_000L, 1_240_000L), out.subList(11, 15))
    }

    @Test
    fun m3u8ParserAndAdFilterPreserveInvariantsAcross300FuzzedPlaylists() {
        val rng = Random(27182818L)
        val tokens = listOf(
            "#EXTM3U",
            "#EXT-X-VERSION:3",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-ENDLIST",
            "#EXT-X-MEDIA-SEQUENCE:abc",
            "#EXT-X-MEDIA-SEQUENCE:42",
            "#EXTINF:4.5,",
            "#EXTINF:nan,",
            "#EXTINF:-10,",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x01",
            "#EXT-X-KEY:METHOD=NONE",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=1280x720,AUDIO=\"a1\"",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a1\",NAME=\"zh\",URI=\"audio.m3u8\",DEFAULT=YES",
            "seg_001.ts",
            "https://ad.example.com/ad1.ts",
            "https://cdn.example.com/main1.ts",
            "   ",
            "%%invalid::uri//bad",
            "#CORRUPT::::"
        )

        // 150 random malformed M3U8 text payloads -> must never throw uncaught exception
        repeat(150) {
            val lineCount = rng.nextInt(0, 30)
            val body = (0 until lineCount).joinToString("\n") { tokens[rng.nextInt(tokens.size)] }
            val parsed = M3u8Parser.parse("https://cdn.example.com/live/index.m3u8", body)
            if (parsed is M3u8Playlist.Media) {
                val filtered = M3u8AdFilter.filterDiscontinuityAds(parsed)
                assertEquals(
                    parsed.segments.size,
                    filtered.playlist.segments.size + filtered.removedSegmentCount
                )
                assertTrue(filtered.removedSegmentCount >= 0)
                if (parsed.segments.isNotEmpty()) {
                    assertTrue(filtered.playlist.segments.isNotEmpty())
                }
            }
        }

        // 150 random multi-discontinuity playlists -> conservation & non-empty invariant
        val hosts = listOf("cdn-main.example.com", "ad-insert.example.net", "sponsor.example.org")
        repeat(150) {
            val segCount = rng.nextInt(1, 60)
            var discGroup = 0
            val segments = (0 until segCount).map { i ->
                if (i > 0 && rng.nextInt(8) == 0) discGroup++
                val host = hosts[rng.nextInt(hosts.size)]
                Segment(
                    index = i,
                    sequence = i.toLong(),
                    url = "https://$host/video/seg_$i.ts",
                    durationSec = rng.nextDouble(0.5, 10.0),
                    key = null,
                    discontinuityGroup = discGroup
                )
            }
            val playlist = M3u8Playlist.Media(segments = segments)
            val filtered = M3u8AdFilter.filterDiscontinuityAds(playlist)
            assertEquals(segments.size, filtered.playlist.segments.size + filtered.removedSegmentCount)
            assertTrue(filtered.removedSegmentCount >= 0)
            assertTrue(filtered.playlist.segments.isNotEmpty())
            // Output segment indices must be strictly normalized 0..N-1
            filtered.playlist.segments.forEachIndexed { idx, seg ->
                assertEquals(idx, seg.index)
            }
        }
    }
}
