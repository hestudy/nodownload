package com.nodownload.app.comic

import java.net.URI

data class ParsedGalleryIndexPage(
    val viewerUrls: List<String>,
    val paginationUrls: List<String>
)

data class ParsedViewerPage(
    val imageUrl: String?,
    val nextPageUrl: String?,
    val reloadToken: String? = null,
    val originalImageUrl: String? = null
)

/**
 * Pure-Kotlin HTML parser for gallery index pages (E-Hentai / ExHentai / nhentai / generic)
 * and single-page comic viewer pages. Designed for deterministic, fast background crawling
 * without requiring a live WebView for each page.
 */
object GalleryHtmlParser {

    private val EH_VIEWER_LINK_RE = Regex(
        """<a\b[^>]*href=["']([^"']*/s/[a-zA-Z0-9]+/\d+-\d+[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val EH_PAGINATION_LINK_RE = Regex(
        """<a\b[^>]*href=["']([^"']*[?&]p=\d+[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_PAGINATION_LINK_RE = Regex(
        """<a\b[^>]*href=["']([^"']*[?&](?:p|page)=\d+[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val ANCHOR_WITH_IMG_RE = Regex(
        """<a\b[^>]*href=["']([^"']+)["'][^>]*>(?:(?!</a\b).)*?<img\b(?:(?!</a\b).)*?</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val IMG_TAG_RE = Regex(
        """<img\b([^>]+)>""",
        RegexOption.IGNORE_CASE
    )
    private val ANCHOR_TAG_RE = Regex(
        """<a\b([^>]+)>""",
        RegexOption.IGNORE_CASE
    )
    private val ATTR_RE = Regex(
        """([a-zA-Z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"""
    )
    private val EH_RELOAD_TOKEN_RE = Regex(
        """return\s+nl\(\s*['"]([^'"]+)['"]\s*\)""",
        RegexOption.IGNORE_CASE
    )
    private val WRAPPING_ANCHOR_FOR_IMG_RE = Regex(
        """<a\b([^>]*)>\s*<img\b([^>]*)>\s*</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val EH_FULLIMG_LINK_RE = Regex(
        """<a\b[^>]*href=["']([^"']*fullimg(?:\.php)?[^"']*)["']""",
        RegexOption.IGNORE_CASE
    )
    private val AD_OR_ICON_URL_RE = Regex(
        """(logo|avatar|icon|favicon|banner|advert|loading|spacer|blank|pixel|1x1|509\.gif|ehgt\.org/g/)""",
        RegexOption.IGNORE_CASE
    )

    fun parseGalleryIndexPage(html: String, baseUrl: String): ParsedGalleryIndexPage {
        val viewerUrls = LinkedHashSet<String>()
        val paginationUrls = LinkedHashSet<String>()

        // 1. E-Hentai / ExHentai viewer links (/s/<hash>/<gid>-<page>)
        EH_VIEWER_LINK_RE.findAll(html).forEach { match ->
            resolveUrl(baseUrl, unescapeHtml(match.groupValues[1]))?.let { viewerUrls.add(it) }
        }

        if (viewerUrls.isNotEmpty()) {
            EH_PAGINATION_LINK_RE.findAll(html).forEach { match ->
                val resolved = resolveUrl(baseUrl, unescapeHtml(match.groupValues[1]))
                if (resolved != null && resolved != baseUrl) {
                    paginationUrls.add(resolved)
                }
            }
            return ParsedGalleryIndexPage(
                viewerUrls = viewerUrls.toList(),
                paginationUrls = paginationUrls.toList()
            )
        }

        // 2. Generic thumbnail gallery: group <a><img></a> links by common same-origin path prefix
        val baseUri = runCatching { URI(baseUrl) }.getOrNull()
        val grouped = LinkedHashMap<String, LinkedHashSet<String>>()
        ANCHOR_WITH_IMG_RE.findAll(html).forEach { match ->
            val resolved = resolveUrl(baseUrl, unescapeHtml(match.groupValues[1])) ?: return@forEach
            if (resolved == baseUrl) return@forEach
            val uri = runCatching { URI(resolved) }.getOrNull() ?: return@forEach
            if (baseUri != null && !uri.host.equals(baseUri.host, ignoreCase = true)) return@forEach
            val segs = uri.path.orEmpty().split('/').filter { it.isNotEmpty() }
            if (segs.size < 2) return@forEach
            val key = "${segs.dropLast(1).joinToString("/")}|len:${segs.size}"
            grouped.getOrPut(key) { LinkedHashSet() }.add(resolved)
        }

        val best = grouped.values.maxByOrNull { it.size }
        if (best != null && best.size >= 2) {
            viewerUrls.addAll(best)
        }

        GENERIC_PAGINATION_LINK_RE.findAll(html).forEach { match ->
            val resolved = resolveUrl(baseUrl, unescapeHtml(match.groupValues[1]))
            if (resolved != null && resolved != baseUrl) {
                paginationUrls.add(resolved)
            }
        }

        return ParsedGalleryIndexPage(
            viewerUrls = viewerUrls.toList(),
            paginationUrls = paginationUrls.toList()
        )
    }

    fun parseViewerPage(html: String, baseUrl: String): ParsedViewerPage {
        val reloadToken = EH_RELOAD_TOKEN_RE.find(html)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        val originalImageUrl = EH_FULLIMG_LINK_RE.find(html)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { resolveUrl(baseUrl, unescapeHtml(it)) }

        // 1. E-Hentai style: <img id="img" src="..."> + <a id="next" href="...">
        var bestImageUrl: String? = null
        var bestImageScore = -1

        IMG_TAG_RE.findAll(html).forEach { match ->
            val attrs = parseAttrs(match.groupValues[1])
            val id = attrs["id"].orEmpty().lowercase()
            val cls = attrs["class"].orEmpty().lowercase()
            val rawSrc = attrs["data-original"]
                ?: attrs["data-src"]
                ?: attrs["data-lazy-src"]
                ?: attrs["src"]
                ?: return@forEach
            val resolved = resolveUrl(baseUrl, unescapeHtml(rawSrc)) ?: return@forEach
            if (AD_OR_ICON_URL_RE.containsMatchIn(resolved)) return@forEach

            var score = 10
            if (id == "img") score += 1000
            if (id.contains("comic") || id.contains("manga") || id.contains("page") || id.contains("image")) score += 200
            if (cls.contains("comic") || cls.contains("manga") || cls.contains("page") || cls.contains("fit")) score += 120

            val w = attrs["width"]?.filter { it.isDigit() }?.toIntOrNull()
                ?: extractStylePx(attrs["style"], "width")
                ?: 0
            val h = attrs["height"]?.filter { it.isDigit() }?.toIntOrNull()
                ?: extractStylePx(attrs["style"], "height")
                ?: 0
            if (w in 1..200 && h in 1..200) score -= 500
            if (w >= 400 || h >= 400) score += 300
            if (resolved.contains("/h/", ignoreCase = true) || resolved.contains("/keystamp=", ignoreCase = true)) {
                score += 250
            }
            if (score > bestImageScore) {
                bestImageScore = score
                bestImageUrl = resolved
            }
        }

        // 2. Find Next Page link (priority: id="next" -> rel="next" -> class="next" -> <a> wrapping main <img>)
        var nextPageUrl: String? = null
        var bestNextPriority = -1

        ANCHOR_TAG_RE.findAll(html).forEach { match ->
            val attrs = parseAttrs(match.groupValues[1])
            val href = resolveUrl(baseUrl, unescapeHtml(attrs["href"].orEmpty())) ?: return@forEach
            if (href == baseUrl) return@forEach
            val id = attrs["id"].orEmpty().lowercase()
            val rel = attrs["rel"].orEmpty().lowercase()
            val cls = attrs["class"].orEmpty().lowercase()
            val title = attrs["title"].orEmpty().lowercase()

            val priority = when {
                id == "next" -> 100
                rel.split(Regex("\\s+")).contains("next") -> 90
                cls.split(Regex("\\s+")).any { it == "next" || it == "next-page" || it == "btn-next" } -> 80
                title.contains("next") || title.contains("下一") -> 70
                else -> -1
            }
            if (priority > bestNextPriority) {
                bestNextPriority = priority
                nextPageUrl = href
            }
        }

        if (nextPageUrl == null && bestImageUrl != null) {
            WRAPPING_ANCHOR_FOR_IMG_RE.findAll(html).forEach { match ->
                val aAttrs = parseAttrs(match.groupValues[1])
                val imgAttrs = parseAttrs(match.groupValues[2])
                val imgSrc = imgAttrs["data-original"] ?: imgAttrs["data-src"] ?: imgAttrs["src"]
                val resolvedImg = imgSrc?.let { resolveUrl(baseUrl, unescapeHtml(it)) }
                if (resolvedImg == bestImageUrl) {
                    val href = resolveUrl(baseUrl, unescapeHtml(aAttrs["href"].orEmpty()))
                    if (href != null && href != baseUrl) {
                        nextPageUrl = href
                    }
                }
            }
        }

        return ParsedViewerPage(
            imageUrl = bestImageUrl,
            nextPageUrl = nextPageUrl,
            reloadToken = reloadToken,
            originalImageUrl = originalImageUrl
        )
    }

    fun appendQueryParam(url: String, key: String, value: String): String {
        val separator = if (url.contains("?")) "&" else "?"
        return "$url$separator$key=$value"
    }

    fun resolveUrl(baseUrl: String, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("javascript:", ignoreCase = true) ||
            trimmed.startsWith("data:", ignoreCase = true) ||
            trimmed.startsWith("#")
        ) {
            return null
        }
        return runCatching {
            val resolved = URI(baseUrl).resolve(trimmed).toString()
            if (resolved.startsWith("http://", ignoreCase = true) ||
                resolved.startsWith("https://", ignoreCase = true)
            ) {
                resolved
            } else {
                null
            }
        }.getOrNull()
    }

    fun unescapeHtml(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")

    private fun parseAttrs(attrBlock: String): Map<String, String> {
        val map = HashMap<String, String>()
        ATTR_RE.findAll(attrBlock).forEach { m ->
            val key = m.groupValues[1].lowercase()
            val value = m.groupValues[2].ifEmpty { m.groupValues[3].ifEmpty { m.groupValues[4] } }
            map[key] = value
        }
        return map
    }

    private fun extractStylePx(style: String?, prop: String): Int? {
        if (style.isNullOrBlank()) return null
        val m = Regex("""(?:^|;)\s*$prop\s*:\s*(\d+)px""", RegexOption.IGNORE_CASE).find(style)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull()
    }
}
