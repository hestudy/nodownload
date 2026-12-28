package com.nodownload.app.browser

import android.content.Context
import android.util.Log
import com.nodownload.app.comic.ComicBridge
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.sniffer.SnifferBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.util.UUID

sealed interface WebPromptRequest {
    fun dismiss()

    class Alert(
        val prompt: GeckoSession.PromptDelegate.AlertPrompt,
        private val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>
    ) : WebPromptRequest {
        override fun dismiss() {
            result.complete(prompt.dismiss())
        }
    }

    class Confirm(
        val prompt: GeckoSession.PromptDelegate.ButtonPrompt,
        private val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>
    ) : WebPromptRequest {
        fun confirm(buttonType: Int) {
            result.complete(prompt.confirm(buttonType))
        }
        override fun dismiss() {
            result.complete(prompt.dismiss())
        }
    }

    class TextInput(
        val prompt: GeckoSession.PromptDelegate.TextPrompt,
        private val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>
    ) : WebPromptRequest {
        fun confirm(text: String) {
            result.complete(prompt.confirm(text))
        }
        override fun dismiss() {
            result.complete(prompt.dismiss())
        }
    }

    class Choice(
        val prompt: GeckoSession.PromptDelegate.ChoicePrompt,
        private val result: GeckoResult<GeckoSession.PromptDelegate.PromptResponse>
    ) : WebPromptRequest {
        fun confirmSingle(choice: GeckoSession.PromptDelegate.ChoicePrompt.Choice) {
            result.complete(prompt.confirm(choice))
        }
        fun confirmMultiple(ids: Array<String>) {
            result.complete(prompt.confirm(ids))
        }
        override fun dismiss() {
            result.complete(prompt.dismiss())
        }
    }
}

data class WebContextMenuRequest(
    val targetUrl: String,
    val title: String?,
    val textContent: String?
) {
    val displayTitle: String
        get() = title?.takeIf { it.isNotBlank() }
            ?: textContent?.takeIf { it.isNotBlank() }
            ?: "链接操作"
}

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
    val isPrivateMode: Boolean = false,
    val isWebFullscreen: Boolean = false
)

class BrowserController(
    context: Context,
    private val mediaRepository: MediaRepository,
    val comicBridge: ComicBridge = ComicBridge()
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
        var lastDockToggleMs: Long = 0L,
        var sessionStateJson: String? = null
    )

    private val historyStore = BrowserHistoryStore(
        historyFile = File(context.filesDir, "browser_history.json"),
        tabsFile = File(context.filesDir, "browser_tabs.json")
    )
    val history: StateFlow<List<VisitedPage>> = historyStore.history

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private val _pendingPrompt = MutableStateFlow<WebPromptRequest?>(null)
    val pendingPrompt: StateFlow<WebPromptRequest?> = _pendingPrompt.asStateFlow()

    private val _pendingContextMenu = MutableStateFlow<WebContextMenuRequest?>(null)
    val pendingContextMenu: StateFlow<WebContextMenuRequest?> = _pendingContextMenu.asStateFlow()

    private val _noticeEvent = MutableStateFlow<String?>(null)
    val noticeEvent: StateFlow<String?> = _noticeEvent.asStateFlow()

    fun clearPendingPrompt() {
        _pendingPrompt.value = null
    }

    fun clearContextMenu() {
        _pendingContextMenu.value = null
    }

    fun consumeNoticeEvent() {
        _noticeEvent.value = null
    }

    fun exitWebFullscreen() {
        if (_uiState.value.isWebFullscreen) {
            activeSession.exitFullScreen()
            _uiState.update { it.copy(isWebFullscreen = false) }
        }
    }

    fun openUrlInNewTab(url: String, isPrivate: Boolean = false) {
        val session = createNewTab(switchTo = true, isPrivate = isPrivate)
        val active = tabs[activeIndex]
        active.url = url
        active.hasLoadedPage = true
        active.isLoading = true
        active.progress = 10
        syncUiState(resetCollapse = true)
        session.loadUri(url)
    }

    private val snifferBridge = SnifferBridge(
        currentPageTitle = { _uiState.value.pageTitle },
        currentPageUrl = { _uiState.value.currentUrl },
        repository = mediaRepository
    )

    val runtime: GeckoRuntime = GeckoRuntimeHolder.getOrCreate(context, snifferBridge, comicBridge)

    private val tabs = mutableListOf<TabEntry>()
    private var activeIndex = 0

    val activeSession: GeckoSession
        get() = tabs[activeIndex].session

    init {
        restorePersistedTabsOrStartFresh()
    }

    fun suggestHistory(query: String, limit: Int = 4): List<VisitedPage> =
        historyStore.suggest(query, limit)

    fun clearHistory() = historyStore.clearHistory()

    fun removeHistoryItem(url: String) = historyStore.removeHistoryItem(url)

    private fun restorePersistedTabsOrStartFresh() {
        val snapshot = historyStore.loadTabs()
        if (snapshot.tabs.isEmpty()) {
            createNewTab(switchTo = true)
            return
        }
        snapshot.tabs.forEach { saved ->
            val settings = GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .useTrackingProtection(false)
                .allowJavascript(true)
                .build()
            val session = GeckoSession(settings).apply { open(runtime) }
            val entry = TabEntry(
                id = saved.id,
                session = session,
                isPrivate = false,
                url = saved.url,
                title = saved.title,
                hasLoadedPage = true,
                sessionStateJson = saved.sessionState
            )
            attachDelegates(entry)
            tabs.add(entry)
            val restoredState = saved.sessionState?.let {
                runCatching { GeckoSession.SessionState.fromString(it) }.getOrNull()
            }
            if (restoredState != null) {
                session.restoreState(restoredState)
            } else {
                session.loadUri(saved.url)
            }
        }
        val targetIdx = snapshot.activeTabId?.let { id -> tabs.indexOfFirst { it.id == id } } ?: -1
        activeIndex = if (targetIdx >= 0) targetIdx else tabs.lastIndex
        mediaRepository.setActiveTab(tabs[activeIndex].id)
        syncActiveSessionStates()
        syncUiState(resetCollapse = true)
    }

    private fun persistNormalTabs() {
        val normalTabs = tabs
            .filter { !it.isPrivate && it.hasLoadedPage && it.url.startsWith("http", true) }
            .map { PersistedTab(it.id, it.url, it.title, it.sessionStateJson) }
        val activeId = tabs.getOrNull(activeIndex)?.takeIf { !it.isPrivate }?.id
        historyStore.saveTabs(normalTabs, activeId)
    }

    private fun syncActiveSessionStates() {
        tabs.forEachIndexed { idx, tab ->
            runCatching { tab.session.setActive(idx == activeIndex) }
        }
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
        syncActiveSessionStates()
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
        syncActiveSessionStates()
        persistNormalTabs()
        syncUiState(resetCollapse = true)
    }

    fun closeTab(tabId: String) {
        val idx = tabs.indexOfFirst { it.id == tabId }
        if (idx < 0) return
        val removed = tabs.removeAt(idx)
        removed.session.close()
        mediaRepository.removeTab(removed.id)

        if (tabs.isEmpty()) {
            persistNormalTabs()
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
        syncActiveSessionStates()
        persistNormalTabs()
        syncUiState(resetCollapse = true)
    }

    fun closeAllTabs() {
        val snapshot = tabs.toList()
        tabs.clear()
        snapshot.forEach {
            it.session.close()
            mediaRepository.removeTab(it.id)
        }
        persistNormalTabs()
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
        active.sessionStateJson = null
        active.progress = 0
        active.isLoading = false
        active.lastScrollY = 0
        persistNormalTabs()
        syncUiState(resetCollapse = true)
    }

    fun closeAll() {
        persistNormalTabs()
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
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                return when (val decision = UrlNavigationGuard.evaluate(request.uri)) {
                    NavigationDecision.Allow -> GeckoResult.fromValue(AllowOrDeny.ALLOW)
                    is NavigationDecision.LoadFallbackUrl -> {
                        session.loadUri(decision.fallbackUrl)
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                    is NavigationDecision.Block -> {
                        _noticeEvent.value = "已拦截外部应用跳转（${decision.scheme}://）"
                        GeckoResult.fromValue(AllowOrDeny.DENY)
                    }
                }
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (url.isNullOrBlank() || url == "about:blank") return
                val previousHost = runCatching { URI(entry.url).host }.getOrNull()
                val newHost = runCatching { URI(url).host }.getOrNull()
                when {
                    previousHost != null && newHost != null && previousHost != newHost -> {
                        mediaRepository.clearForNewPage(entry.id)
                    }
                    entry.url.isNotBlank() && !UrlNavigationGuard.isSamePageRoute(entry.url, url) -> {
                        mediaRepository.markExistingAsPreviousPage(entry.id)
                    }
                }
                entry.url = url
                entry.hasLoadedPage = true
                if (!entry.isPrivate) {
                    historyStore.recordVisit(url, entry.title)
                    persistNormalTabs()
                }
                syncUiState()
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

            override fun onSessionStateChange(
                session: GeckoSession,
                sessionState: GeckoSession.SessionState
            ) {
                if (!entry.isPrivate) {
                    entry.sessionStateJson = sessionState.toString()
                    persistNormalTabs()
                }
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    entry.title = title
                    if (!entry.isPrivate && entry.url.isNotBlank()) {
                        historyStore.updateTitle(entry.url, title)
                        persistNormalTabs()
                    }
                    syncUiState()
                }
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                if (tabs.getOrNull(activeIndex)?.id == entry.id || !fullScreen) {
                    _uiState.update { it.copy(isWebFullscreen = fullScreen) }
                }
            }

            override fun onContextMenu(
                session: GeckoSession,
                screenX: Int,
                screenY: Int,
                element: GeckoSession.ContentDelegate.ContextElement
            ) {
                val url = element.linkUri?.takeIf { it.startsWith("http", true) }
                    ?: element.srcUri?.takeIf { it.startsWith("http", true) }
                    ?: return
                _pendingContextMenu.value = WebContextMenuRequest(
                    targetUrl = url,
                    title = element.title,
                    textContent = element.textContent
                )
            }
        }

        session.promptDelegate = object : GeckoSession.PromptDelegate {
            override fun onAlertPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.AlertPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                _pendingPrompt.value?.dismiss()
                _pendingPrompt.value = WebPromptRequest.Alert(prompt, res)
                return res
            }

            override fun onButtonPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ButtonPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                _pendingPrompt.value?.dismiss()
                _pendingPrompt.value = WebPromptRequest.Confirm(prompt, res)
                return res
            }

            override fun onTextPrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.TextPrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                _pendingPrompt.value?.dismiss()
                _pendingPrompt.value = WebPromptRequest.TextInput(prompt, res)
                return res
            }

            override fun onChoicePrompt(
                session: GeckoSession,
                prompt: GeckoSession.PromptDelegate.ChoicePrompt
            ): GeckoResult<GeckoSession.PromptDelegate.PromptResponse> {
                val res = GeckoResult<GeckoSession.PromptDelegate.PromptResponse>()
                _pendingPrompt.value?.dismiss()
                _pendingPrompt.value = WebPromptRequest.Choice(prompt, res)
                return res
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
