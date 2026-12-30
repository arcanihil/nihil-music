package com.nihil.music.feature.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.feature.player.PlayerController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class StatsUiState(
    val period: StatsPeriod = StatsPeriod.WEEK,
    val offset: Int = 0,
    val isLoading: Boolean = true,
    val snapshot: StatsSnapshot? = null,
    val selectedArtist: String? = null,
    val selectedArtistTracks: List<ArtistTrackItem> = emptyList(),
    val isArtistTracksLoading: Boolean = false,
)

@HiltViewModel
class StatsViewModel @Inject constructor(
    private val statsRepository: StatsRepository,
    private val trackDao: TrackDao,
    private val playerController: PlayerController,
) : ViewModel() {

    private val _uiState = MutableStateFlow(StatsUiState())
    val uiState: StateFlow<StatsUiState> = _uiState.asStateFlow()
    private var refreshJob: Job? = null

    fun selectPeriod(period: StatsPeriod) {
        _uiState.update { it.copy(period = period, offset = 0) }
        refresh()
    }

    fun stepPeriod(delta: Int) {
        val current = _uiState.value
        if (current.period == StatsPeriod.ALL) return
        val nextOffset = (current.offset + delta).coerceAtMost(0)
        if (nextOffset == current.offset) return
        _uiState.update { it.copy(offset = nextOffset) }
        refresh()
    }

    fun refresh() {
        val current = _uiState.value
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            try {
                val snap = statsRepository.loadStats(current.period, current.offset)
                _uiState.update { it.copy(isLoading = false, snapshot = snap) }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    fun playTopTrack(trackId: Long) {
        viewModelScope.launch {
            val track = trackDao.getById(trackId) ?: return@launch
            playerController.playTrack(track)
        }
    }

    fun openArtistTracks(artistName: String) {
        val current = _uiState.value
        _uiState.update {
            it.copy(
                selectedArtist = artistName,
                selectedArtistTracks = emptyList(),
                isArtistTracksLoading = true,
            )
        }
        viewModelScope.launch {
            val items = statsRepository.loadArtistTracks(artistName, current.period, current.offset)
            _uiState.update { state ->
                if (state.selectedArtist != artistName) state
                else state.copy(selectedArtistTracks = items, isArtistTracksLoading = false)
            }
        }
    }

    fun closeArtistTracks() {
        _uiState.update {
            it.copy(
                selectedArtist = null,
                selectedArtistTracks = emptyList(),
                isArtistTracksLoading = false,
            )
        }
    }

    fun playArtistTrack(track: TrackEntity) {
        val queue = _uiState.value.selectedArtistTracks.map { it.track }.ifEmpty { listOf(track) }
        playerController.playTrack(track, queue)
    }

    fun playAllArtistTracks(shuffle: Boolean = false) {
        val tracks = _uiState.value.selectedArtistTracks.map { it.track }
        if (tracks.isEmpty()) return
        val queue = if (shuffle) tracks.shuffled() else tracks
        playerController.playTrack(queue.first(), queue)
    }
}
