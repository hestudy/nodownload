package com.nodownload.app.sniffer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SnifferUiState(
    val items: List<DetectedMedia> = emptyList(),
    val filteredAdCount: Int = 0
)

class MediaRepository {
    private val lock = Any()
    private var activeTabId: String = DEFAULT_TAB_ID
    private val tabStates = LinkedHashMap<String, SnifferUiState>().apply {
        put(DEFAULT_TAB_ID, SnifferUiState())
    }

    private val _state = MutableStateFlow(SnifferUiState())
    val state: StateFlow<SnifferUiState> = _state.asStateFlow()

    private val _tabSniffedCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val tabSniffedCounts: StateFlow<Map<String, Int>> = _tabSniffedCounts.asStateFlow()

    fun setActiveTab(tabId: String) {
        synchronized(lock) {
            activeTabId = tabId
            val current = tabStates.getOrPut(tabId) { SnifferUiState() }
            _state.value = current
            publishCountsLocked()
        }
    }

    fun removeTab(tabId: String) {
        synchronized(lock) {
            tabStates.remove(tabId)
            if (activeTabId == tabId) {
                activeTabId = tabStates.keys.lastOrNull() ?: DEFAULT_TAB_ID
                _state.value = tabStates.getOrPut(activeTabId) { SnifferUiState() }
            }
            publishCountsLocked()
        }
    }

    fun onMediaDetected(media: DetectedMedia, tabId: String = activeTabId) {
        val key = media.canonicalKey()
        synchronized(lock) {
            val current = tabStates.getOrPut(tabId) { SnifferUiState() }

            // If an existing Master M3U8 already owns this child video/audio playlist, suppress duplicate clutter
            if (media.type == MediaType.M3U8 && media.variants.isEmpty()) {
                val ownedByMaster = current.items.any { parent ->
                    parent.variants.isNotEmpty() &&
                        parent.referencedChildUrls.any { childUrl ->
                            DetectedMedia.canonicalizeUrl(MediaType.M3U8, childUrl) == key
                        }
                }
                if (ownedByMaster) return
            }

            val existingIdx = current.items.indexOfFirst { it.canonicalKey() == key }
            val mergedList = if (existingIdx >= 0) {
                val existing = current.items[existingIdx]
                val merged = existing.copy(
                    url = media.url,
                    pageTitle = media.pageTitle.ifBlank { existing.pageTitle },
                    headers = if (media.headers.size >= existing.headers.size) media.headers else existing.headers,
                    contentLength = media.contentLength ?: existing.contentLength,
                    rawM3u8Text = media.rawM3u8Text ?: existing.rawM3u8Text,
                    variants = media.variants.ifEmpty { existing.variants },
                    referencedChildUrls = media.referencedChildUrls.ifEmpty { existing.referencedChildUrls },
                    segmentCount = media.segmentCount ?: existing.segmentCount,
                    durationSec = media.durationSec ?: existing.durationSec,
                    isAesEncrypted = media.isAesEncrypted || existing.isAesEncrypted,
                    isFmp4 = media.isFmp4 || existing.isFmp4,
                    isLiveStream = media.isLiveStream,
                    fromPreviousPage = false,
                    timestamp = media.timestamp
                )
                current.items.toMutableList().apply { set(existingIdx, merged) }
            } else {
                listOf(media) + current.items
            }

            val childKeysOwnedByMasters = mergedList
                .filter { it.variants.isNotEmpty() }
                .flatMap { it.referencedChildUrls }
                .map { DetectedMedia.canonicalizeUrl(MediaType.M3U8, it) }
                .toSet()

            val collapsed = mergedList
                .filterNot { item ->
                    item.type == MediaType.M3U8 &&
                        item.variants.isEmpty() &&
                        item.canonicalKey() in childKeysOwnedByMasters
                }
                .sortedWith(
                    compareBy<DetectedMedia> { it.fromPreviousPage }
                        .thenByDescending { it.variants.isNotEmpty() }
                        .thenByDescending { it.type == MediaType.M3U8 }
                        .thenByDescending { it.contentLength ?: 0L }
                        .thenByDescending { it.timestamp }
                )

            val updated = current.copy(items = collapsed.take(40))
            tabStates[tabId] = updated
            if (tabId == activeTabId) {
                _state.value = updated
            }
            publishCountsLocked()
        }
    }

    fun markExistingAsPreviousPage(tabId: String = activeTabId) {
        synchronized(lock) {
            val current = tabStates[tabId] ?: return
            if (current.items.isEmpty()) return
            val demoted = current.items
                .map { it.copy(fromPreviousPage = true) }
                .take(10)
            val updated = current.copy(items = demoted)
            tabStates[tabId] = updated
            if (tabId == activeTabId) {
                _state.value = updated
            }
            publishCountsLocked()
        }
    }

    fun recordFilteredClip(tabId: String = activeTabId) {
        synchronized(lock) {
            val current = tabStates.getOrPut(tabId) { SnifferUiState() }
            val updated = current.copy(filteredAdCount = current.filteredAdCount + 1)
            tabStates[tabId] = updated
            if (tabId == activeTabId) {
                _state.value = updated
            }
        }
    }

    fun clearForNewPage(tabId: String = activeTabId) {
        synchronized(lock) {
            val fresh = SnifferUiState()
            tabStates[tabId] = fresh
            if (tabId == activeTabId) {
                _state.value = fresh
            }
            publishCountsLocked()
        }
    }

    private fun publishCountsLocked() {
        _tabSniffedCounts.value = tabStates.mapValues { (_, st) -> st.items.size }
    }

    companion object {
        const val DEFAULT_TAB_ID = "default"
    }
}
