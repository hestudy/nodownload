package com.nodownload.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConcurrencyAdvisorTest {

    @Test
    fun flagshipDeviceOnFastWifi_recommendsHighConcurrency() {
        val rec = ConcurrencyAdvisor.recommend(
            EnvironmentSnapshot(
                cpuCores = 8,
                totalRamGb = 12.0,
                isLowRamDevice = false,
                isPowerSaveMode = false,
                networkTier = NetworkTier.WIFI_FAST,
                isMetered = false,
                downstreamMbps = 180
            )
        )
        assertEquals(10, rec.m3u8Concurrency)
        assertEquals(6, rec.mp4Threads)
    }

    @Test
    fun cellularNetwork_recommendsConservativeConcurrency() {
        val rec = ConcurrencyAdvisor.recommend(
            EnvironmentSnapshot(
                cpuCores = 8,
                totalRamGb = 8.0,
                isLowRamDevice = false,
                isPowerSaveMode = false,
                networkTier = NetworkTier.CELLULAR,
                isMetered = true,
                downstreamMbps = 35
            )
        )
        assertEquals(4, rec.m3u8Concurrency)
        assertEquals(3, rec.mp4Threads)
    }

    @Test
    fun powerSaveMode_halvesConcurrencyToPreserveBattery() {
        val rec = ConcurrencyAdvisor.recommend(
            EnvironmentSnapshot(
                cpuCores = 8,
                totalRamGb = 8.0,
                isLowRamDevice = false,
                isPowerSaveMode = true,
                networkTier = NetworkTier.WIFI_FAST,
                isMetered = false,
                downstreamMbps = 120
            )
        )
        assertTrue(rec.m3u8Concurrency <= 5)
        assertTrue(rec.mp4Threads <= 3)
        assertTrue(rec.reason.contains("省电模式"))
    }
}
