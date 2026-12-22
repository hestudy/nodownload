package com.nodownload.app.browser

import java.net.URI
import java.net.URLDecoder

sealed interface NavigationDecision {
    data object Allow : NavigationDecision
    data class LoadFallbackUrl(val fallbackUrl: String) : NavigationDecision
    data class Block(val scheme: String) : NavigationDecision
}

object UrlNavigationGuard {

    private val ALLOWED_SCHEMES = setOf(
        "http",
        "https",
        "about",
        "blob",
        "data",
        "javascript",
        "file",
        "resource"
    )

    private val FALLBACK_REGEX = Regex("""(?:^|;)S\.browser_fallback_url=([^;]+)""")

    fun evaluate(rawUri: String?): NavigationDecision {
        val uri = rawUri?.trim().orEmpty()
        if (uri.isEmpty()) return NavigationDecision.Allow

        val colonIdx = uri.indexOf(':')
        if (colonIdx <= 0) return NavigationDecision.Allow
        val scheme = uri.substring(0, colonIdx).lowercase()
        if (scheme in ALLOWED_SCHEMES) {
            return NavigationDecision.Allow
        }

        if (scheme == "intent") {
            val fallback = extractIntentFallbackUrl(uri)
            if (fallback != null) {
                return NavigationDecision.LoadFallbackUrl(fallback)
            }
            return NavigationDecision.Block("intent")
        }

        return NavigationDecision.Block(scheme)
    }

    fun extractIntentFallbackUrl(intentUri: String): String? {
        val match = FALLBACK_REGEX.find(intentUri) ?: return null
        val encoded = match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrElse { encoded }.trim()
        return if (decoded.startsWith("http://", true) || decoded.startsWith("https://", true)) {
            decoded
        } else {
            null
        }
    }

    fun isSamePageRoute(previousUrl: String?, newUrl: String?): Boolean {
        if (previousUrl.isNullOrBlank() || newUrl.isNullOrBlank()) return true
        return runCatching {
            val prev = URI(previousUrl)
            val next = URI(newUrl)
            val prevHost = prev.host?.lowercase().orEmpty()
            val nextHost = next.host?.lowercase().orEmpty()
            val prevPath = prev.rawPath.orEmpty().trimEnd('/')
            val nextPath = next.rawPath.orEmpty().trimEnd('/')
            val prevQuery = prev.rawQuery.orEmpty()
            val nextQuery = next.rawQuery.orEmpty()
            prevHost == nextHost && prevPath == nextPath && prevQuery == nextQuery
        }.getOrDefault(previousUrl == newUrl)
    }
}
