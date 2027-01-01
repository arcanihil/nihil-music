package com.nihil.music.feature.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nihil.music.core.database.TopArtistStat
import com.nihil.music.core.database.TopTrackStat
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.ArcaneSectionTitle
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.CrimsonAlert
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.EmeraldRune
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.ui.TrackCoverArt
import com.nihil.music.core.ui.formatDurationMs
import com.nihil.music.core.ui.formatListeningDuration

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    viewModel: StatsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refresh()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Хроники",
                        style = MaterialTheme.typography.displayLarge,
                        color = StarlightWhite,
                    )
                    Text(
                        text = "Ежедневная, недельная и месячная статистика",
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                    )
                }
                IconButton(onClick = viewModel::refresh) {
                    Icon(Icons.Rounded.Refresh, "Обновить", tint = StarlightWhite)
                }
            }
        }

        // Period selector
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatsPeriod.entries.forEach { period ->
                    FilterChip(
                        selected = state.period == period,
                        onClick = { viewModel.selectPeriod(period) },
                        label = { Text(period.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ArcaneAmethyst,
                            selectedLabelColor = StarlightWhite,
                            containerColor = ArcaneSurface.copy(alpha = 0.7f),
                            labelColor = MistLavender,
                        ),
                    )
                }
            }
        }

        val snap = state.snapshot

        // Period range navigator
        if (snap != null) {
            item {
                ArcaneGlassCard(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { viewModel.stepPeriod(-1) },
                            enabled = state.period != StatsPeriod.ALL,
                        ) {
                            Icon(
                                Icons.Rounded.ChevronLeft,
                                "Назад",
                                tint = if (state.period != StatsPeriod.ALL) StarlightWhite else DuskSlate,
                            )
                        }
                        Text(
                            text = snap.periodTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = CelestialGold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { viewModel.stepPeriod(+1) },
                            enabled = state.period != StatsPeriod.ALL && state.offset < 0,
                        ) {
                            Icon(
                                Icons.Rounded.ChevronRight,
                                "Вперёд",
                                tint = if (state.period != StatsPeriod.ALL && state.offset < 0) StarlightWhite else DuskSlate,
                            )
                        }
                    }
                }
            }
        }

        if (state.isLoading && snap == null) {
            item {
                Box(modifier = Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ArcaneAmethystGlow)
                }
            }
        } else if (snap != null) {
            // 2x2 Summary cards
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatMetricCard(
                        icon = Icons.Rounded.Schedule,
                        label = "Время",
                        value = formatListeningDuration(snap.totalListenedMs),
                        badge = snap.deltaPercent?.let { d ->
                            val sign = if (d >= 0) "+" else ""
                            "$sign$d%" to (if (d >= 0) EmeraldRune else CrimsonAlert)
                        },
                        accent = AstralCyan,
                        modifier = Modifier.weight(1f),
                    )
                    StatMetricCard(
                        icon = Icons.Rounded.MusicNote,
                        label = "Прослушиваний",
                        value = snap.totalPlays.toString(),
                        badge = "${snap.uniqueTracks} уник." to MistLavender,
                        accent = ArcaneAmethystGlow,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatMetricCard(
                        icon = Icons.Rounded.LocalFireDepartment,
                        label = "Стрик",
                        value = "${snap.streakDays} дн.",
                        badge = "подряд" to CelestialGold,
                        accent = CelestialGold,
                        modifier = Modifier.weight(1f),
                    )
                    StatMetricCard(
                        icon = Icons.Rounded.AutoAwesome,
                        label = "Дослушано",
                        value = "${snap.completionRatePercent}%",
                        badge = "скипов: ${snap.skippedEarlyCount}" to MistLavender,
                        accent = EmeraldRune,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Activity bar chart
            item {
                ArcaneSectionTitle(title = "Активность")
                Spacer(Modifier.height(6.dp))
                ArcaneGlassCard(
                    accentBorder = true,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        ActivityBarChart(
                            buckets = snap.chartBuckets,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Top tracks
            item {
                ArcaneSectionTitle(title = "Топ треки")
            }
            if (snap.topTracks.isEmpty()) {
                item {
                    ArcaneGlassCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Включи любой трек и послушай хотя бы несколько секунд — хроника начнёт заполняться автоматически.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MistLavender,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                val maxMs = snap.topTracks.maxOf { it.totalListenedMs }.coerceAtLeast(1L)
                itemsIndexed(snap.topTracks, key = { _, item -> item.trackId }) { index, item ->
                    TopTrackRow(
                        rank = index + 1,
                        item = item,
                        fraction = item.totalListenedMs.toFloat() / maxMs,
                        onClick = { viewModel.playTopTrack(item.trackId) },
                    )
                }
            }

            // Top artists
            if (snap.topArtists.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(4.dp))
                    ArcaneSectionTitle(title = "Топ исполнители")
                }
                val maxArtistMs = snap.topArtists.maxOf { it.totalListenedMs }.coerceAtLeast(1L)
                itemsIndexed(snap.topArtists, key = { _, item -> item.artist }) { index, artistItem ->
                    TopArtistRow(
                        rank = index + 1,
                        item = artistItem,
                        fraction = artistItem.totalListenedMs.toFloat() / maxArtistMs,
                        onClick = { viewModel.openArtistTracks(artistItem.artist) },
                    )
                }
            }
        }
    }

    val selectedArtist = state.selectedArtist
    if (selectedArtist != null) {
        ArtistTracksBottomSheet(
            artistName = selectedArtist,
            items = state.selectedArtistTracks,
            isLoading = state.isArtistTracksLoading,
            onDismiss = viewModel::closeArtistTracks,
            onPlayTrack = { track ->
                viewModel.playArtistTrack(track)
                viewModel.closeArtistTracks()
            },
            onPlayAll = {
                viewModel.playAllArtistTracks(shuffle = false)
                viewModel.closeArtistTracks()
            },
            onShuffle = {
                viewModel.playAllArtistTracks(shuffle = true)
                viewModel.closeArtistTracks()
            },
        )
    }
}

@Composable
private fun StatMetricCard(
    icon: ImageVector,
    label: String,
    value: String,
    badge: Pair<String, Color>?,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    ArcaneGlassCard(shape = RoundedCornerShape(18.dp), modifier = modifier) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(label, style = MaterialTheme.typography.bodySmall, color = MistLavender)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                color = StarlightWhite,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (badge != null) {
                Spacer(Modifier.height(2.dp))
                Text(badge.first, style = MaterialTheme.typography.labelSmall, color = badge.second)
            }
        }
    }
}

@Composable
private fun ActivityBarChart(
    buckets: List<ChartBucket>,
    modifier: Modifier = Modifier,
) {
    if (buckets.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text("Пока нет данных за этот период", style = MaterialTheme.typography.bodySmall, color = DuskSlate)
        }
        return
    }
    val maxVal = remember(buckets) { buckets.maxOf { it.listenedMinutes }.coerceAtLeast(1f) }
    val peakIdx = remember(buckets) { buckets.indices.maxByOrNull { buckets[it].listenedMinutes } ?: -1 }
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(124.dp)
                .drawWithCache {
                    val emptyBrush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.04f)),
                    )
                    val peakBrush = Brush.verticalGradient(
                        listOf(CelestialGold, ArcaneAmethystGlow),
                    )
                    val regularBrush = Brush.verticalGradient(
                        listOf(AstralCyan, ArcaneAmethyst),
                    )
                    val corner = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                    val minActiveH = 6.dp.toPx()
                    val minEmptyH = 2.dp.toPx()
                    val count = buckets.size
                    val gap = (size.width / count) * 0.28f
                    val barWidth = (size.width - gap * (count - 1)) / count

                    onDrawBehind {
                        buckets.forEachIndexed { idx, bucket ->
                            val x = idx * (barWidth + gap)
                            val heightFrac = (bucket.listenedMinutes / maxVal).coerceIn(0f, 1f)
                            val barH = (size.height * heightFrac).coerceAtLeast(
                                if (bucket.listenedMinutes > 0f) minActiveH else minEmptyH,
                            )
                            val y = size.height - barH
                            val brush = when {
                                bucket.listenedMinutes <= 0f -> emptyBrush
                                idx == peakIdx -> peakBrush
                                else -> regularBrush
                            }
                            drawRoundRect(
                                brush = brush,
                                topLeft = Offset(x, y),
                                size = Size(barWidth, barH),
                                cornerRadius = corner,
                            )
                        }
                    }
                },
        )
        Spacer(Modifier.height(8.dp))
        if (buckets.size > 12) {
            // Place sparse axis labels centered over their bar without wrapping into narrow columns
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val count = buckets.size
                val gap = (maxWidth / count) * 0.28f
                val barWidth = (maxWidth - gap * (count - 1)) / count
                val labelWidth = 32.dp
                val maxOffset = (maxWidth - labelWidth).coerceAtLeast(0.dp)
                buckets.forEachIndexed { idx, bucket ->
                    if (bucket.label.isNotBlank()) {
                        val centerX = (barWidth + gap) * idx + barWidth / 2f
                        val clampedX = (centerX - labelWidth / 2f).coerceIn(0.dp, maxOffset)
                        Text(
                            text = bucket.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MistLavender,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .width(labelWidth)
                                .offset(x = clampedX),
                        )
                    }
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                buckets.forEach { bucket ->
                    Text(
                        text = bucket.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MistLavender,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TopTrackRow(
    rank: Int,
    item: TopTrackStat,
    fraction: Float,
    onClick: () -> Unit,
) {
    ArcaneGlassCard(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "$rank",
                    style = MaterialTheme.typography.titleLarge,
                    color = if (rank == 1) CelestialGold else MistLavender,
                    modifier = Modifier.width(24.dp),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.width(8.dp))
                TrackCoverArt(
                    coverUri = item.coverUri,
                    contentDescription = item.title,
                    modifier = Modifier.size(42.dp),
                    shape = RoundedCornerShape(10.dp),
                    iconSize = 18.dp,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = StarlightWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.artist.ifBlank { "Неизвестный исполнитель" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                        maxLines = 1,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatListeningDuration(item.totalListenedMs),
                        style = MaterialTheme.typography.labelLarge,
                        color = AstralCyan,
                    )
                    Text(
                        text = "${item.playCount}×",
                        style = MaterialTheme.typography.labelSmall,
                        color = DuskSlate,
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0.05f, 1f))
                        .height(3.dp)
                        .background(Brush.horizontalGradient(listOf(ArcaneAmethyst, AstralCyan))),
                )
            }
        }
    }
}

private fun pluralTracks(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    return when {
        mod100 in 11..14 -> "треков"
        mod10 == 1 -> "трек"
        mod10 in 2..4 -> "трека"
        else -> "треков"
    }
}

@Composable
private fun TopArtistRow(
    rank: Int,
    item: TopArtistStat,
    fraction: Float,
    onClick: () -> Unit,
) {
    ArcaneGlassCard(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "$rank",
                    style = MaterialTheme.typography.titleMedium,
                    color = if (rank == 1) CelestialGold else MistLavender,
                    modifier = Modifier.width(24.dp),
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.artist,
                        style = MaterialTheme.typography.titleMedium,
                        color = StarlightWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${item.uniqueTracks} ${pluralTracks(item.uniqueTracks)} • ${item.playCount} прослуш.",
                        style = MaterialTheme.typography.bodySmall,
                        color = DuskSlate,
                    )
                }
                Text(
                    text = formatListeningDuration(item.totalListenedMs),
                    style = MaterialTheme.typography.labelLarge,
                    color = CelestialGold,
                )
                Spacer(Modifier.width(4.dp))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Открыть треки",
                    tint = DuskSlate,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0.05f, 1f))
                        .height(3.dp)
                        .background(Brush.horizontalGradient(listOf(CelestialGold, ArcaneAmethystGlow))),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistTracksBottomSheet(
    artistName: String,
    items: List<ArtistTrackItem>,
    isLoading: Boolean,
    onDismiss: () -> Unit,
    onPlayTrack: (com.nihil.music.core.database.TrackEntity) -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = artistName,
                        style = MaterialTheme.typography.headlineSmall,
                        color = StarlightWhite,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!isLoading) {
                        Text(
                            text = "${items.size} ${pluralTracks(items.size)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MistLavender,
                        )
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "Закрыть", tint = MistLavender)
                }
            }

            if (items.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onPlayAll,
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Играть", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onShuffle,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Shuffle, null, tint = CelestialGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Перемешать", color = StarlightWhite, maxLines = 1)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = ArcaneAmethystGlow)
                    }
                }
                items.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Треки этого исполнителя не найдены в медиатеке.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MistLavender,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        items(items, key = { it.track.id }) { item ->
                            ArcaneGlassCard(
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPlayTrack(item.track) },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TrackCoverArt(
                                        coverUri = item.track.coverUri,
                                        contentDescription = item.track.title,
                                        modifier = Modifier.size(44.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        iconSize = 18.dp,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.track.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = StarlightWhite,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val sub = if (item.playCount > 0 || item.totalListenedMs > 0L) {
                                            "${item.playCount}× • ${formatListeningDuration(item.totalListenedMs)}"
                                        } else {
                                            item.track.artist.ifBlank { "Неизвестный исполнитель" }
                                        }
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (item.playCount > 0) AstralCyan else DuskSlate,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Text(
                                        text = formatDurationMs(item.track.durationMs),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MistLavender,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
