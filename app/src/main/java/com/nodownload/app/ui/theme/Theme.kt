package com.nodownload.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object ObsidianColors {
    val Canvas = Color(0xFF0B0E14)
    val ElevatedCard = Color(0xFF131823)
    val SheetSurface = Color(0xFF151C2C)
    val InteractiveSurface = Color(0xFF1A2130)
    val BorderHairline = Color(0x14FFFFFF)
    val BorderBright = Color(0x24FFFFFF)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)

    val Cyan = Color(0xFF38BDF8)
    val Blue = Color(0xFF2563EB)
    val Emerald = Color(0xFF34D399)
    val EmeraldDark = Color(0xFF059669)
    val Amber = Color(0xFFFBBF24)
    val AmberDark = Color(0xFFD97706)
    val Danger = Color(0xFFF87171)

    val PrimaryGradient = Brush.linearGradient(listOf(Cyan, Blue))
    val EmeraldGradient = Brush.linearGradient(listOf(EmeraldDark, Emerald))
    val AmberGradient = Brush.linearGradient(listOf(AmberDark, Amber))
}

private val ObsidianColorScheme = darkColorScheme(
    primary = ObsidianColors.Cyan,
    onPrimary = Color(0xFF082F49),
    secondary = ObsidianColors.Emerald,
    onSecondary = Color(0xFF052E16),
    tertiary = ObsidianColors.Amber,
    background = ObsidianColors.Canvas,
    onBackground = ObsidianColors.TextPrimary,
    surface = ObsidianColors.ElevatedCard,
    onSurface = ObsidianColors.TextPrimary,
    surfaceVariant = ObsidianColors.InteractiveSurface,
    onSurfaceVariant = ObsidianColors.TextSecondary,
    outline = ObsidianColors.BorderHairline,
    error = ObsidianColors.Danger
)

private val AppTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.4).sp,
        color = ObsidianColors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        color = ObsidianColors.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        fontWeight = FontWeight.Normal,
        color = ObsidianColors.TextPrimary
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = ObsidianColors.TextSecondary
    )
)

@Composable
fun NoDownloadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ObsidianColorScheme,
        typography = AppTypography,
        content = content
    )
}
