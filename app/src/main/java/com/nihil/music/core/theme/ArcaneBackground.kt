package com.nihil.music.core.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nihil.music.core.settings.AppTheme
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private data class StarMote(
    val xFraction: Float,
    val yFraction: Float,
    val radiusDp: Float,
    val maxAlpha: Float,
    val tint: Color,
    val freq: Int,
    val phaseOffset: Float,
)

private const val TWO_PI = (2.0 * PI).toFloat()

/**
 * Atmospheric background adapting to the active theme with ZERO recompositions and
 * ZERO per-frame allocations (all animation states are read strictly inside `onDrawBehind`):
 * - [AppTheme.NIHIL]: deep aquamarine nebula + gently twinkling stars that fade in and out seamlessly.
 * - [AppTheme.PRIMARY]: black & royal purple silk liquid waves on a mathematically seamless slow loop.
 */
@Composable
fun ArcaneBackground(
    modifier: Modifier = Modifier,
    primaryGlow: Color = ArcaneAmethyst,
    secondaryGlow: Color = AstralCyan,
    showStars: Boolean = true,
    appTheme: AppTheme = activeAppTheme,
    content: @Composable BoxScope.() -> Unit,
) {
    if (appTheme == AppTheme.PRIMARY) {
        LiquidWaveBackground(
            modifier = modifier,
            primaryGlow = primaryGlow,
            secondaryGlow = secondaryGlow,
            animate = showStars,
            content = content,
        )
        return
    }

    val motes = remember(appTheme) {
        val rng = Random(42)
        val tints = listOf(StarlightWhite, AstralCyanSoft, ArcaneAmethystGlow)
        List(22) {
            StarMote(
                xFraction = rng.nextFloat(),
                yFraction = rng.nextFloat(),
                radiusDp = 0.8f + rng.nextFloat() * 1.25f,
                maxAlpha = 0.24f + rng.nextFloat() * 0.42f,
                tint = tints[rng.nextInt(tints.size)],
                freq = 1 + rng.nextInt(3), // integer frequencies (1..3) => 100% seamless loop!
                phaseOffset = rng.nextFloat() * TWO_PI,
            )
        }
    }

    val twinklePhase: State<Float> = if (showStars) {
        val transition = rememberInfiniteTransition(label = "nihil_stars")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = TWO_PI,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 16_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "star_phase",
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(VoidObsidian, MidnightIndigo, VoidObsidian),
                ),
            )
            .drawWithCache {
                val w = size.width
                val h = size.height
                val topCenter = Offset(w * 0.24f, h * 0.12f)
                val bottomCenter = Offset(w * 0.82f, h * 0.78f)
                val topBrush = Brush.radialGradient(
                    colors = listOf(primaryGlow.copy(alpha = 0.20f), Color.Transparent),
                    center = topCenter,
                    radius = w * 0.90f,
                )
                val bottomBrush = Brush.radialGradient(
                    colors = listOf(secondaryGlow.copy(alpha = 0.12f), Color.Transparent),
                    center = bottomCenter,
                    radius = w * 0.82f,
                )
                onDrawBehind {
                    drawCircle(brush = topBrush, radius = w * 0.90f, center = topCenter)
                    drawCircle(brush = bottomBrush, radius = w * 0.82f, center = bottomCenter)
                    if (showStars) {
                        // Read phase strictly inside onDrawBehind => zero recompositions & zero shader reallocs!
                        val phase = twinklePhase.value
                        for (mote in motes) {
                            val s = 0.5f + 0.5f * sin(phase * mote.freq + mote.phaseOffset)
                            val alpha = mote.maxAlpha * (s * s)
                            if (alpha > 0.015f) {
                                val r = mote.radiusDp * density * (0.78f + 0.28f * s)
                                drawCircle(
                                    color = mote.tint.copy(alpha = alpha),
                                    radius = r,
                                    center = Offset(w * mote.xFraction, h * mote.yFraction),
                                )
                            }
                        }
                    }
                }
            },
        content = content,
    )
}

@Composable
private fun LiquidWaveBackground(
    modifier: Modifier = Modifier,
    primaryGlow: Color,
    secondaryGlow: Color,
    animate: Boolean,
    content: @Composable BoxScope.() -> Unit,
) {
    // Single slow looping phase (44s per full revolution). Every wave uses integer multipliers
    // so when phase wraps 2π -> 0, ALL waves are at the EXACT same position with zero jump!
    val wavePhase: State<Float> = if (animate) {
        val transition = rememberInfiniteTransition(label = "liquid_bg")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = TWO_PI,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 44_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "wave_phase",
        )
    } else {
        remember { mutableFloatStateOf(0.8f) }
    }

    val wavePath = remember { Path() }
    val crestPath = remember { Path() }
    val deepViolet = ArcaneAmethystDeep
    val obsidian = VoidObsidian
    val darkPurple = MidnightIndigo
    val glowHighlight = ArcaneAmethystGlow

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(obsidian, darkPurple, obsidian),
                ),
            )
            .drawWithCache {
                val w = size.width
                val h = size.height
                val topGlowCenter = Offset(w * 0.25f, h * 0.16f)
                val midGlowCenter = Offset(w * 0.78f, h * 0.56f)
                val topGlow = Brush.radialGradient(
                    colors = listOf(primaryGlow.copy(alpha = 0.26f), Color.Transparent),
                    center = topGlowCenter,
                    radius = w * 0.92f,
                )
                val midGlow = Brush.radialGradient(
                    colors = listOf(secondaryGlow.copy(alpha = 0.18f), Color.Transparent),
                    center = midGlowCenter,
                    radius = w * 0.85f,
                )
                // Pre-build all 4 wave fill brushes once per layout/color change (ZERO per-frame allocs!)
                val fill1 = Brush.verticalGradient(
                    colors = listOf(
                        deepViolet.copy(alpha = 0.34f),
                        primaryGlow.copy(alpha = 0.14f),
                        Color.Transparent,
                    ),
                    startY = 0f,
                    endY = h * 0.52f,
                )
                val fill2 = Brush.verticalGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = 0.18f),
                        deepViolet.copy(alpha = 0.30f),
                        Color.Transparent,
                    ),
                    startY = h * 0.34f,
                    endY = h * 0.86f,
                )
                val fill3 = Brush.verticalGradient(
                    colors = listOf(
                        secondaryGlow.copy(alpha = 0.16f),
                        deepViolet.copy(alpha = 0.40f),
                        obsidian.copy(alpha = 0.65f),
                    ),
                    startY = h * 0.55f,
                    endY = h,
                )
                val fill4 = Brush.verticalGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = 0.20f),
                        obsidian.copy(alpha = 0.82f),
                    ),
                    startY = h * 0.74f,
                    endY = h,
                )
                val crest1Color = secondaryGlow.copy(alpha = 0.22f)
                val crest2Color = primaryGlow.copy(alpha = 0.26f)
                val crest3Color = secondaryGlow.copy(alpha = 0.30f)
                val crest4Color = glowHighlight.copy(alpha = 0.24f)
                val stroke1 = Stroke(width = 1.4.dp.toPx())
                val stroke2 = Stroke(width = 1.2.dp.toPx())
                val stroke3 = Stroke(width = 1.6.dp.toPx())
                val stroke4 = Stroke(width = 1.1.dp.toPx())

                onDrawBehind {
                    val p = wavePhase.value // read strictly inside draw => zero recompositions!
                    drawCircle(brush = topGlow, radius = w * 0.92f, center = topGlowCenter)
                    drawCircle(brush = midGlow, radius = w * 0.85f, center = midGlowCenter)

                    // Integer phase multipliers ONLY (1, -1, 2, -2) => mathematically seamless loop!
                    drawLiquidWaveLayer(
                        fillPath = wavePath,
                        strokePath = crestPath,
                        baseY = h * 0.22f,
                        amp1 = h * 0.042f,
                        amp2 = h * 0.018f,
                        freq1 = 1f,
                        freq2 = 2f,
                        phase1 = p,
                        phase2 = -p,
                        fillBrush = fill1,
                        crestColor = crest1Color,
                        crestStroke = stroke1,
                        fillToBottom = false,
                    )

                    drawLiquidWaveLayer(
                        fillPath = wavePath,
                        strokePath = crestPath,
                        baseY = h * 0.44f,
                        amp1 = h * 0.048f,
                        amp2 = h * 0.022f,
                        freq1 = 1f,
                        freq2 = 2f,
                        phase1 = -p + 0.9f,
                        phase2 = p * 2f + 1.4f,
                        fillBrush = fill2,
                        crestColor = crest2Color,
                        crestStroke = stroke2,
                        fillToBottom = true,
                    )

                    drawLiquidWaveLayer(
                        fillPath = wavePath,
                        strokePath = crestPath,
                        baseY = h * 0.64f,
                        amp1 = h * 0.044f,
                        amp2 = h * 0.020f,
                        freq1 = 2f,
                        freq2 = 1f,
                        phase1 = p + 2.3f,
                        phase2 = -p * 2f + 0.5f,
                        fillBrush = fill3,
                        crestColor = crest3Color,
                        crestStroke = stroke3,
                        fillToBottom = true,
                    )

                    drawLiquidWaveLayer(
                        fillPath = wavePath,
                        strokePath = crestPath,
                        baseY = h * 0.82f,
                        amp1 = h * 0.034f,
                        amp2 = h * 0.016f,
                        freq1 = 2f,
                        freq2 = 3f,
                        phase1 = -p + 4.0f,
                        phase2 = p + 2.1f,
                        fillBrush = fill4,
                        crestColor = crest4Color,
                        crestStroke = stroke4,
                        fillToBottom = true,
                    )
                }
            },
        content = content,
    )
}

private fun DrawScope.drawLiquidWaveLayer(
    fillPath: Path,
    strokePath: Path,
    baseY: Float,
    amp1: Float,
    amp2: Float,
    freq1: Float,
    freq2: Float,
    phase1: Float,
    phase2: Float,
    fillBrush: Brush,
    crestColor: Color,
    crestStroke: Stroke,
    fillToBottom: Boolean,
) {
    val w = size.width
    val h = size.height
    val steps = 20

    fillPath.reset()
    strokePath.reset()

    var prevX = 0f
    var prevY = 0f
    for (i in 0..steps) {
        val t = i.toFloat() / steps
        val x = t * w
        val angle1 = t * TWO_PI * freq1 + phase1
        val angle2 = t * TWO_PI * freq2 + phase2
        val y = baseY + sin(angle1) * amp1 + cos(angle2) * amp2
        if (i == 0) {
            fillPath.moveTo(x, y)
            strokePath.moveTo(x, y)
        } else {
            val midX = (prevX + x) * 0.5f
            val midY = (prevY + y) * 0.5f
            fillPath.quadraticTo(prevX, prevY, midX, midY)
            strokePath.quadraticTo(prevX, prevY, midX, midY)
        }
        prevX = x
        prevY = y
    }
    fillPath.lineTo(w, prevY)
    strokePath.lineTo(w, prevY)

    if (fillToBottom) {
        fillPath.lineTo(w, h)
        fillPath.lineTo(0f, h)
    } else {
        fillPath.lineTo(w, 0f)
        fillPath.lineTo(0f, 0f)
    }
    fillPath.close()

    drawPath(path = fillPath, brush = fillBrush)
    drawPath(path = strokePath, color = crestColor, style = crestStroke)
}

/**
 * Translucent glassmorphic surface with thin luminous border.
 */
@Composable
fun ArcaneGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    borderWidth: Dp = 1.dp,
    accentBorder: Boolean = false,
    backgroundColor: Color = ArcaneGlassFill,
    content: @Composable BoxScope.() -> Unit,
) {
    val borderBrush = remember(accentBorder) {
        if (accentBorder) {
            Brush.linearGradient(
                colors = listOf(
                    ArcaneAmethystGlow.copy(alpha = 0.52f),
                    AstralCyan.copy(alpha = 0.22f),
                ),
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.10f),
                    ArcaneAmethyst.copy(alpha = 0.18f),
                    Color.Transparent,
                ),
            )
        }
    }

    Surface(
        modifier = modifier.background(backgroundColor, shape),
        shape = shape,
        color = Color.Transparent,
        border = BorderStroke(borderWidth, borderBrush),
        tonalElevation = 0.dp,
    ) {
        Box(content = content)
    }
}

/**
 * Section header with a small accent diamond glyph.
 */
@Composable
fun ArcaneSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
    accentColor: Color = CelestialGold,
) {
    Row(
        modifier = modifier.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .drawWithCache {
                    val midX = size.width / 2f
                    val midY = size.height / 2f
                    val path = Path().apply {
                        moveTo(midX, 0f)
                        lineTo(size.width, midY)
                        lineTo(midX, size.height)
                        lineTo(0f, midY)
                        close()
                    }
                    onDrawBehind {
                        drawPath(path, color = accentColor)
                    }
                },
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = StarlightWhite,
        )
    }
}
