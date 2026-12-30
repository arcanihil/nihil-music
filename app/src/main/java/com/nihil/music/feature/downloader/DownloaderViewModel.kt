package com.nihil.music.feature.downloader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nihil.music.core.database.DownloadJobEntity
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.feature.library.LibraryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DownloaderUiState(
    val inputUrl: String = "",
    val jobs: List<DownloadJobEntity> = emptyList(),
    val vkConnected: Boolean = false,
    val detectedSource: String? = null,
    val isLoadingPlaylist: Boolean = false,
    val playlistTitle: String = "Плейлист",
    val playlistItems: List<PlaylistPreviewItem>? = null,
    val feedbackMessage: String? = null,
)

@HiltViewModel
class DownloaderViewModel @Inject constructor(
    private val downloadManager: DownloadManager,
    private val appSettings: AppSettings,
    private val libraryRepository: LibraryRepository,
) : ViewModel() {

    private val _inputUrl = MutableStateFlow("")
    private val _isLoadingPlaylist = MutableStateFlow(false)
    private val _playlistTitle = MutableStateFlow("Плейлист")
    private val _playlistCoverUrl = MutableStateFlow<String?>(null)
    private val _playlistItems = MutableStateFlow<List<PlaylistPreviewItem>?>(null)
    private val _feedback = MutableStateFlow<String?>(null)

    val uiState: StateFlow<DownloaderUiState> = combine(
        _inputUrl,
        downloadManager.jobs,
        appSettings.preferences,
        combine(_isLoadingPlaylist, _playlistTitle) { l, t -> l to t },
        combine(_playlistItems, _feedback) { pl, fb -> pl to fb },
    ) { url, jobs, prefs, (loadingPl, plTitle), (playlist, feedback) ->
        val extracted = DownloadManager.extractFirstUrl(url)
        DownloaderUiState(
            inputUrl = url,
            jobs = jobs,
            vkConnected = prefs.vkConnected,
            detectedSource = extracted?.let { downloadManager.classifySource(it).label },
            isLoadingPlaylist = loadingPl,
            playlistTitle = plTitle,
            playlistItems = playlist,
            feedbackMessage = feedback,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DownloaderUiState())

    fun setUrl(value: String) {
        _inputUrl.value = value
        _feedback.value = null
    }

    fun submitSharedText(sharedText: String) {
        val url = DownloadManager.extractFirstUrl(sharedText) ?: return
        _inputUrl.value = url
        _feedback.value = "Ссылка получена — нажми «Скачать»"
    }

    fun startDownload() {
        val raw = _inputUrl.value.trim()
        val url = DownloadManager.extractFirstUrl(raw)
        if (url == null) {
            _feedback.value = "Вставьте корректную ссылку (http:// или https://)"
            return
        }
        if (downloadManager.isPlaylistUrl(url)) {
            loadPlaylist(url)
            return
        }
        downloadManager.enqueue(url)
        _inputUrl.value = ""
        _feedback.value = "Добавлено в очередь загрузки"
    }

    fun loadPlaylist(url: String) {
        viewModelScope.launch {
            _isLoadingPlaylist.value = true
            _feedback.value = "Загрузка списка треков плейлиста..."
            downloadManager.loadPlaylistPreview(url)
                .onSuccess { data ->
                    if (data.items.isEmpty()) {
                        _feedback.value = "В плейлисте не найдено доступных треков"
                    } else {
                        _playlistTitle.value = data.title
                        _playlistCoverUrl.value = data.coverUrl
                        _playlistItems.value = data.items
                        _feedback.value = null
                    }
                }
                .onFailure { err ->
                    _feedback.value = err.localizedMessage ?: "Не удалось загрузить плейлист"
                }
            _isLoadingPlaylist.value = false
        }
    }

    fun downloadSelectedPlaylistItems(
        items: List<PlaylistPreviewItem>,
        createLocalPlaylist: Boolean,
        localPlaylistName: String,
    ) {
        if (items.isEmpty()) {
            _playlistItems.value = null
            return
        }
        viewModelScope.launch {
            val playlistId = if (createLocalPlaylist && localPlaylistName.isNotBlank()) {
                val id = libraryRepository.createPlaylist(localPlaylistName.trim())
                val coverUrl = _playlistCoverUrl.value
                if (!coverUrl.isNullOrBlank()) {
                    launch { libraryRepository.savePlaylistCover(id, coverUrl) }
                }
                id
            } else null

            items.forEach { item ->
                val label = if (item.uploader.isNotBlank()) "${item.uploader} — ${item.title}" else item.title
                downloadManager.enqueue(
                    url = item.url,
                    customTitle = label,
                    targetPlaylistId = playlistId,
                )
            }
            _playlistItems.value = null
            _playlistCoverUrl.value = null
            _inputUrl.value = ""
            _feedback.value = if (playlistId != null) {
                "Создан плейлист «${localPlaylistName.trim()}», в очереди треков: ${items.size}"
            } else {
                "В очередь добавлено треков: ${items.size}"
            }
        }
    }

    fun dismissPlaylistPreview() {
        _playlistItems.value = null
        _playlistCoverUrl.value = null
    }

    fun retry(job: DownloadJobEntity) = downloadManager.retry(job)
    fun retryWithCapturedVkStream(
        oldJobId: Long,
        sourceUrl: String,
        streamUrl: String,
        title: String?,
        artist: String?,
        coverUrl: String?,
    ) {
        downloadManager.retryWithCapturedVkStream(
            oldJobId = oldJobId,
            sourceUrl = sourceUrl,
            captured = DownloadManager.CapturedVkTrack(
                streamUrl = streamUrl,
                title = title,
                artist = artist,
                coverUrl = coverUrl,
            ),
        )
        _feedback.value = "Поток VK перехвачен — загружаю трек"
    }

    fun retryWithReloadTrackUrl(
        oldJobId: Long,
        trackUrlWithHashes: String,
        title: String?,
        artist: String?,
    ) {
        val label = when {
            !artist.isNullOrBlank() && !title.isNullOrBlank() -> "$artist — $title"
            !title.isNullOrBlank() -> title
            else -> null
        }
        downloadManager.enqueue(url = trackUrlWithHashes, customTitle = label)
        if (oldJobId > 0L) downloadManager.deleteJob(oldJobId)
        _feedback.value = "Ключи трека получены из VK — загружаю трек"
    }
    fun retryAllFailed() {
        uiState.value.jobs
            .filter { it.status == DownloadJobEntity.STATUS_FAILED }
            .forEach { downloadManager.retry(it) }
    }
    fun dismissAllFailed() {
        uiState.value.jobs
            .filter { it.status == DownloadJobEntity.STATUS_FAILED }
            .forEach { downloadManager.deleteJob(it.id) }
    }
    fun cancel(jobId: Long) = downloadManager.cancel(jobId)
    fun cancelAll() = downloadManager.cancelAllActive()
    fun delete(jobId: Long) = downloadManager.deleteJob(jobId)
    fun clearFinished() = downloadManager.clearFinished()
    fun clearFeedback() { _feedback.value = null }
}
