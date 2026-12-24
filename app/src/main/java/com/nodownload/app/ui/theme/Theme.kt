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
 * Obsidian Liquid Glass — translucent darkroom optical instrument palette.
 * Smoked crystal layers with directional Fresnel rims, liquid upper-meniscus catchlights,
 * and internal caustic bounce tuned for crisp mobile contrast:
 * - Cyan: primary interactive focus, active playback, live media sniffer
 * - Emerald: MP4 direct, synced gallery, remote router health
 * - Amber: Private Vault, AES-256 encryption, remuxing & cautions
 * - Violet: Incognito / private browsing session
 */
object ObsidianColors {
    // Deep Optical Chamber Canvas Surfaces (richer depth so glass highlights & caustics read vividly)
    val Canvas = Color(0xFF050811)
    val PrivateCanvas = Color(0xFF090614)
    val VaultCanvas = Color(0xFF0A0806)

    // Translucent Liquid Glass Layer Tints
    val GlassRecessedBody = Color(0x6608101E)      // ~40% calm recessed dark well inside sheets/dialogs
    val GlassCardBody = Color(0x9C101A2C)          // ~61% smoked crystal for grouped cards & tiles
    val GlassElevatedBody = Color(0xC6101B2E)      // ~78% high-clarity glass for floating nav / dock / dialogs
    val GlassSheetBody = Color(0xD60E182B)         // ~84% deep smoked refractive glass for bottom sheets
    val GlassDropletBody = Color(0x881F314F)       // ~53% luminous convex droplet for active pills & keys
    val GlassHudPillBody = Color(0xBA0A1220)       // ~73% crisp dark refractive capsule for video HUDs
    val GlassPrivateDock = Color(0xCC19112E)       // ~80% amethyst-tinted liquid glass dock
    val GlassVaultElevated = Color(0xCE18120B)     // ~81% warm bronze-obsidian glass for Vault dialogs/cards
    val GlassVaultDroplet = Color(0x942B2012)      // ~58% warm obsidian crystal lens for Vault PIN keys
    val GlassCausticIce = Color(0xFF7DD3FC)

    // Legacy-named surface tokens mapped into the Liquid Glass luminance ladder
    val ElevatedCard = Color(0xA6121C2E)
    val SheetSurface = Color(0xD8111B2E)
    val InteractiveSurface = Color(0x8A1D2B44)
    val SurfacePressed = Color(0xB5283B5E)
    val PrivateDock = Color(0xC81A1230)

    // Scrim & Dialog Backdrop
    val GlassScrim = Color(0x8F03060E)

    // Borders & Specular Catchlights
    val BorderHairline = Color(0x22D6ECFF)
    val BorderBright = Color(0x3CDDF2FF)
    val BorderTopSpecular = Color(0x52FFFFFF)

    // Typography Ink (calibrated for >= 7:1 contrast across translucent dark glass)
    val TextPrimary = Color(0xFFF6FAFF)
    val TextSecondary = Color(0xFFB3C4DB)
    val TextMuted = Color(0xFF8396B2)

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

    // Deep Smoked Jewel Gradients (modern liquid crystal depth, zero glossy candy wash)
    val PrimaryGradient = Brush.linearGradient(listOf(Color(0xD80369A1), Color(0xE01D4ED8)))
    val EmeraldGradient = Brush.linearGradient(listOf(Color(0xD8047857), Color(0xE00D9488)))
    val AmberGradient = Brush.linearGradient(listOf(Color(0xD89A3412), Color(0xE0C2410C)))
    val VioletGradient = Brush.linearGradient(listOf(Color(0xD85B21B6), Color(0xE07E22CE)))
    val DangerGradient = Brush.linearGradient(listOf(Color(0xD8991B1B), Color(0xE0B91C1C)))

    // Directional Fresnel top-lit specular border (overhead crystal reflection + soft prismatic bottom bounce)
    val TopLitBorderBrush = Brush.verticalGradient(
        listOf(
            Color(0x54FFFFFF),
            Color(0x1ECDEAFF),
            Color(0x2493C5FD)
        )
    )

    fun accentBorderBrush(accent: Color): Brush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = 0.42f),
            accent.copy(alpha = 0.54f),
            accent.copy(alpha = 0.28f)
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
