package com.nihil.music.feature.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp
import com.nihil.music.core.settings.AppTheme
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.activeAppTheme
import com.nihil.music.core.ui.TrackCoverArt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private fun mirrorSpectrumIndex(barIdx: Int, barCount: Int): Int {
    val halfBars = barCount / 2
    val quarter = (barCount / 4).coerceAtLeast(1)
    val distFromTop = minOf(barIdx, barCount - barIdx)
    val distFromVertical = minOf(distFromTop, halfBars - distFromTop)
    return ((distFromVertical.toFloat() / quarter) * (barCount - 1)).toInt().coerceIn(0, barCount - 1)
}

@Composable
internal fun ReactiveCoverVisualizer(
    coverUri: String?,
    title: String,
    isPlaying: Boolean,
    isVisualizerLive: Boolean,
    onSampleVisualizer: (FloatArray) -> Unit,
    primaryGlow: Color,
    secondaryGlow: Color,
    modifier: Modifier = Modifier
        .fillMaxWidth(0.84f)
        .aspectRatio(1f),
    appTheme: AppTheme = activeAppTheme,
) {
    val barCount = AudioVisualizerManager.BAR_COUNT
    val targetBars = remember { FloatArray(barCount) { 0.06f } }
    val displayBars = remember { FloatArray(barCount) { 0.06f } }
    val smoothBars = remember { FloatArray(barCount) { 0.06f } }
    val waveSamples = 48
    val ringXs = remember { FloatArray(waveSamples) }
    val ringYs = remember { FloatArray(waveSamples) }
    val liquidPath = remember { Path() }
    val haloBrush = remember(primaryGlow, secondaryGlow) {
        Brush.sweepGradient(
            colors = listOf(
                Color.Transparent,
                primaryGlow.copy(alpha = 0.90f),
                secondaryGlow.copy(alpha = 0.85f),
                CelestialGold.copy(alpha = 0.72f),
                Color.Transparent,
            ),
        )
    }

    var vinylAngle by remember { mutableFloatStateOf(0f) }
    var haloAngle by remember { mutableFloatStateOf(0f) }
    var wavePhase by remember { mutableFloatStateOf(0f) }
    var bassEnergy by remember { mutableFloatStateOf(0f) }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying, isVisualizerLive, appTheme) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now

                vinylAngle = (vinylAngle + dt * 15f) % 360f
                haloAngle = (haloAngle + dt * 30f) % 360f
                val phaseSpeed = if (appTheme == AppTheme.PRIMARY) 1.55f else 2.8f
                wavePhase = (wavePhase + dt * phaseSpeed) % (2f * PI.toFloat())

                if (isVisualizerLive) {
                    onSampleVisualizer(targetBars)
                    var bassSum = 0f
                    val isWaveMode = appTheme == AppTheme.PRIMARY
                    for (i in 0 until barCount) {
                        val target = targetBars[i]
                        val cur = displayBars[i]
                        val rate = if (isWaveMode) {
                            if (target > cur) 10f else 5.5f
                        } else {
                            if (target > cur) 24f else 10f
                        }
                        val alpha = (dt * rate).coerceIn(0.05f, 0.90f)
                        val next = cur + (target - cur) * alpha
                        displayBars[i] = next
                        if (i < 8) bassSum += next
                    }
                    if (isWaveMode) {
                        for (i in 0 until barCount) {
                            val i2 = (i - 2 + barCount) % barCount
                            val i1 = (i - 1 + barCount) % barCount
                            val p1 = (i + 1) % barCount
                            val p2 = (i + 2) % barCount
                            smoothBars[i] = displayBars[i2] * 0.12f +
                                displayBars[i1] * 0.22f +
                                displayBars[i] * 0.32f +
                                displayBars[p1] * 0.22f +
                                displayBars[p2] * 0.12f
                        }
                    }
                    bassEnergy = (bassSum / 8f).coerceIn(0f, 1f)
                } else {
                    var bassSum = 0f
                    for (i in 0 until barCount) {
                        val h1 = sin(wavePhase * 2f + i * 0.48f)
                        val h2 = sin(wavePhase * 3f - i * 0.84f)
                        val h3 = cos(wavePhase * 1f + i * 0.28f)
                        val next = ((h1 * 0.48f + h2 * 0.34f + h3 * 0.18f + 1f) / 2f).coerceIn(0.08f, 1f)
                        displayBars[i] = next
                        smoothBars[i] = next
                        if (i < 8) bassSum += next
                    }
                    bassEnergy = (bassSum / 8f).coerceIn(0f, 1f)
                }
                frameTick++
            }
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val unusedTick = frameTick
            @Suppress("UNUSED_EXPRESSION")
            unusedTick

            val cx = size.width / 2f
            val cy = size.height / 2f
            val center = Offset(cx, cy)
            val minDim = size.minDimension
            val pulseScale = if (isPlaying) 0.92f + bassEnergy * 0.16f else 0.92f
            val outerR = (minDim / 2f) * pulseScale

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = if (isPlaying) (0.44f + bassEnergy * 0.28f).coerceAtMost(0.74f) else 0.22f),
                        secondaryGlow.copy(alpha = if (isPlaying) (0.20f + bassEnergy * 0.20f).coerceAtMost(0.44f) else 0.08f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = outerR * 1.15f,
                ),
                radius = outerR * 1.15f,
                center = center,
            )

            val coverPulse = if (isPlaying) 1f + bassEnergy * 0.032f else 1f
            val coverRadius = (minDim * 0.32f) * coverPulse
            val haloRadius = coverRadius + 7.dp.toPx()
            val innerRadius = haloRadius + 5.dp.toPx()
            val maxBarLen = minDim * 0.140f
            val halfBars = barCount / 2
            val quarter = (barCount / 4).coerceAtLeast(1)

            if (appTheme == AppTheme.PRIMARY) {
                val midBand = bassEnergy * 0.65f + smoothBars[barCount / 4] * 0.35f
                val highBand = smoothBars[barCount / 2] * 0.55f + smoothBars[(barCount * 3) / 4] * 0.45f
                drawLiquidAudioRing(
                    path = liquidPath,
                    xs = ringXs,
                    ys = ringYs,
                    samples = waveSamples,
                    cx = cx,
                    cy = cy,
                    baseRadius = innerRadius + 2.dp.toPx(),
                    maxWaveAmp = maxBarLen * 0.88f,
                    bandEnergy = bassEnergy,
                    smoothBars = smoothBars,
                    barCount = barCount,
                    phase1 = wavePhase,
                    phase2 = -wavePhase,
                    lobe1 = 3f,
                    lobe2 = 5f,
                    isPlaying = isPlaying,
                    fillBrush = Brush.radialGradient(
                        colors = listOf(
                            Color.Transparent,
                            primaryGlow.copy(alpha = if (isPlaying) 0.28f else 0.14f),
                            secondaryGlow.copy(alpha = if (isPlaying) 0.16f else 0.08f),
                        ),
                        center = center,
                        radius = innerRadius + maxBarLen,
                    ),
                    strokeColor = secondaryGlow.copy(alpha = if (isPlaying) 0.48f else 0.22f),
                    strokeWidth = 1.6.dp.toPx(),
                )
                drawLiquidAudioRing(
                    path = liquidPath,
                    xs = ringXs,
                    ys = ringYs,
                    samples = waveSamples,
                    cx = cx,
                    cy = cy,
                    baseRadius = innerRadius + 1.dp.toPx(),
                    maxWaveAmp = maxBarLen * 0.72f,
                    bandEnergy = midBand,
                    smoothBars = smoothBars,
                    barCount = barCount,
                    phase1 = -wavePhase + 1.1f,
                    phase2 = wavePhase * 2f + 0.5f,
                    lobe1 = 4f,
                    lobe2 = 3f,
                    isPlaying = isPlaying,
                    fillBrush = null,
                    strokeColor = primaryGlow.copy(alpha = if (isPlaying) 0.90f else 0.36f),
                    strokeWidth = 2.4.dp.toPx(),
                )
                drawLiquidAudioRing(
                    path = liquidPath,
                    xs = ringXs,
                    ys = ringYs,
                    samples = waveSamples,
                    cx = cx,
                    cy = cy,
                    baseRadius = haloRadius + 2.dp.toPx(),
                    maxWaveAmp = maxBarLen * 0.44f,
                    bandEnergy = highBand,
                    smoothBars = smoothBars,
                    barCount = barCount,
                    phase1 = wavePhase * 2f + 2.2f,
                    phase2 = -wavePhase + 1.7f,
                    lobe1 = 5f,
                    lobe2 = 2f,
                    isPlaying = isPlaying,
                    fillBrush = null,
                    strokeColor = CelestialGold.copy(alpha = if (isPlaying) 0.76f else 0.26f),
                    strokeWidth = 1.7.dp.toPx(),
                )
            } else {
                val barStroke = 3.4.dp.toPx()
                for (i in 0 until barCount) {
                    val theta = (i.toFloat() / barCount) * (2f * PI.toFloat()) - (PI.toFloat() / 2f)
                    val specIdx = mirrorSpectrumIndex(i, barCount)
                    val amp = if (isPlaying) displayBars[specIdx].coerceIn(0.10f, 1f) else 0.10f
                    val len = maxBarLen * amp
                    val cosT = cos(theta)
                    val sinT = sin(theta)
                    val start = Offset(cx + innerRadius * cosT, cy + innerRadius * sinT)
                    val end = Offset(cx + (innerRadius + len) * cosT, cy + (innerRadius + len) * sinT)
                    val distFromTop = minOf(i, barCount - i)
                    val distFromVertical = minOf(distFromTop, halfBars - distFromTop)
                    val blendT = distFromVertical.toFloat() / quarter
                    val barColor = when {
                        blendT < 0.5f -> lerp(CelestialGold, primaryGlow, blendT * 2f)
                        else -> lerp(primaryGlow, secondaryGlow, (blendT - 0.5f) * 2f)
                    }.copy(alpha = if (isPlaying) (0.50f + amp * 0.50f).coerceAtMost(1f) else 0.26f)
                    drawLine(
                        color = barColor,
                        start = start,
                        end = end,
                        strokeWidth = barStroke,
                        cap = StrokeCap.Round,
                    )
                }
            }

            rotate(haloAngle) {
                drawArc(
                    brush = haloBrush,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(cx - haloRadius, cy - haloRadius),
                    size = Size(haloRadius * 2f, haloRadius * 2f),
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        TrackCoverArt(
            coverUri = coverUri,
            contentDescription = title,
            modifier = Modifier
                .fillMaxSize(0.64f)
                .graphicsLayer {
                    rotationZ = vinylAngle
                    val s = if (isPlaying) 1f + bassEnergy * 0.032f else 1f
                    scaleX = s
                    scaleY = s
                }
                .clip(CircleShape),
            shape = CircleShape,
            iconSize = 62.dp,
            decodeSizePx = 640,
        )
    }
}

private fun DrawScope.drawLiquidAudioRing(
    path: Path,
    xs: FloatArray,
    ys: FloatArray,
    samples: Int,
    cx: Float,
    cy: Float,
    baseRadius: Float,
    maxWaveAmp: Float,
    bandEnergy: Float,
    smoothBars: FloatArray,
    barCount: Int,
    phase1: Float,
    phase2: Float,
    lobe1: Float,
    lobe2: Float,
    isPlaying: Boolean,
    fillBrush: Brush?,
    strokeColor: Color,
    strokeWidth: Float,
) {
    val twoPi = (2.0 * PI).toFloat()
    for (i in 0 until samples) {
        val theta = (i.toFloat() / samples) * twoPi - (PI.toFloat() / 2f)
        val mirrorIdx = ((i.toFloat() / samples) * barCount).toInt().coerceIn(0, barCount - 1)
        val specIdx = mirrorSpectrumIndex(mirrorIdx, barCount)
        val localAmp = if (isPlaying) {
            (smoothBars[specIdx] * 0.55f + bandEnergy * 0.45f).coerceIn(0.06f, 1f)
        } else {
            0.08f
        }
        val harmonic = if (isPlaying) {
            (sin(theta * lobe1 + phase1) * 0.34f + cos(theta * lobe2 + phase2) * 0.22f) *
                (0.35f + localAmp * 0.65f)
        } else {
            sin(theta * lobe1 + phase1) * 0.05f
        }
        val r = baseRadius + maxWaveAmp * (localAmp * 0.62f + harmonic + 0.14f).coerceAtLeast(0.03f)
        xs[i] = cx + r * cos(theta)
        ys[i] = cy + r * sin(theta)
    }

    path.reset()
    val startMidX = (xs[samples - 1] + xs[0]) * 0.5f
    val startMidY = (ys[samples - 1] + ys[0]) * 0.5f
    path.moveTo(startMidX, startMidY)
    for (i in 0 until samples) {
        val next = (i + 1) % samples
        val midX = (xs[i] + xs[next]) * 0.5f
        val midY = (ys[i] + ys[next]) * 0.5f
        path.quadraticTo(xs[i], ys[i], midX, midY)
    }
    path.close()

    if (fillBrush != null) {
        drawPath(path = path, brush = fillBrush)
    }
    drawPath(path = path, color = strokeColor, style = Stroke(width = strokeWidth))
}

private val coverPaletteCache = LruCache<String, Pair<Color, Color>>(64)

internal fun extractCoverColors(context: Context, coverUri: String?): Pair<Color, Color> {
    if (coverUri.isNullOrBlank()) return ArcaneAmethyst to AstralCyan
    coverPaletteCache.get(coverUri)?.let { return it }
    return runCatching {
        val uri = Uri.parse(coverUri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ArcaneAmethyst to AstralCyan

        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / (sample * 2) >= 48) {
            sample *= 2
        }
        val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: return ArcaneAmethyst to AstralCyan

        var tiny: Bitmap? = null
        val bucketWeight = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)
        try {
            tiny = Bitmap.createScaledBitmap(bmp, 24, 24, true)
            val w = tiny.width
            val h = tiny.height
            val pixels = IntArray(w * h)
            tiny.getPixels(pixels, 0, w, 0, 0, w, h)
            val hsv = FloatArray(3)

            for (px in pixels) {
                val r = android.graphics.Color.red(px)
                val g = android.graphics.Color.green(px)
                val b = android.graphics.Color.blue(px)
                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                val sat = hsv[1]
                val valB = hsv[2]
                if (valB < 0.18f || (sat < 0.18f && valB > 0.85f)) continue
                val weight = (sat * 1.4f + 0.15f) * valB
                val idx = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
                bucketWeight[idx] += weight
                bucketR[idx] += r * weight
                bucketG[idx] += g * weight
                bucketB[idx] += b * weight
            }
        } finally {
            if (tiny != null && tiny !== bmp) tiny.recycle()
            bmp.recycle()
        }

        val topIndices = bucketWeight.indices
            .filter { bucketWeight[it] > 0.5f }
            .sortedByDescending { bucketWeight[it] }

        if (topIndices.isEmpty()) {
            val fallback = ArcaneAmethyst to AstralCyan
            coverPaletteCache.put(coverUri, fallback)
            return fallback
        }

        fun boostColor(idx: Int): Color {
            val w = bucketWeight[idx]
            val r = (bucketR[idx] / w).toInt().coerceIn(0, 255)
            val g = (bucketG[idx] / w).toInt().coerceIn(0, 255)
            val b = (bucketB[idx] / w).toInt().coerceIn(0, 255)
            val outHsv = FloatArray(3)
            android.graphics.Color.RGBToHSV(r, g, b, outHsv)
            outHsv[1] = outHsv[1].coerceIn(0.45f, 0.90f)
            outHsv[2] = outHsv[2].coerceIn(0.62f, 0.92f)
            return Color(android.graphics.Color.HSVToColor(outHsv))
        }

        val primary = boostColor(topIndices.first())
        val secondaryIdx = topIndices.drop(1).firstOrNull { idx ->
            val diff = abs(idx - topIndices.first())
            minOf(diff, 12 - diff) >= 2
        }
        val secondary = if (secondaryIdx != null) {
            boostColor(secondaryIdx)
        } else {
            val outHsv = FloatArray(3)
            android.graphics.Color.colorToHSV(
                android.graphics.Color.rgb(
                    (primary.red * 255).toInt(),
                    (primary.green * 255).toInt(),
                    (primary.blue * 255).toInt(),
                ),
                outHsv,
            )
            outHsv[0] = (outHsv[0] + 60f) % 360f
            outHsv[1] = outHsv[1].coerceIn(0.50f, 0.88f)
            outHsv[2] = outHsv[2].coerceIn(0.65f, 0.95f)
            Color(android.graphics.Color.HSVToColor(outHsv))
        }
        val result = primary to secondary
        coverPaletteCache.put(coverUri, result)
        result
    }.getOrDefault(ArcaneAmethyst to AstralCyan)
}
