package com.nodownload.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.nodownload.app.browser.BrowserTabInfo
import com.nodownload.app.browser.VisitedPage
import com.nodownload.app.download.ConcurrencyRecommendation
import com.nodownload.app.download.DownloadSettings
import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.download.DownloadTask
import com.nodownload.app.download.EnvironmentSnapshot
import com.nodownload.app.download.Formatters
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.NetworkTier
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.download.m3u8.Variant
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.sniffer.SnifferUiState
import com.nodownload.app.ui.components.LiquidAtmosphereMode
import com.nodownload.app.ui.components.LiquidGlassBackdrop
import com.nodownload.app.ui.components.LiquidGlassSheetSurface
import com.nodownload.app.ui.components.ObsidianConfirmDialogCard
import com.nodownload.app.ui.components.ObsidianDragHandle
import com.nodownload.app.ui.theme.NoDownloadTheme
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.update.ReleaseInfo
import com.nodownload.app.update.UpdateUiState
import com.nodownload.app.vault.PinVerifyResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class UiCraftCaptureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val captureDir: File?
        get() = (System.getenv("UI_CAPTURE_DIR") ?: System.getProperty("ui.capture.dir"))
            ?.takeIf { it.isNotBlank() }
            ?.let { File(it).apply { mkdirs() } }

    private fun saveCapture(name: String, hostView: View? = null) {
        val dir = captureDir ?: return
        composeRule.waitForIdle()
        val bitmap: Bitmap = runCatching {
            composeRule.onRoot().captureToImage().asAndroidBitmap()
        }.getOrElse {
            val v = hostView ?: throw it
            val w = v.width.coerceAtLeast(1)
            val h = v.height.coerceAtLeast(1)
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
                v.draw(Canvas(bmp))
            }
        }
        FileOutputStream(File(dir, "$name.png")).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    fun captureStartPageNormalAndPrivate() {
        var hostView: View? = null
        val sampleHistory = listOf(
            VisitedPage("https://m.bilibili.com/video/BV1xx411c7mD", "4K 航拍中国延时摄影合集 - Bilibili", 1730000000000L),
            VisitedPage("https://www.ted.com/talks/sir_ken_robinson", "Do schools kill creativity? | TED Talks", 1729999000000L),
            VisitedPage("https://vimeo.com/channels/staffpicks", "Vimeo Staff Picks — Cinema Reel", 1729998000000L)
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize().background(ObsidianColors.Canvas)) {
                    StartPageOverlay(
                        useChromeUa = false,
                        isPrivateMode = false,
                        libraryCount = 12,
                        currentVersion = "1.4.0",
                        updateVersionBadge = "1.5.0",
                        updateDownloadPercent = null,
                        history = sampleHistory,
                        onFocusUrlBar = {},
                        onClearHistory = {},
                        onRemoveHistoryItem = {},
                        onToggleUa = {},
                        onTogglePrivate = {},
                        onCheckUpdate = {},
                        onNavigate = {},
                        onOpenLibrary = {}
                    )
                }
            }
        }
        composeRule.onNodeWithText("noDownload").assertIsDisplayed()
        composeRule.onNodeWithText("离线视频库 · 12 个视频").assertIsDisplayed()
        saveCapture("01_start_page_normal", hostView)
    }

    @Test
    fun captureStartPagePrivate() {
        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize().background(ObsidianColors.PrivateCanvas)) {
                    StartPageOverlay(
                        useChromeUa = true,
                        isPrivateMode = true,
                        libraryCount = 4,
                        currentVersion = "1.4.0",
                        updateVersionBadge = null,
                        updateDownloadPercent = null,
                        history = emptyList(),
                        onFocusUrlBar = {},
                        onClearHistory = {},
                        onRemoveHistoryItem = {},
                        onToggleUa = {},
                        onTogglePrivate = {},
                        onCheckUpdate = {},
                        onNavigate = {},
                        onOpenLibrary = {}
                    )
                }
            }
        }
        composeRule.onNodeWithText("无痕浏览中").assertIsDisplayed()
        saveCapture("02_start_page_private", hostView)
    }

    @Test
    fun captureDownloadsActiveAndSwitchTab() {
        var hostView: View? = null
        val tasks = listOf(
            DownloadTask(
                id = "t1",
                title = "纪录片：冰岛极光 4K HDR 航拍特辑",
                url = "https://cdn.example.com/aurora/master.m3u8",
                type = MediaType.M3U8,
                qualityLabel = "1080P",
                status = DownloadStatus.DOWNLOADING,
                progress = 0.64f,
                downloadedBytes = 184L * 1024 * 1024,
                totalBytes = 288L * 1024 * 1024,
                completedSegments = 128,
                totalSegments = 200,
                isAesEncrypted = true,
                speedBytesPerSec = 14_200_000L,
                statusDetail = "并发拉取分片并自动解密 AES-128"
            ),
            DownloadTask(
                id = "t2",
                title = "TED 演讲：创意与教育变革（双轨无损合流）",
                url = "https://cdn.example.com/ted/master.m3u8",
                type = MediaType.M3U8,
                qualityLabel = "720P",
                status = DownloadStatus.REMUXING,
                progress = 0.88f,
                downloadedBytes = 92L * 1024 * 1024,
                totalBytes = 92L * 1024 * 1024,
                isFmp4 = true,
                statusDetail = "MediaMuxer 双轨交织封装 MP4..."
            ),
            DownloadTask(
                id = "t3",
                title = "Bilibili 电影级调色教学完整版",
                url = "https://cdn.example.com/bili/grading.mp4",
                type = MediaType.MP4,
                status = DownloadStatus.PAUSED,
                progress = 0.35f,
                downloadedBytes = 42L * 1024 * 1024,
                totalBytes = 120L * 1024 * 1024,
                isPrivate = true,
                statusDetail = "已暂停 · 支持 Range 断点续传"
            ),
            DownloadTask(
                id = "t4",
                title = "已完成离线样片 1080P",
                url = "https://cdn.example.com/done.mp4",
                type = MediaType.MP4,
                status = DownloadStatus.COMPLETED,
                progress = 1f,
                downloadedBytes = 68L * 1024 * 1024,
                totalBytes = 68L * 1024 * 1024,
                statusDetail = "已完成并写入系统相册",
                outputFilePath = "/tmp/done.mp4"
            )
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    DownloadsScreen(
                        tasks = tasks,
                        concurrencyLabel = "智能推荐 · M3U8 8 / MP4 6",
                        onOpenConcurrencySettings = {},
                        onPause = {},
                        onResume = {},
                        onDelete = {},
                        onPlayCompleted = {},
                        onNavigateToBrowser = {}
                    )
                    FloatingBottomNavBar(
                        current = AppDestination.DOWNLOADS,
                        activeDownloadCount = 3,
                        onSelect = {},
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
        }

        composeRule.onNodeWithText("进行中 (3)").assertIsDisplayed()
        saveCapture("03_downloads_active", hostView)

        // Interactive verification: switch to Completed tab
        composeRule.onNodeWithText("已完成 (1)").performClick()
        composeRule.onNodeWithText("已完成离线样片 1080P").assertIsDisplayed()
    }

    @Test
    fun captureDownloadsEmpty() {
        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    DownloadsScreen(
                        tasks = emptyList(),
                        concurrencyLabel = "智能推荐 · M3U8 6 / MP4 4",
                        onOpenConcurrencySettings = {},
                        onPause = {},
                        onResume = {},
                        onDelete = {},
                        onPlayCompleted = {},
                        onNavigateToBrowser = {}
                    )
                    FloatingBottomNavBar(
                        current = AppDestination.DOWNLOADS,
                        activeDownloadCount = 0,
                        onSelect = {},
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
        }
        composeRule.onNodeWithText("暂无进行中的下载任务").assertIsDisplayed()
        saveCapture("04_downloads_empty", hostView)
    }

    @Test
    fun captureLibraryGridAndVerifySortAndDeleteConfirm() {
        var hostView: View? = null
        val ctx = RuntimeEnvironment.getApplication()
        val thumbCache = VideoThumbnailCache(ctx)
        val previewEngine = VideoFramePreviewEngine(ctx)
        var deletedCount = 0

        val sampleVideos = listOf(
            LibraryVideo("v1", "东京雨夜霓虹延时摄影 4K", "/nonexistent/1.mp4", null, 312L * 1024 * 1024, 524_000L, "2160P", true, 3000L),
            LibraryVideo("v2", "TED 演讲：设计与审美直觉", "/nonexistent/2.mp4", null, 84L * 1024 * 1024, 1140_000L, "1080P", true, 2000L),
            LibraryVideo("v3", "极简咖啡拉花慢动作实录", "/nonexistent/3.mp4", null, 45L * 1024 * 1024, 185_000L, "1080P", true, 4000L),
            LibraryVideo("v4", "阿尔卑斯山脉无人机穿梭", "/nonexistent/4.mp4", null, 196L * 1024 * 1024, 410_000L, "1440P", true, 1000L)
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    LibraryScreen(
                        videos = sampleVideos,
                        thumbnailCache = thumbCache,
                        previewEngine = previewEngine,
                        lastPlayedVideo = sampleVideos.first(),
                        onPlay = {},
                        onHideToVault = {},
                        onShare = {},
                        onDelete = { deletedCount++ },
                        onOpenVaultStealth = {},
                        onNavigateToBrowser = {}
                    )
                    FloatingBottomNavBar(
                        current = AppDestination.LIBRARY,
                        activeDownloadCount = 1,
                        onSelect = {},
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                }
            }
        }

        composeRule.onNodeWithText("排序：最新").assertIsDisplayed()
        saveCapture("05_library_grid", hostView)

        // Verify sort menu actually works
        composeRule.onNodeWithText("排序：最新").performClick()
        composeRule.onNodeWithText("体积从大到小").performClick()
        composeRule.onNodeWithText("排序：最大").assertIsDisplayed()

        // Verify delete triggers confirmation dialog rather than deleting immediately
        composeRule.onAllNodesWithContentDescription("视频操作").onFirst().performClick()
        composeRule.onNodeWithText("删除视频").performClick()
        assertEquals(0, deletedCount)
        composeRule.onNodeWithText("删除离线视频？").assertIsDisplayed()
        saveCapture("05b_delete_confirm_dialog", hostView)
        composeRule.onNodeWithText("确认删除").performClick()
        assertEquals(1, deletedCount)
    }

    @Test
    fun captureSnifferSheetAndFilterInteraction() {
        var hostView: View? = null
        val snifferState = SnifferUiState(
            items = listOf(
                DetectedMedia(
                    id = "m1",
                    url = "https://cdn.example.com/movie/master.m3u8",
                    type = MediaType.M3U8,
                    pageUrl = "https://video.example.com/watch/1",
                    pageTitle = "星际穿越 IMAX 原盘片段（多音轨 HDR）",
                    headers = mapOf("Referer" to "https://video.example.com"),
                    variants = listOf(
                        Variant("https://cdn.example.com/v1080.m3u8", 6_400_000L, "1920x1080", "avc1", "https://cdn.example.com/a.m3u8"),
                        Variant("https://cdn.example.com/v720.m3u8", 3_100_000L, "1280x720", "avc1", "https://cdn.example.com/a.m3u8"),
                        Variant("https://cdn.example.com/v480.m3u8", 1_450_000L, "854x480", "avc1", null),
                        Variant("https://cdn.example.com/v360.m3u8", 780_000L, "640x360", "avc1", null)
                    ),
                    isAesEncrypted = true
                ),
                DetectedMedia(
                    id = "m2",
                    url = "https://cdn.example.com/direct/clip.mp4",
                    type = MediaType.MP4,
                    pageUrl = "https://m.bilibili.com/video/1",
                    pageTitle = "摄影构图大师课第 03 集",
                    headers = emptyMap(),
                    contentLength = 148L * 1024 * 1024
                ),
                DetectedMedia(
                    id = "m3",
                    url = "https://live.example.com/stream.m3u8",
                    type = MediaType.M3U8,
                    pageUrl = "https://live.example.com/room",
                    pageTitle = "NASA 国际空间站地球实时直播",
                    headers = emptyMap(),
                    isLiveStream = true,
                    fromPreviousPage = true
                )
            ),
            filteredAdCount = 4
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.STANDARD) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        LiquidGlassSheetSurface(accent = ObsidianColors.Cyan) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ObsidianDragHandle()
                            }
                            SnifferSheetContent(
                                snifferState = snifferState,
                                defaultPrivateDownload = false,
                                onDismiss = {},
                                onClearAll = {},
                                onPreview = { _, _, _, _ -> },
                                onStartDownload = { _, _, _ -> }
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("已嗅探 3 个视频流").assertIsDisplayed()
        saveCapture("06_sniffer_sheet", hostView)

        // Verify filter switch works
        composeRule.onNodeWithText("MP4 (1)").performClick()
        composeRule.onNodeWithText("摄影构图大师课第 03 集").assertIsDisplayed()
    }

    @Test
    fun captureTabSwitcherSheet() {
        var hostView: View? = null
        val tabs = listOf(
            BrowserTabInfo("t1", "Bilibili 4K 航拍频道", "https://m.bilibili.com/video/1", true, isActive = true, isPrivate = false),
            BrowserTabInfo("t2", "私密影院 · 加密会话", "https://vimeo.com/channels", true, isActive = false, isPrivate = true),
            BrowserTabInfo("t3", "TED Talks: Creative Schools", "https://www.ted.com/talks/1", true, isActive = false, isPrivate = false),
            BrowserTabInfo("t4", "", "", false, isActive = false, isPrivate = false)
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.STANDARD) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        LiquidGlassSheetSurface {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ObsidianDragHandle()
                            }
                            TabSwitcherSheetContent(
                                tabs = tabs,
                                tabSniffedCounts = mapOf("t1" to 3, "t2" to 1),
                                onSelectTab = {},
                                onCloseTab = {},
                                onNewTab = {},
                                onNewPrivateTab = {},
                                onCloseAll = {},
                                onDismiss = {}
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("标签页管理 (4)").assertIsDisplayed()
        saveCapture("07_tab_switcher", hostView)
    }

    @Test
    fun captureConcurrencySettingsSheet() {
        var hostView: View? = null
        val rec = ConcurrencyRecommendation(
            m3u8Concurrency = 8,
            mp4Threads = 6,
            headline = "推荐 M3U8 8 协程 / MP4 6 线程",
            reason = "高速 Wi-Fi · 约 240 Mbps · 8 核 CPU · 12.0 GB 内存 · 兼顾吞吐与防 CDN 限流",
            snapshot = EnvironmentSnapshot(
                cpuCores = 8,
                totalRamGb = 12.0,
                isLowRamDevice = false,
                isPowerSaveMode = false,
                networkTier = NetworkTier.WIFI_FAST,
                isMetered = false,
                downstreamMbps = 240
            )
        )
        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.STANDARD) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        LiquidGlassSheetSurface(accent = ObsidianColors.Cyan) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ObsidianDragHandle()
                            }
                            ConcurrencySettingsContent(
                                settings = DownloadSettings(autoRecommend = true, customM3u8Concurrency = 8, customMp4Threads = 6),
                                recommendation = rec,
                                onRefreshRecommendation = {},
                                onToggleAuto = {},
                                onChangeM3u8 = {},
                                onChangeMp4 = {},
                                onApplyRecommended = {},
                                onDismiss = {}
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("下载并发调优").assertIsDisplayed()
        saveCapture("08_concurrency_sheet", hostView)
    }

    @Test
    fun captureVaultPinUnlockAndErrorState() {
        var hostView: View? = null
        var unlocked = false
        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.VAULT) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        VaultPinPadContent(
                            isSetup = false,
                            canUseBiometric = true,
                            onVerifyPin = { if (it == "123456") PinVerifyResult.REAL else PinVerifyResult.INVALID },
                            onSetupComplete = { _, _ -> },
                            onBiometricClick = {},
                            onUnlocked = { unlocked = true },
                            onDismiss = {}
                        )
                    }
                }
            }
        }

        // Enter 3 digits to show active animated dots state
        composeRule.onNodeWithText("1").performClick()
        composeRule.onNodeWithText("2").performClick()
        composeRule.onNodeWithText("3").performClick()
        saveCapture("09_vault_pin_unlock", hostView)

        // Complete wrong PIN and verify error feedback
        composeRule.onNodeWithText("9").performClick()
        composeRule.onNodeWithText("9").performClick()
        composeRule.onNodeWithText("9").performClick()
        composeRule.onNodeWithText("密码错误，请重新输入").assertIsDisplayed()
        assertTrue(!unlocked)
    }

    @Test
    fun captureUpdateDialogAndStreamPreview() {
        var hostView: View? = null
        val release = ReleaseInfo(
            tagName = "v1.5.0",
            versionName = "1.5.0",
            title = "v1.5.0 界面与交互全面升级",
            releaseNotes = "## 本次更新\n- 全面焕新暗色视觉层级与触控反馈体验\n- 播放器新增左右双击快进/退与自动隐藏控制栏\n- 离线视频库新增多维排序、实时搜索与防误删确认",
            htmlUrl = "https://github.com/example/nodownload/releases/tag/v1.5.0",
            publishedAt = "2026-12-22T00:00:00Z",
            apkName = "noDownload-v1.5.0-arm64-v8a-release.apk",
            apkDownloadUrl = "https://example.com/app.apk",
            apkSizeBytes = 48L * 1024 * 1024,
            sha256Url = null,
            expectedSha256 = null
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.STANDARD) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        UpdateDialogContent(
                            state = UpdateUiState.UpdateAvailable(release = release, currentVersion = "1.4.0"),
                            currentVersion = "1.4.0",
                            canInstallNow = true,
                            onStartDownload = {},
                            onCancelDownload = {},
                            onSkipVersion = {},
                            onRetryCheck = {},
                            onTriggerInstall = {},
                            onOpenExternalUrl = {},
                            onDismiss = {}
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("发现新版本").assertIsDisplayed()
        saveCapture("10_update_dialog", hostView)
    }

    @Test
    fun captureStreamPreviewDialog() {
        var hostView: View? = null
        val media = DetectedMedia(
            id = "p1",
            url = "https://cdn.example.com/stream/master.m3u8",
            type = MediaType.M3U8,
            pageUrl = "https://example.com",
            pageTitle = "BBC 地球脉动 4K 杜比视界预览片段",
            headers = emptyMap()
        )
        val variant = Variant("https://cdn.example.com/1080.m3u8", 5_200_000L, "1920x1080", "avc1", "https://cdn.example.com/a.m3u8")

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.STANDARD) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        StreamPreviewCardChrome(
                        request = StreamPreviewRequest(media = media, variant = variant, isPrivateDownload = false),
                        isPlaying = true,
                        isBuffering = false,
                        isMuted = false,
                        currentPosMs = 42_000L,
                        durationMs = 245_000L,
                        errorMessage = null,
                        onToggleMute = {},
                        onScrub = {},
                        onScrubFinished = {},
                        onTogglePlayPause = {},
                        onSeekDelta = {},
                        onConfirmDownload = {},
                        onDismiss = {},
                        playerViewport = {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF0F2038), Color(0xFF1D4E73), Color(0xFF0C1829))
                                        )
                                    )
                            )
                        }
                    )
                }
            }
        }
        }
        composeRule.onNodeWithText("确认下载此视频").assertIsDisplayed()
        saveCapture("11_stream_preview", hostView)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w360dp-h780dp-xhdpi")
    fun captureCompact360dpViewport() {
        var hostView: View? = null
        val snifferState = SnifferUiState(
            items = listOf(
                DetectedMedia(
                    id = "c1",
                    url = "https://cdn.example.com/compact/master.m3u8",
                    type = MediaType.M3U8,
                    pageUrl = "https://example.com",
                    pageTitle = "窄屏测试超长标题视频片段_2026_1080P_HDR_完整无删减版",
                    headers = emptyMap(),
                    variants = listOf(
                        Variant("https://cdn.example.com/1.m3u8", 6_800_000L, "1920x1080", "avc1", "https://cdn.example.com/a.m3u8"),
                        Variant("https://cdn.example.com/2.m3u8", 3_200_000L, "1280x720", "avc1", "https://cdn.example.com/a.m3u8"),
                        Variant("https://cdn.example.com/3.m3u8", 1_600_000L, "854x480", "avc1", null),
                        Variant("https://cdn.example.com/4.m3u8", 800_000L, "640x360", "avc1", null),
                        Variant("https://cdn.example.com/5.m3u8", 400_000L, "426x240", "avc1", null)
                    ),
                    isAesEncrypted = true
                )
            ),
            filteredAdCount = 2
        )

        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.PRIVATE) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        LiquidGlassSheetSurface(accent = ObsidianColors.Amber) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ObsidianDragHandle()
                            }
                            SnifferSheetContent(
                                snifferState = snifferState,
                                defaultPrivateDownload = true,
                                onDismiss = {},
                                onClearAll = {},
                                onPreview = { _, _, _, _ -> },
                                onStartDownload = { _, _, _ -> }
                            )
                        }
                    }
                }
            }
        }
        composeRule.onNodeWithText("已嗅探 1 个视频流").assertIsDisplayed()
        saveCapture("12_compact_360dp_sniffer", hostView)
    }

    @Test
    fun captureDeleteConfirmDialogCard() {
        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            NoDownloadTheme {
                LiquidGlassBackdrop(mode = LiquidAtmosphereMode.STANDARD) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        ObsidianConfirmDialogCard(
                            title = "删除离线视频？",
                            message = "将彻底删除「东京雨夜霓虹延时摄影 4K」(${Formatters.formatBytes(312L * 1024 * 1024)}) 及其相册副本，此操作不可撤销。",
                            confirmText = "确认删除",
                            onConfirm = {},
                            onDismiss = {}
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithText("删除离线视频？").assertIsDisplayed()
        saveCapture("13_delete_confirm_dialog", hostView)
    }
}
