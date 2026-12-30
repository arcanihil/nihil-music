package com.nihil.music.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.feature.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import kotlin.math.pow

enum class LibraryTab(val label: String) {
    ALL("Все треки"),
    FAVORITES("Избранное"),
    PLAYLISTS("Плейлисты"),
}

enum class LibrarySort(val label: String) {
    RECENT("Недавние"),
    MOST_PLAYED("По прослушиваниям"),
    LEAST_PLAYED("Редко слушаемые"),
    TITLE("По названию"),
    ARTIST("По артисту"),
}

data class LibraryUiState(
    val tracks: List<TrackEntity> = emptyList(),
    val allTracks: List<TrackEntity> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    val playlistCounts: Map<Long, Int> = emptyMap(),
    val playlistCovers: Map<Long, List<String>> = emptyMap(),
    val playCounts: Map<Long, Int> = emptyMap(),
    val selectedTab: LibraryTab = LibraryTab.ALL,
    val selectedPlaylist: PlaylistEntity? = null,
    val sortMode: LibrarySort = LibrarySort.RECENT,
    val searchQuery: String = "",
    val isScanning: Boolean = false,
    val scanMessage: String? = null,
    val availableFolders: List<LibraryRepository.AudioFolderInfo> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val repository: LibraryRepository,
    val playerController: PlayerController,
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(LibraryTab.ALL)
    private val _selectedPlaylist = MutableStateFlow<PlaylistEntity?>(null)
    private val _sortMode = MutableStateFlow(LibrarySort.RECENT)
    private val _searchQuery = MutableStateFlow("")
    private val _debouncedQuery = _searchQuery
        .debounce(180L)
        .distinctUntilChanged()
    private val _isScanning = MutableStateFlow(false)
    private val _scanMessage = MutableStateFlow<String?>(null)
    private val _availableFolders = MutableStateFlow<List<LibraryRepository.AudioFolderInfo>>(emptyList())

    private val baseTracks = combine(_selectedTab, _selectedPlaylist, _debouncedQuery) { tab, playlist, query ->
        Triple(tab, playlist, query)
    }.flatMapLatest { (tab, playlist, query) ->
        when {
            playlist != null -> repository.observePlaylistTracks(playlist.id)
            tab == LibraryTab.FAVORITES -> repository.favoriteTracks
            query.isNotBlank() -> repository.searchTracks(query)
            else -> repository.allTracks
        }
    }

    val uiState: StateFlow<LibraryUiState> = combine(
        baseTracks,
        combine(repository.allTracks, repository.playCounts) { all, plays -> all to plays },
        combine(repository.playlists, repository.playlistCounts, repository.playlistCovers) { list, counts, covers ->
            Triple(list, counts, covers)
        },
        combine(_selectedTab, _selectedPlaylist) { tab, pl -> tab to pl },
        combine(_sortMode, _searchQuery, _isScanning, _scanMessage, _availableFolders) { sort, query, scanning, msg, folders ->
            Quad(sort, query, scanning, msg, folders)
        },
    ) { tracks, (allTracks, playCounts), (playlists, counts, covers), (tab, playlist), meta ->
        val filtered = if (meta.query.isNotBlank() && (tab == LibraryTab.FAVORITES || playlist != null)) {
            val q = meta.query.trim().lowercase()
            tracks.filter {
                it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.album.lowercase().contains(q)
            }
        } else tracks

        val sorted = when (meta.sort) {
            LibrarySort.RECENT -> filtered.sortedByDescending { it.addedAt }
            LibrarySort.MOST_PLAYED -> filtered.sortedWith(
                compareByDescending<TrackEntity> { playCounts[it.id] ?: 0 }
                    .thenByDescending { it.addedAt },
            )
            LibrarySort.LEAST_PLAYED -> filtered.sortedWith(
                compareBy<TrackEntity> { playCounts[it.id] ?: 0 }
                    .thenBy { it.title.lowercase() },
            )
            LibrarySort.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySort.ARTIST -> filtered.sortedBy { it.artist.ifBlank { "zzz" }.lowercase() }
        }

        LibraryUiState(
            tracks = sorted,
            allTracks = allTracks,
            playlists = playlists,
            playlistCounts = counts,
            playlistCovers = covers,
            playCounts = playCounts,
            selectedTab = tab,
            selectedPlaylist = playlist,
            sortMode = meta.sort,
            searchQuery = meta.query,
            isScanning = meta.scanning,
            scanMessage = meta.msg,
            availableFolders = meta.folders,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LibraryUiState())

    private data class Quad(
        val sort: LibrarySort,
        val query: String,
        val scanning: Boolean,
        val msg: String?,
        val folders: List<LibraryRepository.AudioFolderInfo>,
    )

    fun selectTab(tab: LibraryTab) {
        _selectedTab.value = tab
        if (tab != LibraryTab.PLAYLISTS) _selectedPlaylist.value = null
    }

    fun openPlaylist(playlist: PlaylistEntity) {
        _selectedPlaylist.value = playlist
    }

    fun closePlaylist() {
        _selectedPlaylist.value = null
    }

    fun setSort(sort: LibrarySort) {
        _sortMode.value = sort
    }

    fun setSearchQuery(q: String) {
        _searchQuery.value = q
    }

    fun rescanDevice() {
        if (_isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            _scanMessage.value = null
            try {
                val mig = try {
                    repository.migrateDownloadedFilesMetadataDetailed(
                        skipTrackId = playerController.state.value.currentTrack?.id,
                    )
                } catch (c: kotlinx.coroutines.CancellationException) {
                    throw c
                } catch (_: Exception) {
                    null
                }
                val added = repository.scanDeviceAudio()
                _scanMessage.value = when {
                    mig != null && mig.failed > 0 ->
                        "Теги: ок=${mig.tagged}, err=${mig.failed} (${mig.lastError?.take(45).orEmpty()})"
                    mig != null && mig.tagged > 0 -> "Записано тегов: ${mig.tagged}"
                    added > 0 -> "Найдено новых треков: $added"
                    else -> "Медиатека актуальна"
                }
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun clearMessage() {
        _scanMessage.value = null
    }

    fun playTrack(track: TrackEntity) {
        playerController.playTrack(track, uiState.value.tracks)
    }

    fun playAllShuffled() {
        val list = uiState.value.tracks
        if (list.isEmpty()) return
        val shuffled = list.shuffled()
        playerController.playTrack(shuffled.first(), shuffled)
        _scanMessage.value = "Обычное перемешивание"
    }

    /**
     * Weighted shuffle using actual listening play counts in O(N log N) on Dispatchers.Default:
     * weight = 1 + playCount (Efraimidis-Spirakis sampling).
     */
    fun playShuffledByPlayCount() {
        val list = uiState.value.tracks
        if (list.isEmpty()) return
        val plays = uiState.value.playCounts
        viewModelScope.launch {
            val ordered = withContext(Dispatchers.Default) {
                list.map { track ->
                    val weight = 1.0 + (plays[track.id] ?: 0).toDouble()
                    val u = kotlin.random.Random.nextDouble().coerceAtLeast(1e-9)
                    track to u.pow(1.0 / weight)
                }.sortedByDescending { it.second }.map { it.first }
            }
            playerController.playTrack(ordered.first(), ordered)
            _scanMessage.value = "Умный микс по прослушиваниям"
        }
    }

    fun toggleFavorite(track: TrackEntity) {
        viewModelScope.launch {
            repository.toggleFavorite(track.id, track.isFavorite)
            playerController.notifyTrackUpdated(track.copy(isFavorite = !track.isFavorite))
        }
    }

    fun updateMetadata(
        track: TrackEntity,
        title: String,
        artist: String,
        album: String,
        onNeedsWritePermission: ((android.content.IntentSender) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val (updated, sender) = repository.updateTrackMetadataWithResult(track.id, title, artist, album)
            if (updated != null) playerController.notifyTrackUpdated(updated)
            if (sender != null && onNeedsWritePermission != null) {
                onNeedsWritePermission(sender)
            } else if (updated != null) {
                _scanMessage.value = "Теги сохранены в файл ✓"
            }
        }
    }

    fun updateTrackCover(
        track: TrackEntity,
        imageUri: android.net.Uri,
        onNeedsWritePermission: ((android.content.IntentSender) -> Unit)? = null,
    ) {
        viewModelScope.launch {
            val (updated, sender) = repository.updateTrackCoverWithResult(track.id, imageUri)
            if (updated != null) {
                playerController.notifyTrackUpdated(updated)
                if (sender != null && onNeedsWritePermission != null) {
                    onNeedsWritePermission(sender)
                } else {
                    _scanMessage.value = "Обложка обновлена и вшита в файл ✓"
                }
            }
        }
    }

    fun onWritePermissionGranted(track: TrackEntity) {
        viewModelScope.launch {
            val ok = repository.retryEmbedMetadata(track.id)
            _scanMessage.value = if (ok) {
                "Обложка и теги записаны в файл ✓"
            } else {
                "Сохранено в приложении, но файл не перезаписан"
            }
        }
    }

    fun loadFoldersForImport() {
        viewModelScope.launch {
            _availableFolders.value = repository.getAudioFolders()
        }
    }

    fun importFoldersAsPlaylists(folders: List<LibraryRepository.AudioFolderInfo>) {
        if (folders.isEmpty()) return
        viewModelScope.launch {
            folders.forEach { repository.importFolderAsPlaylist(it) }
            _scanMessage.value = "Импортировано плейлистов: ${folders.size}"
        }
    }

    fun deleteTrack(track: TrackEntity, deleteFile: Boolean) {
        viewModelScope.launch {
            repository.deleteTrack(track, deleteFile)
            playerController.removeTrackById(track.id)
        }
    }

    fun requestDeleteFromDevice(
        track: TrackEntity,
        onNeedsConfirmation: (android.content.IntentSender) -> Unit,
    ) {
        viewModelScope.launch {
            when (val res = repository.deleteTrackFromDevice(track)) {
                is LibraryRepository.DeleteFromDeviceResult.Deleted -> {
                    playerController.removeTrackById(track.id)
                    _scanMessage.value = "Трек «${track.title}» удалён с телефона"
                }
                is LibraryRepository.DeleteFromDeviceResult.NeedsConfirmation -> {
                    onNeedsConfirmation(res.intentSender)
                }
                is LibraryRepository.DeleteFromDeviceResult.Failed -> {
                    _scanMessage.value = "Ошибка удаления: ${res.reason}"
                }
            }
        }
    }

    fun confirmDeviceTrackDeleted(track: TrackEntity) {
        viewModelScope.launch {
            repository.finishTrackDbDeletion(track)
            playerController.removeTrackById(track.id)
            _scanMessage.value = "Трек «${track.title}» удалён с телефона"
        }
    }

    fun cancelDeviceTrackDelete() {
        _scanMessage.value = "Удаление отменено"
    }

    fun createPlaylist(name: String, initialTrackId: Long? = null) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val newId = repository.createPlaylist(name)
            if (initialTrackId != null && newId > 0L) {
                repository.addTrackToPlaylist(newId, initialTrackId)
                _scanMessage.value = "Добавлено в «${name.trim()}»"
            } else {
                _scanMessage.value = "Создан плейлист «${name.trim()}»"
            }
        }
    }

    fun deletePlaylist(playlist: PlaylistEntity) {
        viewModelScope.launch {
            repository.deletePlaylist(playlist.id)
            if (_selectedPlaylist.value?.id == playlist.id) _selectedPlaylist.value = null
        }
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: Long, playlistName: String? = null) {
        viewModelScope.launch {
            repository.addTrackToPlaylist(playlistId, trackId)
            _scanMessage.value = if (playlistName != null) "Добавлено в «$playlistName»" else "Добавлено в плейлист"
        }
    }

    fun addTracksToCurrentPlaylist(trackIds: List<Long>) {
        val pl = _selectedPlaylist.value ?: return
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            repository.addTracksToPlaylist(pl.id, trackIds)
            _scanMessage.value = "Добавлено треков: ${trackIds.size}"
        }
    }

    fun removeFromCurrentPlaylist(trackId: Long) {
        val pl = _selectedPlaylist.value ?: return
        viewModelScope.launch { repository.removeTrackFromPlaylist(pl.id, trackId) }
    }
}
