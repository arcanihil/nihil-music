package com.nihil.music.feature.player

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nihil.music.core.settings.AppTheme
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.MiniPlayerBackground
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.theme.activeAppTheme
import com.nihil.music.core.ui.TrackCoverArt
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.sin

@Composable
fun MiniPlayerBar(
    state: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgress>,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    appTheme: AppTheme = activeAppTheme,
    isAnimationActive: Boolean = true,
    compact: Boolean = false,
) {
    val track = state.currentTrack ?: return

    ArcaneGlassCard(
        modifier = (if (compact) {
            modifier
        } else {
            modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
        }).clickable(onClick = onExpand),
        shape = RoundedCornerShape(18.dp),
        accentBorder = true,
        backgroundColor = MiniPlayerBackground,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Isolated leaf composable so 250ms progress ticks NEVER recompose MiniPlayerBar
            MiniPlayerProgressFilament(progressFlow = progressFlow)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (compact) Modifier.weight(1f) else Modifier)
                    .padding(
                        horizontal = if (compact) 8.dp else 12.dp,
                        vertical = if (compact) 4.dp else 9.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCoverArt(
                    coverUri = track.coverUri,
                    contentDescription = track.title,
                    modifier = Modifier.size(if (compact) 34.dp else 44.dp),
                    shape = RoundedCornerShape(if (compact) 9.dp else 12.dp),
                    iconSize = if (compact) 16.dp else 20.dp,
                )
                Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = track.title,
                            style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                            color = StarlightWhite,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        MiniEqualizerBars(isPlaying = state.isPlaying && isAnimationActive, appTheme = appTheme)
                    }
                    Text(
                        text = track.artist.ifBlank { "Неизвестный исполнитель" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onTogglePlay,
                    modifier = if (compact) Modifier.size(34.dp) else Modifier,
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Воспроизвести / Пауза",
                        tint = StarlightWhite,
                        modifier = Modifier.size(if (compact) 22.dp else 28.dp),
                    )
                }
                IconButton(
                    onClick = onNext,
                    modifier = if (compact) Modifier.size(34.dp) else Modifier,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Следующий",
                        tint = MistLavender,
                        modifier = Modifier.size(if (compact) 21.dp else 26.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerProgressFilament(progressFlow: StateFlow<PlaybackProgress>) {
    val progressState by progressFlow.collectAsStateWithLifecycle()
    val frac = if (progressState.durationMs > 0L) {
        (progressState.positionMs.toFloat() / progressState.durationMs).coerceIn(0f, 1f)
    } else 0f
    val gradientColors = remember { listOf(ArcaneAmethyst, AstralCyan, CelestialGold) }

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .background(Color.White.copy(alpha = 0.06f)),
    ) {
        if (frac > 0.001f) {
            val fillW = size.width * frac
            drawRect(
                brush = Brush.horizontalGradient(colors = gradientColors, endX = size.width),
                size = Size(fillW, size.height),
            )
        }
    }
}

/**
 * Compact 3-bar dancing equalizer indicator shown beside the active playing track title.
 */
@Composable
fun MiniEqualizerBars(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    appTheme: AppTheme = activeAppTheme,
) {
    if (appTheme == AppTheme.PRIMARY) {
        MiniEqualizerWave(isPlaying = isPlaying, modifier = modifier)
        return
    }
    val colors = remember { listOf(ArcaneAmethystGlow, AstralCyan, CelestialGold) }

    if (!isPlaying) {
        val staticHeights = remember { listOf(0.28f, 0.42f, 0.25f) }
        Canvas(modifier = modifier.size(width = 16.dp, height = 14.dp)) {
            val barW = 3.dp.toPx()
            val gap = (size.width - barW * 3f) / 2f
            val cr = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            staticHeights.forEachIndexed { idx, frac ->
                val h = size.height * frac
                val x = idx * (barW + gap)
                drawRoundRect(
                    color = colors[idx],
                    topLeft = Offset(x, size.height - h),
                    size = Size(barW, h),
                    cornerRadius = cr,
                )
            }
        }
        return
    }

    val transition = rememberInfiniteTransition(label = "mini_eq")
    val b1 = transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b1",
    )
    val b2 = transition.animateFloat(
        initialValue = 0.95f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b2",
    )
    val b3 = transition.animateFloat(
        initialValue = 0.40f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(tween(370, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b3",
    )

    Canvas(modifier = modifier.size(width = 16.dp, height = 14.dp)) {
        val barW = 3.dp.toPx()
        val gap = (size.width - barW * 3f) / 2f
        val cr = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        val h1 = size.height * b1.value
        val h2 = size.height * b2.value
        val h3 = size.height * b3.value
        drawRoundRect(colors[0], Offset(0f, size.height - h1), Size(barW, h1), cr)
        drawRoundRect(colors[1], Offset(barW + gap, size.height - h2), Size(barW, h2), cr)
        drawRoundRect(colors[2], Offset((barW + gap) * 2f, size.height - h3), Size(barW, h3), cr)
    }
}

@Composable
private fun MiniEqualizerWave(
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val primaryColor = ArcaneAmethystGlow
    val secondaryColor = AstralCyan
    val wavePath = remember { Path() }

    val phaseState = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "mini_wave")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing), RepeatMode.Restart),
            label = "mini_wave_phase",
        )
    } else {
        remember { mutableFloatStateOf(0.4f) }
    }
    val ampState = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "mini_wave_a")
        transition.animateFloat(
            initialValue = 0.62f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "mini_wave_amp",
        )
    } else {
        remember { mutableFloatStateOf(0.26f) }
    }

    Canvas(modifier = modifier.size(width = 20.dp, height = 14.dp)) {
        val phase = phaseState.value
        val amp = ampState.value
        val w = size.width
        val cy = size.height / 2f
        val maxAmp = size.height * 0.36f * amp
        val steps = 14
        val twoPi = (2.0 * PI).toFloat()

        wavePath.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val env = sin(t * PI).toFloat()
            val y = cy + sin(t * twoPi * 1.5f - phase) * maxAmp * 0.72f * env
            val x = t * w
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        drawPath(wavePath, color = secondaryColor.copy(alpha = 0.72f), style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round))

        wavePath.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val env = sin(t * PI).toFloat()
            val y = cy + sin(t * twoPi * 1.5f + phase) * maxAmp * env
            val x = t * w
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        drawPath(wavePath, color = primaryColor, style = Stroke(width = 2.0.dp.toPx(), cap = StrokeCap.Round))
    }
}
