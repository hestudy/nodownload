package com.nodownload.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.remote.RemoteFile
import com.nodownload.app.remote.RemoteVaultVideo
import com.nodownload.app.ui.theme.NoDownloadTheme
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.vault.CryptoOperationType
import com.nodownload.app.vault.VaultCryptoTaskProgress
import com.nodownload.app.vault.VaultRepository
import com.nodownload.app.vault.VaultVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class VideoLivePreviewAndCryptoUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun libraryScreenShowsCryptoProgressAndSupportsRemoteLongPressLivePreviewFallback() {
        val ctx = RuntimeEnvironment.getApplication()
        val thumbCache = VideoThumbnailCache(ctx)
        val previewEngine = VideoFramePreviewEngine(ctx)

        val localVideo = LibraryVideo(
            id = "loc-1",
            title = "本机加密进度样片",
            filePath = "/nonexistent/loc1.mp4",
            mediaStoreUri = null,
            sizeBytes = 200L * 1024 * 1024,
            durationMs = 120_000L,
            resolutionLabel = "1080P",
            syncedToGallery = true,
            addedAt = 1000L
        )
        val remoteFile = RemoteFile(
            id = "rem-1",
            title = "软路由实时帧样片",
            fileName = "rem-1.mp4",
            sizeBytes = 350L * 1024 * 1024,
            durationMs = 180_000L,
            resolutionLabel = "1080P",
            addedAt = 2000L
        )
        val localCrypto = VaultCryptoTaskProgress(
            id = "loc-1",
            title = "本机加密进度样片",
            operation = CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT,
            bytesProcessed = 80L * 1024 * 1024,
            totalBytes = 200L * 1024 * 1024,
            speedBytesPerSec = 40L * 1024 * 1024,
            stageLabel = "AES-256-CTR 加密入库中"
        )
        val remoteCrypto = VaultCryptoTaskProgress(
            id = "rem-1",
            title = "软路由实时帧样片",
            operation = CryptoOperationType.ENCRYPT_TO_REMOTE_VAULT,
            totalBytes = 350L * 1024 * 1024,
            stageLabel = "软路由端 AES-256 加密入库中…",
            isIndeterminate = true
        )

        var hideLocalClicks = 0
        val playedRemoteIds = mutableListOf<String>()

        composeRule.setContent {
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize().background(ObsidianColors.Canvas)) {
                    LibraryScreen(
                        videos = listOf(localVideo),
                        thumbnailCache = thumbCache,
                        previewEngine = previewEngine,
                        lastPlayedVideo = null,
                        onPlay = {},
                        onHideToVault = { hideLocalClicks++ },
                        onShare = {},
                        onDelete = {},
                        onOpenVaultStealth = {},
                        remoteConfigured = true,
                        remoteFiles = listOf(remoteFile),
                        localCryptoTasks = listOf(localCrypto),
                        remoteCryptoTasks = listOf(remoteCrypto),
                        onPlayRemote = { playedRemoteIds += it.id }
                    )
                }
            }
        }

        // 1. Switch to Remote tab first: verify indeterminate remote crypto progress & long-press live frame preview
        composeRule.onNodeWithText("软路由库 (1)").performClick()
        composeRule.onNodeWithText("加密中…").assertIsDisplayed()
        composeRule.onNodeWithText("软路由端 AES-256 加密入库中…", substring = true).assertIsDisplayed()

        // Long-press remote card triggers live preview mode -> without okHttpClient falls back cleanly to 暂无实时帧 (never infinite spin)
        composeRule.onAllNodesWithText("软路由实时帧样片").onLast().performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("暂无实时帧").assertIsDisplayed()

        // Tap remote card exits preview and plays
        composeRule.onAllNodesWithText("软路由实时帧样片").onLast().performClick()
        assertEquals(listOf("rem-1"), playedRemoteIds)

        // 2. Switch back to Local tab: verify determinate progress banner + card badge + disabled duplicate hide menu item
        composeRule.onNodeWithText("本机视频 (1)").performClick()
        composeRule.onNodeWithText("40%").assertIsDisplayed()
        composeRule.onNodeWithText("加密中 40%").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("视频操作").performClick()
        composeRule.onNodeWithText("正在加密入库 (40%)…").assertIsDisplayed().assertIsNotEnabled().performClick()
        assertEquals("Disabled menu item must not trigger duplicate hide", 0, hideLocalClicks)
    }

    @Test
    fun vaultScreenShowsDecryptProgressAndSupportsRemoteVaultLongPressPreview() {
        val ctx = RuntimeEnvironment.getApplication()
        val exporter = MediaStoreExporter(ctx)
        val thumbCache = VideoThumbnailCache(ctx)
        val testKey = ByteArray(32) { (it + 1).toByte() }
        val vaultRepo = VaultRepository(ctx, exporter, thumbCache, customKeyProvider = { testKey })
        val previewEngine = VideoFramePreviewEngine(ctx)

        val localVaultVideo = VaultVideo(
            id = "vv-1",
            title = "保险箱解密样片",
            encryptedFilePath = "/nonexistent/vv1.enc",
            encryptedThumbPath = null,
            sizeBytes = 100L * 1024 * 1024,
            durationMs = 90_000L,
            resolutionLabel = "1080P",
            addedAt = 1000L
        )
        val remoteVaultVideo = RemoteVaultVideo(
            id = "rv-1",
            title = "软路由密文实时帧测试",
            sizeBytes = 250L * 1024 * 1024,
            durationMs = 150_000L,
            resolutionLabel = "720P",
            addedAt = 2000L
        )
        val decryptTask = VaultCryptoTaskProgress(
            id = "vv-1",
            title = "保险箱解密样片",
            operation = CryptoOperationType.DECRYPT_TO_GALLERY,
            bytesProcessed = 60L * 1024 * 1024,
            totalBytes = 100L * 1024 * 1024,
            speedBytesPerSec = 30L * 1024 * 1024,
            stageLabel = "AES-256-CTR 解密中"
        )

        var unhideClicks = 0

        composeRule.setContent {
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize().background(ObsidianColors.Canvas)) {
                    VaultScreen(
                        videos = listOf(localVaultVideo),
                        vaultRepository = vaultRepo,
                        previewEngine = previewEngine,
                        onPlay = {},
                        onUnhideToGallery = { unhideClicks++ },
                        onDelete = {},
                        onLock = {},
                        remoteConfigured = true,
                        remoteVaultVideos = listOf(remoteVaultVideo),
                        cryptoTasks = listOf(decryptTask)
                    )
                }
            }
        }

        // 1. Switch to Remote Vault tab first: long-press card -> enters 密文实时帧 & falls back cleanly to 暂无实时帧
        composeRule.onNodeWithText("软路由私密库 (1)").performClick()
        composeRule.onNodeWithText("软路由密文实时帧测试").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("密文实时帧").assertIsDisplayed()
        composeRule.onNodeWithText("暂无实时帧").assertIsDisplayed()

        // 2. Switch back to Local Vault tab: decrypt progress banner + card badge + disabled duplicate unhide action
        composeRule.onNodeWithText("本机保险箱 (1)").performClick()
        composeRule.onNodeWithText("60%").assertIsDisplayed()
        composeRule.onNodeWithText("解密中 60%").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("更多操作").performClick()
        composeRule.onNodeWithText("正在解密还原 (60%)…").assertIsDisplayed().assertIsNotEnabled().performClick()
        assertEquals("Disabled menu item must not trigger duplicate unhide", 0, unhideClicks)
    }

    @Test
    fun remoteExtractorAutoWarmUpRequiresCachedPrefixAndHealthyBuffer() {
        assertFalse(shouldAutoWarmUpRemoteExtractor(hasCachedPrefix = false, bufferedAheadMs = 30_000L))
        assertFalse(shouldAutoWarmUpRemoteExtractor(hasCachedPrefix = true, bufferedAheadMs = 0L))
        assertFalse(shouldAutoWarmUpRemoteExtractor(hasCachedPrefix = true, bufferedAheadMs = 9_999L))
        assertTrue(shouldAutoWarmUpRemoteExtractor(hasCachedPrefix = true, bufferedAheadMs = 10_000L))
        assertTrue(shouldAutoWarmUpRemoteExtractor(hasCachedPrefix = true, bufferedAheadMs = 25_000L))
    }

    @Test
    fun downloadsScreenPausesRemoteTaskPollingWhileVideoIsPlaying() {
        var refreshCalls = 0
        composeRule.setContent {
            NoDownloadTheme {
                Box(modifier = Modifier.fillMaxSize().background(ObsidianColors.Canvas)) {
                    DownloadsScreen(
                        tasks = emptyList(),
                        concurrencyLabel = "智能推荐",
                        onOpenConcurrencySettings = {},
                        onPause = {},
                        onResume = {},
                        onDelete = {},
                        onPlayCompleted = {},
                        remoteConfigured = true,
                        remoteTasks = emptyList(),
                        onRefreshRemoteTasks = { refreshCalls++ },
                        isVideoPlaying = true
                    )
                }
            }
        }
        composeRule.onNodeWithText("软路由 (0)").performClick()
        composeRule.waitForIdle()
        assertEquals("Remote task polling must stay paused during video playback", 0, refreshCalls)
    }

    @Test
    fun gestureSeekMathScalesAcrossShortAndLongVideosAndClampsBounds() {
        // Short clip (30s): full-width swipe covers full 30s
        assertEquals(
            15_000L,
            computeGestureSeekTargetMs(startPosMs = 0L, deltaPx = 500f, viewportWidthPx = 1000f, durationMs = 30_000L)
        )
        // Normal video (10m = 600s): 28% = 168s full-width span -> half-width right = +84s
        assertEquals(
            144_000L,
            computeGestureSeekTargetMs(startPosMs = 60_000L, deltaPx = 500f, viewportWidthPx = 1000f, durationMs = 600_000L)
        )
        // Long movie (2h = 7200s): capped at 180s full-width span -> half-width left = -90s
        assertEquals(
            210_000L,
            computeGestureSeekTargetMs(startPosMs = 300_000L, deltaPx = -500f, viewportWidthPx = 1000f, durationMs = 7_200_000L)
        )
        // Clamps cleanly at 0 and durationMs
        assertEquals(
            0L,
            computeGestureSeekTargetMs(startPosMs = 10_000L, deltaPx = -800f, viewportWidthPx = 1000f, durationMs = 600_000L)
        )
        assertEquals(
            600_000L,
            computeGestureSeekTargetMs(startPosMs = 590_000L, deltaPx = 800f, viewportWidthPx = 1000f, durationMs = 600_000L)
        )
    }

    @Test
    fun longPressBoostSpeedAndFormattingWorkAsExpected() {
        assertEquals(2.0f, resolveLongPressBoostSpeed(0.75f), 0.001f)
        assertEquals(2.0f, resolveLongPressBoostSpeed(1.0f), 0.001f)
        assertEquals(2.0f, resolveLongPressBoostSpeed(1.5f), 0.001f)
        assertEquals(3.0f, resolveLongPressBoostSpeed(2.0f), 0.001f)
        assertEquals(3.0f, resolveLongPressBoostSpeed(3.0f), 0.001f)

        assertEquals("+15s", formatSignedSeekDelta(15_000L))
        assertEquals("-8s", formatSignedSeekDelta(-8_000L))
        assertEquals("+01:24", formatSignedSeekDelta(84_000L))
        assertEquals("-02:05", formatSignedSeekDelta(-125_000L))

        assertEquals("0.5x", formatSpeedLabel(0.5f))
        assertEquals("0.75x", formatSpeedLabel(0.75f))
        assertEquals("1.0x", formatSpeedLabel(1.0f))
        assertEquals("1.25x", formatSpeedLabel(1.25f))
        assertEquals("2.0x", formatSpeedLabel(2.0f))
        assertEquals("3.0x", formatSpeedLabel(3.0f))
    }
}
