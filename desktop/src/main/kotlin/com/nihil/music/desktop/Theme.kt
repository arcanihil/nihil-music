package com.nihil.music.desktop

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

// Exact dark aquamarine palette matching Android Nihil Music v1.0.4
val VoidObsidian = Color(0xFF070D0E)
val MidnightIndigo = Color(0xFF0C1618)
val ArcaneSurface = Color(0xFF111F22)
val ArcaneSurfaceElevated = Color(0xFF172A2E)
val ArcaneGlassFill = Color(0xD9101D20)
val ArcaneGlassBorder = Color(0x332BA8A0)
val ArcaneGlassBorderSubtle = Color(0x16FFFFFF)

val ArcaneAmethyst = Color(0xFF147D7B)
val ArcaneAmethystGlow = Color(0xFF2AB3AB)
val ArcaneAmethystDeep = Color(0xFF0C4F4E)
val AstralCyan = Color(0xFF4FD1C5)
val CelestialGold = Color(0xFFD9C08C)
val EmeraldRune = Color(0xFF34D399)
val CrimsonAlert = Color(0xFFF2747E)

val StarlightWhite = Color(0xFFEAF4F3)
val MistLavender = Color(0xFF9EB5B3)
val DuskSlate = Color(0xFF607A79)

private val NihilColors = darkColorScheme(
    primary = ArcaneAmethyst,
    onPrimary = StarlightWhite,
    primaryContainer = ArcaneAmethystDeep,
    onPrimaryContainer = StarlightWhite,
    secondary = AstralCyan,
    onSecondary = VoidObsidian,
    tertiary = CelestialGold,
    background = VoidObsidian,
    onBackground = StarlightWhite,
    surface = MidnightIndigo,
    onSurface = StarlightWhite,
    surfaceVariant = ArcaneSurface,
    onSurfaceVariant = MistLavender,
    error = CrimsonAlert,
)

private val NihilTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 30.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 15.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 13.sp),
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp),
)

@Composable
fun NihilDesktopTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NihilColors,
        typography = NihilTypography,
        content = content,
    )
}

@Composable
fun ArcaneBackground(
    showStars: Boolean = true,
    primaryGlow: Color = ArcaneAmethyst,
    secondaryGlow: Color = AstralCyan,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
    val stars = remember {
        val rng = Random(42)
        List(20) {
            Triple(rng.nextFloat(), rng.nextFloat(), 1.0f + rng.nextFloat() * 1.8f)
        }
    }
    Box(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    colors = listOf(VoidObsidian, MidnightIndigo, VoidObsidian),
                ),
            )
            .drawWithCache {
                val topCenter = Offset(size.width * 0.18f, size.height * 0.12f)
                val bottomCenter = Offset(size.width * 0.85f, size.height * 0.85f)
                val topRadius = size.maxDimension * 0.55f
                val bottomRadius = size.maxDimension * 0.50f
                val topBrush = Brush.radialGradient(
                    colors = listOf(primaryGlow.copy(alpha = 0.20f), Color.Transparent),
                    center = topCenter,
                    radius = topRadius,
                )
                val bottomBrush = Brush.radialGradient(
                    colors = listOf(secondaryGlow.copy(alpha = 0.12f), Color.Transparent),
                    center = bottomCenter,
                    radius = bottomRadius,
                )
                onDrawBehind {
                    drawCircle(brush = topBrush, radius = topRadius, center = topCenter)
                    drawCircle(brush = bottomBrush, radius = bottomRadius, center = bottomCenter)
                    if (showStars) {
                        stars.forEach { (fx, fy, r) ->
                            drawCircle(
                                color = AstralCyan.copy(alpha = 0.16f),
                                radius = r,
                                center = Offset(size.width * fx, size.height * fy),
                            )
                        }
                    }
                }
            },
        content = content,
    )
}

@Composable
fun ArcaneGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
    accentBorder: Boolean = false,
    backgroundColor: Color = ArcaneGlassFill,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor)
            .border(
                BorderStroke(1.dp, if (accentBorder) ArcaneGlassBorder else ArcaneGlassBorderSubtle),
                shape = shape,
            ),
        content = content,
    )
}

private const val MAX_IMAGE_CACHE_ENTRIES = 80
private val imageCacheLock = Any()
private val imageCache = object : LinkedHashMap<String, ImageBitmap>(MAX_IMAGE_CACHE_ENTRIES, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
        size > MAX_IMAGE_CACHE_ENTRIES
}

private fun decodeScaledCover(file: File): ImageBitmap? {
    val src = ImageIO.read(file) ?: return null
    val maxDim = 360
    val w = src.width
    val h = src.height
    if (w <= maxDim && h <= maxDim) {
        return src.toComposeImageBitmap()
    }
    val scale = maxDim.toDouble() / maxOf(w, h).toDouble()
    val nw = (w * scale).toInt().coerceAtLeast(1)
    val nh = (h * scale).toInt().coerceAtLeast(1)
    val dst = BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB)
    val g = dst.createGraphics()
    try {
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(src, 0, 0, nw, nh, null)
    } finally {
        g.dispose()
    }
    return dst.toComposeImageBitmap()
}

@Composable
fun DesktopCoverArt(
    coverPath: String?,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(10.dp),
    iconSize: Dp = 20.dp,
) {
    var bitmap by remember(coverPath) {
        mutableStateOf(coverPath?.let { synchronized(imageCacheLock) { imageCache[it] } })
    }
    LaunchedEffect(coverPath) {
        if (coverPath.isNullOrBlank() || bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val f = File(coverPath)
                if (f.exists() && f.length() > 0L) decodeScaledCover(f) else null
            }.getOrNull()
        }
        if (loaded != null) {
            synchronized(imageCacheLock) { imageCache[coverPath] = loaded }
            bitmap = loaded
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(listOf(ArcaneSurfaceElevated, ArcaneAmethystDeep.copy(alpha = 0.65f))),
            ),
        contentAlignment = Alignment.Center,
    ) {
        val img = bitmap
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = CelestialGold.copy(alpha = 0.85f),
                modifier = Modifier.size(iconSize),
            )
        }
    }
}

@Composable
fun MiniEqualizerBars(isPlaying: Boolean, modifier: Modifier = Modifier) {
    val colors = listOf(ArcaneAmethystGlow, AstralCyan, CelestialGold)
    if (!isPlaying) {
        val staticH = listOf(0.28f, 0.45f, 0.25f)
        Canvas(modifier = modifier.size(14.dp, 12.dp)) {
            val barW = 2.6.dp.toPx()
            val gap = (size.width - barW * 3f) / 2f
            staticH.forEachIndexed { idx, f ->
                val h = size.height * f
                drawRoundRect(colors[idx], Offset(idx * (barW + gap), size.height - h), Size(barW, h), CornerRadius(2f, 2f))
            }
        }
        return
    }
    val tr = rememberInfiniteTransition()
    val b1 by tr.animateFloat(0.25f, 1.0f, infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse))
    val b2 by tr.animateFloat(0.95f, 0.30f, infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse))
    val b3 by tr.animateFloat(0.40f, 0.92f, infiniteRepeatable(tween(370, easing = FastOutSlowInEasing), RepeatMode.Reverse))
    val hs = listOf(b1, b2, b3)
    Canvas(modifier = modifier.size(14.dp, 12.dp)) {
        val barW = 2.6.dp.toPx()
        val gap = (size.width - barW * 3f) / 2f
        hs.forEachIndexed { idx, f ->
            val h = size.height * f
            drawRoundRect(colors[idx], Offset(idx * (barW + gap), size.height - h), Size(barW, h), CornerRadius(2f, 2f))
        }
    }
}

@Composable
fun ArcaneSeekBar(
    fraction: Float,
    onSeek: (Float) -> Unit,
    primaryGlow: Color = ArcaneAmethystGlow,
    secondaryGlow: Color = AstralCyan,
    modifier: Modifier = Modifier,
) {
    var isDragging by remember { mutableStateOf(false) }
    var dragFrac by remember { mutableFloatStateOf(fraction) }
    val latestOnSeek by rememberUpdatedState(onSeek)
    val displayed = if (isDragging) dragFrac else fraction.coerceIn(0f, 1f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(22.dp)
            .pointerInput(Unit) {
                fun xToF(x: Float): Float {
                    val r = 6.dp.toPx()
                    val usable = (size.width - r * 2f).coerceAtLeast(1f)
                    return ((x - r) / usable).coerceIn(0f, 1f)
                }
                detectTapGestures { off ->
                    val f = xToF(off.x)
                    dragFrac = f
                    latestOnSeek(f)
                }
            }
            .pointerInput(Unit) {
                fun xToF(x: Float): Float {
                    val r = 6.dp.toPx()
                    val usable = (size.width - r * 2f).coerceAtLeast(1f)
                    return ((x - r) / usable).coerceIn(0f, 1f)
                }
                detectHorizontalDragGestures(
                    onDragStart = { off ->
                        isDragging = true
                        dragFrac = xToF(off.x)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragFrac = xToF(change.position.x)
                    },
                    onDragEnd = {
                        isDragging = false
                        latestOnSeek(dragFrac)
                    },
                    onDragCancel = { isDragging = false },
                )
            },
    ) {
        val cy = size.height / 2f
        val r = if (isDragging) 7.dp.toPx() else 5.5.dp.toPx()
        val usable = (size.width - r * 2f).coerceAtLeast(1f)
        val thumbX = r + usable * displayed

        drawLine(Color.White.copy(alpha = 0.14f), Offset(r, cy), Offset(size.width - r, cy), 4.dp.toPx(), StrokeCap.Round)
        if (displayed > 0.002f) {
            drawLine(
                brush = Brush.horizontalGradient(listOf(primaryGlow, secondaryGlow, CelestialGold), startX = r, endX = size.width - r),
                start = Offset(r, cy),
                end = Offset(thumbX, cy),
                strokeWidth = 4.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        drawCircle(CelestialGold.copy(alpha = if (isDragging) 0.34f else 0.18f), r * 1.9f, Offset(thumbX, cy))
        drawCircle(CelestialGold, r, Offset(thumbX, cy))
        drawCircle(StarlightWhite.copy(alpha = 0.85f), r * 0.42f, Offset(thumbX, cy))
    }
}

@Composable
fun DesktopCoverVisualizer(
    coverPath: String?,
    isPlaying: Boolean,
    onSampleBars: (FloatArray) -> Unit,
    primaryGlow: Color,
    secondaryGlow: Color,
    modifier: Modifier = Modifier,
) {
    val barCount = FfmpegAudioEngine.BAR_COUNT
    val targetBars = remember { FloatArray(barCount) { 0.06f } }
    val displayBars = remember { FloatArray(barCount) { 0.06f } }

    var vinylAngle by remember { mutableFloatStateOf(0f) }
    var haloAngle by remember { mutableFloatStateOf(0f) }
    var bassEnergy by remember { mutableFloatStateOf(0f) }
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying) {
        if (!isPlaying) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0.016f else ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                last = now
                vinylAngle = (vinylAngle + dt * 15f) % 360f
                haloAngle = (haloAngle + dt * 30f) % 360f
                onSampleBars(targetBars)
                var bassSum = 0f
                for (i in 0 until barCount) {
                    val t = targetBars[i]
                    val c = displayBars[i]
                    val alpha = (dt * if (t > c) 24f else 10f).coerceIn(0.08f, 0.94f)
                    val next = c + (t - c) * alpha
                    displayBars[i] = next
                    if (i < 8) bassSum += next
                }
                bassEnergy = (bassSum / 8f).coerceIn(0f, 1f)
                tick++
            }
        }
    }

    val glow1 by animateColorAsState(if (isPlaying) primaryGlow else primaryGlow.copy(alpha = 0.55f), tween(500))
    val glow2 by animateColorAsState(secondaryGlow, tween(500))

    Box(modifier = modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            @Suppress("UNUSED_EXPRESSION") tick
            val cx = size.width / 2f
            val cy = size.height / 2f
            val center = Offset(cx, cy)
            val minDim = size.minDimension
            val pulseScale = if (isPlaying) 0.92f + bassEnergy * 0.14f else 0.92f
            val outerR = (minDim / 2f) * pulseScale

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(glow1.copy(alpha = if (isPlaying) 0.44f + bassEnergy * 0.25f else 0.20f), glow2.copy(alpha = if (isPlaying) 0.20f else 0.08f), Color.Transparent),
                    center = center,
                    radius = outerR * 1.15f,
                ),
                radius = outerR * 1.15f,
                center = center,
            )

            val coverPulse = if (isPlaying) 1f + bassEnergy * 0.032f else 1f
            val coverR = (minDim * 0.31f) * coverPulse
            val haloR = coverR + 8.dp.toPx()
            val innerR = haloR + 6.dp.toPx()
            val maxLen = minDim * 0.14f
            val halfBars = barCount / 2
            val quarter = barCount / 4

            for (i in 0 until barCount) {
                val theta = (i.toFloat() / barCount) * (2f * PI.toFloat()) - (PI.toFloat() / 2f)
                val distTop = minOf(i, barCount - i)
                val distVert = minOf(distTop, halfBars - distTop)
                val specIdx = ((distVert.toFloat() / quarter.coerceAtLeast(1)) * (barCount - 1)).toInt().coerceIn(0, barCount - 1)
                val amp = if (isPlaying) displayBars[specIdx].coerceIn(0.10f, 1f) else 0.10f
                val len = maxLen * amp
                val ct = cos(theta); val st = sin(theta)
                val blendT = distVert.toFloat() / quarter.coerceAtLeast(1)
                val barColor = (if (blendT < 0.5f) lerp(CelestialGold, glow1, blendT * 2f) else lerp(glow1, glow2, (blendT - 0.5f) * 2f))
                    .copy(alpha = if (isPlaying) (0.52f + amp * 0.48f).coerceAtMost(1f) else 0.26f)
                drawLine(barColor, Offset(cx + innerR * ct, cy + innerR * st), Offset(cx + (innerR + len) * ct, cy + (innerR + len) * st), 3.4.dp.toPx(), StrokeCap.Round)
            }

            rotate(haloAngle) {
                drawArc(
                    brush = Brush.sweepGradient(listOf(Color.Transparent, glow1.copy(alpha = 0.9f), glow2.copy(alpha = 0.85f), CelestialGold.copy(alpha = 0.72f), Color.Transparent)),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(cx - haloR, cy - haloR),
                    size = Size(haloR * 2f, haloR * 2f),
                    style = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        DesktopCoverArt(
            coverPath = coverPath,
            modifier = Modifier
                .fillMaxSize(0.62f)
                .graphicsLayer {
                    rotationZ = vinylAngle
                    val s = if (isPlaying) 1f + bassEnergy * 0.032f else 1f
                    scaleX = s; scaleY = s
                }
                .clip(CircleShape),
            shape = CircleShape,
            iconSize = 64.dp,
        )
    }
}
