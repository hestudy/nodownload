package com.nodownload.app.comic

import org.json.JSONArray
import org.json.JSONObject

enum class ComicExtractionMode(val displayLabel: String) {
    WEBTOON("条漫直采"),
    CANVAS("Canvas 捕获"),
    GALLERY_INDEX("画廊目录"),
    GALLERY_SINGLE("单页跟随")
}

data class ComicCandidateImage(
    val index: Int,
    val url: String,
    val width: Int = 0,
    val height: Int = 0
)

data class GalleryIndexInfo(
    val viewerUrls: List<String>,
    val paginationUrls: List<String>,
    val totalPagesHint: Int? = null,
    val coverUrl: String? = null
)

data class GallerySingleInfo(
    val currentImageUrl: String?,
    val nextPageUrl: String?,
    val currentPageHint: Int? = null,
    val totalPagesHint: Int? = null,
    val currentOriginalImageUrl: String? = null
)

data class ComicScanResult(
    val title: String,
    val pageUrl: String,
    val headers: Map<String, String>,
    val recommendedMode: ComicExtractionMode,
    val webtoonImages: List<ComicCandidateImage>,
    val canvasCount: Int,
    val mixedPanelCount: Int,
    val galleryIndex: GalleryIndexInfo?,
    val gallerySingle: GallerySingleInfo?
) {
    val hasWebtoon: Boolean get() = webtoonImages.isNotEmpty()
    val hasCanvas: Boolean get() = canvasCount > 0 || mixedPanelCount > 0
    val hasGallery: Boolean get() = galleryIndex != null || gallerySingle != null

    val effectiveCanvasCount: Int
        get() = maxOf(mixedPanelCount, canvasCount, webtoonImages.size)

    companion object {
        fun fromJson(json: JSONObject): ComicScanResult {
            val title = json.optString("title").trim().ifBlank { "未命名漫画" }
            val pageUrl = json.optString("pageUrl").trim()
            val headersObj = json.optJSONObject("headers")
            val headers = buildMap {
                headersObj?.keys()?.forEach { k ->
                    val v = headersObj.optString(k)
                    if (v.isNotEmpty()) put(k, v)
                }
            }
            val recommended = runCatching {
                ComicExtractionMode.valueOf(json.optString("recommendedMode", "WEBTOON").uppercase())
            }.getOrDefault(ComicExtractionMode.WEBTOON)

            val webtoonArr = json.optJSONArray("webtoonImages")
            val webtoonImages = buildList {
                if (webtoonArr != null) {
                    for (i in 0 until webtoonArr.length()) {
                        val o = webtoonArr.optJSONObject(i) ?: continue
                        val url = o.optString("url").trim()
                        if (url.isNotEmpty()) {
                            add(
                                ComicCandidateImage(
                                    index = o.optInt("index", i),
                                    url = url,
                                    width = o.optInt("width", 0),
                                    height = o.optInt("height", 0)
                                )
                            )
                        }
                    }
                }
            }

            val galleryIndexObj = json.optJSONObject("galleryIndex")
            val galleryIndex = if (galleryIndexObj != null) {
                val viewerUrls = jsonStringList(galleryIndexObj.optJSONArray("viewerUrls"))
                val paginationUrls = jsonStringList(galleryIndexObj.optJSONArray("paginationUrls"))
                if (viewerUrls.isNotEmpty()) {
                    GalleryIndexInfo(
                        viewerUrls = viewerUrls,
                        paginationUrls = paginationUrls,
                        totalPagesHint = galleryIndexObj.optInt("totalPagesHint", -1).takeIf { it > 0 },
                        coverUrl = galleryIndexObj.optString("coverUrl").takeIf { it.isNotBlank() && it != "null" }
                    )
                } else null
            } else null

            val gallerySingleObj = json.optJSONObject("gallerySingle")
            val gallerySingle = if (gallerySingleObj != null) {
                val curImg = gallerySingleObj.optString("currentImageUrl").takeIf { it.isNotBlank() && it != "null" }
                val nextUrl = gallerySingleObj.optString("nextPageUrl").takeIf { it.isNotBlank() && it != "null" }
                val curOrig = gallerySingleObj.optString("currentOriginalImageUrl").takeIf { it.isNotBlank() && it != "null" }
                if (curImg != null || nextUrl != null) {
                    GallerySingleInfo(
                        currentImageUrl = curImg,
                        nextPageUrl = nextUrl,
                        currentPageHint = gallerySingleObj.optInt("currentPageHint", -1).takeIf { it > 0 },
                        totalPagesHint = gallerySingleObj.optInt("totalPagesHint", -1).takeIf { it > 0 },
                        currentOriginalImageUrl = curOrig
                    )
                } else null
            } else null

            return ComicScanResult(
                title = title,
                pageUrl = pageUrl,
                headers = headers,
                recommendedMode = recommended,
                webtoonImages = webtoonImages,
                canvasCount = json.optInt("canvasCount", 0),
                mixedPanelCount = json.optInt("mixedPanelCount", 0),
                galleryIndex = galleryIndex,
                gallerySingle = gallerySingle
            )
        }

        private fun jsonStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i).trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        }
    }
}

/**
 * Serializable blueprint persisted alongside a COMIC DownloadTask so pause/resume works reliably.
 */
data class ComicDownloadSpec(
    val mode: ComicExtractionMode,
    val pageUrl: String,
    val imageUrls: List<String> = emptyList(),
    val viewerUrls: List<String> = emptyList(),
    val paginationUrls: List<String> = emptyList(),
    val singleStartPageUrl: String? = null,
    val singleFirstImageUrl: String? = null,
    val singleFirstOriginalImageUrl: String? = null,
    val singleNextPageUrl: String? = null,
    val maxPages: Int = 500,
    val requestDelayMs: Long = 1500L,
    val preferOriginalImage: Boolean = false,
    val canvasQuality: Double = 0.95,
    val canvasFormat: String = "jpeg",
    val canvasSelectedIndices: List<Int> = emptyList(),
    val sourceTabId: String? = null,
    val uploadToRemoteAfterPack: Boolean = false
) {
    fun toJson(): String = JSONObject().apply {
        put("mode", mode.name)
        put("pageUrl", pageUrl)
        put("imageUrls", JSONArray(imageUrls))
        put("viewerUrls", JSONArray(viewerUrls))
        put("paginationUrls", JSONArray(paginationUrls))
        put("singleStartPageUrl", singleStartPageUrl ?: JSONObject.NULL)
        put("singleFirstImageUrl", singleFirstImageUrl ?: JSONObject.NULL)
        put("singleFirstOriginalImageUrl", singleFirstOriginalImageUrl ?: JSONObject.NULL)
        put("singleNextPageUrl", singleNextPageUrl ?: JSONObject.NULL)
        put("maxPages", maxPages)
        put("requestDelayMs", requestDelayMs)
        put("preferOriginalImage", preferOriginalImage)
        put("canvasQuality", canvasQuality)
        put("canvasFormat", canvasFormat)
        put("canvasSelectedIndices", JSONArray(canvasSelectedIndices))
        put("sourceTabId", sourceTabId ?: JSONObject.NULL)
        put("uploadToRemoteAfterPack", uploadToRemoteAfterPack)
    }.toString()

    companion object {
        fun fromJson(raw: String): ComicDownloadSpec {
            val o = JSONObject(raw)
            fun strList(key: String): List<String> {
                val arr = o.optJSONArray(key) ?: return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i).trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }
            fun intList(key: String): List<Int> {
                val arr = o.optJSONArray(key) ?: return emptyList()
                return buildList {
                    for (i in 0 until arr.length()) {
                        add(arr.optInt(i))
                    }
                }
            }
            val fmt = o.optString("canvasFormat", "jpeg").lowercase().takeIf { it in setOf("jpeg", "png", "webp") } ?: "jpeg"
            return ComicDownloadSpec(
                mode = runCatching { ComicExtractionMode.valueOf(o.getString("mode")) }
                    .getOrDefault(ComicExtractionMode.WEBTOON),
                pageUrl = o.optString("pageUrl"),
                imageUrls = strList("imageUrls"),
                viewerUrls = strList("viewerUrls"),
                paginationUrls = strList("paginationUrls"),
                singleStartPageUrl = o.optString("singleStartPageUrl").takeIf { it.isNotBlank() && it != "null" },
                singleFirstImageUrl = o.optString("singleFirstImageUrl").takeIf { it.isNotBlank() && it != "null" },
                singleFirstOriginalImageUrl = o.optString("singleFirstOriginalImageUrl").takeIf { it.isNotBlank() && it != "null" },
                singleNextPageUrl = o.optString("singleNextPageUrl").takeIf { it.isNotBlank() && it != "null" },
                maxPages = o.optInt("maxPages", 500).coerceIn(1, 2000),
                requestDelayMs = o.optLong("requestDelayMs", 1500L).coerceIn(0L, 10_000L),
                preferOriginalImage = o.optBoolean("preferOriginalImage", false),
                canvasQuality = o.optDouble("canvasQuality", 0.95).coerceIn(0.5, 1.0),
                canvasFormat = fmt,
                canvasSelectedIndices = intList("canvasSelectedIndices"),
                sourceTabId = o.optString("sourceTabId").takeIf { it.isNotBlank() && it != "null" },
                uploadToRemoteAfterPack = o.optBoolean("uploadToRemoteAfterPack", false)
            )
        }
    }
}

data class CanvasPagePayload(
    val captureId: String,
    val pageIndex: Int,
    val totalPages: Int,
    val mimeType: String,
    val base64Data: String?,
    val fallbackUrl: String?
)

data class LibraryComic(
    val id: String,
    val title: String,
    val filePath: String,
    val publicUri: String? = null,
    val sizeBytes: Long,
    val pageCount: Int,
    val addedAt: Long
)

data class VaultComic(
    val id: String,
    val title: String,
    val encryptedFilePath: String,
    val encryptedThumbPath: String?,
    val sizeBytes: Long,
    val pageCount: Int,
    val addedAt: Long,
    val isDecoySpace: Boolean = false
)
