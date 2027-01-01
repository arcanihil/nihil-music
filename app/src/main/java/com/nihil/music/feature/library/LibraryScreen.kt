package com.nihil.music.feature.library

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun LibraryScreen(
    hasAudioPermission: Boolean,
    onRequestAudioPermission: () -> Unit,
    viewModel: LibraryViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playbackStatus by remember(viewModel.playerController) {
        viewModel.playerController.state
            .map { it.currentTrack?.id to it.isPlaying }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = null to false)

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

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscape = maxWidth > maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(Modifier.height(if (isLandscape) 4.dp else 10.dp))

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

        Spacer(Modifier.height(if (isLandscape) 4.dp else 10.dp))

        if (isLandscape && state.selectedPlaylist == null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = viewModel::setSearchQuery,
                    modifier = Modifier.weight(1f),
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
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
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
        } else {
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
        }

        Spacer(Modifier.height(if (isLandscape) 6.dp else 8.dp))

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
        } else if (state.tracks.isEmpty()) {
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
                    val isPlayingThis = playbackStatus.first == track.id
                    TrackRowItem(
                        track = track,
                        playCount = state.playCounts[track.id] ?: 0,
                        isCurrent = isPlayingThis,
                        isPlaying = isPlayingThis && playbackStatus.second,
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
        val candidates = remember(state.tracks, state.allTracks) {
            val currentIds = state.tracks.map { it.id }.toSet()
            state.allTracks.filter { it.id !in currentIds }
        }
        PickTracksForPlaylistDialog(
            playlistName = state.selectedPlaylist!!.name,
            candidates = candidates,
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
