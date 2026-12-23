package com.nihil.music.core.theme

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.random.Random

private data class StarMote(
    val xFraction: Float,
    val yFraction: Float,
    val radiusDp: Float,
    val alpha: Float,
    val tint: Color,
)

/**
 * Battery-friendly atmospheric obsidian & nebula background using cached GPU shaders.
 * Zero continuous frame redraws while browsing lists — keeps phones cool and smooth at 120Hz.
 */
@Composable
fun ArcaneBackground(
    modifier: Modifier = Modifier,
    primaryGlow: Color = ArcaneAmethyst,
    secondaryGlow: Color = AstralCyan,
    showStars: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val motes = remember {
        val rng = Random(42)
        val tints = listOf(StarlightWhite, ArcaneAmethystGlow, AstralCyanSoft, CelestialGoldBright)
        List(26) {
            StarMote(
                xFraction = rng.nextFloat(),
                yFraction = rng.nextFloat(),
                radiusDp = 0.8f + rng.nextFloat() * 1.4f,
                alpha = 0.22f + rng.nextFloat() * 0.42f,
                tint = tints[rng.nextInt(tints.size)],
            )
        }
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
                    colors = listOf(primaryGlow.copy(alpha = 0.24f), Color.Transparent),
                    center = topCenter,
                    radius = w * 0.90f,
                )
                val bottomBrush = Brush.radialGradient(
                    colors = listOf(secondaryGlow.copy(alpha = 0.16f), Color.Transparent),
                    center = bottomCenter,
                    radius = w * 0.82f,
                )
                onDrawBehind {
                    drawCircle(brush = topBrush, radius = w * 0.90f, center = topCenter)
                    drawCircle(brush = bottomBrush, radius = w * 0.82f, center = bottomCenter)
                    if (showStars) {
                        for (mote in motes) {
                            drawCircle(
                                color = mote.tint.copy(alpha = mote.alpha),
                                radius = mote.radiusDp * density,
                                center = Offset(w * mote.xFraction, h * mote.yFraction),
                            )
                        }
                    }
                }
            },
        content = content,
    )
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
    val borderBrush = if (accentBorder) {
        Brush.linearGradient(
            colors = listOf(
                ArcaneAmethystGlow.copy(alpha = 0.55f),
                AstralCyan.copy(alpha = 0.30f),
                CelestialGold.copy(alpha = 0.25f),
            ),
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.14f),
                ArcaneAmethyst.copy(alpha = 0.14f),
                Color.Transparent,
            ),
        )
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
 * Fantasy section header with a small golden diamond glyph.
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
        androidx.compose.foundation.Canvas(modifier = Modifier.size(7.dp)) {
            val midX = size.width / 2f
            val midY = size.height / 2f
            val path = Path().apply {
                moveTo(midX, 0f)
                lineTo(size.width, midY)
                lineTo(midX, size.height)
                lineTo(0f, midY)
                close()
            }
            drawPath(path, color = accentColor)
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = StarlightWhite,
        )
    }
}
