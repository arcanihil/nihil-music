package com.nihil.music.feature.library

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.theme.ArcaneAmethyst
import com.nihil.music.core.theme.ArcaneAmethystGlow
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
fun LibraryScreen(
    hasAudioPermission: Boolean,
    onRequestAudioPermission: () -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playerState by viewModel.playerController.state.collectAsStateWithLifecycle()

    var showCreatePlaylist by remember { mutableStateOf(false) }
    var showImportFolders by remember { mutableStateOf(false) }
    var showDeletePlaylistConfirm by remember { mutableStateOf(false) }
    var showAddTracksPicker by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showShuffleMenu by remember { mutableStateOf(false) }
    var trackForPlaylist by remember { mutableStateOf<TrackEntity?>(null) }
    var trackToEdit by remember { mutableStateOf<TrackEntity?>(null) }
    var trackToDeleteFromPhone by remember { mutableStateOf<TrackEntity?>(null) }
    var pendingSystemDeleteTrack by remember { mutableStateOf<TrackEntity?>(null) }
    var pendingWritePermissionTrack by remember { mutableStateOf<TrackEntity?>(null) }

    val deviceWriteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val pending = pendingWritePermissionTrack
        pendingWritePermissionTrack = null
        if (pending != null && result.resultCode == Activity.RESULT_OK) {
            viewModel.onWritePermissionGranted(pending)
        }
    }

    val deviceDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val pending = pendingSystemDeleteTrack
        pendingSystemDeleteTrack = null
        if (pending != null) {
            if (result.resultCode == Activity.RESULT_OK) {
                viewModel.confirmDeviceTrackDeleted(pending)
            } else {
                viewModel.cancelDeviceTrackDelete()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(10.dp))

        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.selectedPlaylist != null) {
                IconButton(onClick = viewModel::closePlaylist) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Назад", tint = StarlightWhite)
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.selectedPlaylist?.name ?: "Медиатека",
                    style = MaterialTheme.typography.headlineLarge,
                    color = StarlightWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = state.scanMessage ?: "${state.tracks.size} треков",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.scanMessage != null) AstralCyan else MistLavender,
                )
            }
            if (state.selectedPlaylist != null) {
                IconButton(onClick = { showAddTracksPicker = true }) {
                    Icon(Icons.Rounded.Add, "Добавить треки", tint = CelestialGold)
                }
                IconButton(onClick = { showDeletePlaylistConfirm = true }) {
                    Icon(Icons.Rounded.Delete, "Удалить плейлист", tint = CrimsonAlert)
                }
            } else if (state.selectedTab == LibraryTab.PLAYLISTS) {
                IconButton(onClick = {
                    viewModel.loadFoldersForImport()
                    showImportFolders = true
                }) {
                    Icon(Icons.Rounded.CreateNewFolder, "Импорт папок", tint = AstralCyan)
                }
                IconButton(onClick = { showCreatePlaylist = true }) {
                    Icon(Icons.Rounded.Add, "Создать плейлист", tint = CelestialGold)
                }
            }
            val showTrackActions = state.selectedTab != LibraryTab.PLAYLISTS || state.selectedPlaylist != null
            if (showTrackActions && state.tracks.isNotEmpty()) {
                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.AutoMirrored.Rounded.Sort, "Сортировка", tint = MistLavender)
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                        containerColor = MidnightIndigo,
                    ) {
                        LibrarySort.entries.forEach { sort ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = sort.label,
                                        color = if (state.sortMode == sort) CelestialGold else StarlightWhite,
                                    )
                                },
                                onClick = {
                                    showSortMenu = false
                                    viewModel.setSort(sort)
                                },
                            )
                        }
                    }
                }
                Box {
                    IconButton(onClick = { showShuffleMenu = true }) {
                        Icon(Icons.Rounded.Shuffle, "Перемешать", tint = CelestialGold)
                    }
                    DropdownMenu(
                        expanded = showShuffleMenu,
                        onDismissRequest = { showShuffleMenu = false },
                        containerColor = MidnightIndigo,
                    ) {
                        DropdownMenuItem(
                            text = { Text("Случайный порядок", color = StarlightWhite) },
                            onClick = {
                                showShuffleMenu = false
                                viewModel.playAllShuffled()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("По прослушиваниям (умный микс)", color = CelestialGold) },
                            onClick = {
                                showShuffleMenu = false
                                viewModel.playShuffledByPlayCount()
                            },
                        )
                    }
                }
            }
            IconButton(onClick = viewModel::rescanDevice) {
                if (state.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = AstralCyan,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(Icons.Rounded.Refresh, "Обновить библиотеку", tint = StarlightWhite)
                }
            }
        }

        if (!hasAudioPermission) {
            Spacer(Modifier.height(10.dp))
            ArcaneGlassCard(
                accentBorder = true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Доступ к музыке", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Разрешите чтение аудиофайлов, чтобы увидеть треки с телефона",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onRequestAudioPermission,
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                    ) {
                        Text("Разрешить")
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Search input
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = viewModel::setSearchQuery,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Поиск трека или исполнителя...", color = DuskSlate) },
            leadingIcon = { Icon(Icons.Rounded.Search, null, tint = ArcaneAmethystGlow) },
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setSearchQuery("") }) {
                        Icon(Icons.Rounded.Close, "Очистить", tint = MistLavender)
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ArcaneSurface.copy(alpha = 0.85f),
                unfocusedContainerColor = ArcaneSurface.copy(alpha = 0.65f),
                focusedBorderColor = ArcaneAmethystGlow,
                unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
                focusedTextColor = StarlightWhite,
                unfocusedTextColor = StarlightWhite,
            ),
        )

        if (state.selectedPlaylist == null) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibraryTab.entries.forEach { tab ->
                    FilterChip(
                        selected = state.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        label = { Text(tab.label) },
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

        Spacer(Modifier.height(8.dp))

        if (state.selectedTab == LibraryTab.PLAYLISTS && state.selectedPlaylist == null) {
            if (state.playlists.isEmpty()) {
                EmptyLibraryPlaceholder(
                    title = "Плейлистов пока нет",
                    subtitle = "Создай свой гримуар любимых композиций",
                    buttonText = "Создать плейлист",
                    onClick = { showCreatePlaylist = true },
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(state.playlists, key = { it.id }) { pl ->
                        PlaylistRow(
                            playlist = pl,
                            trackCount = state.playlistCounts[pl.id] ?: 0,
                            coverUris = state.playlistCovers[pl.id].orEmpty(),
                            onOpen = { viewModel.openPlaylist(pl) },
                        )
                    }
                }
            }
        } else {
            if (state.tracks.isEmpty()) {
                if (state.selectedPlaylist != null) {
                    EmptyLibraryPlaceholder(
                        title = "Плейлист пуст",
                        subtitle = "Добавь треки из медиатеки в «${state.selectedPlaylist?.name}»",
                        buttonText = "Добавить треки",
                        onClick = { showAddTracksPicker = true },
                    )
                } else {
                    EmptyLibraryPlaceholder(
                        title = "Тишина в чертогах",
                        subtitle = if (state.searchQuery.isNotBlank()) {
                            "Ничего не найдено по запросу «${state.searchQuery}»"
                        } else {
                            "Нажми обновить для поиска музыки на телефоне или скачай трек по ссылке во вкладке «Загрузки»"
                        },
                        buttonText = "Сканировать телефон",
                        onClick = viewModel::rescanDevice,
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(state.tracks, key = { it.id }) { track ->
                        val isPlayingThis = playerState.currentTrack?.id == track.id
                        TrackRowItem(
                            track = track,
                            playCount = state.playCounts[track.id] ?: 0,
                            isCurrent = isPlayingThis,
                            isPlaying = isPlayingThis && playerState.isPlaying,
                            inPlaylist = state.selectedPlaylist != null,
                            onClick = { viewModel.playTrack(track) },
                            onToggleFavorite = { viewModel.toggleFavorite(track) },
                            onPlayNext = { viewModel.playerController.playNext(track) },
                            onAddToQueue = { viewModel.playerController.addToQueue(track) },
                            onAddToPlaylist = { trackForPlaylist = track },
                            onEdit = { trackToEdit = track },
                            onRemoveFromPlaylist = { viewModel.removeFromCurrentPlaylist(track.id) },
                            onDelete = { viewModel.deleteTrack(track, deleteFile = false) },
                            onDeleteFromPhone = { trackToDeleteFromPhone = track },
                        )
                    }
                }
            }
        }
    }

    if (showCreatePlaylist) {
        CreatePlaylistDialog(
            onDismiss = { showCreatePlaylist = false },
            onCreate = { name ->
                viewModel.createPlaylist(name)
                showCreatePlaylist = false
            },
        )
    }

    trackForPlaylist?.let { target ->
        AddToPlaylistDialog(
            playlists = state.playlists,
            onDismiss = { trackForPlaylist = null },
            onSelect = { pl ->
                viewModel.addTrackToPlaylist(pl.id, target.id, pl.name)
                trackForPlaylist = null
            },
            onCreateNew = { name ->
                viewModel.createPlaylist(name, initialTrackId = target.id)
                trackForPlaylist = null
            },
        )
    }

    if (showAddTracksPicker && state.selectedPlaylist != null) {
        val currentIds = state.tracks.map { it.id }.toSet()
        PickTracksForPlaylistDialog(
            playlistName = state.selectedPlaylist!!.name,
            candidates = state.allTracks.filter { it.id !in currentIds },
            onDismiss = { showAddTracksPicker = false },
            onConfirm = { pickedIds ->
                viewModel.addTracksToCurrentPlaylist(pickedIds)
                showAddTracksPicker = false
            },
        )
    }

    if (showDeletePlaylistConfirm && state.selectedPlaylist != null) {
        val pl = state.selectedPlaylist!!
        AlertDialog(
            onDismissRequest = { showDeletePlaylistConfirm = false },
            containerColor = MidnightIndigo,
            title = { Text("Удалить плейлист?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "Плейлист «${pl.name}» будет удалён. Сами треки останутся в медиатеке.",
                    color = MistLavender,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deletePlaylist(pl)
                        showDeletePlaylistConfirm = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                ) { Text("Удалить", color = StarlightWhite) }
            },
            dismissButton = {
                TextButton(onClick = { showDeletePlaylistConfirm = false }) { Text("Отмена") }
            },
        )
    }

    trackToDeleteFromPhone?.let { target ->
        AlertDialog(
            onDismissRequest = { trackToDeleteFromPhone = null },
            containerColor = MidnightIndigo,
            title = { Text("Удалить с телефона?", style = MaterialTheme.typography.titleLarge) },
            text = {
                Text(
                    "Файл трека «${target.title}»${target.artist.takeIf(String::isNotBlank)?.let { " — $it" }.orEmpty()} будет удалён с устройства безвозвратно.",
                    color = MistLavender,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        trackToDeleteFromPhone = null
                        viewModel.requestDeleteFromDevice(target) { sender ->
                            pendingSystemDeleteTrack = target
                            deviceDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = CrimsonAlert),
                ) { Text("Удалить файл", color = StarlightWhite) }
            },
            dismissButton = {
                TextButton(onClick = { trackToDeleteFromPhone = null }) { Text("Отмена") }
            },
        )
    }

    if (showImportFolders) {
        ImportFoldersDialog(
            folders = state.availableFolders,
            onDismiss = { showImportFolders = false },
            onImport = { picked ->
                viewModel.importFoldersAsPlaylists(picked)
                showImportFolders = false
            },
        )
    }

    trackToEdit?.let { target ->
        EditTrackDialog(
            track = target,
            onDismiss = { trackToEdit = null },
            onPickCover = { uri ->
                viewModel.updateTrackCover(target, uri) { sender ->
                    pendingWritePermissionTrack = target
                    deviceWriteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                }
                trackToEdit = null
            },
            onSave = { title, artist, album ->
                viewModel.updateMetadata(target, title, artist, album) { sender ->
                    pendingWritePermissionTrack = target
                    deviceWriteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                }
                trackToEdit = null
            },
        )
    }
}

@Composable
private fun TrackRowItem(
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
private fun PlaylistRow(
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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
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
private fun PlaylistCoverArt(coverUris: List<String>) {
    val shape = RoundedCornerShape(14.dp)
    when {
        coverUris.size >= 4 -> {
            Column(
                modifier = Modifier
                    .size(50.dp)
                    .clip(shape),
            ) {
                Row(modifier = Modifier.weight(1f)) {
                    TrackCoverArt(
                        coverUri = coverUris[0],
                        contentDescription = null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        shape = RoundedCornerShape(0.dp),
                        iconSize = 12.dp,
                    )
                    TrackCoverArt(
                        coverUri = coverUris[1],
                        contentDescription = null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        shape = RoundedCornerShape(0.dp),
                        iconSize = 12.dp,
                    )
                }
                Row(modifier = Modifier.weight(1f)) {
                    TrackCoverArt(
                        coverUri = coverUris[2],
                        contentDescription = null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        shape = RoundedCornerShape(0.dp),
                        iconSize = 12.dp,
                    )
                    TrackCoverArt(
                        coverUri = coverUris[3],
                        contentDescription = null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize(),
                        shape = RoundedCornerShape(0.dp),
                        iconSize = 12.dp,
                    )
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
                    .background(Brush.linearGradient(listOf(ArcaneAmethyst, AstralCyan))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.LibraryMusic, null, tint = VoidObsidian)
            }
        }
    }
}

private fun formatTracksCount(count: Int): String {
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
private fun PickTracksForPlaylistDialog(
    playlistName: String,
    candidates: List<TrackEntity>,
    onDismiss: () -> Unit,
    onConfirm: (List<Long>) -> Unit,
) {
    val selectedIds = remember(candidates) { androidx.compose.runtime.mutableStateMapOf<Long, Boolean>() }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Добавить в «$playlistName»", style = MaterialTheme.typography.titleLarge) },
        text = {
            if (candidates.isEmpty()) {
                Text("Все треки из медиатеки уже добавлены в этот плейлист.", color = MistLavender)
            } else {
                LazyColumn(modifier = Modifier.height(340.dp)) {
                    items(candidates, key = { it.id }) { t ->
                        val checked = selectedIds[t.id] == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedIds[t.id] = !checked }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { selectedIds[t.id] = it },
                                colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t.title, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    t.artist.ifBlank { "Неизвестный исполнитель" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MistLavender,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (candidates.isNotEmpty()) {
                Button(
                    onClick = { onConfirm(selectedIds.filterValues { it }.keys.toList()) },
                    colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                ) { Text("Добавить") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun EmptyLibraryPlaceholder(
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
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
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

@Composable
private fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Новый плейлист", style = MaterialTheme.typography.titleLarge) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название") },
                singleLine = true,
            )
        },
        confirmButton = {
            Button(
                onClick = { onCreate(name) },
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun AddToPlaylistDialog(
    playlists: List<PlaylistEntity>,
    onDismiss: () -> Unit,
    onSelect: (PlaylistEntity) -> Unit,
    onCreateNew: (String) -> Unit,
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Добавить в плейлист", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                playlists.forEach { pl ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(ArcaneSurface)
                            .clickable { onSelect(pl) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.LibraryMusic, null, tint = ArcaneAmethystGlow, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(pl.name, color = StarlightWhite)
                    }
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Или создай новый") },
                    singleLine = true,
                    trailingIcon = {
                        if (newName.isNotBlank()) {
                            IconButton(onClick = {
                                onCreateNew(newName)
                                newName = ""
                            }) {
                                Icon(Icons.Rounded.Add, null, tint = CelestialGold)
                            }
                        }
                    },
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun ImportFoldersDialog(
    folders: List<LibraryRepository.AudioFolderInfo>,
    onDismiss: () -> Unit,
    onImport: (List<LibraryRepository.AudioFolderInfo>) -> Unit,
) {
    val selectedPaths = remember(folders) {
        androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Импорт папок как плейлисты", style = MaterialTheme.typography.titleLarge) },
        text = {
            if (folders.isEmpty()) {
                Text("Папки с аудиофайлами пока не найдены.", color = MistLavender)
            } else {
                LazyColumn(modifier = Modifier.height(340.dp)) {
                    items(folders, key = { it.path }) { folder ->
                        val checked = selectedPaths[folder.path] == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedPaths[folder.path] = !checked }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { selectedPaths[folder.path] = it },
                                colors = CheckboxDefaults.colors(checkedColor = ArcaneAmethyst),
                            )
                            TrackCoverArt(
                                coverUri = folder.coverUri,
                                contentDescription = null,
                                modifier = Modifier.size(38.dp),
                                shape = RoundedCornerShape(8.dp),
                                iconSize = 18.dp,
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(folder.name, color = StarlightWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    formatTracksCount(folder.trackIds.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MistLavender,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (folders.isNotEmpty()) {
                Button(
                    onClick = { onImport(folders.filter { selectedPaths[it.path] == true }) },
                    enabled = selectedPaths.values.any { it },
                    colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
                ) { Text("Импортировать") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun EditTrackDialog(
    track: TrackEntity,
    onDismiss: () -> Unit,
    onPickCover: (Uri) -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var title by remember { mutableStateOf(track.title) }
    var artist by remember { mutableStateOf(track.artist) }
    var album by remember { mutableStateOf(track.album) }
    val coverPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri != null) onPickCover(uri)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MidnightIndigo,
        title = { Text("Теги и обложка", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TrackCoverArt(
                        coverUri = track.coverUri,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        shape = RoundedCornerShape(12.dp),
                        iconSize = 24.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    Button(
                        onClick = {
                            coverPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ArcaneSurface),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Image, null, tint = AstralCyan, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Своя обложка", color = AstralCyan)
                    }
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Название") }, singleLine = true)
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Исполнитель") }, singleLine = true)
                OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Альбом") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, artist, album) },
                colors = ButtonDefaults.buttonColors(containerColor = ArcaneAmethyst),
            ) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
