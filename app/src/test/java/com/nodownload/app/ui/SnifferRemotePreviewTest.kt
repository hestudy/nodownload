package com.nodownload.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nodownload.app.download.m3u8.Variant
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.sniffer.SnifferUiState
import com.nodownload.app.ui.theme.NoDownloadTheme
import com.nodownload.app.ui.theme.ObsidianColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class SnifferRemotePreviewTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun selectingPushToRemotePreservesRemoteTargetThroughPreviewConfirm() {
        val masterMedia = DetectedMedia(
            id = "m1",
            url = "https://cdn.example.com/master.m3u8",
            type = MediaType.M3U8,
            pageUrl = "https://example.com/watch",
            pageTitle = "远端试播 M3U8 测试",
            headers = emptyMap(),
            variants = listOf(
                Variant("https://cdn.example.com/1080.m3u8", 5_200_000L, "1920x1080", "avc1", null)
            )
        )
        val mp4Media = DetectedMedia(
            id = "m2",
            url = "https://cdn.example.com/video.mp4",
            type = MediaType.MP4,
            pageUrl = "https://example.com/watch",
            pageTitle = "远端试播 MP4 测试",
            headers = emptyMap(),
            contentLength = 12_000_000L
        )
        val snifferState = SnifferUiState(items = listOf(masterMedia, mp4Media))

        var previewRequest by mutableStateOf<StreamPreviewRequest?>(null)
        val localCalls = mutableListOf<Triple<String, Boolean, Boolean>>()
        val remoteCalls = mutableListOf<Triple<String, Boolean, Boolean>>()

        composeRule.setContent {
            NoDownloadTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianColors.Canvas)
                ) {
                    SnifferSheetContent(
                        snifferState = snifferState,
                        defaultPrivateDownload = false,
                        onDismiss = {},
                        onClearAll = {},
                        onPreview = { media, variant, isPrivate, sendToRemote ->
                            previewRequest = StreamPreviewRequest(
                                media = media,
                                variant = variant,
                                isPrivateDownload = isPrivate,
                                sendToRemote = sendToRemote
                            )
                        },
                        onStartDownload = { media, _, isPrivate ->
                            localCalls += Triple(media.id, isPrivate, false)
                        },
                        remoteConfigured = true,
                        defaultRemoteDownload = false,
                        onStartRemoteDownload = { media, _, isPrivate ->
                            remoteCalls += Triple(media.id, isPrivate, true)
                        }
                    )

                    previewRequest?.let { req ->
                        StreamPreviewCardChrome(
                            request = req,
                            isPlaying = true,
                            isBuffering = false,
                            isMuted = false,
                            currentPosMs = 5_000L,
                            durationMs = 60_000L,
                            errorMessage = null,
                            onToggleMute = {},
                            onScrub = {},
                            onScrubFinished = {},
                            onTogglePlayPause = {},
                            onSeekDelta = {},
                            onConfirmDownload = {
                                if (req.sendToRemote) {
                                    remoteCalls += Triple(req.media.id, req.isPrivateDownload, true)
                                } else {
                                    localCalls += Triple(req.media.id, req.isPrivateDownload, false)
                                }
                                previewRequest = null
                            },
                            onDismiss = { previewRequest = null },
                            playerViewport = { Box(Modifier.fillMaxSize()) }
                        )
                    }
                }
            }
        }

        // 1. Switch to "推给软路由" and preview M3U8 master card
        composeRule.onNodeWithText("推给软路由").performClick()
        composeRule.onNodeWithText("试播").performClick()

        val m3u8Req = previewRequest
        assertNotNull(m3u8Req)
        assertTrue(m3u8Req!!.sendToRemote)
        assertFalse(m3u8Req.isPrivateDownload)

        composeRule.onNodeWithText("确认推给软路由下载").assertIsDisplayed().performClick()
        assertEquals(listOf(Triple("m1", false, true)), remoteCalls)
        assertTrue(localCalls.isEmpty())

        // 2. Also enable private toggle while "推给软路由" is active, and preview compact MP4 card
        composeRule.onNodeWithText("软路由私密加密下载").performClick()
        composeRule.onNodeWithContentDescription("试播预览").performClick()

        val mp4PrivateReq = previewRequest
        assertNotNull(mp4PrivateReq)
        assertTrue(mp4PrivateReq!!.sendToRemote)
        assertTrue(mp4PrivateReq.isPrivateDownload)

        composeRule.onNodeWithText("确认推给软路由私密下载").assertIsDisplayed().performClick()
        assertEquals(
            listOf(Triple("m1", false, true), Triple("m2", true, true)),
            remoteCalls
        )
        assertTrue(localCalls.isEmpty())

        // 3. Switch back to "本机下载" and preview M3U8 card -> should trigger local download
        composeRule.onNodeWithText("本机下载").performClick()
        composeRule.onNodeWithText("试播").performClick()

        val localPrivateReq = previewRequest
        assertNotNull(localPrivateReq)
        assertFalse(localPrivateReq!!.sendToRemote)
        assertTrue(localPrivateReq.isPrivateDownload)

        composeRule.onNodeWithText("确认私密下载").assertIsDisplayed().performClick()
        assertEquals(listOf(Triple("m1", true, false)), localCalls)
        assertEquals(2, remoteCalls.size)
    }
}
