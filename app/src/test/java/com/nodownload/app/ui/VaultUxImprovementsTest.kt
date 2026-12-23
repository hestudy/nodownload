package com.nodownload.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.nodownload.app.remote.RemoteVaultPullProgress
import com.nodownload.app.ui.theme.NoDownloadTheme
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.vault.CryptoOperationType
import com.nodownload.app.vault.PinVerifyResult
import com.nodownload.app.vault.VaultCryptoTaskProgress
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class VaultUxImprovementsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun configuredVaultAutoTriggersBiometricOnceOnEntry() {
        var biometricTriggerCount = 0

        composeRule.setContent {
            NoDownloadTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianColors.Canvas)
                        .padding(20.dp)
                ) {
                    VaultPinPadContent(
                        isSetup = false,
                        canUseBiometric = true,
                        autoTriggerBiometric = true,
                        onVerifyPin = { PinVerifyResult.INVALID },
                        onSetupComplete = { _, _ -> },
                        onBiometricClick = { biometricTriggerCount++ },
                        onUnlocked = {},
                        onDismiss = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, biometricTriggerCount)

        // Manual tap on fingerprint icon still allows retrying biometric
        composeRule.onNodeWithContentDescription("生物识别解锁").performClick()
        assertEquals(2, biometricTriggerCount)
    }

    @Test
    fun setupOrPinOnlyModeDoesNotAutoTriggerBiometric() {
        var biometricTriggerCount = 0

        composeRule.setContent {
            NoDownloadTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianColors.Canvas)
                        .padding(20.dp)
                ) {
                    VaultPinPadContent(
                        isSetup = true,
                        canUseBiometric = true,
                        autoTriggerBiometric = true,
                        onVerifyPin = { PinVerifyResult.INVALID },
                        onSetupComplete = { _, _ -> },
                        onBiometricClick = { biometricTriggerCount++ },
                        onUnlocked = {},
                        onDismiss = {}
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertEquals(0, biometricTriggerCount)
    }

    @Test
    fun vaultPullProgressListDisplaysCopyProgressAndSupportsCancel() {
        val cancelledIds = mutableListOf<String>()
        val task = RemoteVaultPullProgress(
            videoId = "rv-1",
            title = "远端私密视频测试",
            bytesCopied = 50L * 1024 * 1024,
            totalBytes = 100L * 1024 * 1024,
            speedBytesPerSec = 10L * 1024 * 1024
        )
        assertEquals(0.5f, task.progress, 0.001f)

        composeRule.setContent {
            NoDownloadTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianColors.Canvas)
                        .padding(16.dp)
                ) {
                    VaultPullProgressList(
                        tasks = listOf(task),
                        onCancel = { cancelledIds += it }
                    )
                }
            }
        }

        composeRule.onNodeWithText("远端私密视频测试").assertIsDisplayed()
        composeRule.onNodeWithText("50%").assertIsDisplayed()
        composeRule.onNodeWithText("加密复制至本机 · 保留远端副本", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("取消拉回").performClick()
        assertEquals(listOf("rv-1"), cancelledIds)
    }

    @Test
    fun vaultCryptoProgressListDisplaysEncryptAndDecryptProgress() {
        val encryptTask = VaultCryptoTaskProgress(
            id = "v-enc",
            title = "4K 航拍原片",
            operation = CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT,
            bytesProcessed = 128L * 1024 * 1024,
            totalBytes = 256L * 1024 * 1024,
            speedBytesPerSec = 64L * 1024 * 1024,
            stageLabel = "AES-256-CTR 加密入库中"
        )
        val decryptTask = VaultCryptoTaskProgress(
            id = "v-dec",
            title = "私密视频还原测试",
            operation = CryptoOperationType.DECRYPT_TO_GALLERY,
            bytesProcessed = 75L * 1024 * 1024,
            totalBytes = 100L * 1024 * 1024,
            speedBytesPerSec = 50L * 1024 * 1024,
            stageLabel = "AES-256-CTR 解密中"
        )
        val indeterminateTask = VaultCryptoTaskProgress(
            id = "v-rem",
            title = "软路由大文件入库",
            operation = CryptoOperationType.ENCRYPT_TO_REMOTE_VAULT,
            totalBytes = 512L * 1024 * 1024,
            stageLabel = "软路由端 AES-256 加密入库中…",
            isIndeterminate = true
        )

        composeRule.setContent {
            NoDownloadTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianColors.Canvas)
                        .padding(16.dp)
                ) {
                    VaultCryptoProgressList(
                        tasks = listOf(encryptTask, decryptTask, indeterminateTask)
                    )
                }
            }
        }

        composeRule.onNodeWithText("4K 航拍原片").assertIsDisplayed()
        composeRule.onNodeWithText("50%").assertIsDisplayed()
        composeRule.onNodeWithText("私密视频还原测试").assertIsDisplayed()
        composeRule.onNodeWithText("75%").assertIsDisplayed()
        composeRule.onNodeWithText("软路由大文件入库").assertIsDisplayed()
        composeRule.onNodeWithText("加密中").assertIsDisplayed()
    }
}
