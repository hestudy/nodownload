package com.nodownload.app.download.m3u8

import org.junit.Assert.assertEquals
import org.junit.Test

class M3u8AdFilterTest {

    @Test
    fun stripsMidRollAdSplice_andPreservesMainSegments() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:0
            #EXTINF:6.0,
            https://cdn.main.example/vod/seg0.ts
            #EXTINF:6.0,
            https://cdn.main.example/vod/seg1.ts
            #EXTINF:6.0,
            https://cdn.main.example/vod/seg2.ts
            #EXTINF:6.0,
            https://cdn.main.example/vod/seg3.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:5.0,
            https://cdn.main.example/ads/promo_01.ts
            #EXTINF:5.0,
            https://cdn.main.example/ads/promo_02.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://cdn.main.example/vod/seg4.ts
            #EXTINF:6.0,
            https://cdn.main.example/vod/seg5.ts
        """.trimIndent()

        val parsed = M3u8Parser.parse("https://cdn.main.example/vod/index.m3u8", m3u8) as M3u8Playlist.Media
        val filtered = M3u8AdFilter.filterDiscontinuityAds(parsed)

        assertEquals(2, filtered.removedSegmentCount)
        assertEquals(6, filtered.playlist.segments.size)
        assertEquals("https://cdn.main.example/vod/seg4.ts", filtered.playlist.segments[4].url)
    }

    @Test
    fun preservesTedStyleSameHostIntroBumper() {
        val m3u8 = """
            #EXTM3U
            #EXTINF:3.5,
            https://pu.tedcdn.com/consus/videos/9294/segment-1.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://pu.tedcdn.com/consus/videos/1253/segment-1.ts
            #EXTINF:6.0,
            https://pu.tedcdn.com/consus/videos/1253/segment-2.ts
            #EXTINF:6.0,
            https://pu.tedcdn.com/consus/videos/1253/segment-3.ts
        """.trimIndent()

        val parsed = M3u8Parser.parse("https://hls.ted.com/manifest.m3u8", m3u8) as M3u8Playlist.Media
        val filtered = M3u8AdFilter.filterDiscontinuityAds(parsed)

        assertEquals(0, filtered.removedSegmentCount)
        assertEquals(4, filtered.playlist.segments.size)
    }
}
