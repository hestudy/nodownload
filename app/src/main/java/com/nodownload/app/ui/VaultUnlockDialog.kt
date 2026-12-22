package com.nodownload.app.ui

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.vault.PinVerifyResult
import com.nodownload.app.vault.VaultRepository

@Composable
fun VaultUnlockDialog(
    vaultRepository: VaultRepository,
    onUnlocked: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val isSetup = remember { !vaultRepository.isConfigured }

    // Setup steps: 0 = Real PIN, 1 = Optional Decoy PIN
    var setupStep by remember { mutableIntStateOf(0) }
    var firstRealPin by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val canUseBiometric = remember(context) {
        if (isSetup || !vaultRepository.isBiometricEnabled) return@remember false
        val bm = BiometricManager.from(context)
        bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun launchBiometric() {
        val activity = context as? FragmentActivity ?: return
        val executor = ContextCompat.getMainExecutor(context)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    vaultRepository.unlockViaBiometric()
                    onUnlocked()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("身份验证")
            .setSubtitle("验证指纹或面容以进入私密空间")
            .setNegativeButtonText("使用 PIN 密码")
            .build()
        prompt.authenticate(info)
    }

    fun onPinComplete(code: String) {
        if (isSetup) {
            if (setupStep == 0) {
                firstRealPin = code
                pinInput = ""
                errorMsg = null
                setupStep = 1
            } else {
                if (code == firstRealPin) {
                    errorMsg = "诱饵密码不能与主密码相同"
                    pinInput = ""
                } else {
                    vaultRepository.setupPins(
                        realPin = firstRealPin,
                        decoyPin = code,
                        enableBiometric = true
                    )
                    onUnlocked()
                }
            }
        } else {
            when (vaultRepository.verifyPinAndUnlock(code)) {
                PinVerifyResult.REAL, PinVerifyResult.DECOY -> onUnlocked()
                PinVerifyResult.INVALID -> {
                    errorMsg = "密码错误，请重试"
                    pinInput = ""
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = ObsidianColors.SheetSurface,
            border = BorderStroke(1.dp, ObsidianColors.BorderBright),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = ObsidianColors.Amber,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = when {
                                !isSetup -> "输入 6 位密码"
                                setupStep == 0 -> "设置主空间密码"
                                else -> "设置诱饵密码（可选）"
                            },
                            color = ObsidianColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = ObsidianColors.TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Text(
                    text = when {
                        !isSetup -> "支持真实密码与诱饵密码，退出后台自动落锁"
                        setupStep == 0 -> "用于加密保护私密空间（AES-256-CTR 全文件加密）"
                        else -> "他人索要密码时输入诱饵密码，将进入独立空白空间"
                    },
                    color = ObsidianColors.TextSecondary,
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center
                )

                // 6 PIN Dots
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 8.dp)
                ) {
                    repeat(6) { idx ->
                        val filled = idx < pinInput.length
                        Box(
                            modifier = Modifier
                                .size(14.dp)
                                .clip(CircleShape)
                                .background(
                                    if (filled) ObsidianColors.Cyan else Color.White.copy(alpha = 0.12f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (filled) ObsidianColors.Cyan else ObsidianColors.BorderBright,
                                    shape = CircleShape
                                )
                        )
                    }
                }

                if (errorMsg != null) {
                    Text(
                        text = errorMsg!!,
                        color = ObsidianColors.Danger,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Numeric Keypad
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9")
                )
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly
                        ) {
                            row.forEach { digit ->
                                PinDigitKey(digit) {
                                    if (pinInput.length < 6) {
                                        errorMsg = null
                                        val next = pinInput + digit
                                        pinInput = next
                                        if (next.length == 6) {
                                            onPinComplete(next)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Bottom row: Biometric/Skip | 0 | Backspace
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .clickable(enabled = canUseBiometric || (isSetup && setupStep == 1)) {
                                    if (isSetup && setupStep == 1) {
                                        vaultRepository.setupPins(
                                            realPin = firstRealPin,
                                            decoyPin = null,
                                            enableBiometric = true
                                        )
                                        onUnlocked()
                                    } else if (canUseBiometric) {
                                        launchBiometric()
                                    }
                                }
                        ) {
                            when {
                                isSetup && setupStep == 1 -> {
                                    Text("跳过", color = ObsidianColors.Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                canUseBiometric -> {
                                    Icon(
                                        imageVector = Icons.Rounded.Fingerprint,
                                        contentDescription = "指纹解锁",
                                        tint = ObsidianColors.Cyan,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                                else -> Spacer(Modifier.size(24.dp))
                            }
                        }

                        PinDigitKey("0") {
                            if (pinInput.length < 6) {
                                errorMsg = null
                                val next = pinInput + "0"
                                pinInput = next
                                if (next.length == 6) {
                                    onPinComplete(next)
                                }
                            }
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(58.dp)
                                .clip(CircleShape)
                                .clickable {
                                    if (pinInput.isNotEmpty()) {
                                        pinInput = pinInput.dropLast(1)
                                    }
                                }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Backspace,
                                contentDescription = "退格",
                                tint = ObsidianColors.TextSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PinDigitKey(digit: String, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(58.dp)
            .clip(CircleShape)
            .background(ObsidianColors.ElevatedCard)
            .border(1.dp, ObsidianColors.BorderHairline, CircleShape)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = digit,
            color = ObsidianColors.TextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
