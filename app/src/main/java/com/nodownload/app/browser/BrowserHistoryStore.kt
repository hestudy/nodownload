package com.nodownload.app.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

data class VisitedPage(
    val url: String,
    val title: String,
    val visitedAtMs: Long
) {
    val hostName: String
        get() = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull().orEmpty()

    val displayTitle: String
        get() = title.ifBlank { hostName.ifBlank { url } }
}

data class PersistedTab(
    val id: String,
    val url: String,
    val title: String,
    val sessionState: String?
)

data class PersistedTabSnapshot(
    val activeTabId: String?,
    val tabs: List<PersistedTab>
)

/**
 * Persists non-private browsing history and open normal tabs (with Gecko SessionState)
 * so visited pages & tabs survive app restarts and support instant URL autocomplete.
 * Private tabs are strictly excluded from all persistence.
 */
class BrowserHistoryStore(
    private val historyFile: File,
    private val tabsFile: File
) {
    private val lock = Any()
    private val _history = MutableStateFlow<List<VisitedPage>>(emptyList())
    val history: StateFlow<List<VisitedPage>> = _history.asStateFlow()

    init {
        _history.value = loadHistoryFromDisk()
    }

    fun recordVisit(url: String, title: String = "", visitedAtMs: Long = System.currentTimeMillis()) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) return
        synchronized(lock) {
            val current = _history.value
            val prevTitle = current.firstOrNull { it.url == cleanUrl }?.title.orEmpty()
            val resolvedTitle = title.trim().ifBlank { prevTitle }
            val updated = (listOf(VisitedPage(cleanUrl, resolvedTitle, visitedAtMs)) +
                current.filterNot { it.url == cleanUrl })
                .take(MAX_HISTORY_ITEMS)
            _history.value = updated
            saveHistoryToDisk(updated)
        }
    }

    fun updateTitle(url: String, title: String) {
        val cleanUrl = url.trim()
        val cleanTitle = title.trim()
        if (cleanUrl.isEmpty() || cleanTitle.isEmpty()) return
        synchronized(lock) {
            val current = _history.value
            if (current.none { it.url == cleanUrl }) {
                recordVisit(cleanUrl, cleanTitle)
                return
            }
            val updated = current.map { item ->
                if (item.url == cleanUrl) item.copy(title = cleanTitle) else item
            }
            _history.value = updated
            saveHistoryToDisk(updated)
        }
    }

    fun removeHistoryItem(url: String) {
        synchronized(lock) {
            val updated = _history.value.filterNot { it.url == url }
            _history.value = updated
            saveHistoryToDisk(updated)
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            _history.value = emptyList()
            runCatching { historyFile.delete() }
        }
    }

    fun suggest(query: String, limit: Int = 4): List<VisitedPage> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return _history.value
            .filter { it.url.lowercase().contains(q) || it.title.lowercase().contains(q) }
            .take(limit)
    }

    fun saveTabs(tabs: List<PersistedTab>, activeTabId: String?) {
        synchronized(lock) {
            runCatching {
                val validTabs = tabs
                    .filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
                    .take(MAX_PERSISTED_TABS)
                if (validTabs.isEmpty()) {
                    tabsFile.delete()
                    return
                }
                val root = JSONObject().apply {
                    put("activeTabId", activeTabId ?: JSONObject.NULL)
                    val arr = JSONArray()
                    validTabs.forEach { t ->
                        arr.put(
                            JSONObject().apply {
                                put("id", t.id)
                                put("url", t.url)
                                put("title", t.title)
                                put("sessionState", t.sessionState ?: JSONObject.NULL)
                            }
                        )
                    }
                    put("tabs", arr)
                }
                tabsFile.parentFile?.mkdirs()
                val tmp = File(tabsFile.parentFile, "${tabsFile.name}.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(tabsFile)) {
                    tabsFile.writeText(root.toString())
                    tmp.delete()
                }
            }
        }
    }

    fun loadTabs(): PersistedTabSnapshot {
        synchronized(lock) {
            if (!tabsFile.exists()) return PersistedTabSnapshot(null, emptyList())
            return runCatching {
                val root = JSONObject(tabsFile.readText())
                val activeId = root.optString("activeTabId").takeIf { it.isNotBlank() && it != "null" }
                val arr = root.optJSONArray("tabs") ?: JSONArray()
                val list = buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val url = o.optString("url").trim()
                        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
                        add(
                            PersistedTab(
                                id = o.optString("id").ifBlank { "tab-$i" },
                                url = url,
                                title = o.optString("title"),
                                sessionState = o.optString("sessionState").takeIf { it.isNotBlank() && it != "null" }
                            )
                        )
                    }
                }
                PersistedTabSnapshot(activeTabId = activeId, tabs = list)
            }.getOrDefault(PersistedTabSnapshot(null, emptyList()))
        }
    }

    private fun loadHistoryFromDisk(): List<VisitedPage> {
        if (!historyFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(historyFile.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url").trim()
                    if (url.isNotEmpty()) {
                        add(
                            VisitedPage(
                                url = url,
                                title = o.optString("title"),
                                visitedAtMs = o.optLong("visitedAtMs", 0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistoryToDisk(items: List<VisitedPage>) {
        runCatching {
            val arr = JSONArray()
            items.forEach { item ->
                arr.put(
                    JSONObject().apply {
                        put("url", item.url)
                        put("title", item.title)
                        put("visitedAtMs", item.visitedAtMs)
                    }
                )
            }
            historyFile.parentFile?.mkdirs()
            val tmp = File(historyFile.parentFile, "${historyFile.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(historyFile)) {
                historyFile.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    companion object {
        private const val MAX_HISTORY_ITEMS = 40
        private const val MAX_PERSISTED_TABS = 10
    }
}
