package com.nodownload.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpriteTileMathTest {

    @Test
    fun frameIndexForPosition_clampsAndMapsEvenly() {
        assertEquals(0, SpriteTileMath.frameIndexForPosition(0L, 100_000L, 24))
        assertEquals(23, SpriteTileMath.frameIndexForPosition(100_000L, 100_000L, 24))
        assertEquals(23, SpriteTileMath.frameIndexForPosition(150_000L, 100_000L, 24))
        assertEquals(11, SpriteTileMath.frameIndexForPosition(50_000L, 100_000L, 24))
    }

    @Test
    fun tileRectForIndex_mapsRowsAndColumnsCorrectly() {
        val first = SpriteTileMath.tileRectForIndex(0, cols = 4, tileWidth = 240, tileHeight = 135)
        assertEquals(TileRect(0, 0, 240, 135), first)

        val row1Col2 = SpriteTileMath.tileRectForIndex(6, cols = 4, tileWidth = 240, tileHeight = 135)
        assertEquals(TileRect(480, 135, 240, 135), row1Col2)

        val last = SpriteTileMath.tileRectForIndex(23, cols = 4, tileWidth = 240, tileHeight = 135)
        assertEquals(TileRect(720, 675, 240, 135), last)
    }

    @Test
    fun timestampForFrame_avoidsPureStartAndEndFadeFrames() {
        val t0 = SpriteTileMath.timestampForFrame(0, 24, 100_000L)
        val tLast = SpriteTileMath.timestampForFrame(23, 24, 100_000L)
        assertEquals(2_000L, t0)
        assertEquals(96_000L, tLast)
        assertTrue(tLast > t0)
    }
}
