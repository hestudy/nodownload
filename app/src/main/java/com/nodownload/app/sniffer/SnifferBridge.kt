package com.nodownload.app.sniffer

import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension

class SnifferBridge(
    private val currentPageTitle: () -> String,
    private val currentPageUrl: () -> String,
    private val repository: MediaRepository
) : WebExtension.MessageDelegate {

    override fun onMessage(
        nativeApp: String,
        message: Any,
        sender: WebExtension.MessageSender
    ): GeckoResult<Any>? {
        val json = message as? JSONObject ?: return null
        val url = json.optString("url").trim()
        if (url.isEmpty()) return null

        val filteredReason = if (json.isNull("filteredReason")) null else json.optString("filteredReason")
        if (!filteredReason.isNullOrBlank()) {
            repository.recordFilteredClip()
            return null
        }

        val headersJson = json.optJSONObject("headers")
        val headers = buildMap {
            headersJson?.keys()?.forEach { key ->
                val value = headersJson.optString(key)
                if (value.isNotEmpty()) put(key, value)
            }
        }

        val type = when (json.optString("type").uppercase()) {
            "M3U8" -> MediaType.M3U8
            else -> MediaType.MP4
        }

        val contentLength = json.optLong("contentLength", -1L).takeIf { it > 0L }
        val rawM3u8Text = if (json.isNull("rawM3u8Text")) null else json.optString("rawM3u8Text")
        val pageUrl = json.optString("pageUrl").ifBlank { currentPageUrl() }

        val media = DetectedMedia.enrich(
            DetectedMedia(
                url = url,
                type = type,
                pageUrl = pageUrl,
                pageTitle = currentPageTitle(),
                headers = headers,
                contentLength = contentLength,
                rawM3u8Text = rawM3u8Text,
                timestamp = json.optLong("timestamp", System.currentTimeMillis())
            )
        )
        android.util.Log.i(
            "SnifferBridge",
            "Detected ${media.type}: ${media.url} (variants=${media.variants.size}, segs=${media.segmentCount}, len=${media.contentLength}, headers=${media.headers.size})"
        )
        repository.onMediaDetected(media)
        return null
    }
}
