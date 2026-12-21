package com.nodownload.app.download.m3u8

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3u8ParserTest {

    @Test
    fun parseMasterPlaylist_sortsByBandwidthAndResolvesRelativeUrls() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=854x480
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=5200000,RESOLUTION=1920x1080
            high/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2600000,RESOLUTION=1280x720
            https://cdn.other.com/mid/index.m3u8
        """.trimIndent()

        val result = M3u8Parser.parse("https://example.com/videos/master.m3u8", master)
        assertTrue(result is M3u8Playlist.Master)
        val variants = (result as M3u8Playlist.Master).variants
        assertEquals(3, variants.size)
        assertEquals("1080P", variants[0].displayQuality)
        assertEquals("https://example.com/videos/high/index.m3u8", variants[0].url)
        assertEquals("720P", variants[1].displayQuality)
        assertEquals("https://cdn.other.com/mid/index.m3u8", variants[1].url)
        assertEquals("480P", variants[2].displayQuality)
    }

    @Test
    fun parseMediaPlaylist_handlesAes128KeyResetAndFmp4Map() {
        val media = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MEDIA-SEQUENCE:100
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="keys/k1.key",IV=0x00000000000000000000000000000001
            #EXTINF:6.0,
            seg0.m4s
            #EXT-X-KEY:METHOD=NONE
            #EXTINF:5.5,
            seg1.m4s
        """.trimIndent()

        val result = M3u8Parser.parse("https://cdn.example.com/hls/play.m3u8", media)
        assertTrue(result is M3u8Playlist.Media)
        val playlist = result as M3u8Playlist.Media
        assertTrue(playlist.isFmp4)
        assertEquals("https://cdn.example.com/hls/init.mp4", playlist.initMapUrl)
        assertEquals(2, playlist.segments.size)

        assertEquals(100L, playlist.segments[0].sequence)
        assertEquals("https://cdn.example.com/hls/keys/k1.key", playlist.segments[0].key?.uri)
        assertEquals("0x00000000000000000000000000000001", playlist.segments[0].key?.ivHex)

        assertEquals(101L, playlist.segments[1].sequence)
        assertNull(playlist.segments[1].key)
        assertEquals(11.5, playlist.totalDurationSec, 0.001)
    }

    @Test
    fun parseMediaPlaylist_standardTsWithoutEncryption() {
        val media = """
            #EXTM3U
            #EXTINF:4.0,
            001.ts
            #EXTINF:4.0,
            002.ts
        """.trimIndent()

        val playlist = M3u8Parser.parse("https://example.com/a/b.m3u8", media) as M3u8Playlist.Media
        assertFalse(playlist.isFmp4)
        assertFalse(playlist.hasAesEncryption)
        assertEquals(2, playlist.segments.size)
        assertEquals("https://example.com/a/001.ts", playlist.segments[0].url)
    }

    @Test
    fun parseMasterPlaylist_attachesSeparatedAudioGroupAndTracksChildUrls() {
        val tedStyleMaster = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aac",NAME="English",LANGUAGE="en",DEFAULT=YES,AUTOSELECT=YES,URI="index-f8-a1.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aac",NAME="Alt",LANGUAGE="es",DEFAULT=NO,URI="index-f9-a2.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720,AUDIO="audio-aac"
            index-f6-v1.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=650000,RESOLUTION=640x360,AUDIO="audio-aac"
            index-f2-v1.m3u8
        """.trimIndent()

        val master = M3u8Parser.parse("https://hls.ted.com/project_masters/1253/manifest.m3u8", tedStyleMaster)
            as M3u8Playlist.Master

        assertEquals(2, master.variants.size)
        assertTrue(master.variants[0].hasSeparateAudio)
        assertEquals(
            "https://hls.ted.com/project_masters/1253/index-f8-a1.m3u8",
            master.variants[0].audioUrl
        )
        assertEquals(
            "https://hls.ted.com/project_masters/1253/index-f8-a1.m3u8",
            master.variants[1].audioUrl
        )
        assertTrue(master.referencedChildUrls.contains("https://hls.ted.com/project_masters/1253/index-f6-v1.m3u8"))
        assertTrue(master.referencedChildUrls.contains("https://hls.ted.com/project_masters/1253/index-f8-a1.m3u8"))
    }
}
