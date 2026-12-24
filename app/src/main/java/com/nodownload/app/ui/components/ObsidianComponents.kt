package com.nodownload.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nodownload.app.ui.theme.ObsidianColors
import com.nodownload.app.ui.theme.ObsidianType
import kotlin.math.abs

object ObsidianMotion {
    const val ScreenEnterMs = 240
    const val ScreenExitMs = 170
    const val FastMs = 160
    const val MediumMs = 240

    val SnappySpring = spring<Float>(
        dampingRatio = 0.68f,
        stiffness = 620f
    )

    val FluidSpring = spring<Float>(
        dampingRatio = 0.78f,
        stiffness = 420f
    )
}

/**
 * Tactile spring scale-down + subtle liquid press sheen + bounded specular ripple on tap.
 * Clickable is registered BEFORE graphicsLayer scaling so the touch hit box never shrinks mid-press.
 * Honors Android reduced-motion settings cleanly.
 */
fun Modifier.tactileClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    pressedAlpha: Float = 0.90f,
    rippleColor: Color = Color(0xFFE0F2FE),
    haptic: Boolean = false,
    onClick: () -> Unit
): Modifier = composed {
    val reducedMotion = rememberReducedMotion()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) pressedScale else 1f,
        animationSpec = ObsidianMotion.SnappySpring,
        label = "tactileScale"
    )
    val pressAlpha by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedAlpha else 1f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 90),
        label = "tactileAlpha"
    )
    this
        .clickable(
            interactionSource = interactionSource,
            indication = ripple(bounded = true, color = rippleColor),
            enabled = enabled
        ) {
            if (haptic) {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            onClick()
        }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = pressAlpha
        }
}

/**
 * Tactile press scale + bounded ripple supporting both click and long-click.
 * Hit target stays stable by registering combinedClickable before graphicsLayer scale.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tactileCombinedClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    rippleColor: Color = Color(0xFFE0F2FE),
    hapticOnLongClick: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit
): Modifier = composed {
    val reducedMotion = rememberReducedMotion()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) pressedScale else 1f,
        animationSpec = ObsidianMotion.SnappySpring,
        label = "tactileCombinedScale"
    )
    this
        .combinedClickable(
            interactionSource = interactionSource,
            indication = ripple(bounded = true, color = rippleColor),
            enabled = enabled,
            onClick = onClick,
            onLongClick = {
                if (hapticOnLongClick) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                }
                onLongClick()
            }
        )
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
}

/**
 * Smooth vertical rolling counter transition for live tab counts, sniffed badges, and active task totals.
 */
@Composable
fun AnimatedCounterText(
    count: Int,
    style: TextStyle = ObsidianType.Telemetry,
    color: Color = ObsidianColors.TextPrimary,
    fontSize: TextUnit = 12.sp,
    modifier: Modifier = Modifier
) {
    AnimatedContent(
        targetState = count,
        transitionSpec = {
            if (targetState > initialState) {
                (slideInVertically(tween(190, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(160))) togetherWith
                    (slideOutVertically(tween(150)) { -it / 2 } + fadeOut(tween(120)))
            } else {
                (slideInVertically(tween(190, easing = FastOutSlowInEasing)) { -it / 2 } + fadeIn(tween(160))) togetherWith
                    (slideOutVertically(tween(150)) { it / 2 } + fadeOut(tween(120)))
            }
        },
        modifier = modifier,
        label = "animatedCounter"
    ) { value ->
        Text(
            text = "$value",
            style = style,
            color = color,
            fontSize = fontSize,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * Animated icon swapper (e.g., Play <-> Pause, Mute <-> Unmute, Reload <-> Stop).
 */
@Composable
fun AnimatedMorphIcon(
    icon: ImageVector,
    contentDescription: String?,
    tint: Color,
    modifier: Modifier = Modifier
) {
    AnimatedContent(
        targetState = icon,
        transitionSpec = {
            (fadeIn(tween(150)) + scaleIn(tween(170, easing = FastOutSlowInEasing), initialScale = 0.72f)) togetherWith
                (fadeOut(tween(110)) + scaleOut(tween(120), targetScale = 0.72f))
        },
        label = "morphIcon"
    ) { targetIcon ->
        Icon(
            imageVector = targetIcon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = modifier
        )
    }
}

@Composable
fun ObsidianCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    containerColor: Color = ObsidianColors.GlassCardBody,
    accentBorder: Color? = null,
    borderWidth: Dp = 1.dp,
    tier: LiquidGlassTier = LiquidGlassTier.CARD,
    highlightBoost: Float = 1f,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier.liquidGlassSurface(
            shape = shape,
            tier = tier,
            tint = containerColor,
            accent = accentBorder,
            borderWidth = borderWidth,
            cornerRadiusHint = 20.dp,
            highlightBoost = highlightBoost
        ),
        content = content
    )
}

@Composable
fun ObsidianIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 38.dp,
    iconSize: Dp = 18.dp,
    tint: Color = ObsidianColors.TextPrimary,
    containerColor: Color = ObsidianColors.GlassDropletBody,
    borderColor: Color = ObsidianColors.BorderHairline,
    enabled: Boolean = true
) {
    val shape = CircleShape
    val accentHint = borderColor.takeIf { it != ObsidianColors.BorderHairline && it != ObsidianColors.BorderBright }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .liquidGlassSurface(
                shape = shape,
                tier = LiquidGlassTier.DROPLET,
                tint = if (enabled) containerColor else containerColor.copy(alpha = 0.36f),
                accent = accentHint,
                borderWidth = 1.dp,
                cornerRadiusHint = size / 2
            )
            .tactileClickable(enabled = enabled, pressedScale = 0.91f, onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) tint else ObsidianColors.TextMuted.copy(alpha = 0.45f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun ObsidianPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    brush: Brush = ObsidianColors.PrimaryGradient,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(45.dp)
            .clip(shape)
            .background(
                if (enabled) brush
                else Brush.linearGradient(listOf(ObsidianColors.InteractiveSurface, ObsidianColors.InteractiveSurface))
            )
            .drawWithContent {
                drawContent()
                if (enabled) {
                    // Subtle modern crystal meniscus highlight (avoids heavy Aqua gel wash)
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.White.copy(alpha = 0.14f),
                                0.34f to Color.White.copy(alpha = 0.03f),
                                0.50f to Color.Transparent
                            )
                        ),
                        cornerRadius = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                    )
                }
            }
            .border(
                width = 1.dp,
                brush = if (enabled) {
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.36f),
                            Color.White.copy(alpha = 0.12f),
                            Color.White.copy(alpha = 0.22f)
                        )
                    )
                } else {
                    Brush.verticalGradient(listOf(ObsidianColors.BorderHairline, ObsidianColors.BorderHairline))
                },
                shape = shape
            )
            .tactileClickable(enabled = enabled, pressedScale = 0.965f, haptic = true, onClick = onClick)
            .padding(horizontal = 18.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) Color.White else ObsidianColors.TextMuted,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            color = if (enabled) Color.White else ObsidianColors.TextMuted,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ObsidianSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    accent: Color = ObsidianColors.TextPrimary
) {
    val shape = RoundedCornerShape(999.dp)
    val accentTint = accent.takeIf { it != ObsidianColors.TextPrimary }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(45.dp)
            .liquidGlassSurface(
                shape = shape,
                tier = LiquidGlassTier.DROPLET,
                tint = accentTint?.copy(alpha = 0.16f) ?: ObsidianColors.GlassDropletBody,
                accent = accentTint,
                borderWidth = 1.dp,
                cornerRadiusHint = 22.dp
            )
            .tactileClickable(pressedScale = 0.965f, onClick = onClick)
            .padding(horizontal = 16.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp)
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ObsidianBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    filled: Boolean = false
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        color.copy(alpha = if (filled) 0.30f else 0.19f),
                        color.copy(alpha = if (filled) 0.16f else 0.09f)
                    )
                )
            )
            .border(
                width = 0.9.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (filled) 0.36f else 0.22f),
                        color.copy(alpha = if (filled) 0.48f else 0.28f)
                    )
                ),
                shape = shape
            )
            .padding(horizontal = 8.dp, vertical = 2.5.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(10.5.dp)
            )
        }
        Text(
            text = text,
            style = ObsidianType.TelemetrySmall,
            color = color,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
fun ObsidianStatusDot(
    color: Color,
    pulsing: Boolean = false,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier
) {
    val reducedMotion = rememberReducedMotion()
    if (!pulsing || reducedMotion) {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(color)
        )
        return
    }
    val infiniteTransition = rememberInfiniteTransition(label = "statusPulse")
    val alpha by infiniteTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(size + 5.dp)) {
        Box(
            modifier = Modifier
                .size(size + 5.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = alpha * 0.32f))
        )
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(color)
        )
    }
}

@Composable
fun ObsidianProgressTrack(
    progress: Float,
    brush: Brush,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp
) {
    val animatedProgress by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing),
        label = "progressTrack"
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(999.dp))
            .background(Color.White.copy(alpha = 0.09f))
            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(999.dp))
    ) {
        if (animatedProgress > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress.coerceAtLeast(0.02f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(999.dp))
                    .background(brush)
                    .drawWithContent {
                        drawContent()
                        drawRect(
                            brush = Brush.verticalGradient(
                                listOf(Color.White.copy(alpha = 0.38f), Color.Transparent)
                            ),
                            size = Size(size.width, size.height * 0.55f)
                        )
                    }
            )
        }
    }
}

@Composable
fun ObsidianSegmentedControl(
    items: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return
    val reducedMotion = rememberReducedMotion()
    val outerShape = RoundedCornerShape(999.dp)
    val thumbShape = RoundedCornerShape(999.dp)
    val safeIndex = selectedIndex.coerceIn(0, items.lastIndex)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(44.dp)
            .liquidGlassSurface(
                shape = outerShape,
                tier = LiquidGlassTier.RECESSED,
                tint = Color(0x8A0A1222),
                borderWidth = 0.75.dp,
                cornerRadiusHint = 22.dp,
                highlightBoost = 0.85f
            )
            .padding(3.5.dp)
    ) {
        val segmentWidth = maxWidth / items.size
        val targetOffset = segmentWidth * safeIndex
        val indicatorOffset by animateDpAsState(
            targetValue = targetOffset,
            animationSpec = if (reducedMotion) {
                tween(durationMillis = 120)
            } else {
                spring(dampingRatio = 0.78f, stiffness = 460f)
            },
            label = "segmentIndicator"
        )
        val travelFraction = if (reducedMotion) 0f else {
            (abs((indicatorOffset - targetOffset).value) / segmentWidth.value.coerceAtLeast(1f)).coerceIn(0f, 1f)
        }

        // Sliding convex liquid-glass droplet thumb (sole specular focal point inside recessed track)
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .graphicsLayer {
                    scaleX = 1f + travelFraction * 0.055f
                    scaleY = 1f - travelFraction * 0.035f
                }
                .liquidGlassSurface(
                    shape = thumbShape,
                    tier = LiquidGlassTier.DROPLET,
                    tint = Color(0x9E213A5E),
                    accent = ObsidianColors.Cyan,
                    borderWidth = 1.dp,
                    cornerRadiusHint = 19.dp
                )
        )

        Row(modifier = Modifier.fillMaxSize()) {
            items.forEachIndexed { idx, label ->
                val selected = idx == safeIndex
                val textColor by animateColorAsState(
                    targetValue = if (selected) ObsidianColors.TextPrimary else ObsidianColors.TextSecondary,
                    animationSpec = tween(180),
                    label = "segTextColor"
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .tactileClickable(pressedScale = 0.96f, haptic = true) { onSelect(idx) }
                ) {
                    Text(
                        text = label,
                        style = ObsidianType.Telemetry,
                        color = textColor,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
fun ObsidianDragHandle() {
    Box(
        modifier = Modifier
            .padding(top = 11.dp, bottom = 6.dp)
            .width(40.dp)
            .height(4.5.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.22f),
                        Color.White.copy(alpha = 0.56f),
                        Color.White.copy(alpha = 0.22f)
                    )
                )
            )
    )
}

@Composable
fun ObsidianSheetHeader(
    title: String,
    subtitle: String? = null,
    onClose: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = ObsidianColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = ObsidianColors.TextSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            trailing?.invoke()
            if (onClose != null) {
                ObsidianIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "关闭",
                    size = 34.dp,
                    iconSize = 17.dp,
                    tint = ObsidianColors.TextSecondary,
                    onClick = onClose
                )
            }
        }
    }
}

@Composable
fun ObsidianEmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color = ObsidianColors.Cyan,
    actionLabel: String? = null,
    usePrimaryAction: Boolean = true,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 28.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(72.dp)
                .liquidGlassSurface(
                    shape = RoundedCornerShape(24.dp),
                    tier = LiquidGlassTier.DROPLET,
                    tint = accent.copy(alpha = 0.16f),
                    accent = accent,
                    borderWidth = 1.2.dp,
                    cornerRadiusHint = 24.dp
                )
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(30.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            text = title,
            color = ObsidianColors.TextPrimary,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = subtitle,
            color = ObsidianColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(Modifier.height(18.dp))
            if (usePrimaryAction) {
                ObsidianPrimaryButton(
                    text = actionLabel,
                    onClick = onAction
                )
            } else {
                ObsidianSecondaryButton(
                    text = actionLabel,
                    accent = accent,
                    onClick = onAction
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObsidianSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    recommendedFraction: Float? = null,
    bufferedFraction: Float? = null,
    onValueChangeFinished: (() -> Unit)? = null,
    accent: Color = ObsidianColors.Cyan,
    modifier: Modifier = Modifier
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier.height(28.dp),
        thumb = {
            // Convex crystal lens droplet thumb
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(22.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.28f))
                )
                Box(
                    modifier = Modifier
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color.White, Color(0xFFD8F3FF)),
                                center = Offset(4f, 4f)
                            )
                        )
                        .border(2.2.dp, accent, CircleShape)
                )
            }
        },
        track = {
            BoxWithConstraints(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(20.dp)
            ) {
                val trackW = maxWidth
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(999.dp))
                ) {
                    val safeBuffered = bufferedFraction?.coerceIn(0f, 1f) ?: 0f
                    if (safeBuffered > 0.003f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(safeBuffered)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.30f))
                        )
                    }
                    if (fraction > 0.003f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(accent.copy(alpha = 0.72f), accent)
                                    )
                                )
                        )
                    }
                }
                if (recommendedFraction != null) {
                    val recX = (trackW * recommendedFraction.coerceIn(0f, 1f) - 1.dp).coerceIn(0.dp, trackW - 2.dp)
                    Box(
                        modifier = Modifier
                            .offset(x = recX)
                            .width(2.dp)
                            .height(11.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(Color.White.copy(alpha = 0.78f))
                    )
                }
            }
        }
    )
}

@Composable
fun ObsidianConfirmDialog(
    title: String,
    message: String,
    confirmText: String = "确认删除",
    cancelText: String = "取消",
    isDestructive: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        EnableLiquidWindowBlur()
        ObsidianConfirmDialogCard(
            title = title,
            message = message,
            confirmText = confirmText,
            cancelText = cancelText,
            isDestructive = isDestructive,
            onConfirm = {
                onConfirm()
                onDismiss()
            },
            onDismiss = onDismiss
        )
    }
}

@Composable
internal fun ObsidianConfirmDialogCard(
    title: String,
    message: String,
    confirmText: String = "确认删除",
    cancelText: String = "取消",
    isDestructive: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val iconAccent = if (isDestructive) ObsidianColors.Danger else ObsidianColors.Cyan
    ObsidianCard(
        shape = RoundedCornerShape(26.dp),
        containerColor = ObsidianColors.GlassElevatedBody,
        accentBorder = iconAccent,
        borderWidth = 1.15.dp,
        tier = LiquidGlassTier.ELEVATED,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .liquidGlassSurface(
                            shape = RoundedCornerShape(12.dp),
                            tier = LiquidGlassTier.DROPLET,
                            tint = iconAccent.copy(alpha = 0.18f),
                            accent = iconAccent,
                            cornerRadiusHint = 12.dp
                        )
                ) {
                    Icon(
                        imageVector = if (isDestructive) Icons.Rounded.DeleteOutline else Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = iconAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Text(
                    text = title,
                    color = ObsidianColors.TextPrimary,
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            Text(
                text = message,
                color = ObsidianColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ObsidianSecondaryButton(
                    text = cancelText,
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss
                )
                ObsidianPrimaryButton(
                    text = confirmText,
                    brush = if (isDestructive) ObsidianColors.DangerGradient else ObsidianColors.PrimaryGradient,
                    modifier = Modifier.weight(1f),
                    onClick = onConfirm
                )
            }
        }
    }
}
