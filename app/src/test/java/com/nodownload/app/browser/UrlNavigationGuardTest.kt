package com.nodownload.app.browser

import com.nodownload.app.download.m3u8.M3u8Parser
import com.nodownload.app.download.m3u8.M3u8Playlist
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.sniffer.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlNavigationGuardTest {

    @Test
    fun allowsStandardWebSchemesAndBlocksAppHijacks() {
        assertEquals(NavigationDecision.Allow, UrlNavigationGuard.evaluate("https://m.bilibili.com/video/BV123"))
        assertEquals(NavigationDecision.Allow, UrlNavigationGuard.evaluate("blob:https://example.com/uuid"))
        assertEquals(NavigationDecision.Allow, UrlNavigationGuard.evaluate("about:blank"))
        assertEquals(NavigationDecision.Block("bilibili"), UrlNavigationGuard.evaluate("bilibili://video/12345"))
        assertEquals(NavigationDecision.Block("weixin"), UrlNavigationGuard.evaluate("weixin://dl/chat"))
    }

    @Test
    fun extractsIntentBrowserFallbackUrl() {
        val intentUri =
            "intent://video/123#Intent;scheme=bilibili;package=tv.danmaku.bili;S.browser_fallback_url=https%3A%2F%2Fm.bilibili.com%2Fvideo%2FBV1xx;end"
        assertEquals(
            NavigationDecision.LoadFallbackUrl("https://m.bilibili.com/video/BV1xx"),
            UrlNavigationGuard.evaluate(intentUri)
        )

        val noFallback = "intent://open#Intent;scheme=app;package=com.foo.bar;end"
        assertEquals(NavigationDecision.Block("intent"), UrlNavigationGuard.evaluate(noFallback))
    }

    @Test
    fun detectsSameHostRouteChangesIgnoringFragment() {
        assertTrue(
            UrlNavigationGuard.isSamePageRoute(
                "https://example.com/watch?v=1#t=10",
                "https://example.com/watch?v=1#t=90"
            )
        )
        assertFalse(
            UrlNavigationGuard.isSamePageRoute(
                "https://example.com/watch?v=1",
                "https://example.com/watch?v=2"
            )
        )
        assertFalse(
            UrlNavigationGuard.isSamePageRoute(
                "https://example.com/video/ep1",
                "https://example.com/video/ep2"
            )
        )
    }

    @Test
    fun detectsLiveStreamM3u8WithoutEndList() {
        val liveM3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:100
            #EXTINF:6.0,
            seg100.ts
            #EXTINF:6.0,
            seg101.ts
        """.trimIndent()
        val live = M3u8Parser.parse("https://live.example.com/stream.m3u8", liveM3u8) as M3u8Playlist.Media
        assertTrue(live.isLiveStream)

        val vod = M3u8Parser.parse(
            "https://vod.example.com/movie.m3u8",
            "$liveM3u8\n#EXT-X-ENDLIST"
        ) as M3u8Playlist.Media
        assertFalse(vod.isLiveStream)
    }

    @Test
    fun prioritizesCurrentPageMediaAheadOfPreviousPageMedia() {
        val repo = MediaRepository()
        repo.setActiveTab("tab-1")
        repo.onMediaDetected(
            DetectedMedia(
                url = "https://cdn.example.com/ep1.mp4",
                type = MediaType.MP4,
                pageUrl = "https://example.com/ep1",
                pageTitle = "Episode 1",
                headers = emptyMap(),
                contentLength = 50_000_000L
            ),
            tabId = "tab-1"
        )
        repo.markExistingAsPreviousPage("tab-1")
        repo.onMediaDetected(
            DetectedMedia(
                url = "https://cdn.example.com/ep2.mp4",
                type = MediaType.MP4,
                pageUrl = "https://example.com/ep2",
                pageTitle = "Episode 2",
                headers = emptyMap(),
                contentLength = 10_000_000L
            ),
            tabId = "tab-1"
        )

        val items = repo.state.value.items
        assertEquals(2, items.size)
        assertEquals("Episode 2", items[0].pageTitle)
        assertFalse(items[0].fromPreviousPage)
        assertEquals("Episode 1", items[1].pageTitle)
        assertTrue(items[1].fromPreviousPage)
    }
}
