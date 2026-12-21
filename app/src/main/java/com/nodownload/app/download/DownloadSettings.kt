package com.nodownload.app.download

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

enum class NetworkTier(val displayName: String) {
    WIFI_FAST("高速 Wi-Fi"),
    WIFI_STANDARD("Wi-Fi"),
    CELLULAR("蜂窝移动网络"),
    OFFLINE("未联网")
}

data class EnvironmentSnapshot(
    val cpuCores: Int,
    val totalRamGb: Double,
    val isLowRamDevice: Boolean,
    val isPowerSaveMode: Boolean,
    val networkTier: NetworkTier,
    val isMetered: Boolean,
    val downstreamMbps: Int
)

data class ConcurrencyRecommendation(
    val m3u8Concurrency: Int,
    val mp4Threads: Int,
    val headline: String,
    val reason: String,
    val snapshot: EnvironmentSnapshot
)

data class DownloadSettings(
    val autoRecommend: Boolean = true,
    val customM3u8Concurrency: Int = 6,
    val customMp4Threads: Int = 4
)

object ConcurrencyAdvisor {

    fun inspectEnvironment(context: Context): EnvironmentSnapshot {
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamGb = if (memInfo.totalMem > 0L) {
            memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        } else 4.0
        val isLowRam = am?.isLowRamDevice ?: false

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isPowerSave = pm?.isPowerSaveMode ?: false

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val downstreamMbps = ((caps?.linkDownstreamBandwidthKbps ?: 0) / 1000).coerceAtLeast(0)
        val isMetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false

        val tier = when {
            caps == null -> NetworkTier.OFFLINE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                if (downstreamMbps >= 50) NetworkTier.WIFI_FAST else NetworkTier.WIFI_STANDARD
            }
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTier.CELLULAR
            else -> NetworkTier.WIFI_STANDARD
        }

        return EnvironmentSnapshot(
            cpuCores = cpuCores,
            totalRamGb = totalRamGb,
            isLowRamDevice = isLowRam,
            isPowerSaveMode = isPowerSave,
            networkTier = tier,
            isMetered = isMetered,
            downstreamMbps = downstreamMbps
        )
    }

    /**
     * Pure scoring function (easy to unit test) balancing network throughput,
     * CDN anti-throttle limits, CPU threads, RAM, and battery saver state.
     */
    fun recommend(snapshot: EnvironmentSnapshot): ConcurrencyRecommendation {
        // 1. Hardware score (0..3)
        val hwTier = when {
            snapshot.isLowRamDevice || snapshot.totalRamGb < 3.0 || snapshot.cpuCores <= 2 -> 0
            snapshot.cpuCores >= 8 && snapshot.totalRamGb >= 7.0 -> 3
            snapshot.cpuCores >= 6 && snapshot.totalRamGb >= 4.0 -> 2
            else -> 1
        }

        // 2. Base concurrency from network + hardware matrix
        var m3u8 = when (snapshot.networkTier) {
            NetworkTier.WIFI_FAST -> when (hwTier) {
                3 -> 10
                2 -> 8
                1 -> 6
                else -> 4
            }
            NetworkTier.WIFI_STANDARD -> when (hwTier) {
                3 -> 8
                2 -> 6
                1 -> 5
                else -> 3
            }
            NetworkTier.CELLULAR -> when (hwTier) {
                3, 2 -> 4
                else -> 3
            }
            NetworkTier.OFFLINE -> 4
        }

        var mp4 = when (snapshot.networkTier) {
            NetworkTier.WIFI_FAST -> if (hwTier >= 2) 6 else 4
            NetworkTier.WIFI_STANDARD -> if (hwTier >= 2) 4 else 3
            NetworkTier.CELLULAR -> 3
            NetworkTier.OFFLINE -> 2
        }

        // 3. Apply power-saving / metered throttling guards
        if (snapshot.isPowerSaveMode) {
            m3u8 = (m3u8 / 2).coerceAtLeast(2)
            mp4 = (mp4 / 2).coerceAtLeast(2)
        } else if (snapshot.isMetered && snapshot.networkTier != NetworkTier.CELLULAR) {
            m3u8 = m3u8.coerceAtMost(5)
            mp4 = mp4.coerceAtMost(4)
        }

        m3u8 = m3u8.coerceIn(1, 12)
        mp4 = mp4.coerceIn(1, 8)

        val ramText = String.format(Locale.US, "%.1f GB", snapshot.totalRamGb)
        val bwText = if (snapshot.downstreamMbps > 0) " · 约 ${snapshot.downstreamMbps} Mbps" else ""
        val headline = "推荐 M3U8 $m3u8 协程 / MP4 $mp4 线程"
        val reason = buildString {
            append("${snapshot.networkTier.displayName}$bwText")
            append(" · ${snapshot.cpuCores} 核 CPU · $ramText 内存")
            if (snapshot.isPowerSaveMode) append(" · 省电模式已降频保续航")
            else if (snapshot.isLowRamDevice) append(" · 轻内存设备保守并发")
            else if (snapshot.networkTier == NetworkTier.CELLULAR) append(" · 移动网络控制并发防断流")
            else append(" · 兼顾吞吐与防 CDN 限流")
        }

        return ConcurrencyRecommendation(
            m3u8Concurrency = m3u8,
            mp4Threads = mp4,
            headline = headline,
            reason = reason,
            snapshot = snapshot
        )
    }
}

class DownloadSettingsStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("nodownload_settings", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<DownloadSettings> = _settings.asStateFlow()

    private val _recommendation = MutableStateFlow(computeRecommendation())
    val recommendation: StateFlow<ConcurrencyRecommendation> = _recommendation.asStateFlow()

    fun refreshRecommendation(): ConcurrencyRecommendation {
        val next = computeRecommendation()
        _recommendation.value = next
        return next
    }

    fun effectiveM3u8Concurrency(): Int {
        val s = _settings.value
        return if (s.autoRecommend) {
            refreshRecommendation().m3u8Concurrency
        } else {
            s.customM3u8Concurrency.coerceIn(1, 12)
        }
    }

    fun effectiveMp4Threads(): Int {
        val s = _settings.value
        return if (s.autoRecommend) {
            refreshRecommendation().mp4Threads
        } else {
            s.customMp4Threads.coerceIn(1, 8)
        }
    }

    fun setAutoRecommend(enabled: Boolean) {
        if (enabled) refreshRecommendation()
        update { it.copy(autoRecommend = enabled) }
    }

    fun setCustomM3u8Concurrency(value: Int) {
        update { it.copy(autoRecommend = false, customM3u8Concurrency = value.coerceIn(1, 12)) }
    }

    fun setCustomMp4Threads(value: Int) {
        update { it.copy(autoRecommend = false, customMp4Threads = value.coerceIn(1, 8)) }
    }

    fun applyRecommendedToCustom() {
        val rec = refreshRecommendation()
        update {
            it.copy(
                autoRecommend = true,
                customM3u8Concurrency = rec.m3u8Concurrency,
                customMp4Threads = rec.mp4Threads
            )
        }
    }

    private fun computeRecommendation(): ConcurrencyRecommendation =
        ConcurrencyAdvisor.recommend(ConcurrencyAdvisor.inspectEnvironment(context))

    private fun update(transform: (DownloadSettings) -> DownloadSettings) {
        _settings.update { cur ->
            val next = transform(cur)
            prefs.edit()
                .putBoolean(KEY_AUTO, next.autoRecommend)
                .putInt(KEY_M3U8, next.customM3u8Concurrency)
                .putInt(KEY_MP4, next.customMp4Threads)
                .apply()
            next
        }
    }

    private fun load(): DownloadSettings = DownloadSettings(
        autoRecommend = prefs.getBoolean(KEY_AUTO, true),
        customM3u8Concurrency = prefs.getInt(KEY_M3U8, 6).coerceIn(1, 12),
        customMp4Threads = prefs.getInt(KEY_MP4, 4).coerceIn(1, 8)
    )

    companion object {
        private const val KEY_AUTO = "auto_recommend"
        private const val KEY_M3U8 = "custom_m3u8_concurrency"
        private const val KEY_MP4 = "custom_mp4_threads"
    }
}
