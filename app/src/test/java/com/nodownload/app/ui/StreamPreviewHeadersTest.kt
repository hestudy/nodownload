package com.nodownload.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StreamPreviewHeadersTest {

    @Test
    fun stripsHopByHopAndRangeHeadersWhilePreservingAuthHeaders() {
        val raw = mapOf(
            "User-Agent" to "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0",
            "Referer" to "https://video.example.com/watch/123",
            "Origin" to "https://video.example.com",
            "Cookie" to "session=abc123; token=xyz",
            "Authorization" to "Bearer secret",
            "Host" to "origin-a.example.com",
            "Range" to "bytes=0-65535",
            "Accept-Encoding" to "gzip, deflate, br",
            "Content-Length" to "0",
            ":authority" to "origin-a.example.com"
        )

        val sanitized = StreamPreviewHeaders.sanitize(raw)
        assertEquals(
            "Mozilla/5.0 (Android 14; Mobile; rv:133.0) Gecko/133.0 Firefox/133.0",
            sanitized.userAgent
        )
        assertEquals("https://video.example.com/watch/123", sanitized.requestHeaders["Referer"])
        assertEquals("https://video.example.com", sanitized.requestHeaders["Origin"])
        assertEquals("session=abc123; token=xyz", sanitized.requestHeaders["Cookie"])
        assertEquals("Bearer secret", sanitized.requestHeaders["Authorization"])
        assertFalse(sanitized.requestHeaders.containsKey("Host"))
        assertFalse(sanitized.requestHeaders.containsKey("Range"))
        assertFalse(sanitized.requestHeaders.containsKey("Accept-Encoding"))
        assertFalse(sanitized.requestHeaders.containsKey("User-Agent"))
        assertFalse(sanitized.requestHeaders.containsKey(":authority"))
    }
}
