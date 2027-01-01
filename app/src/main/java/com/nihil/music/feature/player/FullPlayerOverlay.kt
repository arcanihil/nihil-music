package com.nihil.music.feature.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.nihil.music.core.settings.AppTheme
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneBackground
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.theme.VoidObsidian
import com.nihil.music.core.theme.activeAppTheme
import com.nihil.music.core.ui.TrackCoverArt
import com.nihil.music.core.ui.formatDurationMs
import com.nihil.music.shared.SongKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerOverlay(
    state: PlayerUiState,
    progressFlow: StateFlow<PlaybackProgress>,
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

        val context = LocalContext.current
        var targetPrimary by remember { mutableStateOf(ArcaneAmethyst) }
        var targetSecondary by remember { mutableStateOf(AstralCyan) }
        LaunchedEffect(track.coverUri) {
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
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                val isLandscape = maxWidth > maxHeight
                val cleanAlbum = remember(track.album) {
                    track.album.trim().takeIf { a -> a.isNotBlank() && !SongKey.isGenericFolderAlbum(a) }
                }
                val playBtnBrush = remember { Brush.linearGradient(colors = listOf(ArcaneAmethyst, AstralCyan)) }

                val topBarContent: @Composable () -> Unit = {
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
                }

                val controlsContent: @Composable (Boolean) -> Unit = { compact ->
                    Text(
                        text = track.title,
                        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
                        color = StarlightWhite,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(if (compact) 4.dp else 6.dp))
                    Text(
                        text = track.artist.ifBlank { "Неизвестный исполнитель" },
                        style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                        color = MistLavender,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(if (compact) 10.dp else 22.dp))

                    PlayerSeekSection(
                        trackId = track.id,
                        progressFlow = progressFlow,
                        primaryGlow = primaryGlow,
                        secondaryGlow = secondaryGlow,
                        onSeekTo = onSeekTo,
                    )

                    Spacer(Modifier.height(if (compact) 8.dp else 14.dp))

                    val playSize = if (compact) 62.dp else 74.dp
                    val skipBtnSize = if (compact) 46.dp else 54.dp
                    val skipIconSize = if (compact) 32.dp else 38.dp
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
                        IconButton(onClick = onPrevious, modifier = Modifier.size(skipBtnSize)) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = "Предыдущий",
                                tint = StarlightWhite,
                                modifier = Modifier.size(skipIconSize),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(playSize)
                                .clip(CircleShape)
                                .background(playBtnBrush)
                                .clickable(onClick = onTogglePlay),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Пауза / Старт",
                                tint = VoidObsidian,
                                modifier = Modifier.size(if (compact) 34.dp else 40.dp),
                            )
                        }
                        IconButton(onClick = onNext, modifier = Modifier.size(skipBtnSize)) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = "Следующий",
                                tint = StarlightWhite,
                                modifier = Modifier.size(skipIconSize),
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

                    Spacer(Modifier.height(if (compact) 10.dp else 22.dp))

                    ArcaneGlassCard(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = if (compact) 2.dp else 4.dp),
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
                                Text("EQ", color = if (eqState.enabled) AstralCyan else StarlightWhite)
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
                }

                if (isLandscape) {
                    val coverSize = minOf(maxHeight - 60.dp, maxWidth * 0.42f).coerceAtLeast(120.dp)
                    Column(modifier = Modifier.fillMaxSize()) {
                        topBarContent()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(0.45f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                ReactiveCoverVisualizer(
                                    coverUri = track.coverUri,
                                    title = track.title,
                                    isPlaying = state.isPlaying,
                                    isVisualizerLive = isVisualizerLive,
                                    onSampleVisualizer = onSampleVisualizer,
                                    primaryGlow = primaryGlow,
                                    secondaryGlow = secondaryGlow,
                                    modifier = Modifier.size(coverSize),
                                    appTheme = appTheme,
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .weight(0.55f)
                                    .fillMaxHeight(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                controlsContent(true)
                            }
                        }
                    }
                } else {
                    val maxCoverSide = minOf(maxWidth * 0.84f, maxHeight * 0.44f).coerceAtLeast(140.dp)
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        topBarContent()
                        Spacer(Modifier.weight(0.7f))
                        ReactiveCoverVisualizer(
                            coverUri = track.coverUri,
                            title = track.title,
                            isPlaying = state.isPlaying,
                            isVisualizerLive = isVisualizerLive,
                            onSampleVisualizer = onSampleVisualizer,
                            primaryGlow = primaryGlow,
                            secondaryGlow = secondaryGlow,
                            modifier = Modifier
                                .size(maxCoverSide)
                                .aspectRatio(1f),
                            appTheme = appTheme,
                        )
                        Spacer(Modifier.weight(0.7f))
                        controlsContent(false)
                        Spacer(Modifier.height(8.dp))
                    }
                }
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
            QueueBottomSheet(
                queue = state.queue,
                currentIndex = state.currentIndex,
                onDismiss = { showQueueSheet = false },
                onPlayIndex = onPlayQueueIndex,
                onMoveItem = onMoveQueueItem,
                onRemoveItem = onRemoveQueueItem,
            )
        }

        if (showSleepSheet) {
            ChipPickerBottomSheet(
                title = "Таймер сна",
                options = listOf<Int?>(null, 10, 20, 30, 45, 60),
                selected = state.sleepTimerMinutesLeft,
                labelOf = { it?.let { m -> "$m мин" } ?: "Выкл" },
                onSelect = {
                    onSelectSleepTimer(it)
                    showSleepSheet = false
                },
                onDismiss = { showSleepSheet = false },
            )
        }

        if (showSpeedSheet) {
            ChipPickerBottomSheet(
                title = "Скорость воспроизведения",
                options = listOf(0.75f, 1.0f, 1.15f, 1.25f, 1.5f, 2.0f),
                selected = state.playbackSpeed,
                labelOf = { "${it}x" },
                onSelect = {
                    onSelectSpeed(it)
                    showSpeedSheet = false
                },
                onDismiss = { showSpeedSheet = false },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueBottomSheet(
    queue: List<com.nihil.music.core.database.TrackEntity>,
    currentIndex: Int,
    onDismiss: () -> Unit,
    onPlayIndex: (Int) -> Unit,
    onMoveItem: (Int, Int) -> Unit,
    onRemoveItem: (Int) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                itemsIndexed(queue, key = { idx, t -> "${t.id}_$idx" }) { idx, item ->
                    val isCurrent = idx == currentIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isCurrent) ArcaneAmethyst.copy(alpha = 0.22f) else Color.Transparent)
                            .clickable { onPlayIndex(idx) }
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
                            IconButton(onClick = { onMoveItem(idx, idx - 1) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.ArrowUpward, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                            }
                        }
                        if (idx < queue.lastIndex) {
                            IconButton(onClick = { onMoveItem(idx, idx + 1) }, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.ArrowDownward, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(onClick = { onRemoveItem(idx) }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Close, null, tint = DuskSlate, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> ChipPickerBottomSheet(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
    ) {
        Column(
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .navigationBarsPadding(),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            options.chunked(3).forEach { rowOptions ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    rowOptions.forEach { opt ->
                        FilterChip(
                            selected = selected == opt,
                            onClick = { onSelect(opt) },
                            label = { Text(labelOf(opt)) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = ArcaneAmethyst),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PlayerSeekSection(
    trackId: Long,
    progressFlow: StateFlow<PlaybackProgress>,
    primaryGlow: Color,
    secondaryGlow: Color,
    onSeekTo: (Long) -> Unit,
) {
    val progress by progressFlow.collectAsStateWithLifecycle()
    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(trackId) {
        isScrubbing = false
    }

    val duration = progress.durationMs.coerceAtLeast(1L)
    val currentDuration by rememberUpdatedState(duration)
    val currentOnSeekTo by rememberUpdatedState(onSeekTo)
    val displayedFraction = if (isScrubbing) scrubFraction else (progress.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val displayedPositionMs = (displayedFraction * duration).toLong()

    ArcaneSeekBar(
        fraction = displayedFraction,
        primaryGlow = primaryGlow,
        secondaryGlow = secondaryGlow,
        isScrubbing = isScrubbing,
        onScrubStart = { f ->
            isScrubbing = true
            scrubFraction = f
        },
        onScrub = { f -> scrubFraction = f },
        onScrubEnd = { f ->
            isScrubbing = false
            currentOnSeekTo((f * currentDuration).toLong())
        },
        onScrubCancel = { isScrubbing = false },
    )
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = formatDurationMs(displayedPositionMs),
            style = MaterialTheme.typography.bodySmall,
            color = MistLavender,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = formatDurationMs(progress.durationMs),
            style = MaterialTheme.typography.bodySmall,
            color = MistLavender,
        )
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

        drawLine(
            color = Color.White.copy(alpha = 0.14f),
            start = Offset(thumbR, cy),
            end = Offset(size.width - thumbR, cy),
            strokeWidth = trackH,
            cap = StrokeCap.Round,
        )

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
