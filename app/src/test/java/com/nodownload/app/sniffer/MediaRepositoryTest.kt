package com.nodownload.app.sniffer

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaRepositoryTest {

    @Test
    fun onMediaDetected_deduplicatesByCanonicalPathAndMergesRicherMetadata() {
        val repo = MediaRepository()
        val first = DetectedMedia(
            url = "https://cdn.example.com/video/movie.mp4?token=aaa",
            type = MediaType.MP4,
            pageUrl = "https://example.com/watch",
            pageTitle = "演示视频",
            headers = mapOf("Referer" to "https://example.com/watch"),
            contentLength = null
        )
        val second = DetectedMedia(
            url = "https://cdn.example.com/video/movie.mp4?token=bbb",
            type = MediaType.MP4,
            pageUrl = "https://example.com/watch",
            pageTitle = "演示视频",
            headers = mapOf(
                "Referer" to "https://example.com/watch",
                "Cookie" to "sid=123"
            ),
            contentLength = 52_428_800L
        )

        repo.onMediaDetected(first)
        repo.onMediaDetected(second)

        val items = repo.state.value.items
        assertEquals(1, items.size)
        assertEquals(52_428_800L, items[0].contentLength)
        assertEquals("sid=123", items[0].headers["Cookie"])
    }

    @Test
    fun recordFilteredClip_andClearForNewPage() {
        val repo = MediaRepository()
        repo.recordFilteredClip()
        repo.recordFilteredClip()
        assertEquals(2, repo.state.value.filteredAdCount)

        repo.clearForNewPage()
        assertEquals(0, repo.state.value.filteredAdCount)
        assertEquals(0, repo.state.value.items.size)
    }

    @Test
    fun masterPlaylist_collapsesOwnedChildVideoAndAudioPlaylists() {
        val repo = MediaRepository()
        val masterRaw = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a1",NAME="Audio",DEFAULT=YES,URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,AUDIO="a1"
            video720.m3u8
        """.trimIndent()

        val childBefore = DetectedMedia.enrich(
            DetectedMedia(
                url = "https://hls.ted.com/1253/video720.m3u8?token=1",
                type = MediaType.M3U8,
                pageUrl = "https://www.ted.com/talks/demo",
                pageTitle = "TED Talk",
                headers = emptyMap(),
                rawM3u8Text = "#EXTM3U\n#EXTINF:4.0,\nseg0.ts"
            )
        )
        val master = DetectedMedia.enrich(
            DetectedMedia(
                url = "https://hls.ted.com/1253/manifest.m3u8?token=1",
                type = MediaType.M3U8,
                pageUrl = "https://www.ted.com/talks/demo",
                pageTitle = "TED Talk",
                headers = emptyMap(),
                rawM3u8Text = masterRaw
            )
        )
        val audioAfter = DetectedMedia.enrich(
            DetectedMedia(
                url = "https://hls.ted.com/1253/audio.m3u8?token=2",
                type = MediaType.M3U8,
                pageUrl = "https://www.ted.com/talks/demo",
                pageTitle = "TED Talk",
                headers = emptyMap(),
                rawM3u8Text = "#EXTM3U\n#EXTINF:4.0,\naseg0.ts"
            )
        )

        repo.onMediaDetected(childBefore)
        repo.onMediaDetected(master)
        repo.onMediaDetected(audioAfter)

        assertEquals(1, repo.state.value.items.size)
        assertEquals(master.url, repo.state.value.items.first().url)
    }

    @Test
    fun perTabIsolation_preservesSniffedMediaAcrossTabSwitches() {
        val repo = MediaRepository()
        repo.setActiveTab("tab-ted")
        repo.onMediaDetected(
            DetectedMedia(
                url = "https://hls.ted.com/1999/manifest.m3u8",
                type = MediaType.M3U8,
                pageUrl = "https://www.ted.com/talks/demo",
                pageTitle = "TED",
                headers = emptyMap()
            )
        )

        repo.setActiveTab("tab-bili")
        assertEquals(0, repo.state.value.items.size)
        repo.onMediaDetected(
            DetectedMedia(
                url = "https://cdn.bilivideo.com/video.mp4",
                type = MediaType.MP4,
                pageUrl = "https://m.bilibili.com/video/1",
                pageTitle = "Bili",
                headers = emptyMap()
            )
        )

        assertEquals(1, repo.tabSniffedCounts.value["tab-ted"])
        assertEquals(1, repo.tabSniffedCounts.value["tab-bili"])

        // Switching back restores TED sniffed items
        repo.setActiveTab("tab-ted")
        assertEquals(1, repo.state.value.items.size)
        assertEquals("TED", repo.state.value.items.first().pageTitle)

        repo.removeTab("tab-bili")
        assertEquals(null, repo.tabSniffedCounts.value["tab-bili"])
    }
}
