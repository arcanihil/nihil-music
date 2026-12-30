package com.nihil.music.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneGlassCard
import com.nihil.music.core.theme.ArcaneSurface
import com.nihil.music.core.theme.AstralCyan
import com.nihil.music.core.theme.CelestialGold
import com.nihil.music.core.theme.CrimsonAlert
import com.nihil.music.core.theme.DuskSlate
import com.nihil.music.core.theme.MidnightIndigo
import com.nihil.music.core.theme.MistLavender
import com.nihil.music.core.theme.StarlightWhite
import com.nihil.music.core.theme.VoidObsidian
import com.nihil.music.core.ui.TrackCoverArt
import com.nihil.music.core.ui.formatDurationMs
import com.nihil.music.core.ui.sourceBadgeLabel
import com.nihil.music.feature.player.MiniEqualizerBars

@Composable
internal fun TrackRowItem(
    track: TrackEntity,
    playCount: Int,
    isCurrent: Boolean,
    isPlaying: Boolean,
    inPlaylist: Boolean,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onEdit: () -> Unit,
    onRemoveFromPlaylist: () -> Unit,
    onDelete: () -> Unit,
    onDeleteFromPhone: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val badge = sourceBadgeLabel(track.sourceType)

    ArcaneGlassCard(
        shape = RoundedCornerShape(16.dp),
        accentBorder = isCurrent,
        backgroundColor = if (isCurrent) ArcaneAmethyst.copy(alpha = 0.22f) else ArcaneSurface.copy(alpha = 0.65f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TrackCoverArt(
                coverUri = track.coverUri,
                contentDescription = track.title,
                modifier = Modifier.size(48.dp),
                shape = RoundedCornerShape(12.dp),
                iconSize = 22.dp,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isCurrent) CelestialGold else StarlightWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isCurrent) {
                        Spacer(Modifier.width(6.dp))
                        MiniEqualizerBars(isPlaying = isPlaying)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (badge != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(badge.second.copy(alpha = 0.20f))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text(
                                text = badge.first,
                                style = MaterialTheme.typography.labelSmall,
                                color = badge.second,
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(
                        text = track.artist.ifBlank { "Неизвестный исполнитель" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MistLavender,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (track.durationMs > 0L) {
                        Text(
                            text = " • ${formatDurationMs(track.durationMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = DuskSlate,
                        )
                    }
                    if (playCount > 0) {
                        Text(
                            text = " • ${playCount}×",
                            style = MaterialTheme.typography.bodySmall,
                            color = CelestialGold.copy(alpha = 0.85f),
                        )
                    }
                }
            }
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(36.dp)) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "Избранное",
                    tint = if (track.isFavorite) CelestialGold else DuskSlate,
                    modifier = Modifier.size(20.dp),
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Меню",
                        tint = MistLavender,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = MidnightIndigo,
                ) {
                    DropdownMenuItem(
                        text = { Text("Играть следующим") },
                        leadingIcon = { Icon(Icons.Rounded.QueuePlayNext, null) },
                        onClick = {
                            menuExpanded = false
                            onPlayNext()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Добавить в очередь") },
                        leadingIcon = { Icon(Icons.Rounded.PlayArrow, null) },
                        onClick = {
                            menuExpanded = false
                            onAddToQueue()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("В плейлист") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                        onClick = {
                            menuExpanded = false
                            onAddToPlaylist()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Редактировать теги") },
                        leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                        onClick = {
                            menuExpanded = false
                            onEdit()
                        },
                    )
                    if (inPlaylist) {
                        DropdownMenuItem(
                            text = { Text("Убрать из плейлиста", color = CrimsonAlert) },
                            leadingIcon = { Icon(Icons.Rounded.Close, null, tint = CrimsonAlert) },
                            onClick = {
                                menuExpanded = false
                                onRemoveFromPlaylist()
                            },
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text("Удалить из списка", color = MistLavender) },
                            leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MistLavender) },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Удалить с телефона", color = CrimsonAlert) },
                        leadingIcon = { Icon(Icons.Rounded.DeleteForever, null, tint = CrimsonAlert) },
                        onClick = {
                            menuExpanded = false
                            onDeleteFromPhone()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlaylistRow(
    playlist: PlaylistEntity,
    trackCount: Int,
    coverUris: List<String>,
    onOpen: () -> Unit,
) {
    ArcaneGlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlaylistCoverArt(coverUris = coverUris)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = playlist.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = StarlightWhite,
                )
                Text(
                    text = formatTracksCount(trackCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MistLavender,
                )
            }
        }
    }
}

@Composable
internal fun PlaylistCoverArt(coverUris: List<String>) {
    val shape = RoundedCornerShape(14.dp)
    val fallbackBrush = remember { Brush.linearGradient(listOf(ArcaneAmethyst, AstralCyan)) }
    when {
        coverUris.size >= 4 -> {
            Column(
                modifier = Modifier
                    .size(50.dp)
                    .clip(shape),
            ) {
                Row(modifier = Modifier.weight(1f)) {
                    TrackCoverArt(coverUris[0], null, Modifier.weight(1f).fillMaxSize(), RoundedCornerShape(0.dp), 12.dp, decodeSizePx = 128)
                    TrackCoverArt(coverUris[1], null, Modifier.weight(1f).fillMaxSize(), RoundedCornerShape(0.dp), 12.dp, decodeSizePx = 128)
                }
                Row(modifier = Modifier.weight(1f)) {
                    TrackCoverArt(coverUris[2], null, Modifier.weight(1f).fillMaxSize(), RoundedCornerShape(0.dp), 12.dp, decodeSizePx = 128)
                    TrackCoverArt(coverUris[3], null, Modifier.weight(1f).fillMaxSize(), RoundedCornerShape(0.dp), 12.dp, decodeSizePx = 128)
                }
            }
        }
        coverUris.isNotEmpty() -> {
            TrackCoverArt(
                coverUri = coverUris.first(),
                contentDescription = null,
                modifier = Modifier.size(50.dp),
                shape = shape,
                iconSize = 22.dp,
            )
        }
        else -> {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .clip(shape)
                    .background(fallbackBrush),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.LibraryMusic, null, tint = VoidObsidian)
            }
        }
    }
}

internal fun formatTracksCount(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    val word = when {
        mod100 in 11..14 -> "треков"
        mod10 == 1 -> "трек"
        mod10 in 2..4 -> "трека"
        else -> "треков"
    }
    return "$count $word"
}

@Composable
internal fun EmptyLibraryPlaceholder(
    title: String,
    subtitle: String,
    buttonText: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(ArcaneAmethyst.copy(alpha = 0.22f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.LibraryMusic, null, tint = CelestialGold, modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MistLavender,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) {
                Text(buttonText)
            }
        }
    }
}
