package com.nodownload.app.ui.components

import android.animation.ValueAnimator
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader as AndroidShader
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.nodownload.app.ui.theme.ObsidianColors
import kotlin.math.roundToInt

/**
 * Optical mood presets for the atmospheric refraction light-field behind Liquid Glass surfaces.
 */
enum class LiquidAtmosphereMode {
    /** Deep midnight sapphire + cool glacial cyan + soft teal underwater caustics */
    STANDARD,
    /** Deep amethyst obsidian + luminous violet + cool orchid rim glow for Incognito */
    PRIVATE,
    /** Burnished dark bronze-obsidian + warm molten amber security glow for Private Vault */
    VAULT
}

/**
 * Disciplined optical glass elevation ladder:
 * - RECESSED: quiet dark smoked wells inside sheets/dialogs/docks (eliminates wireframe-on-wireframe clutter)
 * - CARD: top-level smoked crystal cards on screen canvas
 * - ELEVATED: high-clarity floating shells (modal sheets, dialogs, floating bottom dock)
 * - DROPLET: convex crystal lens pills (active segmented/nav thumbs, keypad keys, icon buttons)
 * - HUD_PILL: compact crisp dark refractive capsules over live video
 */
enum class LiquidGlassTier {
    RECESSED,
    CARD,
    ELEVATED,
    DROPLET,
    HUD_PILL
}

/**
 * Returns true when Android system animator scale is 0 (Reduced Motion / Remove Animations).
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val scale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        scale == 0f || !ValueAnimator.areAnimatorsEnabled()
    }
}

/**
 * AGSL shader (Android 13+ / API 33+) computing exact 4-corner rounded-rectangle SDF,
 * physical-pixel upper liquid meniscus gloss (never washing tall sheets into grey fog),
 * subtle internal caustic bounce, and clean smoked translucency.
 *
 * Outer bevel rim is drawn once in Compose [drawGlassRim] so GPU and fallback share
 * a single crisp specular rim with zero double/triple stacked lines.
 */
private const val LIQUID_GLASS_AGSL_SRC = """
uniform float2 uSize;
uniform float4 uRadii; // (topRight, bottomRight, topLeft, bottomLeft)
uniform float4 uTint;
uniform float4 uAccent;
uniform float uFresnelStrength;
uniform float uMeniscusStrength;
uniform float uMeniscusBandPx;
uniform float uCausticStrength;
uniform float uMaxAlpha;

float sdRoundBox4(float2 p, float2 b, float4 r) {
    float2 rr = (p.x > 0.0) ? r.xy : r.zw;
    float radius = (p.y > 0.0) ? rr.y : rr.x;
    float2 q = abs(p) - b + float2(radius);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

half4 main(float2 fragCoord) {
    float2 halfSize = max(uSize * 0.5, float2(1.0));
    float2 p = fragCoord - halfSize;
    float maxR = min(halfSize.x, halfSize.y);
    float4 clampedR = clamp(uRadii, float4(0.0), float4(maxR));
    float dist = sdRoundBox4(p, halfSize, clampedR);

    float inside = 1.0 - smoothstep(-0.75, 0.75, dist);
    if (inside <= 0.001) {
        return half4(0.0);
    }

    float2 uv = fragCoord / max(uSize, float2(1.0));
    float2 dir = normalize(p + float2(0.0001));

    // 1. Deep dark smoked refractive body (no grey floor lift)
    float verticalGrad = smoothstep(0.0, 1.0, uv.y);
    float3 bodyRgb = mix(uTint.rgb * 1.05, uTint.rgb * 0.76, verticalGrad);
    float bodyAlpha = mix(uTint.a * 0.90, min(uTint.a * 1.06, uMaxAlpha), verticalGrad);

    // 2. Physical-pixel upper meniscus specular gloss (tight 26-44dp optical band, never fogs tall sheets)
    float yNorm = fragCoord.y / max(uMeniscusBandPx, 12.0);
    float topBand = exp(-pow(yNorm * 1.35, 1.65));
    float horizontalArc = 1.0 - pow((uv.x - 0.42) * 1.10, 2.0);
    float meniscus = clamp(topBand * clamp(horizontalArc, 0.25, 1.0), 0.0, 1.0) * uMeniscusStrength;

    // 3. Subtle transmitted internal bottom caustic focus
    float bottomNorm = (uSize.y - fragCoord.y) / max(uMeniscusBandPx * 1.2, 16.0);
    float bottomBand = exp(-pow(bottomNorm * 1.45, 1.7));
    float causticArc = clamp(1.0 - pow((uv.x - 0.52) * 1.30, 2.0), 0.0, 1.0);
    float caustic = bottomBand * causticArc * uCausticStrength;

    // 4. Soft interior edge refractive glow (subtle volume, zero hard duplicate rim line)
    float innerEdge = exp(dist / max(4.0, min(uSize.x, uSize.y) * 0.035));
    float topLeftLight = clamp(dot(dir, normalize(float2(-0.52, -0.85))) * 0.5 + 0.5, 0.0, 1.0);
    float innerHalo = innerEdge * (0.045 + 0.055 * topLeftLight) * uFresnelStrength;

    float3 prismTint = mix(float3(0.76, 0.91, 1.0), uAccent.rgb, uAccent.a * 0.65);

    float3 finalRgb = bodyRgb
        + float3(0.86, 0.94, 1.0) * meniscus
        + mix(float3(0.42, 0.80, 1.0), uAccent.rgb, max(0.30, uAccent.a)) * caustic
        + prismTint * innerHalo;

    float finalAlpha = clamp(bodyAlpha + meniscus * 0.22 + innerHalo * 0.18, 0.0, uMaxAlpha) * inside;
    return half4(clamp(finalRgb, 0.0, 1.0) * finalAlpha, finalAlpha);
}
"""

private object LiquidShaderSupport {
    @Volatile
    private var shaderVerified: Boolean? = null

    fun canUseRuntimeShader(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        shaderVerified?.let { return it }
        val ok = runCatching {
            val s = RuntimeShader(LIQUID_GLASS_AGSL_SRC)
            s.setFloatUniform("uSize", 100f, 100f)
            true
        }.getOrDefault(false)
        shaderVerified = ok
        return ok
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun updateLiquidShaderBrush(
    shader: RuntimeShader,
    size: Size,
    topLeftRadiusPx: Float,
    topRightRadiusPx: Float,
    bottomRightRadiusPx: Float,
    bottomLeftRadiusPx: Float,
    tint: Color,
    accent: Color?,
    fresnelStrength: Float,
    meniscusStrength: Float,
    meniscusBandPx: Float,
    causticStrength: Float,
    maxAlpha: Float
): ShaderBrush? = runCatching {
    shader.setFloatUniform("uSize", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
    // Order matches sdRoundBox4: (topRight, bottomRight, topLeft, bottomLeft)
    shader.setFloatUniform(
        "uRadii",
        topRightRadiusPx.coerceAtLeast(0f),
        bottomRightRadiusPx.coerceAtLeast(0f),
        topLeftRadiusPx.coerceAtLeast(0f),
        bottomLeftRadiusPx.coerceAtLeast(0f)
    )
    shader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
    if (accent != null) {
        shader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, 0.72f)
    } else {
        shader.setFloatUniform("uAccent", 0.55f, 0.84f, 1.0f, 0.0f)
    }
    shader.setFloatUniform("uFresnelStrength", fresnelStrength)
    shader.setFloatUniform("uMeniscusStrength", meniscusStrength)
    shader.setFloatUniform("uMeniscusBandPx", meniscusBandPx)
    shader.setFloatUniform("uCausticStrength", causticStrength)
    shader.setFloatUniform("uMaxAlpha", maxAlpha)
    ShaderBrush(shader)
}.getOrNull()

/**
 * Full-bleed darkroom optical light field placed behind screens so Liquid Glass surfaces
 * visibly refract, diffuse, and catch luminous color depth instead of sitting on dead flat black.
 */
@Composable
fun LiquidGlassBackdrop(
    mode: LiquidAtmosphereMode = LiquidAtmosphereMode.STANDARD,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val baseColor by animateColorAsState(
        targetValue = when (mode) {
            LiquidAtmosphereMode.STANDARD -> ObsidianColors.Canvas
            LiquidAtmosphereMode.PRIVATE -> ObsidianColors.PrivateCanvas
            LiquidAtmosphereMode.VAULT -> ObsidianColors.VaultCanvas
        },
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "atmBase"
    )
    val orbPrimary by animateColorAsState(
        targetValue = when (mode) {
            LiquidAtmosphereMode.STANDARD -> Color(0xFF0EA5E9)
            LiquidAtmosphereMode.PRIVATE -> Color(0xFFA855F7)
            LiquidAtmosphereMode.VAULT -> Color(0xFFF59E0B)
        },
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "atmPrimary"
    )
    val orbSecondary by animateColorAsState(
        targetValue = when (mode) {
            LiquidAtmosphereMode.STANDARD -> Color(0xFF3B82F6)
            LiquidAtmosphereMode.PRIVATE -> Color(0xFF6366F1)
            LiquidAtmosphereMode.VAULT -> Color(0xFFEA580C)
        },
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "atmSecondary"
    )
    val orbTertiary by animateColorAsState(
        targetValue = when (mode) {
            LiquidAtmosphereMode.STANDARD -> Color(0xFF14B8A6)
            LiquidAtmosphereMode.PRIVATE -> Color(0xFFC084FC)
            LiquidAtmosphereMode.VAULT -> Color(0xFFD97706)
        },
        animationSpec = tween(320, easing = FastOutSlowInEasing),
        label = "atmTertiary"
    )

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(color = baseColor)

            // 1. Upper-left primary optical light bloom
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        orbPrimary.copy(alpha = 0.24f),
                        orbPrimary.copy(alpha = 0.08f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.16f, h * 0.08f),
                    radius = w * 0.90f
                ),
                radius = w * 0.90f,
                center = Offset(w * 0.16f, h * 0.08f)
            )

            // 2. Mid-right indigo/amethyst/copper refractive swell
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        orbSecondary.copy(alpha = 0.21f),
                        orbSecondary.copy(alpha = 0.07f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.92f, h * 0.38f),
                    radius = w * 0.85f
                ),
                radius = w * 0.85f,
                center = Offset(w * 0.92f, h * 0.38f)
            )

            // 3. Lower-left soft caustic tide
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        orbTertiary.copy(alpha = 0.15f),
                        orbTertiary.copy(alpha = 0.05f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.12f, h * 0.72f),
                    radius = w * 0.78f
                ),
                radius = w * 0.78f,
                center = Offset(w * 0.12f, h * 0.72f)
            )

            // 4. Bottom-center/right glacial glow behind floating bottom dock
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        orbPrimary.copy(alpha = 0.16f),
                        orbSecondary.copy(alpha = 0.05f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.62f, h * 0.95f),
                    radius = w * 0.76f
                ),
                radius = w * 0.76f,
                center = Offset(w * 0.62f, h * 0.95f)
            )

            // 5. Ultra-subtle diagonal refractive light veil
            drawRect(
                brush = Brush.linearGradient(
                    colorStops = arrayOf(
                        0.0f to Color.Transparent,
                        0.38f to orbPrimary.copy(alpha = 0.04f),
                        0.52f to Color.White.copy(alpha = 0.02f),
                        0.68f to orbSecondary.copy(alpha = 0.03f),
                        1.0f to Color.Transparent
                    ),
                    start = Offset(0f, h * 0.15f),
                    end = Offset(w, h * 0.78f)
                )
            )
        }
        content()
    }
}

/**
 * Unified physical Liquid Glass surface modifier.
 *
 * - Supports exact 4-corner rounded geometry (including open-bottom modal sheets via [openBottom])
 * - Uses cached per-node AGSL RuntimeShader on Android 13+ GPU (zero per-frame recompilation)
 * - Draws a single unified directional Fresnel bevel rim (eliminating double/triple stacked outlines)
 */
fun Modifier.liquidGlassSurface(
    shape: Shape = RoundedCornerShape(20.dp),
    tier: LiquidGlassTier = LiquidGlassTier.CARD,
    tint: Color? = null,
    accent: Color? = null,
    borderWidth: Dp = 1.dp,
    cornerRadiusHint: Dp = 20.dp,
    highlightBoost: Float = 1f,
    openBottom: Boolean = false
): Modifier = composed {
    // Retain a single compiled RuntimeShader instance per modifier node instead of recompiling on every drawWithCache
    val cachedShader = remember {
        if (LiquidShaderSupport.canUseRuntimeShader() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIQUID_GLASS_AGSL_SRC) }.getOrNull()
        } else null
    }

    this
        .clip(shape)
        .drawWithCache {
            val baseTint = tint ?: when (tier) {
                LiquidGlassTier.RECESSED -> ObsidianColors.GlassRecessedBody
                LiquidGlassTier.CARD -> ObsidianColors.GlassCardBody
                LiquidGlassTier.ELEVATED -> ObsidianColors.GlassElevatedBody
                LiquidGlassTier.DROPLET -> ObsidianColors.GlassDropletBody
                LiquidGlassTier.HUD_PILL -> ObsidianColors.GlassHudPillBody
            }
            val fresnelStrength = when (tier) {
                LiquidGlassTier.RECESSED -> 0.28f
                LiquidGlassTier.CARD -> 0.72f
                LiquidGlassTier.ELEVATED -> 0.92f
                LiquidGlassTier.DROPLET -> 1.00f
                LiquidGlassTier.HUD_PILL -> 0.80f
            } * highlightBoost

            val meniscusStrength = when (tier) {
                LiquidGlassTier.RECESSED -> 0.015f
                LiquidGlassTier.CARD -> 0.055f
                LiquidGlassTier.ELEVATED -> 0.075f
                LiquidGlassTier.DROPLET -> 0.105f
                LiquidGlassTier.HUD_PILL -> 0.075f
            } * highlightBoost

            val causticStrength = when (tier) {
                LiquidGlassTier.RECESSED -> 0.0f
                LiquidGlassTier.CARD -> 0.075f
                LiquidGlassTier.ELEVATED -> 0.065f
                LiquidGlassTier.DROPLET -> 0.13f
                LiquidGlassTier.HUD_PILL -> 0.07f
            } * highlightBoost

            val maxAlpha = when (tier) {
                LiquidGlassTier.RECESSED -> 0.62f
                LiquidGlassTier.CARD -> 0.78f
                LiquidGlassTier.ELEVATED -> 0.86f
                LiquidGlassTier.DROPLET -> 0.86f
                LiquidGlassTier.HUD_PILL -> 0.84f
            }

            val outline = shape.createOutline(size, layoutDirection, this)
            val clipPathObj = Path().apply {
                when (outline) {
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }

            val maxAllowedR = minOf(size.width, size.height) * 0.5f
            val hintPx = cornerRadiusHint.toPx().coerceIn(0f, maxAllowedR)
            val tlR: Float
            val trR: Float
            val brR: Float
            val blR: Float
            if (outline is Outline.Rounded) {
                tlR = outline.roundRect.topLeftCornerRadius.x.coerceIn(0f, maxAllowedR)
                trR = outline.roundRect.topRightCornerRadius.x.coerceIn(0f, maxAllowedR)
                brR = outline.roundRect.bottomRightCornerRadius.x.coerceIn(0f, maxAllowedR)
                blR = outline.roundRect.bottomLeftCornerRadius.x.coerceIn(0f, maxAllowedR)
            } else {
                tlR = hintPx; trR = hintPx; brR = hintPx; blR = hintPx
            }

            val meniscusBandPx = minOf(size.height * 0.55f, 38.dp.toPx()).coerceAtLeast(14f)

            val agslBrush = if (cachedShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                updateLiquidShaderBrush(
                    shader = cachedShader,
                    size = size,
                    topLeftRadiusPx = tlR,
                    topRightRadiusPx = trR,
                    bottomRightRadiusPx = brR,
                    bottomLeftRadiusPx = blR,
                    tint = baseTint,
                    accent = accent,
                    fresnelStrength = fresnelStrength,
                    meniscusStrength = meniscusStrength,
                    meniscusBandPx = meniscusBandPx,
                    causticStrength = causticStrength,
                    maxAlpha = maxAlpha
                )
            } else null

            val strokePx = borderWidth.toPx().coerceAtLeast(0.75f)
            val innerInset = strokePx * 0.5f

            // Exact 4-corner inset path for the single unified Fresnel bevel rim
            val rimPath = Path().apply {
                if (outline is Outline.Rounded) {
                    val rr = outline.roundRect
                    addRoundRect(
                        RoundRect(
                            rect = Rect(
                                left = innerInset,
                                top = innerInset,
                                right = (size.width - innerInset).coerceAtLeast(innerInset + 1f),
                                bottom = if (openBottom) size.height + strokePx * 3f else (size.height - innerInset).coerceAtLeast(innerInset + 1f)
                            ),
                            topLeft = CornerRadius((rr.topLeftCornerRadius.x - innerInset).coerceAtLeast(0f)),
                            topRight = CornerRadius((rr.topRightCornerRadius.x - innerInset).coerceAtLeast(0f)),
                            bottomRight = if (openBottom) CornerRadius.Zero else CornerRadius((rr.bottomRightCornerRadius.x - innerInset).coerceAtLeast(0f)),
                            bottomLeft = if (openBottom) CornerRadius.Zero else CornerRadius((rr.bottomLeftCornerRadius.x - innerInset).coerceAtLeast(0f))
                        )
                    )
                } else {
                    addPath(clipPathObj)
                }
            }

            // Fallback optical brushes calibrated 1:1 with the AGSL shader
            val bodyBrush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.0f to baseTint.copy(alpha = (baseTint.alpha * 0.90f).coerceIn(0.08f, maxAlpha)),
                    0.5f to baseTint.copy(alpha = baseTint.alpha.coerceAtMost(maxAlpha)),
                    1.0f to Color(
                        red = (baseTint.red * 0.76f).coerceIn(0f, 1f),
                        green = (baseTint.green * 0.78f).coerceIn(0f, 1f),
                        blue = (baseTint.blue * 0.84f).coerceIn(0f, 1f),
                        alpha = (baseTint.alpha * 1.06f).coerceIn(0.14f, maxAlpha)
                    )
                )
            )

            val meniscusBrush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0.0f to Color.White.copy(alpha = (meniscusStrength * 1.25f).coerceIn(0f, 0.20f)),
                    0.45f to Color(0xFFD8F3FF).copy(alpha = (meniscusStrength * 0.35f).coerceIn(0f, 0.08f)),
                    1.0f to Color.Transparent
                ),
                startY = 0f,
                endY = meniscusBandPx * 1.35f
            )

            val causticColor = accent ?: ObsidianColors.GlassCausticIce
            val causticBrush = if (causticStrength > 0.005f) {
                Brush.radialGradient(
                    colors = listOf(
                        causticColor.copy(alpha = (causticStrength * 1.35f).coerceIn(0f, 0.22f)),
                        causticColor.copy(alpha = (causticStrength * 0.40f).coerceIn(0f, 0.08f)),
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.52f, size.height * 1.04f),
                    radius = maxOf(size.width * 0.62f, meniscusBandPx * 1.6f).coerceAtLeast(1f)
                )
            } else null

            // Single continuous directional Fresnel bevel rim (top-left bright catchlight -> subtle prism/accent -> shadow side -> soft bottom-right bounce)
            val rimTopLeft = Color.White.copy(alpha = (0.44f * fresnelStrength).coerceIn(0.08f, 0.60f))
            val rimPrismMid = (accent ?: Color(0xFF93E5FF)).copy(alpha = (0.28f * fresnelStrength).coerceIn(0.06f, 0.48f))
            val rimShadowSide = Color.White.copy(alpha = (0.06f * fresnelStrength).coerceIn(0.03f, 0.14f))
            val rimBackBounce = (accent ?: Color(0xFFC4B5FD)).copy(alpha = (0.20f * fresnelStrength).coerceIn(0.05f, 0.38f))

            val rimBrush = Brush.linearGradient(
                colorStops = arrayOf(
                    0.00f to rimTopLeft,
                    0.28f to rimPrismMid,
                    0.58f to rimShadowSide,
                    0.86f to rimBackBounce,
                    1.00f to Color.White.copy(alpha = (0.22f * fresnelStrength).coerceIn(0.06f, 0.36f))
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height)
            )

            onDrawWithContent {
                // 1. Optical glass substrate
                if (agslBrush != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                    drawPath(path = clipPathObj, brush = agslBrush)
                } else {
                    drawPath(path = clipPathObj, brush = bodyBrush)
                    clipPath(clipPathObj) {
                        if (meniscusStrength > 0.004f) {
                            drawRect(brush = meniscusBrush)
                        }
                        if (causticBrush != null) {
                            drawRect(brush = causticBrush)
                        }
                    }
                }

                // 2. Child UI content
                drawContent()

                // 3. Single crisp directional Fresnel bevel rim (open at bottom for docked sheets)
                drawSingleGlassRim(
                    rimPath = rimPath,
                    rimBrush = rimBrush,
                    strokePx = strokePx,
                    openBottom = openBottom
                )
            }
        }
}

private fun DrawScope.drawSingleGlassRim(
    rimPath: Path,
    rimBrush: Brush,
    strokePx: Float,
    openBottom: Boolean
) {
    if (openBottom) {
        clipRect(left = 0f, top = 0f, right = size.width, bottom = size.height) {
            drawPath(
                path = rimPath,
                brush = rimBrush,
                style = Stroke(width = strokePx)
            )
        }
    } else {
        drawPath(
            path = rimPath,
            brush = rimBrush,
            style = Stroke(width = strokePx)
        )
    }
}

/**
 * Liquid glass container tailored for ModalBottomSheet top-rounded shells:
 * renders an exact top-arch liquid glass rim anchored flush into the bottom viewport
 * with zero detached bottom rounding or rim slash.
 */
@Composable
fun LiquidGlassSheetSurface(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 0.dp, bottomEnd = 0.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .liquidGlassSurface(
                shape = shape,
                tier = LiquidGlassTier.ELEVATED,
                tint = ObsidianColors.GlassSheetBody,
                accent = accent,
                borderWidth = 1.0.dp,
                cornerRadiusHint = 28.dp,
                openBottom = true
            ),
        content = content
    )
}

/**
 * Enables genuine hardware-composited SurfaceFlinger backdrop blur behind Android 12+ (API 31+)
 * Dialog and ModalBottomSheet windows, and cleanly resets blur on disposal.
 */
@Composable
fun EnableLiquidWindowBlur(blurRadiusPx: Int = 24) {
    val view = LocalView.current
    DisposableEffect(view, blurRadiusPx) {
        val window = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { (view.parent as? DialogWindowProvider)?.window }.getOrNull()
        } else null

        if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                val params = window.attributes
                params.blurBehindRadius = blurRadiusPx
                window.attributes = params
            }
        }
        onDispose {
            if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    val params = window.attributes
                    params.blurBehindRadius = 0
                    window.attributes = params
                    window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                }
            }
        }
    }
}

// =================================================================================================
// Real-Time Same-Window Content Refractive Blur (API 31+ GPU Blur, API 33+ AGSL Optical Lens Shader)
// =================================================================================================

/**
 * AGSL optical liquid-lens refraction shader chained AFTER GPU Gaussian blur (`createBlurEffect`).
 * Samples the live blurred background content with:
 * - Curved rounded-capsule SDF edge normal Snell-like magnification/refraction
 * - Delicate RGB prismatic chromatic dispersion strictly along the outer curved bevel
 * - Subtle optical vibrancy boost + luminance soft-clamp so white thumbnails never wash out UI labels
 * - Smoked glass body tint + tight physical-pixel upper meniscus sheen
 */
private const val LIQUID_LENS_REFRACTION_AGSL_SRC = """
uniform shader content;
uniform float2 uSize;
uniform float uPadPx;
uniform float4 uRadii; // (topRight, bottomRight, topLeft, bottomLeft)
uniform float4 uTint;
uniform float uRefractionPx;
uniform float uChromaticPx;
uniform float uBevelPx;
uniform float uMeniscusBandPx;
uniform float uMeniscusStrength;

float sdRoundBox4(float2 p, float2 b, float4 r) {
    float2 rr = (p.x > 0.0) ? r.xy : r.zw;
    float radius = (p.y > 0.0) ? rr.y : rr.x;
    float2 q = abs(p) - b + float2(radius);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

half4 main(float2 fragCoord) {
    // Convert overscanned layer coordinate back to local glass box coordinates [0..uSize]
    float2 localCoord = fragCoord - float2(uPadPx);
    float2 halfSize = max(uSize * 0.5, float2(1.0));
    float2 p = localCoord - halfSize;
    float maxR = min(halfSize.x, halfSize.y);
    float4 clampedR = clamp(uRadii, float4(0.0), float4(maxR));
    float dist = sdRoundBox4(p, halfSize, clampedR);

    float inside = 1.0 - smoothstep(-0.75, 0.75, dist);
    if (inside <= 0.001) {
        return half4(0.0);
    }

    // Exact SDF surface normal for curved-bevel Snell refraction
    float eps = 1.5;
    float gx = sdRoundBox4(p + float2(eps, 0.0), halfSize, clampedR) - sdRoundBox4(p - float2(eps, 0.0), halfSize, clampedR);
    float gy = sdRoundBox4(p + float2(0.0, eps), halfSize, clampedR) - sdRoundBox4(p - float2(0.0, eps), halfSize, clampedR);
    float2 normal = normalize(float2(gx, gy) + float2(0.0001));

    // Curved glass bevel profile: smooth flat optics in center, dramatic optical bend along curved perimeter
    float bevel = max(uBevelPx, 8.0);
    float rimT = clamp(1.0 + dist / bevel, 0.0, 1.0);
    float bend = pow(rimT, 1.95) * uRefractionPx;

    // Gentle convex center magnification + strong curved-rim inward refraction pulling overscanned backdrop light
    float2 centerWarp = (p / halfSize) * 4.5;
    float2 sampleBase = fragCoord - normal * bend - centerWarp;

    // Delicate RGB prismatic chromatic dispersion right along curved glass bevel
    float disp = pow(rimT, 2.3) * uChromaticPx;
    float2 fullSize = uSize + float2(uPadPx * 2.0);
    float2 minC = float2(1.0);
    float2 maxC = max(fullSize - float2(1.0), float2(2.0));

    float2 cR = clamp(sampleBase - normal * disp, minC, maxC);
    float2 cG = clamp(sampleBase, minC, maxC);
    float2 cB = clamp(sampleBase + normal * disp, minC, maxC);

    float3 refracted = float3(
        content.eval(cR).r,
        content.eval(cG).g,
        content.eval(cB).b
    );

    // Optical vibrancy boost + soft highlight knee so bright thumbnails glow richly without washing out white text
    float luma = dot(refracted, float3(0.299, 0.587, 0.114));
    refracted = mix(float3(luma), refracted, 1.38);
    refracted = refracted / (1.0 + refracted * 0.24);

    // Composite translucent smoked glass body over live refracted backdrop
    float3 glassRgb = mix(refracted, uTint.rgb, uTint.a);

    // Tight physical-pixel upper liquid meniscus gloss
    float2 uv = localCoord / max(uSize, float2(1.0));
    float yNorm = clamp(localCoord.y, 0.0, uSize.y) / max(uMeniscusBandPx, 12.0);
    float topBand = exp(-pow(yNorm * 1.45, 1.65));
    float horizontalArc = 1.0 - pow((uv.x - 0.44) * 1.10, 2.0);
    float meniscus = clamp(topBand * clamp(horizontalArc, 0.25, 1.0), 0.0, 1.0) * uMeniscusStrength;

    // Luminous internal rim caustic energized by the actual refracted scene colors
    float rimGlow = pow(rimT, 2.5) * 0.20;
    glassRgb += float3(0.88, 0.95, 1.0) * meniscus + (refracted * 0.58 + float3(0.45, 0.80, 1.0) * 0.42) * rimGlow;

    return half4(clamp(glassRgb, 0.0, 1.0) * inside, inside);
}
"""

private object LiquidRefractionShaderSupport {
    @Volatile
    private var verified: Boolean? = null

    fun canUse(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        verified?.let { return it }
        val ok = runCatching {
            val s = RuntimeShader(LIQUID_LENS_REFRACTION_AGSL_SRC)
            s.setFloatUniform("uSize", 100f, 100f)
            true
        }.getOrDefault(false)
        verified = ok
        return ok
    }
}

/**
 * Shared state linking a [liquidBackdropSource] (live scrolling content) with sibling
 * [liquidRefractiveGlass] overlays (floating bottom nav bar, floating omnibox dock, mini-player).
 */
@Stable
class LiquidBackdropState internal constructor(
    internal val sourceLayer: GraphicsLayer
) {
    internal var sourceOriginInRoot by mutableStateOf(Offset.Zero)
    internal var hasRecordedFrame by mutableStateOf(false)

    // Read ONLY in draw phase of refractive overlays -> triggers zero recompositions on scroll!
    internal var drawTick by mutableLongStateOf(0L)

    fun invalidate() {
        drawTick++
    }
}

val LocalLiquidBackdropState = staticCompositionLocalOf<LiquidBackdropState?> { null }

@Composable
fun rememberLiquidBackdropState(): LiquidBackdropState {
    val layer = rememberGraphicsLayer()
    return remember(layer) { LiquidBackdropState(layer) }
}

/**
 * Invalidates the active [LiquidBackdropState] draw pass on every pixel of LazyColumn scroll
 * with zero Compose recompositions.
 */
@Composable
fun ObserveBackdropListScroll(
    listState: LazyListState,
    backdropState: LiquidBackdropState? = LocalLiquidBackdropState.current
) {
    if (backdropState == null) return
    LaunchedEffect(listState, backdropState) {
        snapshotFlow {
            listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
        }.collect {
            backdropState.invalidate()
        }
    }
}

/**
 * Invalidates the active [LiquidBackdropState] draw pass on every pixel of LazyVerticalGrid scroll.
 */
@Composable
fun ObserveBackdropGridScroll(
    gridState: LazyGridState,
    backdropState: LiquidBackdropState? = LocalLiquidBackdropState.current
) {
    if (backdropState == null) return
    LaunchedEffect(gridState, backdropState) {
        snapshotFlow {
            gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        }.collect {
            backdropState.invalidate()
        }
    }
}

/**
 * Invalidates the active [LiquidBackdropState] draw pass on every pixel of verticalScroll.
 */
@Composable
fun ObserveBackdropScrollState(
    scrollState: ScrollState,
    backdropState: LiquidBackdropState? = LocalLiquidBackdropState.current
) {
    if (backdropState == null) return
    LaunchedEffect(scrollState, backdropState) {
        snapshotFlow { scrollState.value }.collect {
            backdropState.invalidate()
        }
    }
}

/**
 * Marks a container as the live visual backdrop source captured into a hardware [GraphicsLayer]
 * on Android 12+ GPU. Sibling [liquidRefractiveGlass] bars sample, blur, and optically refract
 * the live pixels rendered inside this container in real time.
 *
 * IMPORTANT: Never place a [liquidRefractiveGlass] child INSIDE its own [liquidBackdropSource];
 * always keep them as siblings in a parent Box to guarantee zero self-recursion.
 */
fun Modifier.liquidBackdropSource(state: LiquidBackdropState): Modifier = this
    .onGloballyPositioned { coords ->
        state.sourceOriginInRoot = coords.positionInRoot()
        state.invalidate()
    }
    .drawWithContent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            state.sourceLayer.record {
                this@drawWithContent.drawContent()
            }
            drawLayer(state.sourceLayer)
            if (!state.hasRecordedFrame) {
                state.hasRecordedFrame = true
                state.invalidate()
            }
        } else {
            drawContent()
        }
    }

/**
 * Real-time same-window content refractive Liquid Glass surface for floating bars & docks.
 *
 * - Android 13+ (API 33+) GPU: samples live pixels directly behind this node from [backdropState],
 *   applies hardware Gaussian blur (`TileMode.MIRROR`) chained with our AGSL optical liquid-lens
 *   refraction + curved-bevel chromatic dispersion shader, then draws content + crisp Fresnel rim.
 * - Android 12 (API 31–32) GPU: applies real hardware Gaussian blur + smoked refractive overlay.
 * - Android 7–11 & Software Canvas / Robolectric: gracefully falls back to [liquidGlassSurface].
 */
fun Modifier.liquidRefractiveGlass(
    backdropState: LiquidBackdropState?,
    shape: Shape = RoundedCornerShape(999.dp),
    tint: Color = Color(0x56081224),
    accent: Color? = null,
    blurRadius: Dp = 8.dp,
    refraction: Dp = 18.dp,
    chromaticDispersion: Dp = 2.6.dp,
    borderWidth: Dp = 0.95.dp,
    cornerRadiusHint: Dp = 28.dp,
    highlightBoost: Float = 0.85f
): Modifier = composed {
    if (backdropState == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        return@composed this.liquidGlassSurface(
            shape = shape,
            tier = LiquidGlassTier.ELEVATED,
            tint = ObsidianColors.GlassElevatedBody,
            accent = accent,
            borderWidth = borderWidth,
            cornerRadiusHint = cornerRadiusHint,
            highlightBoost = highlightBoost
        )
    }

    val blurLayer = rememberGraphicsLayer()
    val lensShader = remember {
        if (LiquidRefractionShaderSupport.canUse() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LIQUID_LENS_REFRACTION_AGSL_SRC) }.getOrNull()
        } else null
    }
    var barOriginInRoot by remember { mutableStateOf(Offset.Zero) }

    this
        .onGloballyPositioned { coords ->
            barOriginInRoot = coords.positionInRoot()
        }
        .clip(shape)
        .drawWithCache {
            val outline = shape.createOutline(size, layoutDirection, this)
            val clipPathObj = Path().apply {
                when (outline) {
                    is Outline.Rectangle -> addRect(outline.rect)
                    is Outline.Rounded -> addRoundRect(outline.roundRect)
                    is Outline.Generic -> addPath(outline.path)
                }
            }

            val maxAllowedR = minOf(size.width, size.height) * 0.5f
            val hintPx = cornerRadiusHint.toPx().coerceIn(0f, maxAllowedR)
            val tlR: Float
            val trR: Float
            val brR: Float
            val blR: Float
            if (outline is Outline.Rounded) {
                tlR = outline.roundRect.topLeftCornerRadius.x.coerceIn(0f, maxAllowedR)
                trR = outline.roundRect.topRightCornerRadius.x.coerceIn(0f, maxAllowedR)
                brR = outline.roundRect.bottomRightCornerRadius.x.coerceIn(0f, maxAllowedR)
                blR = outline.roundRect.bottomLeftCornerRadius.x.coerceIn(0f, maxAllowedR)
            } else {
                tlR = hintPx; trR = hintPx; brR = hintPx; blR = hintPx
            }

            val blurPx = blurRadius.toPx().coerceAtLeast(2f)
            val padPx = 16.dp.toPx().roundToInt().coerceAtLeast(8)
            val refractionPx = refraction.toPx()
            val chromaticPx = chromaticDispersion.toPx()
            val bevelPx = minOf(size.height * 0.54f, 24.dp.toPx()).coerceAtLeast(10f)
            val meniscusBandPx = minOf(size.height * 0.52f, 34.dp.toPx()).coerceAtLeast(12f)

            val composeEffect = runCatching {
                val blurEffect = AndroidRenderEffect.createBlurEffect(
                    blurPx,
                    blurPx,
                    AndroidShader.TileMode.MIRROR
                )
                if (lensShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    lensShader.setFloatUniform("uSize", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
                    lensShader.setFloatUniform("uPadPx", padPx.toFloat())
                    lensShader.setFloatUniform("uRadii", trR, brR, tlR, blR)
                    lensShader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
                    lensShader.setFloatUniform("uRefractionPx", refractionPx)
                    lensShader.setFloatUniform("uChromaticPx", chromaticPx)
                    lensShader.setFloatUniform("uBevelPx", bevelPx)
                    lensShader.setFloatUniform("uMeniscusBandPx", meniscusBandPx)
                    lensShader.setFloatUniform("uMeniscusStrength", 0.085f * highlightBoost)
                    val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(lensShader, "content")
                    AndroidRenderEffect.createChainEffect(lensEffect, blurEffect).asComposeRenderEffect()
                } else {
                    blurEffect.asComposeRenderEffect()
                }
            }.getOrNull()

            val strokePx = borderWidth.toPx().coerceAtLeast(0.75f)
            val innerInset = strokePx * 0.5f
            val rimPath = Path().apply {
                if (outline is Outline.Rounded) {
                    val rr = outline.roundRect
                    addRoundRect(
                        RoundRect(
                            rect = Rect(
                                left = innerInset,
                                top = innerInset,
                                right = (size.width - innerInset).coerceAtLeast(innerInset + 1f),
                                bottom = (size.height - innerInset).coerceAtLeast(innerInset + 1f)
                            ),
                            topLeft = CornerRadius((rr.topLeftCornerRadius.x - innerInset).coerceAtLeast(0f)),
                            topRight = CornerRadius((rr.topRightCornerRadius.x - innerInset).coerceAtLeast(0f)),
                            bottomRight = CornerRadius((rr.bottomRightCornerRadius.x - innerInset).coerceAtLeast(0f)),
                            bottomLeft = CornerRadius((rr.bottomLeftCornerRadius.x - innerInset).coerceAtLeast(0f))
                        )
                    )
                } else {
                    addPath(clipPathObj)
                }
            }

            // Fallback smoked brush (used on software canvas / Robolectric or before first recorded backdrop frame)
            val fallbackBodyBrush = Brush.verticalGradient(
                listOf(
                    ObsidianColors.GlassElevatedBody.copy(alpha = 0.80f),
                    ObsidianColors.GlassElevatedBody.copy(alpha = 0.90f)
                )
            )
            // Subtle tint overlay for API 31-32 (when pure blurEffect is used without AGSL tinting)
            val api31TintOverlay = Brush.verticalGradient(
                listOf(
                    tint.copy(alpha = (tint.alpha * 0.92f).coerceIn(0.35f, 0.78f)),
                    tint.copy(alpha = (tint.alpha * 1.08f).coerceIn(0.45f, 0.86f))
                )
            )

            val fresnel = 0.90f * highlightBoost
            val rimBrush = Brush.linearGradient(
                colorStops = arrayOf(
                    0.00f to Color.White.copy(alpha = (0.48f * fresnel).coerceIn(0.14f, 0.62f)),
                    0.28f to (accent ?: Color(0xFF93E5FF)).copy(alpha = (0.30f * fresnel).coerceIn(0.08f, 0.48f)),
                    0.58f to Color.White.copy(alpha = (0.07f * fresnel).coerceIn(0.03f, 0.14f)),
                    0.86f to (accent ?: Color(0xFFC4B5FD)).copy(alpha = (0.22f * fresnel).coerceIn(0.06f, 0.38f)),
                    1.00f to Color.White.copy(alpha = (0.24f * fresnel).coerceIn(0.08f, 0.36f))
                ),
                start = Offset(0f, 0f),
                end = Offset(size.width, size.height)
            )

            onDrawWithContent {
                // Reading drawTick here subscribes ONLY the draw phase (zero recompositions during scroll!)
                @Suppress("UNUSED_VARIABLE")
                val tick = backdropState.drawTick

                val wPx = size.width.roundToInt().coerceAtLeast(1)
                val hPx = size.height.roundToInt().coerceAtLeast(1)
                val canLiveRefract = backdropState.hasRecordedFrame &&
                    composeEffect != null &&
                    drawContext.canvas.nativeCanvas.isHardwareAccelerated

                if (canLiveRefract) {
                    val dx = backdropState.sourceOriginInRoot.x - barOriginInRoot.x
                    val dy = backdropState.sourceOriginInRoot.y - barOriginInRoot.y
                    val padF = padPx.toFloat()
                    blurLayer.renderEffect = composeEffect
                    blurLayer.record(size = IntSize(wPx + padPx * 2, hPx + padPx * 2)) {
                        translate(left = dx + padF, top = dy + padF) {
                            drawLayer(backdropState.sourceLayer)
                        }
                    }
                    clipPath(clipPathObj) {
                        translate(left = -padF, top = -padF) {
                            drawLayer(blurLayer)
                        }
                        // On API 31-32 (blur only, no AGSL), apply dark smoked tint veil over blurred scene
                        if (lensShader == null) {
                            drawRect(brush = api31TintOverlay)
                        }
                    }
                } else {
                    drawPath(path = clipPathObj, brush = fallbackBodyBrush)
                }

                // Child icons / labels / sliding droplet
                drawContent()

                // Crisp single directional Fresnel rim
                drawSingleGlassRim(
                    rimPath = rimPath,
                    rimBrush = rimBrush,
                    strokePx = strokePx,
                    openBottom = false
                )
            }
        }
}
