package com.nihil.music.feature.player

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.NightlightRound
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import com.nihil.music.core.settings.AppTheme
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneBackground
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.ArcaneSurfaceElevated
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MiniPlayerBackground
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.theme.VoidObsidian
import com.nihil.music.core.theme.activeAppTheme
import com.nihil.music.core.ui.TrackCoverArt
import com.nihil.music.core.ui.formatDurationMs

@Composable
fun MiniPlayerBar(
    state: PlayerUiState,
    onExpand: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    appTheme: AppTheme = activeAppTheme,
) {
    val track = state.currentTrack ?: return
    val progress = if (state.durationMs > 0L) {
        (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
    } else 0f

    ArcaneGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable(onClick = onExpand),
        shape = RoundedCornerShape(18.dp),
        accentBorder = true,
        backgroundColor = MiniPlayerBackground,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Glowing progress filament along top edge
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(Color.White.copy(alpha = 0.06f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(2.5.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(ArcaneAmethyst, AstralCyan, CelestialGold),
                            ),
                        ),
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCoverArt(
                    coverUri = track.coverUri,
                    contentDescription = track.title,
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(12.dp),
                    iconSize = 20.dp,
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = StarlightWhite,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(6.dp))
                        MiniEqualizerBars(isPlaying = state.isPlaying, appTheme = appTheme)
                    }
                    Text(
                        text = track.artist.ifBlank { "Неизвестный исполнитель" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onTogglePlay) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Воспроизвести / Пауза",
                        tint = StarlightWhite,
                        modifier = Modifier.size(28.dp),
                    )
                }
                IconButton(onClick = onNext) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Следующий",
                        tint = MistLavender,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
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
    val colors = listOf(ArcaneAmethystGlow, AstralCyan, CelestialGold)

    if (!isPlaying) {
        // Zero CPU/GPU animations while paused
        val staticHeights = listOf(0.28f, 0.42f, 0.25f)
        Canvas(modifier = modifier.size(width = 16.dp, height = 14.dp)) {
            val barW = 3.dp.toPx()
            val gap = (size.width - barW * 3f) / 2f
            staticHeights.forEachIndexed { idx, frac ->
                val h = size.height * frac
                val x = idx * (barW + gap)
                drawRoundRect(
                    color = colors[idx],
                    topLeft = Offset(x, size.height - h),
                    size = androidx.compose.ui.geometry.Size(barW, h),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                )
            }
        }
        return
    }

    val transition = rememberInfiniteTransition(label = "mini_eq")
    val b1 by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b1",
    )
    val b2 by transition.animateFloat(
        initialValue = 0.95f,
        targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(520, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b2",
    )
    val b3 by transition.animateFloat(
        initialValue = 0.40f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(tween(370, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b3",
    )
    val heights = listOf(b1, b2, b3)

    Canvas(modifier = modifier.size(width = 16.dp, height = 14.dp)) {
        val barW = 3.dp.toPx()
        val gap = (size.width - barW * 3f) / 2f
        heights.forEachIndexed { idx, frac ->
            val h = size.height * frac
            val x = idx * (barW + gap)
            drawRoundRect(
                color = colors[idx],
                topLeft = Offset(x, size.height - h),
                size = androidx.compose.ui.geometry.Size(barW, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx()),
            )
        }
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
        val phase = phaseState.value // read inside draw => zero recompositions!
        val amp = ampState.value
        val w = size.width
        val cy = size.height / 2f
        val maxAmp = size.height * 0.36f * amp
        val steps = 14
        val twoPi = (2.0 * PI).toFloat()
        // Back ribbon
        wavePath.reset()
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val env = sin(t * PI).toFloat()
            val y = cy + sin(t * twoPi * 1.5f - phase) * maxAmp * 0.72f * env
            val x = t * w
            if (i == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        drawPath(wavePath, color = secondaryColor.copy(alpha = 0.72f), style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round))

        // Front ribbon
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerOverlay(
    state: PlayerUiState,
    eqState: EqualizerUiState,
    onSampleVisualizer: (FloatArray) -> Unit,
    isVisualizerLive: Boolean,
    showStars: Boolean,
    appTheme: AppTheme = activeAppTheme,
    onClose: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectSleepTimer: (Int?) -> Unit,
    onToggleEqEnabled: (Boolean) -> Unit,
    onSelectEqPreset: (EqPreset) -> Unit,
    onChangeEqBand: (Int, Int) -> Unit,
    onChangeBassBoost: (Int) -> Unit,
    onToggleAutoHeadroom: (Boolean) -> Unit,
    onPlayQueueIndex: (Int) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onRemoveQueueItem: (Int) -> Unit,
) {
    AnimatedVisibility(
        visible = state.isFullPlayerVisible && state.currentTrack != null,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
    ) {
        val track = state.currentTrack ?: return@AnimatedVisibility
        var showQueueSheet by remember { mutableStateOf(false) }
        var showSleepSheet by remember { mutableStateOf(false) }
        var showSpeedSheet by remember { mutableStateOf(false) }
        var showEqSheet by remember { mutableStateOf(false) }

        var isScrubbing by remember { mutableStateOf(false) }
        var scrubFraction by remember { mutableFloatStateOf(0f) }

        LaunchedEffect(track.id) {
            isScrubbing = false
        }

        val duration = state.durationMs.coerceAtLeast(1L)
        val currentDuration by rememberUpdatedState(duration)
        val currentOnSeekTo by rememberUpdatedState(onSeekTo)
        val displayedFraction = if (isScrubbing) scrubFraction else (state.positionMs.toFloat() / duration).coerceIn(0f, 1f)
        val displayedPositionMs = (displayedFraction * duration).toLong()

        val context = LocalContext.current
        var targetPrimary by remember { mutableStateOf(ArcaneAmethyst) }
        var targetSecondary by remember { mutableStateOf(AstralCyan) }
        LaunchedEffect(track.coverUri, appTheme) {
            val palette = withContext(Dispatchers.IO) { extractCoverColors(context, track.coverUri) }
            targetPrimary = palette.first
            targetSecondary = palette.second
        }
        val primaryGlow by animateColorAsState(
            targetValue = if (state.isPlaying) targetPrimary else targetPrimary.copy(alpha = 0.55f),
            animationSpec = tween(durationMillis = 650),
            label = "primary_glow",
        )
        val secondaryGlow by animateColorAsState(
            targetValue = targetSecondary,
            animationSpec = tween(durationMillis = 650),
            label = "secondary_glow",
        )

        ArcaneBackground(
            showStars = showStars,
            primaryGlow = primaryGlow,
            secondaryGlow = secondaryGlow,
            appTheme = appTheme,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount > 28f) onClose()
                    }
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Top bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Свернуть",
                            tint = StarlightWhite,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = "СЕЙЧАС ЗВУЧИТ",
                            style = MaterialTheme.typography.labelSmall,
                            color = CelestialGold.copy(alpha = 0.9f),
                        )
                        val cleanAlbum = track.album.trim().takeIf { a ->
                            a.isNotBlank() && a.lowercase() !in setOf("download", "downloads", "music", "nihilmusic", "<unknown>")
                        }
                        if (cleanAlbum != null) {
                            Text(
                                text = cleanAlbum,
                                style = MaterialTheme.typography.bodySmall,
                                color = MistLavender,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(onClick = onToggleFavorite) {
                        Icon(
                            imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            contentDescription = "Избранное",
                            tint = if (track.isFavorite) CelestialGold else MistLavender,
                        )
                    }
                }

                Spacer(Modifier.weight(0.7f))

                // Isolated reactive visualizer & smooth continuous 360° rotating vinyl cover (zero lag!)
                ReactiveCoverVisualizer(
                    coverUri = track.coverUri,
                    title = track.title,
                    isPlaying = state.isPlaying,
                    isVisualizerLive = isVisualizerLive,
                    onSampleVisualizer = onSampleVisualizer,
                    primaryGlow = primaryGlow,
                    secondaryGlow = secondaryGlow,
                    appTheme = appTheme,
                )

                Spacer(Modifier.weight(0.7f))

                // Title & artist
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = StarlightWhite,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = track.artist.ifBlank { "Неизвестный исполнитель" },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MistLavender,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(22.dp))

                // Sleek custom glowing seek bar (replaces chunky M3 Expressive vertical-stick Slider)
                ArcaneSeekBar(
                    fraction = displayedFraction,
                    primaryGlow = primaryGlow,
                    secondaryGlow = secondaryGlow,
                    isScrubbing = isScrubbing,
                    onScrubStart = { f ->
                        isScrubbing = true
                        scrubFraction = f
                    },
                    onScrub = { f ->
                        scrubFraction = f
                    },
                    onScrubEnd = { f ->
                        isScrubbing = false
                        currentOnSeekTo((f * currentDuration).toLong())
                    },
                    onScrubCancel = {
                        isScrubbing = false
                    },
                )
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = formatDurationMs(displayedPositionMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = formatDurationMs(state.durationMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                }

                Spacer(Modifier.height(14.dp))

                // Primary transport controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onToggleShuffle) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Перемешать",
                            tint = if (state.shuffleEnabled) CelestialGold else DuskSlate,
                        )
                    }
                    IconButton(onClick = onPrevious, modifier = Modifier.size(54.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Предыдущий",
                            tint = StarlightWhite,
                            modifier = Modifier.size(38.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(74.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.linearGradient(
                                    colors = listOf(ArcaneAmethyst, AstralCyan),
                                ),
                            )
                            .clickable(onClick = onTogglePlay),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Пауза / Старт",
                            tint = VoidObsidian,
                            modifier = Modifier.size(40.dp),
                        )
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(54.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Следующий",
                            tint = StarlightWhite,
                            modifier = Modifier.size(38.dp),
                        )
                    }
                    IconButton(onClick = onCycleRepeat) {
                        val (icon, tint) = when (state.repeatMode) {
                            Player.REPEAT_MODE_ONE -> Icons.Rounded.RepeatOne to CelestialGold
                            Player.REPEAT_MODE_ALL -> Icons.Rounded.Repeat to AstralCyan
                            else -> Icons.Rounded.Repeat to DuskSlate
                        }
                        Icon(imageVector = icon, contentDescription = "Повтор", tint = tint)
                    }
                }

                Spacer(Modifier.height(22.dp))

                // Utility row: EQ, Speed, Sleep timer, Queue
                ArcaneGlassCard(
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        TextButton(onClick = { showEqSheet = true }) {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                null,
                                tint = if (eqState.enabled) AstralCyan else MistLavender,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "EQ",
                                color = if (eqState.enabled) AstralCyan else StarlightWhite,
                            )
                        }
                        TextButton(onClick = { showSpeedSheet = true }) {
                            Icon(Icons.Rounded.Speed, null, tint = MistLavender, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("${state.playbackSpeed}x", color = StarlightWhite)
                        }
                        TextButton(onClick = { showSleepSheet = true }) {
                            Icon(
                                Icons.Rounded.NightlightRound,
                                null,
                                tint = if (state.sleepTimerMinutesLeft != null) CelestialGold else MistLavender,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                state.sleepTimerMinutesLeft?.let { "${it}м" } ?: "Сон",
                                color = if (state.sleepTimerMinutesLeft != null) CelestialGold else StarlightWhite,
                            )
                        }
                        TextButton(onClick = { showQueueSheet = true }) {
                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = MistLavender, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("${state.queue.size}", color = StarlightWhite)
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))
            }
        }

        if (showEqSheet) {
            EqualizerBottomSheet(
                state = eqState,
                onDismiss = { showEqSheet = false },
                onToggleEnabled = onToggleEqEnabled,
                onSelectPreset = onSelectEqPreset,
                onChangeBand = onChangeEqBand,
                onChangeBassBoost = onChangeBassBoost,
                onToggleAutoHeadroom = onToggleAutoHeadroom,
            )
        }

        if (showQueueSheet) {
            ModalBottomSheet(
                onDismissRequest = { showQueueSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = MidnightIndigo,
            ) {
                Column(modifier = Modifier.padding(bottom = 24.dp)) {
                    Text(
                        text = "Очередь воспроизведения",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        itemsIndexed(state.queue, key = { idx, t -> "${t.id}_$idx" }) { idx, item ->
                            val isCurrent = idx == state.currentIndex
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isCurrent) ArcaneAmethyst.copy(alpha = 0.22f) else Color.Transparent)
                                    .clickable { onPlayQueueIndex(idx) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TrackCoverArt(
                                    coverUri = item.coverUri,
                                    contentDescription = null,
                                    modifier = Modifier.size(40.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    iconSize = 18.dp,
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (isCurrent) CelestialGold else StarlightWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = item.artist.ifBlank { "Неизвестный" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MistLavender,
                                        maxLines = 1,
                                    )
                                }
                                if (idx > 0) {
                                    IconButton(onClick = { onMoveQueueItem(idx, idx - 1) }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.ArrowUpward, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                                    }
                                }
                                if (idx < state.queue.lastIndex) {
                                    IconButton(onClick = { onMoveQueueItem(idx, idx + 1) }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Rounded.ArrowDownward, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                                    }
                                }
                                IconButton(onClick = { onRemoveQueueItem(idx) }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.Close, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showSleepSheet) {
            ModalBottomSheet(
                onDismissRequest = { showSleepSheet = false },
                containerColor = MidnightIndigo,
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).navigationBarsPadding()) {
                    Text("Таймер сна", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(12.dp))
                    val options = listOf<Int?>(null, 10, 20, 30, 45, 60)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        options.take(3).forEach { mins ->
                            FilterChip(
                                selected = state.sleepTimerMinutesLeft == mins,
                                onClick = {
                                    onSelectSleepTimer(mins)
                                    showSleepSheet = false
                                },
                                label = { Text(mins?.let { "$it мин" } ?: "Выкл") },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        options.drop(3).forEach { mins ->
                            FilterChip(
                                selected = state.sleepTimerMinutesLeft == mins,
                                onClick = {
                                    onSelectSleepTimer(mins)
                                    showSleepSheet = false
                                },
                                label = { Text("$mins мин") },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }

        if (showSpeedSheet) {
            ModalBottomSheet(
                onDismissRequest = { showSpeedSheet = false },
                containerColor = MidnightIndigo,
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).navigationBarsPadding()) {
                    Text("Скорость воспроизведения", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(12.dp))
                    val speeds = listOf(0.75f, 1.0f, 1.15f, 1.25f, 1.5f, 2.0f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        speeds.take(3).forEach { spd ->
                            FilterChip(
                                selected = state.playbackSpeed == spd,
                                onClick = {
                                    onSelectSpeed(spd)
                                    showSpeedSheet = false
                                },
                                label = { Text("${spd}x") },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        speeds.drop(3).forEach { spd ->
                            FilterChip(
                                selected = state.playbackSpeed == spd,
                                onClick = {
                                    onSelectSpeed(spd)
                                    showSpeedSheet = false
                                },
                                label = { Text("${spd}x") },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

@Composable
private fun ArcaneSeekBar(
    fraction: Float,
    primaryGlow: Color,
    secondaryGlow: Color,
    isScrubbing: Boolean,
    onScrubStart: (Float) -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    var latestFrac by remember { mutableFloatStateOf(clamped) }
    if (!isScrubbing) latestFrac = clamped

    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrub by rememberUpdatedState(onScrub)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val latestOnScrubCancel by rememberUpdatedState(onScrubCancel)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(32.dp)
            .pointerInput(Unit) {
                fun xToFraction(x: Float): Float {
                    val thumbR = 6.5.dp.toPx()
                    val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
                    return ((x - thumbR) / usableW).coerceIn(0f, 1f)
                }
                detectTapGestures { offset ->
                    val f = xToFraction(offset.x)
                    latestFrac = f
                    latestOnScrubEnd(f)
                }
            }
            .pointerInput(Unit) {
                fun xToFraction(x: Float): Float {
                    val thumbR = 6.5.dp.toPx()
                    val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
                    return ((x - thumbR) / usableW).coerceIn(0f, 1f)
                }
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val f = xToFraction(offset.x)
                        latestFrac = f
                        latestOnScrubStart(f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = xToFraction(change.position.x)
                        latestFrac = f
                        latestOnScrub(f)
                    },
                    onDragEnd = { latestOnScrubEnd(latestFrac) },
                    onDragCancel = { latestOnScrubCancel() },
                )
            },
    ) {
        val cy = size.height / 2f
        val trackH = 4.5.dp.toPx()
        val thumbR = if (isScrubbing) 8.5.dp.toPx() else 6.5.dp.toPx()
        val usableW = (size.width - thumbR * 2f).coerceAtLeast(1f)
        val thumbX = thumbR + usableW * clamped

        // Inactive track
        drawLine(
            color = Color.White.copy(alpha = 0.14f),
            start = Offset(thumbR, cy),
            end = Offset(size.width - thumbR, cy),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )

        // Active glowing gradient track
        if (clamped > 0.002f) {
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(primaryGlow, secondaryGlow, CelestialGold),
                    startX = thumbR,
                    endX = size.width - thumbR,
                ),
                start = Offset(thumbR, cy),
                end = Offset(thumbX, cy),
                strokeWidth = trackH,
                cap = StrokeCap.Round,
            )
        }

        // Soft halo + crisp glowing circular thumb
        drawCircle(
            color = CelestialGold.copy(alpha = if (isScrubbing) 0.36f else 0.20f),
            radius = thumbR * 1.9f,
            center = Offset(thumbX, cy),
        )
        drawCircle(
            color = CelestialGold,
            radius = thumbR,
            center = Offset(thumbX, cy),
        )
        drawCircle(
            color = StarlightWhite.copy(alpha = 0.85f),
            radius = thumbR * 0.42f,
            center = Offset(thumbX, cy),
        )
    }
}

@Composable
private fun ReactiveCoverVisualizer(
    coverUri: String?,
    title: String,
    isPlaying: Boolean,
    isVisualizerLive: Boolean,
    onSampleVisualizer: (FloatArray) -> Unit,
    primaryGlow: Color,
    secondaryGlow: Color,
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

    // Continuous angle accumulator: rotates a full 360° smoothly and pauses right where it is (no snapback!)
    var vinylAngle by remember { mutableFloatStateOf(0f) }
    var haloAngle by remember { mutableFloatStateOf(0f) }
    var wavePhase by remember { mutableFloatStateOf(0f) }
    var bassEnergy by remember { mutableFloatStateOf(0f) }
    var frameTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(isPlaying, isVisualizerLive) {
        if (!isPlaying) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (lastNanos == 0L) 0.016f else ((now - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = now

                // Full smooth 360° rotation (~24s per graceful vinyl revolution, ~12s for halo ring)
                vinylAngle = (vinylAngle + dt * 15f) % 360f
                haloAngle = (haloAngle + dt * 30f) % 360f
                // Slow graceful phase for liquid rings (all multipliers are integers => seamless wrap!)
                val phaseSpeed = if (appTheme == AppTheme.PRIMARY) 1.55f else 2.8f
                wavePhase = (wavePhase + dt * phaseSpeed) % (2f * PI.toFloat())

                if (isVisualizerLive) {
                    onSampleVisualizer(targetBars)
                    var bassSum = 0f
                    val isWaveMode = appTheme == AppTheme.PRIMARY
                    for (i in 0 until barCount) {
                        val target = targetBars[i]
                        val cur = displayBars[i]
                        // Frame-rate independent interpolation: silky fluid motion for waves, crisp for bars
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
                    // Spatial 5-tap smoothing for wave rings so crests flow like liquid, never jagged spikes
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
        modifier = Modifier
            .fillMaxWidth(0.84f)
            .aspectRatio(1f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Read frameTick inside draw lambda so ONLY the Canvas invalidates — zero recompositions!
            val unusedTick = frameTick
            @Suppress("UNUSED_EXPRESSION")
            unusedTick

            val cx = size.width / 2f
            val cy = size.height / 2f
            val center = Offset(cx, cy)
            val minDim = size.minDimension
            val pulseScale = if (isPlaying) 0.92f + bassEnergy * 0.16f else 0.92f
            val outerR = (minDim / 2f) * pulseScale

            // Reactive ambient glow matched to cover art colors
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

            // Unified breathing scale so cover, halo ring, and equalizer ALWAYS stay locked together
            val coverPulse = if (isPlaying) 1f + bassEnergy * 0.032f else 1f
            val coverRadius = (minDim * 0.32f) * coverPulse
            val haloRadius = coverRadius + 7.dp.toPx()
            val innerRadius = haloRadius + 5.dp.toPx()
            val maxBarLen = (minDim * 0.140f)
            val halfBars = barCount / 2
            val quarter = barCount / 4

            if (appTheme == AppTheme.PRIMARY) {
                // Organic 3-layer liquid wave rings: ZERO allocations, integer phase loops, spatially smoothed!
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
                    // Exact 4-way mirror centered dead-on at 12:00, 3:00, 6:00, and 9:00 (zero leaning!)
                    val distFromTop = minOf(i, barCount - i)
                    val distFromVertical = minOf(distFromTop, halfBars - distFromTop)
                    val specIdx = ((distFromVertical.toFloat() / quarter.coerceAtLeast(1)) * (barCount - 1)).toInt()
                        .coerceIn(0, barCount - 1)
                    val amp = if (isPlaying) {
                        displayBars[specIdx].coerceIn(0.10f, 1f)
                    } else {
                        0.10f
                    }
                    val len = maxBarLen * amp
                    val cosT = cos(theta)
                    val sinT = sin(theta)
                    val start = Offset(cx + innerRadius * cosT, cy + innerRadius * sinT)
                    val end = Offset(cx + (innerRadius + len) * cosT, cy + (innerRadius + len) * sinT)
                    // Symmetric color gradient matching the cover palette (no lopsided stripe shift)
                    val blendT = distFromVertical.toFloat() / quarter.coerceAtLeast(1)
                    val barColor = when {
                        blendT < 0.5f -> androidx.compose.ui.graphics.lerp(
                            CelestialGold,
                            primaryGlow,
                            blendT * 2f,
                        )
                        else -> androidx.compose.ui.graphics.lerp(
                            primaryGlow,
                            secondaryGlow,
                            (blendT - 0.5f) * 2f,
                        )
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

            // Rotating sweep halo border locked directly around the cover edge
            rotate(haloAngle) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            primaryGlow.copy(alpha = 0.90f),
                            secondaryGlow.copy(alpha = 0.85f),
                            CelestialGold.copy(alpha = 0.72f),
                            Color.Transparent,
                        ),
                    ),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(cx - haloRadius, cy - haloRadius),
                    size = androidx.compose.ui.geometry.Size(haloRadius * 2f, haloRadius * 2f),
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }

        // Smooth continuous 360° rotating vinyl cover art (shares exact coverPulse scale!)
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
        )
    }
}

/**
 * Draws a closed, silky-smooth organic liquid wave ring around the cover art.
 * Reuses pre-allocated [xs]/[ys]/[path] buffers (ZERO heap allocations per frame!) and blends
 * low-frequency harmonic lobes with spatially smoothed FFT energy so waves never kink or jerk.
 */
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
    val halfBars = barCount / 2
    val quarter = (barCount / 4).coerceAtLeast(1)

    for (i in 0 until samples) {
        val theta = (i.toFloat() / samples) * twoPi - (PI.toFloat() / 2f)
        val mirrorIdx = ((i.toFloat() / samples) * barCount).toInt().coerceIn(0, barCount - 1)
        val distFromTop = minOf(mirrorIdx, barCount - mirrorIdx)
        val distFromVertical = minOf(distFromTop, halfBars - distFromTop)
        val specIdx = ((distFromVertical.toFloat() / quarter) * (barCount - 1)).toInt().coerceIn(0, barCount - 1)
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

/**
 * Extracts a vivid (primary, secondary) glow color pair from the track's cover image.
 * Samples a tiny scaled bitmap on IO for instant <5ms performance with zero external dependencies.
 */
private fun extractCoverColors(context: android.content.Context, coverUri: String?): Pair<Color, Color> {
    if (coverUri.isNullOrBlank()) return ArcaneAmethyst to AstralCyan
    return runCatching {
        val uri = Uri.parse(coverUri)
        val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
            val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: return ArcaneAmethyst to AstralCyan

        val tiny = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        if (tiny !== bmp) bmp.recycle()

        val hsv = FloatArray(3)
        // Quantize hue into 12 buckets (30° each), weighted by saturation & mid-high brightness
        val bucketWeight = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)

        for (y in 0 until tiny.height) {
            for (x in 0 until tiny.width) {
                val px = tiny.getPixel(x, y)
                val r = android.graphics.Color.red(px)
                val g = android.graphics.Color.green(px)
                val b = android.graphics.Color.blue(px)
                android.graphics.Color.RGBToHSV(r, g, b, hsv)
                val sat = hsv[1]
                val valB = hsv[2]
                // Skip near-black, near-white, and dull grey pixels
                if (valB < 0.18f || (sat < 0.18f && valB > 0.85f)) continue
                val weight = (sat * 1.4f + 0.15f) * valB
                val idx = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
                bucketWeight[idx] += weight
                bucketR[idx] += r * weight
                bucketG[idx] += g * weight
                bucketB[idx] += b * weight
            }
        }
        tiny.recycle()

        val topIndices = bucketWeight.indices
            .filter { bucketWeight[it] > 0.5f }
            .sortedByDescending { bucketWeight[it] }

        if (topIndices.isEmpty()) return ArcaneAmethyst to AstralCyan

        fun boostColor(idx: Int): Color {
            val w = bucketWeight[idx]
            val r = (bucketR[idx] / w).toInt().coerceIn(0, 255)
            val g = (bucketG[idx] / w).toInt().coerceIn(0, 255)
            val b = (bucketB[idx] / w).toInt().coerceIn(0, 255)
            val outHsv = FloatArray(3)
            android.graphics.Color.RGBToHSV(r, g, b, outHsv)
            // Keep glow rich and visible against our dark obsidian background
            outHsv[1] = outHsv[1].coerceIn(0.45f, 0.90f)
            outHsv[2] = outHsv[2].coerceIn(0.62f, 0.92f)
            return Color(android.graphics.Color.HSVToColor(outHsv))
        }

        val primary = boostColor(topIndices.first())
        val secondaryIdx = topIndices.drop(1).firstOrNull { idx ->
            val diff = kotlin.math.abs(idx - topIndices.first())
            minOf(diff, 12 - diff) >= 2
        }
        val secondary = if (secondaryIdx != null) {
            boostColor(secondaryIdx)
        } else {
            // Derive a harmonious complementary shift (+60° hue) for single-tone covers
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
        primary to secondary
    }.getOrDefault(ArcaneAmethyst to AstralCyan)
}
