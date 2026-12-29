package com.nihil.music.feature.settings

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.core.settings.AppTheme
import com.nihil.music.core.settings.AudioOutputFormat
import com.nihil.music.core.settings.AudioQuality
import com.nihil.music.core.settings.UserPreferences
import com.nihil.music.feature.downloader.YtDlpEngine
import com.nihil.music.feature.library.LibraryRepository
import com.nihil.music.feature.stats.StatsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val prefs: UserPreferences = UserPreferences(),
    val isUpdatingEngine: Boolean = false,
    val isCleaningDuplicates: Boolean = false,
    val availableArtists: List<LibraryRepository.ArtistGroupInfo> = emptyList(),
    val statusMessage: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appSettings: AppSettings,
    private val ytDlpEngine: YtDlpEngine,
    private val statsRepository: StatsRepository,
    private val libraryRepository: LibraryRepository,
) : ViewModel() {

    private val _isUpdating = MutableStateFlow(false)
    private val _isCleaning = MutableStateFlow(false)
    private val _artists = MutableStateFlow<List<LibraryRepository.ArtistGroupInfo>>(emptyList())
    private val _statusMsg = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SettingsUiState> = combine(
        appSettings.preferences,
        _isUpdating,
        _isCleaning,
        _artists,
        _statusMsg,
    ) { prefs, updating, cleaning, artists, msg ->
        SettingsUiState(
            prefs = prefs,
            isUpdatingEngine = updating,
            isCleaningDuplicates = cleaning,
            availableArtists = artists,
            statusMessage = msg,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    init {
        viewModelScope.launch {
            val ver = ytDlpEngine.getVersion()
            appSettings.setYtDlpVersion(ver)
        }
    }

    fun setFormat(format: AudioOutputFormat) {
        viewModelScope.launch { appSettings.setAudioFormat(format) }
    }

    fun setQuality(quality: AudioQuality) {
        viewModelScope.launch { appSettings.setAudioQuality(quality) }
    }

    fun setEmbedTags(enabled: Boolean) {
        viewModelScope.launch { appSettings.setEmbedCoverAndTags(enabled) }
    }

    fun setShowStars(enabled: Boolean) {
        viewModelScope.launch { appSettings.setShowStars(enabled) }
    }

    fun setAppTheme(theme: AppTheme) {
        viewModelScope.launch { appSettings.setAppTheme(theme) }
    }

    fun updateYtDlp() {
        if (_isUpdating.value) return
        viewModelScope.launch {
            _isUpdating.value = true
            _statusMsg.value = "Обновление yt-dlp..."
            ytDlpEngine.updateEngine()
                .onSuccess { msg ->
                    _statusMsg.value = msg
                    appSettings.setYtDlpVersion(ytDlpEngine.getVersion())
                }
                .onFailure { err ->
                    _statusMsg.value = "Ошибка обновления: ${err.localizedMessage}"
                }
            _isUpdating.value = false
        }
    }

    fun saveVkCookies(cookieHeader: String) {
        viewModelScope.launch {
            val hasAuth = listOf("remixsid=", "remixnsid=", "remixdsid=").any { m ->
                cookieHeader.contains(m) && !cookieHeader.contains("${m}deleted") && !cookieHeader.contains("$m;")
            }
            appSettings.saveVkCookies(cookieHeader)
            _statusMsg.value = if (hasAuth) {
                "Сессия VK сохранена и зашифрована (токен входа ✓)"
            } else {
                "Cookies сохранены, но токен входа (remixsid) не найден — войдите в VK ещё раз"
            }
        }
    }

    fun disconnectVk() {
        viewModelScope.launch {
            appSettings.clearVkSession()
            _statusMsg.value = "Сессия VK удалена"
        }
    }

    fun exportJsonBackup(onShareIntent: (Intent) -> Unit) {
        viewModelScope.launch {
            runCatching { statsRepository.exportJsonBackup() }
                .onSuccess { file ->
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/json"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    onShareIntent(Intent.createChooser(intent, "Экспорт резервной копии"))
                }
                .onFailure { _statusMsg.value = "Ошибка экспорта: ${it.localizedMessage}" }
        }
    }

    fun exportCsvStats(onShareIntent: (Intent) -> Unit) {
        viewModelScope.launch {
            runCatching { statsRepository.exportSessionsCsv() }
                .onSuccess { file ->
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    onShareIntent(Intent.createChooser(intent, "Экспорт статистики CSV"))
                }
                .onFailure { _statusMsg.value = "Ошибка экспорта: ${it.localizedMessage}" }
        }
    }

    fun importJsonBackup(rawJson: String) {
        viewModelScope.launch {
            statsRepository.importJsonBackup(rawJson)
                .onSuccess { count -> _statusMsg.value = "Импортировано записей: $count" }
                .onFailure { _statusMsg.value = "Ошибка импорта: ${it.localizedMessage}" }
        }
    }

    fun removeDuplicates() {
        if (_isCleaning.value) return
        viewModelScope.launch {
            _isCleaning.value = true
            _statusMsg.value = "Поиск копий треков..."
            runCatching { libraryRepository.removeDuplicateTracks() }
                .onSuccess { removed ->
                    _statusMsg.value = if (removed > 0) {
                        "Удалено копий: $removed (плейлисты, обложки и статистика сохранены)"
                    } else {
                        "Копий не найдено — в медиатеке всё чисто"
                    }
                }
                .onFailure { err ->
                    _statusMsg.value = "Ошибка при удалении копий: ${err.localizedMessage}"
                }
            _isCleaning.value = false
        }
    }

    fun loadArtistsForMerge() {
        viewModelScope.launch {
            _artists.value = libraryRepository.getArtistGroups()
        }
    }

    fun mergeArtists(sourceNames: Set<String>, targetName: String) {
        if (sourceNames.isEmpty() || targetName.isBlank()) return
        viewModelScope.launch {
            runCatching { libraryRepository.mergeArtists(sourceNames, targetName) }
                .onSuccess { count ->
                    _statusMsg.value = if (count > 0) {
                        "Объединено треков: $count → «${targetName.trim()}»"
                    } else {
                        "Выбранные авторы уже используют имя «${targetName.trim()}»"
                    }
                    _artists.value = libraryRepository.getArtistGroups()
                }
                .onFailure { err ->
                    _statusMsg.value = "Ошибка объединения: ${err.localizedMessage}"
                }
        }
    }

    fun clearMessage() { _statusMsg.value = null }
}
