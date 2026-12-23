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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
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

object ObsidianMotion {
    const val ScreenEnterMs = 240
    const val ScreenExitMs = 170
    const val FastMs = 160
    const val MediumMs = 240

    val SnappySpring = spring<Float>(
        dampingRatio = 0.72f,
        stiffness = 680f
    )

    val FluidSpring = spring<Float>(
        dampingRatio = 0.86f,
        stiffness = 440f
    )
}

/**
 * Tactile spring scale-down + subtle press recess + bounded specular ripple on tap.
 */
fun Modifier.tactileClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.96f,
    pressedAlpha: Float = 0.88f,
    rippleColor: Color = Color.White,
    haptic: Boolean = false,
    onClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = ObsidianMotion.SnappySpring,
        label = "tactileScale"
    )
    val pressAlpha by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedAlpha else 1f,
        animationSpec = tween(durationMillis = 90),
        label = "tactileAlpha"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
            alpha = pressAlpha
        }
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
}

/**
 * Tactile press scale + bounded ripple supporting both click and long-click (e.g., Library / Vault video cards).
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tactileCombinedClickable(
    enabled: Boolean = true,
    pressedScale: Float = 0.965f,
    rippleColor: Color = Color.White,
    hapticOnLongClick: Boolean = true,
    onClick: () -> Unit,
    onLongClick: () -> Unit
): Modifier = composed {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hapticFeedback = LocalHapticFeedback.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) pressedScale else 1f,
        animationSpec = ObsidianMotion.SnappySpring,
        label = "tactileCombinedScale"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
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
    shape: Shape = RoundedCornerShape(18.dp),
    containerColor: Color = ObsidianColors.ElevatedCard,
    accentBorder: Color? = null,
    borderWidth: Dp = 1.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val borderBrush = if (accentBorder != null) {
        ObsidianColors.accentBorderBrush(accentBorder)
    } else {
        ObsidianColors.TopLitBorderBrush
    }
    Surface(
        shape = shape,
        color = containerColor,
        border = BorderStroke(borderWidth, borderBrush),
        modifier = modifier
    ) {
        Column(content = content)
    }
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
    containerColor: Color = ObsidianColors.InteractiveSurface,
    borderColor: Color = ObsidianColors.BorderHairline,
    enabled: Boolean = true
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(if (enabled) containerColor else containerColor.copy(alpha = 0.45f))
            .border(1.dp, borderColor, shape)
            .tactileClickable(enabled = enabled, pressedScale = 0.92f, onClick = onClick)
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
    val shape = RoundedCornerShape(14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(if (enabled) brush else Brush.linearGradient(listOf(ObsidianColors.InteractiveSurface, ObsidianColors.InteractiveSurface)))
            .border(
                width = 1.dp,
                color = if (enabled) Color.White.copy(alpha = 0.22f) else ObsidianColors.BorderHairline,
                shape = shape
            )
            .tactileClickable(enabled = enabled, pressedScale = 0.97f, haptic = true, onClick = onClick)
            .padding(horizontal = 16.dp)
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
    val shape = RoundedCornerShape(14.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(ObsidianColors.InteractiveSurface)
            .border(1.dp, ObsidianColors.BorderBright, shape)
            .tactileClickable(pressedScale = 0.97f, onClick = onClick)
            .padding(horizontal = 14.dp)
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
    val shape = RoundedCornerShape(7.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .clip(shape)
            .background(if (filled) color.copy(alpha = 0.24f) else color.copy(alpha = 0.13f))
            .border(1.dp, color.copy(alpha = if (filled) 0.45f else 0.24f), shape)
            .padding(horizontal = 7.dp, vertical = 2.5.dp)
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
    if (!pulsing) {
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
                .background(color.copy(alpha = alpha * 0.28f))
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
            .background(Color.White.copy(alpha = 0.08f))
    ) {
        if (animatedProgress > 0.005f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress.coerceAtLeast(0.02f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(999.dp))
                    .background(brush)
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
    val outerShape = RoundedCornerShape(14.dp)
    val thumbShape = RoundedCornerShape(11.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(outerShape)
            .background(ObsidianColors.ElevatedCard)
            .border(1.dp, ObsidianColors.BorderHairline, outerShape)
            .padding(3.dp)
    ) {
        val segmentWidth = maxWidth / items.size
        val indicatorOffset by animateDpAsState(
            targetValue = segmentWidth * selectedIndex.coerceIn(0, items.lastIndex),
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "segmentIndicator"
        )

        // Sliding active thumb
        Box(
            modifier = Modifier
                .offset(x = indicatorOffset)
                .width(segmentWidth)
                .fillMaxHeight()
                .clip(thumbShape)
                .background(ObsidianColors.SurfacePressed)
                .border(1.dp, ObsidianColors.BorderBright, thumbShape)
        )

        Row(modifier = Modifier.fillMaxSize()) {
            items.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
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
            .padding(top = 12.dp, bottom = 6.dp)
            .width(38.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(Color.White.copy(alpha = 0.24f))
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
                .size(68.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(
                    Brush.radialGradient(
                        listOf(
                            accent.copy(alpha = 0.22f),
                            ObsidianColors.ElevatedCard
                        )
                    )
                )
                .border(1.dp, accent.copy(alpha = 0.30f), RoundedCornerShape(22.dp))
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
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(20.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.24f))
                )
                Box(
                    modifier = Modifier
                        .size(13.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .border(2.5.dp, accent, CircleShape)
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
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.White.copy(alpha = 0.14f))
                ) {
                    val safeBuffered = bufferedFraction?.coerceIn(0f, 1f) ?: 0f
                    if (safeBuffered > 0.003f) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(safeBuffered)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.28f))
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
                // Subtle tick notch pinned accurately to recommended value on track
                if (recommendedFraction != null) {
                    val recX = (trackW * recommendedFraction.coerceIn(0f, 1f) - 1.dp).coerceIn(0.dp, trackW - 2.dp)
                    Box(
                        modifier = Modifier
                            .offset(x = recX)
                            .width(2.dp)
                            .height(11.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(Color.White.copy(alpha = 0.70f))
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
        shape = RoundedCornerShape(22.dp),
        containerColor = ObsidianColors.SheetSurface,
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
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(iconAccent.copy(alpha = 0.14f))
                        .border(1.dp, iconAccent.copy(alpha = 0.32f), RoundedCornerShape(10.dp))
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
