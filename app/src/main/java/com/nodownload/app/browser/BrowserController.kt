package com.nodownload.app.browser

import android.content.Context
import android.util.Log
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.sniffer.SnifferBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import java.net.URI
import java.net.URLEncoder
import java.util.UUID

data class BrowserTabInfo(
    val id: String,
    val title: String,
    val url: String,
    val hasLoadedPage: Boolean,
    val isActive: Boolean,
    val isPrivate: Boolean = false
) {
    val displayTitle: String
        get() = when {
            title.isNotBlank() -> title
            url.isNotBlank() -> hostName
            else -> "起始页"
        }

    val hostName: String
        get() = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull().orEmpty()
}

data class BrowserUiState(
    val activeTabId: String = "",
    val tabs: List<BrowserTabInfo> = emptyList(),
    val currentUrl: String = "",
    val pageTitle: String = "",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val useChromeUa: Boolean = false,
    val tabCount: Int = 1,
    val hasLoadedPage: Boolean = false,
    val isBottomBarCollapsed: Boolean = false,
    val isPrivateMode: Boolean = false
)

class BrowserController(
    context: Context,
    private val mediaRepository: MediaRepository
) {
    private class TabEntry(
        val id: String = UUID.randomUUID().toString(),
        val session: GeckoSession,
        val isPrivate: Boolean = false,
        var url: String = "",
        var title: String = "",
        var hasLoadedPage: Boolean = false,
        var progress: Int = 0,
        var isLoading: Boolean = false,
        var canGoBack: Boolean = false,
        var canGoForward: Boolean = false,
        var lastScrollY: Int = 0,
        var lastDockToggleMs: Long = 0L
    )

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val snifferBridge = SnifferBridge(
        currentPageTitle = { _uiState.value.pageTitle },
        currentPageUrl = { _uiState.value.currentUrl },
        repository = mediaRepository
    )

    val runtime: GeckoRuntime = GeckoRuntimeHolder.getOrCreate(context, snifferBridge)

    private val tabs = mutableListOf<TabEntry>()
    private var activeIndex = 0

    val activeSession: GeckoSession
        get() = tabs[activeIndex].session

    init {
        createNewTab(switchTo = true)
    }

    fun createNewTab(
        switchTo: Boolean = true,
        isPrivate: Boolean = false,
        openImmediately: Boolean = true
    ): GeckoSession {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(isPrivate)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .useTrackingProtection(false)
            .allowJavascript(true)
            .apply {
                if (_uiState.value.useChromeUa) {
                    userAgentOverride(GeckoRuntimeHolder.CHROME_MOBILE_UA)
                }
            }
            .build()

        val session = GeckoSession(settings).apply {
            if (openImmediately) open(runtime)
        }
        val entry = TabEntry(session = session, isPrivate = isPrivate)
        attachDelegates(entry)
        tabs.add(entry)

        if (switchTo) {
            activeIndex = tabs.lastIndex
            mediaRepository.setActiveTab(entry.id)
        }
        syncUiState(resetCollapse = switchTo)
        return session
    }

    fun togglePrivateMode() {
        val currentlyPrivate = tabs.getOrNull(activeIndex)?.isPrivate == true
        if (currentlyPrivate) {
            val normalTab = tabs.firstOrNull { !it.isPrivate }
            if (normalTab != null) {
                switchToTab(normalTab.id)
            } else {
                createNewTab(switchTo = true, isPrivate = false)
            }
        } else {
            val existingPrivate = tabs.firstOrNull { it.isPrivate }
            if (existingPrivate != null) {
                switchToTab(existingPrivate.id)
            } else {
                createNewTab(switchTo = true, isPrivate = true)
            }
        }
    }

    fun switchToTab(tabId: String) {
        val targetIdx = tabs.indexOfFirst { it.id == tabId }
        if (targetIdx < 0) return
        activeIndex = targetIdx
        val active = tabs[activeIndex]
        mediaRepository.setActiveTab(active.id)
        syncUiState(resetCollapse = true)
    }

    fun closeTab(tabId: String) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val removed = tabs.removeAt(idx)
        removed.session.close()
        mediaRepository.removeTab(removed.id)

        if (tabs.isEmpty()) {
            createNewTab(switchTo = true)
            return
        }

        if (activeIndex >= tabs.size) {
            activeIndex = tabs.lastIndex
        } else if (idx < activeIndex) {
            activeIndex--
        }
        val active = tabs[activeIndex]
        mediaRepository.setActiveTab(active.id)
        syncUiState(resetCollapse = true)
    }

    fun closeAllTabs() {
        val snapshot = tabs.toList()
        tabs.clear()
        snapshot.forEach {
            it.session.close()
            mediaRepository.removeTab(it.id)
        }
        createNewTab(switchTo = true)
    }

    fun loadInput(rawInput: String) {
        val target = normalizeUrlOrSearch(rawInput)
        if (target.isBlank()) return
        val active = tabs[activeIndex]
        mediaRepository.clearForNewPage(active.id)
        active.url = target
        active.hasLoadedPage = true
        active.isLoading = true
        active.progress = 10
        active.lastScrollY = 0
        syncUiState(resetCollapse = true)
        active.session.loadUri(target)
    }

    fun setBottomBarCollapsed(collapsed: Boolean) {
        _uiState.update { it.copy(isBottomBarCollapsed = collapsed) }
    }

    fun goBack() {
        if (_uiState.value.canGoBack) activeSession.goBack()
    }

    fun goForward() {
        if (_uiState.value.canGoForward) activeSession.goForward()
    }

    fun reloadOrStop() {
        val active = tabs[activeIndex]
        if (active.isLoading) {
            active.session.stop()
        } else if (active.url.isNotBlank()) {
            active.session.reload()
        }
    }

    fun toggleChromeUa() {
        val next = !_uiState.value.useChromeUa
        tabs.forEach { tab ->
            tab.session.settings.userAgentOverride =
                if (next) GeckoRuntimeHolder.CHROME_MOBILE_UA else null
        }
        _uiState.update { it.copy(useChromeUa = next) }
        val active = tabs[activeIndex]
        if (active.hasLoadedPage && active.url.isNotBlank()) {
            active.session.reload()
        }
    }

    fun goHome() {
        val active = tabs[activeIndex]
        mediaRepository.clearForNewPage(active.id)
        active.hasLoadedPage = false
        active.url = ""
        active.title = ""
        active.progress = 0
        active.isLoading = false
        active.lastScrollY = 0
        syncUiState(resetCollapse = true)
    }

    fun closeAll() {
        tabs.forEach { it.session.close() }
        tabs.clear()
    }

    private fun syncUiState(resetCollapse: Boolean = false) {
        val active = tabs.getOrNull(activeIndex) ?: return
        val tabInfos = tabs.mapIndexed { i, t ->
            BrowserTabInfo(
                id = t.id,
                title = t.title,
                url = t.url,
                hasLoadedPage = t.hasLoadedPage,
                isActive = i == activeIndex,
                isPrivate = t.isPrivate
            )
        }
        _uiState.update { prev ->
            prev.copy(
                activeTabId = active.id,
                tabs = tabInfos,
                currentUrl = active.url,
                pageTitle = active.title,
                progress = active.progress,
                isLoading = active.isLoading,
                canGoBack = active.canGoBack,
                canGoForward = active.canGoForward,
                tabCount = tabs.size,
                hasLoadedPage = active.hasLoadedPage,
                isPrivateMode = active.isPrivate,
                isBottomBarCollapsed = if (resetCollapse) false else prev.isBottomBarCollapsed
            )
        }
    }

    private fun attachDelegates(entry: TabEntry) {
        val session = entry.session
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (url.isNullOrBlank() || url == "about:blank") return
                val previousHost = runCatching { URI(entry.url).host }.getOrNull()
                val newHost = runCatching { URI(url).host }.getOrNull()
                if (previousHost != null && newHost != null && previousHost != newHost) {
                    mediaRepository.clearForNewPage(entry.id)
                }
                entry.url = url
                entry.hasLoadedPage = true
                if (tabs.getOrNull(activeIndex)?.id == entry.id) {
                    syncUiState()
                } else {
                    syncUiState()
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                entry.canGoBack = canGoBack
                if (tabs.getOrNull(activeIndex)?.id == entry.id) syncUiState()
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                entry.canGoForward = canGoForward
                if (tabs.getOrNull(activeIndex)?.id == entry.id) syncUiState()
            }

            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                // GeckoView opens the returned session itself to preserve window.opener
                val newSession = createNewTab(
                    switchTo = true,
                    isPrivate = entry.isPrivate,
                    openImmediately = false
                )
                return GeckoResult.fromValue(newSession)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                Log.e(
                    "BrowserController",
                    "onLoadError uri=$uri category=${error.category} code=${error.code} msg=${error.message}"
                )
                return null
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (url == "about:blank") return
                entry.isLoading = true
                entry.progress = 10
                entry.hasLoadedPage = true
                if (tabs.getOrNull(activeIndex)?.id == entry.id) syncUiState()
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                entry.progress = progress
                entry.isLoading = progress in 1..99
                if (tabs.getOrNull(activeIndex)?.id == entry.id) syncUiState()
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                entry.isLoading = false
                entry.progress = 100
                if (tabs.getOrNull(activeIndex)?.id == entry.id) syncUiState()
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    entry.title = title
                    syncUiState()
                }
            }
        }

        session.permissionDelegate = object : GeckoSession.PermissionDelegate {
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: GeckoSession.PermissionDelegate.ContentPermission
            ): GeckoResult<Int> {
                val decision = when (perm.permission) {
                    GeckoSession.PermissionDelegate.PERMISSION_STORAGE_ACCESS,
                    GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
                    GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE ->
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else ->
                        GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
                }
                return GeckoResult.fromValue(decision)
            }
        }

        session.scrollDelegate = object : GeckoSession.ScrollDelegate {
            override fun onScrollChanged(session: GeckoSession, scrollX: Int, scrollY: Int) {
                if (tabs.getOrNull(activeIndex)?.id != entry.id || !entry.hasLoadedPage) return
                val delta = scrollY - entry.lastScrollY
                entry.lastScrollY = scrollY
                val now = System.currentTimeMillis()
                if (now - entry.lastDockToggleMs < 400L) return
                if (scrollY <= 30 || delta < -60) {
                    if (_uiState.value.isBottomBarCollapsed) {
                        entry.lastDockToggleMs = now
                        _uiState.update { it.copy(isBottomBarCollapsed = false) }
                    }
                } else if (scrollY > 180 && delta > 70) {
                    if (!_uiState.value.isBottomBarCollapsed) {
                        entry.lastDockToggleMs = now
                        _uiState.update { it.copy(isBottomBarCollapsed = true) }
                    }
                }
            }
        }
    }

    companion object {
        fun normalizeUrlOrSearch(input: String): String {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                return trimmed
            }
            val looksLikeDomain = !trimmed.contains(" ") && trimmed.contains(".")
            return if (looksLikeDomain) {
                "https://$trimmed"
            } else {
                "https://www.bing.com/search?q=${URLEncoder.encode(trimmed, "UTF-8")}"
            }
        }
    }
}
