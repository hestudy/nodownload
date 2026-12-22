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

/**
 * Obsidian Deck — darkroom media instrument palette.
 * Stepped slate-obsidian surfaces with top-lit specular hairlines and disciplined accent roles:
 * - Cyan: primary interactive focus, active playback, live media sniffer
 * - Emerald: MP4 direct, synced gallery, verified integrity
 * - Amber: Private Vault, AES-256 encryption, remuxing & cautions
 * - Violet: Incognito / private browsing session
 */
object ObsidianColors {
    // Stepped Surfaces
    val Canvas = Color(0xFF080A0F)
    val ElevatedCard = Color(0xFF10151F)
    val SheetSurface = Color(0xFF131926)
    val InteractiveSurface = Color(0xFF1A2233)
    val SurfacePressed = Color(0xFF222C42)

    // Private / Incognito Tinted Surfaces
    val PrivateCanvas = Color(0xFF0D0A14)
    val PrivateDock = Color(0xFF171124)

    // Borders & Specular Catchlights
    val BorderHairline = Color(0x14FFFFFF)
    val BorderBright = Color(0x26FFFFFF)
    val BorderTopSpecular = Color(0x2EFFFFFF)

    // Typography Ink (calibrated for crisp mobile contrast on #080A0F–#131926 surfaces)
    val TextPrimary = Color(0xFFF4F7FC)
    val TextSecondary = Color(0xFFA3B2C7)
    val TextMuted = Color(0xFF7D8DA6)

    // Disciplined Semantic Accents
    val Cyan = Color(0xFF38BDF8)
    val Blue = Color(0xFF2563EB)
    val CyanDeep = Color(0xFF0284C7)

    val Emerald = Color(0xFF34D399)
    val EmeraldDark = Color(0xFF059669)

    val Amber = Color(0xFFFBBF24)
    val AmberDark = Color(0xFFD97706)

    val Violet = Color(0xFFA855F7)
    val VioletSoft = Color(0xFFD8B4FE)
    val VioletDark = Color(0xFF7C3AED)

    val Danger = Color(0xFFF87171)
    val DangerDark = Color(0xFFDC2626)

    // Refined Gradients (tuned for >=4.5:1 white text contrast across full button width)
    val PrimaryGradient = Brush.linearGradient(listOf(Color(0xFF0284C7), Color(0xFF2563EB)))
    val EmeraldGradient = Brush.linearGradient(listOf(Color(0xFF047857), Color(0xFF10B981)))
    val AmberGradient = Brush.linearGradient(listOf(Color(0xFFB45309), Color(0xFFD97706)))
    val VioletGradient = Brush.linearGradient(listOf(Color(0xFF6D28D9), Color(0xFF9333EA)))
    val DangerGradient = Brush.linearGradient(listOf(Color(0xFFB91C1C), Color(0xFFDC2626)))

    // Directional top-lit bezel border (simulates subtle overhead reflection on anodized dark metal)
    val TopLitBorderBrush = Brush.verticalGradient(
        listOf(
            Color(0x2AFFFFFF),
            Color(0x10FFFFFF),
            Color(0x08FFFFFF)
        )
    )

    fun accentBorderBrush(accent: Color): Brush = Brush.verticalGradient(
        listOf(
            accent.copy(alpha = 0.52f),
            accent.copy(alpha = 0.20f)
        )
    )
}

object ObsidianType {
    val Display = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.5).sp,
        color = ObsidianColors.TextPrimary
    )

    val ScreenTitle = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.ExtraBold,
        letterSpacing = (-0.4).sp,
        color = ObsidianColors.TextPrimary
    )

    val SectionTitle = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.2.sp,
        color = ObsidianColors.TextSecondary
    )

    val CardTitle = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
        color = ObsidianColors.TextPrimary
    )

    val Body = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        color = ObsidianColors.TextSecondary
    )

    val Caption = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        color = ObsidianColors.TextMuted
    )

    /** Tabular-numerals style for speeds, byte sizes, durations, percentages and counters */
    val Telemetry = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Bold,
        fontFeatureSettings = "tnum",
        color = ObsidianColors.TextPrimary
    )

    val TelemetrySmall = TextStyle(
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum",
        color = ObsidianColors.TextSecondary
    )
}

private val ObsidianColorScheme = darkColorScheme(
    primary = ObsidianColors.Cyan,
    onPrimary = Color(0xFF062033),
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
    titleLarge = ObsidianType.ScreenTitle,
    titleMedium = ObsidianType.CardTitle,
    bodyMedium = ObsidianType.Body,
    labelSmall = ObsidianType.Caption
)

@Composable
fun NoDownloadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ObsidianColorScheme,
        typography = AppTypography,
        content = content
    )
}
