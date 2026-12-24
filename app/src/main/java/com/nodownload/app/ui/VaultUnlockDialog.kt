package com.nodownload.app.ui

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nodownload.app.ui.components.EnableLiquidWindowBlur
import com.nodownload.app.ui.components.LiquidGlassTier
import com.nodownload.app.ui.components.ObsidianBadge
import com.nodownload.app.ui.components.ObsidianCard
import com.nodownload.app.ui.components.ObsidianIconButton
import com.nodownload.app.ui.components.liquidGlassSurface
import com.nodownload.app.ui.components.tactileClickable
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import com.nodownload.app.vault.PinVerifyResult
import com.nodownload.app.vault.VaultRepository
import kotlin.math.roundToInt

@Composable
fun VaultUnlockDialog(
    vaultRepository: VaultRepository,
    onUnlocked: () -> Unit,
    onDismiss: () -> Unit,
    requirePinOnly: Boolean = false
) {
    val context = LocalContext.current
    val isSetup = remember { !vaultRepository.isConfigured }

    val canUseBiometric = remember(context, isSetup, requirePinOnly) {
        if (isSetup || requirePinOnly || !vaultRepository.isBiometricEnabled) return@remember false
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

    Dialog(onDismissRequest = onDismiss) {
        EnableLiquidWindowBlur()
        VaultPinPadContent(
            isSetup = isSetup,
            canUseBiometric = canUseBiometric,
            autoTriggerBiometric = !requirePinOnly,
            onVerifyPin = { code -> vaultRepository.verifyPinAndUnlock(code) },
            onSetupComplete = { realPin, decoyPin ->
                vaultRepository.setupPins(realPin = realPin, decoyPin = decoyPin, enableBiometric = true)
            },
            onBiometricClick = { launchBiometric() },
            onUnlocked = onUnlocked,
            onDismiss = onDismiss
        )
    }
}

@Composable
internal fun VaultPinPadContent(
    isSetup: Boolean,
    canUseBiometric: Boolean,
    onVerifyPin: (String) -> PinVerifyResult,
    onSetupComplete: (realPin: String, decoyPin: String?) -> Unit,
    onBiometricClick: () -> Unit,
    onUnlocked: () -> Unit,
    onDismiss: () -> Unit,
    autoTriggerBiometric: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    var setupStep by remember { mutableIntStateOf(0) }
    var firstRealPin by remember { mutableStateOf("") }
    var pinInput by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var shakeTrigger by remember { mutableIntStateOf(0) }

    LaunchedEffect(isSetup, canUseBiometric, autoTriggerBiometric) {
        if (!isSetup && canUseBiometric && autoTriggerBiometric) {
            onBiometricClick()
        }
    }

    val shakeOffset = remember { Animatable(0f) }
    LaunchedEffect(shakeTrigger) {
        if (shakeTrigger == 0) return@LaunchedEffect
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        for (target in listOf(14f, -14f, 10f, -10f, 5f, -5f, 0f)) {
            shakeOffset.animateTo(target, animationSpec = tween(42))
        }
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
                    shakeTrigger++
                } else {
                    onSetupComplete(firstRealPin, code)
                    onUnlocked()
                }
            }
        } else {
            when (onVerifyPin(code)) {
                PinVerifyResult.REAL, PinVerifyResult.DECOY -> onUnlocked()
                PinVerifyResult.INVALID -> {
                    errorMsg = "密码错误，请重新输入"
                    pinInput = ""
                    shakeTrigger++
                }
            }
        }
    }

    fun appendDigit(digit: String) {
        if (pinInput.length < 6) {
            errorMsg = null
            val next = pinInput + digit
            pinInput = next
            if (next.length == 6) {
                onPinComplete(next)
            }
        }
    }

    ObsidianCard(
        shape = RoundedCornerShape(30.dp),
        containerColor = ObsidianColors.GlassVaultElevated,
        accentBorder = if (errorMsg != null) ObsidianColors.Danger else ObsidianColors.Amber,
        borderWidth = 1.dp,
        tier = LiquidGlassTier.ELEVATED,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Unified centered header axis with top-right close button
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 36.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ObsidianColors.Amber.copy(alpha = 0.16f))
                            .border(1.dp, ObsidianColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = ObsidianColors.Amber,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    AnimatedContent(
                        targetState = if (!isSetup) -1 else setupStep,
                        transitionSpec = {
                            (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 4 } + fadeIn(tween(180))) togetherWith
                                (slideOutHorizontally(tween(150)) { -it / 4 } + fadeOut(tween(130)))
                        },
                        label = "vaultStepHeader"
                    ) { stepState ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = when (stepState) {
                                    -1 -> "解锁私密空间"
                                    0 -> "设置主空间密码"
                                    else -> "设置诱饵密码（可选）"
                                },
                                color = ObsidianColors.TextPrimary,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                textAlign = TextAlign.Center
                            )
                            if (stepState >= 0) {
                                ObsidianBadge(
                                    text = "步骤 ${stepState + 1} / 2",
                                    color = ObsidianColors.Amber
                                )
                            }
                        }
                    }
                }
                ObsidianIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    size = 34.dp,
                    iconSize = 17.dp,
                    tint = ObsidianColors.TextSecondary,
                    containerColor = ObsidianColors.GlassVaultDroplet,
                    borderColor = ObsidianColors.Amber.copy(alpha = 0.25f),
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.TopEnd)
                )
            }

            // Neutral unlock subtitle: never disclose decoy PIN existence on lock screen
            Text(
                text = when {
                    !isSetup -> "请输入 6 位私密空间密码"
                    setupStep == 0 -> "用于加密保护本地密文视频（AES-256-CTR）"
                    else -> "他人索要密码时输入诱饵密码，将展示独立空白空间"
                },
                color = ObsidianColors.TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center
            )

            // 6 Animated PIN Dots with Error Shake & clear empty-slot contrast
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .offset { IntOffset(shakeOffset.value.roundToInt(), 0) }
            ) {
                repeat(6) { idx ->
                    val filled = idx < pinInput.length
                    val dotScale by animateFloatAsState(
                        targetValue = if (filled) 1.18f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium
                        ),
                        label = "pinDotScale"
                    )
                    val dotColor by animateColorAsState(
                        targetValue = when {
                            errorMsg != null -> ObsidianColors.Danger.copy(alpha = 0.7f)
                            filled -> ObsidianColors.Amber
                            else -> Color.White.copy(alpha = 0.14f)
                        },
                        animationSpec = tween(150),
                        label = "pinDotColor"
                    )
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .graphicsLayer {
                                scaleX = dotScale
                                scaleY = dotScale
                            }
                            .clip(CircleShape)
                            .background(dotColor)
                            .border(
                                width = 1.25.dp,
                                color = when {
                                    errorMsg != null -> ObsidianColors.Danger
                                    filled -> ObsidianColors.Amber
                                    else -> Color.White.copy(alpha = 0.34f)
                                },
                                shape = CircleShape
                            )
                    )
                }
            }

            if (errorMsg != null) {
                Text(
                    text = errorMsg!!,
                    color = ObsidianColors.Danger,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Tactile Numeric Keypad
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
                            PinDigitKey(digit) { appendDigit(digit) }
                        }
                    }
                }

                    // Bottom row: Biometric/Skip | 0 | Backspace (matched circular containers)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val showLeftAction = canUseBiometric || (isSetup && setupStep == 1)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(64.dp)
                                .then(
                                    if (showLeftAction) {
                                        Modifier.liquidGlassSurface(
                                            shape = CircleShape,
                                            tier = LiquidGlassTier.DROPLET,
                                            tint = ObsidianColors.GlassVaultDroplet,
                                            accent = if (canUseBiometric) ObsidianColors.Amber else ObsidianColors.Cyan,
                                            borderWidth = 0.9.dp,
                                            cornerRadiusHint = 32.dp
                                        )
                                    } else Modifier.clip(CircleShape)
                                )
                                .tactileClickable(
                                    enabled = showLeftAction,
                                    pressedScale = 0.90f,
                                    haptic = true
                                ) {
                                    if (isSetup && setupStep == 1) {
                                        onSetupComplete(firstRealPin, null)
                                        onUnlocked()
                                    } else if (canUseBiometric) {
                                        onBiometricClick()
                                    }
                                }
                        ) {
                            when {
                                isSetup && setupStep == 1 -> {
                                    Text("跳过", color = ObsidianColors.Cyan, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                }
                                canUseBiometric -> {
                                    Icon(
                                        imageVector = Icons.Rounded.Fingerprint,
                                        contentDescription = "生物识别解锁",
                                        tint = ObsidianColors.Amber,
                                        modifier = Modifier.size(26.dp)
                                    )
                                }
                                else -> Spacer(Modifier.size(24.dp))
                            }
                        }

                        PinDigitKey("0") { appendDigit("0") }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(64.dp)
                                .liquidGlassSurface(
                                    shape = CircleShape,
                                    tier = LiquidGlassTier.DROPLET,
                                    tint = ObsidianColors.GlassVaultDroplet,
                                    accent = ObsidianColors.Amber.copy(alpha = 0.5f),
                                    borderWidth = 0.9.dp,
                                    cornerRadiusHint = 32.dp
                                )
                                .tactileClickable(
                                    enabled = pinInput.isNotEmpty(),
                                    pressedScale = 0.90f,
                                    haptic = true
                                ) {
                                    if (pinInput.isNotEmpty()) {
                                        pinInput = pinInput.dropLast(1)
                                    }
                                }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Backspace,
                                contentDescription = "退格",
                                tint = if (pinInput.isNotEmpty()) ObsidianColors.TextPrimary else ObsidianColors.TextMuted.copy(alpha = 0.45f),
                                modifier = Modifier.size(22.dp)
                            )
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
            .size(64.dp)
            .liquidGlassSurface(
                shape = CircleShape,
                tier = LiquidGlassTier.DROPLET,
                tint = ObsidianColors.GlassVaultDroplet,
                accent = ObsidianColors.Amber.copy(alpha = 0.45f),
                borderWidth = 0.9.dp,
                cornerRadiusHint = 32.dp,
                highlightBoost = 0.95f
            )
            .tactileClickable(pressedScale = 0.90f, haptic = true, onClick = onClick)
    ) {
        Text(
            text = digit,
            style = ObsidianType.Telemetry,
            color = ObsidianColors.TextPrimary,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
