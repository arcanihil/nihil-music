package com.nihil.music.desktop

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import kotlin.random.Random

enum class DesktopPage(val label: String) {
    LIBRARY("Медиатека"),
    FAVORITES("Избранное"),
    DOWNLOADS("Загрузки"),
    PLAYLISTS("Плейлисты"),
    STATS("Хроники"),
    SETTINGS("Настройки"),
}

enum class SortMode(val label: String) {
    RECENT("Недавние"),
    MOST_PLAYED("По прослушиваниям"),
    TITLE("По названию"),
    ARTIST("По артисту"),
}

@Immutable
data class DesktopPlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

data class DesktopUiState(
    val page: DesktopPage = DesktopPage.LIBRARY,
    val library: DesktopLibraryData = DesktopLibraryData(),
    val settings: DesktopSettings = DesktopSettings(),
    val selectedPlaylistId: Long? = null,
    val searchQuery: String = "",
    val sortMode: SortMode = SortMode.RECENT,
    val currentTrack: TrackEntity? = null,
    val queue: List<TrackEntity> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isFullPlayerVisible: Boolean = false,
    val showEqDialog: Boolean = false,
    val showQueueDialog: Boolean = false,
    val isScanning: Boolean = false,
    val statusMessage: String? = null,
    val ffmpegAvailable: Boolean = true,
    val ytDlpAvailable: Boolean = true,
    val ytDlpVersion: String = "—",
    val downloads: List<DesktopDownloadJob> = emptyList(),
    val statsPeriod: StatsPeriod = StatsPeriod.WEEK,
    val statsOffset: Int = 0,
    val selectedArtist: String? = null,
    val selectedArtistTracks: List<TopTrackStat> = emptyList(),
)

class DesktopController {
    val storage = DesktopStorage()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val audioEngine = FfmpegAudioEngine(
        onPositionMs = ::handleEnginePosition,
        onTrackEnded = ::handleTrackEnded,
        onError = ::handleEngineError,
    )
    val library = DesktopLibrary(storage, audioEngine)
    val vkClient = DesktopVkClient(audioEngine, storage.coversDir)
    val downloader = DesktopDownloader(
        audioEngine = audioEngine,
        vkClient = vkClient,
        getVkCookies = { _state.value.settings.vkCookies },
        onEnsurePlaylist = { title, _ -> ensurePlaylistByName(title) },
        onFileDownloaded = { file, _, _, targetPlaylistId ->
            val dlDir = downloaderDirPath()
            val curFolders = _state.value.settings.musicFolders
            if (dlDir !in curFolders) {
                val updated = _state.value.settings.copy(musicFolders = curFolders + dlDir)
                _state.update { it.copy(settings = updated) }
                storage.saveSettings(updated)
            }
            scope.launch {
                val (newLib, _) = library.scanFolders(_state.value.library, listOf(dlDir))
                var finalLib = newLib
                if (targetPlaylistId != null) {
                    val normPath = SongKey.normalizePath(file.absolutePath)
                    val addedTrack = newLib.tracks.firstOrNull {
                        it.filePath?.let(SongKey::normalizePath) == normPath
                    }
                    if (addedTrack != null && newLib.playlistTracks.none { it.playlistId == targetPlaylistId && it.trackId == addedTrack.id }) {
                        val pos = newLib.playlistTracks.count { it.playlistId == targetPlaylistId }
                        finalLib = newLib.copy(playlistTracks = newLib.playlistTracks + PlaylistTrackRef(targetPlaylistId, addedTrack.id, pos))
                    }
                }
                storage.saveLibrary(finalLib)
                _state.update {
                    it.copy(
                        library = finalLib,
                        statusMessage = "Скачано и добавлено: ${file.nameWithoutExtension}",
                    )
                }
            }
        },
    )

    private fun ensurePlaylistByName(name: String): Long {
        val clean = name.trim().ifBlank { "Плейлист VK" }
        val lib = _state.value.library
        val existing = lib.playlists.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (existing != null) return existing.id
        val newId = lib.nextPlaylistId
        val pl = PlaylistEntity(id = newId, name = clean)
        val newLib = lib.copy(nextPlaylistId = newId + 1L, playlists = lib.playlists + pl)
        storage.saveLibrary(newLib)
        _state.update { it.copy(library = newLib) }
        return newId
    }

    private fun downloaderDirPath(): String = downloader.downloadsDir.absolutePath

    private val _state = MutableStateFlow(DesktopUiState())
    val state: StateFlow<DesktopUiState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(DesktopPlaybackProgress())
    val progress: StateFlow<DesktopPlaybackProgress> = _progress.asStateFlow()

    // Playback tracking session state
    private val trackerLock = Any()
    private var activeTrackId = -1L
    private var activeDurationMs = 0L
    private var sessionStartWall = 0L
    private var accumulatedMs = 0L
    private var playingSinceWall: Long? = null
    private var reachedEnd = false

    @Volatile private var lastSaveWall = 0L
    @Volatile private var pendingSeekUntil = 0L

    init {
        val loadedLib = storage.loadLibrary()
        val loadedSettings = storage.loadSettings()
        val ffmpegOk = audioEngine.isFfmpegAvailable()
        val ytDlpOk = downloader.isAvailable()
        val ytDlpVer = if (ytDlpOk) downloader.getVersion() else "не найден"

        audioEngine.setVolume(loadedSettings.volume)
        audioEngine.setEq(loadedSettings.eq)

        // Restore last playback paused (same UX as Android!)
        val localTracksById = loadedLib.tracks.filter { !it.uri.startsWith("remote://") }.associateBy { it.id }
        val restoredQueue = loadedSettings.lastQueueIds.mapNotNull { localTracksById[it] }
            .ifEmpty { listOfNotNull(localTracksById[loadedSettings.lastTrackId]) }
        val restoredIdx = restoredQueue.indexOfFirst { it.id == loadedSettings.lastTrackId }.coerceAtLeast(0)
        val restoredTrack = restoredQueue.getOrNull(restoredIdx)
        val maxPos = if (restoredTrack != null && restoredTrack.durationMs > 2_000L) restoredTrack.durationMs - 1_500L else Long.MAX_VALUE
        val restoredPos = loadedSettings.lastPositionMs.coerceIn(0L, maxPos)

        if (restoredTrack?.filePath != null) {
            audioEngine.play(restoredTrack.filePath, restoredPos, startPaused = true)
        }

        _progress.value = DesktopPlaybackProgress(
            positionMs = restoredPos,
            durationMs = restoredTrack?.durationMs ?: 0L,
        )
        _state.value = DesktopUiState(
            library = loadedLib,
            settings = loadedSettings,
            currentTrack = restoredTrack,
            queue = restoredQueue,
            currentIndex = if (restoredTrack != null) restoredIdx else -1,
            ffmpegAvailable = ffmpegOk,
            ytDlpAvailable = ytDlpOk,
            ytDlpVersion = ytDlpVer,
            statusMessage = if (!ffmpegOk) "ffmpeg.exe не найден — поместите ffmpeg.exe и ffprobe.exe в папку bin" else null,
        )

        scope.launch {
            downloader.jobs.collect { list ->
                _state.update { it.copy(downloads = list) }
            }
        }

        if (loadedSettings.musicFolders.isNotEmpty() && ffmpegOk) {
            rescanFolders(silent = true)
        }
    }

    fun copyVisualizerBars(out: FloatArray) = audioEngine.copyBarsInto(out)

    fun setPage(page: DesktopPage) {
        _state.update {
            it.copy(
                page = page,
                selectedPlaylistId = if (page == DesktopPage.PLAYLISTS) it.selectedPlaylistId else null,
            )
        }
    }

    fun setSearchQuery(q: String) = _state.update { it.copy(searchQuery = q) }
    fun setSortMode(mode: SortMode) = _state.update { it.copy(sortMode = mode) }
    fun openPlaylist(id: Long?) = _state.update { it.copy(selectedPlaylistId = id) }
    fun setFullPlayerVisible(visible: Boolean) = _state.update { it.copy(isFullPlayerVisible = visible) }
    fun setShowEqDialog(visible: Boolean) = _state.update { it.copy(showEqDialog = visible) }
    fun setShowQueueDialog(visible: Boolean) = _state.update { it.copy(showQueueDialog = visible) }
    fun clearStatus() = _state.update { it.copy(statusMessage = null) }

    fun playCounts(): Map<Long, Int> = _state.value.library.sessions
        .filter { it.countedAsPlay }
        .groupingBy { it.trackId }
        .eachCount()

    fun visibleTracks(): List<TrackEntity> {
        val st = _state.value
        val lib = st.library
        val base = when {
            st.selectedPlaylistId != null -> {
                val ids = lib.playlistTracks.filter { it.playlistId == st.selectedPlaylistId }
                    .sortedBy { it.position }.map { it.trackId }.toSet()
                lib.tracks.filter { it.id in ids && !it.uri.startsWith("remote://") }
            }
            st.page == DesktopPage.FAVORITES -> lib.tracks.filter { it.isFavorite && !it.uri.startsWith("remote://") }
            else -> lib.tracks.filter { !it.uri.startsWith("remote://") }
        }
        val filtered = if (st.searchQuery.isBlank()) base else {
            val q = st.searchQuery.trim().lowercase(SongKey.ruLocale)
            base.filter {
                it.title.lowercase(SongKey.ruLocale).contains(q) ||
                    it.artist.lowercase(SongKey.ruLocale).contains(q) ||
                    it.album.lowercase(SongKey.ruLocale).contains(q)
            }
        }
        val counts = playCounts()
        return when (st.sortMode) {
            SortMode.RECENT -> filtered.sortedByDescending { it.addedAt }
            SortMode.MOST_PLAYED -> filtered.sortedWith(
                compareByDescending<TrackEntity> { counts[it.id] ?: 0 }.thenByDescending { it.addedAt },
            )
            SortMode.TITLE -> filtered.sortedBy { it.title.lowercase(SongKey.ruLocale) }
            SortMode.ARTIST -> filtered.sortedBy { it.artist.ifBlank { "zzz" }.lowercase(SongKey.ruLocale) }
        }
    }

    fun playTrack(track: TrackEntity, queue: List<TrackEntity> = visibleTracks()) {
        val fp = track.filePath ?: run {
            _state.update { it.copy(statusMessage = "У этого трека пока нет файла на ПК (только статистика с телефона)") }
            return
        }
        val effectiveQueue = queue.filter { !it.uri.startsWith("remote://") }.let { q ->
            if (q.any { it.id == track.id }) q else listOf(track) + q
        }
        val idx = effectiveQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)

        flushSession(endedEarly = true)
        startSession(track.id, track.durationMs, playing = true)

        _progress.value = DesktopPlaybackProgress(positionMs = 0L, durationMs = track.durationMs)
        _state.update {
            it.copy(
                currentTrack = track,
                queue = effectiveQueue,
                currentIndex = idx,
                isPlaying = true,
            )
        }
        audioEngine.play(fp, 0L, startPaused = false)
        savePlaybackState(track.id, 0L, effectiveQueue)
    }

    fun togglePlayPause() {
        val st = _state.value
        val cur = st.currentTrack
        if (cur == null) {
            val list = visibleTracks()
            if (list.isNotEmpty()) playTrack(list.first(), list)
            return
        }
        if (st.isPlaying) {
            audioEngine.pause()
            setSessionPlaying(false)
            _state.update { it.copy(isPlaying = false) }
            savePlaybackState(cur.id, _progress.value.positionMs, st.queue)
        } else {
            audioEngine.resume()
            if (activeTrackId <= 0L) startSession(cur.id, cur.durationMs, playing = true)
            else setSessionPlaying(true)
            _state.update { it.copy(isPlaying = true) }
        }
    }

    fun seekTo(positionMs: Long) {
        val st = _state.value
        val dur = _progress.value.durationMs.coerceAtLeast(1L)
        val safe = positionMs.coerceIn(0L, dur)
        pendingSeekUntil = System.currentTimeMillis() + 600L
        _progress.update { it.copy(positionMs = safe) }
        audioEngine.seekTo(safe)
        st.currentTrack?.let { savePlaybackState(it.id, safe, st.queue) }
    }

    fun skipNext(autoFromEnd: Boolean = false) {
        val st = _state.value
        if (st.queue.isEmpty()) return
        if (autoFromEnd && st.settings.repeatMode == RepeatMode.ONE) {
            st.currentTrack?.let { playTrack(it, st.queue) }
            return
        }
        val nextIdx = when {
            st.settings.shuffleEnabled && st.queue.size > 1 -> {
                var pick = Random.nextInt(st.queue.size)
                if (pick == st.currentIndex) pick = (pick + 1) % st.queue.size
                pick
            }
            st.currentIndex + 1 < st.queue.size -> st.currentIndex + 1
            st.settings.repeatMode == RepeatMode.ALL || !autoFromEnd -> 0
            else -> {
                _progress.update { it.copy(positionMs = 0L) }
                _state.update { it.copy(isPlaying = false) }
                audioEngine.stop()
                return
            }
        }
        playTrack(st.queue[nextIdx], st.queue)
    }

    fun skipPrevious() {
        val st = _state.value
        if (st.queue.isEmpty()) return
        if (_progress.value.positionMs > 4_000L) {
            seekTo(0L)
            return
        }
        val prevIdx = if (st.currentIndex - 1 >= 0) st.currentIndex - 1 else st.queue.lastIndex
        playTrack(st.queue[prevIdx], st.queue)
    }

    fun playShuffledSmart() {
        val list = visibleTracks()
        if (list.isEmpty()) return
        val plays = playCounts()
        val remaining = list.toMutableList()
        val ordered = mutableListOf<TrackEntity>()
        while (remaining.isNotEmpty()) {
            val weights = remaining.map { 1.0 + (plays[it.id] ?: 0).toDouble() }
            val total = weights.sum()
            var pick = Random.nextDouble(total)
            var idx = remaining.lastIndex
            for (i in remaining.indices) {
                pick -= weights[i]
                if (pick <= 0.0) { idx = i; break }
            }
            ordered += remaining.removeAt(idx)
        }
        playTrack(ordered.first(), ordered)
        _state.update { it.copy(statusMessage = "Умный микс по прослушиваниям") }
    }

    fun toggleShuffle() {
        val updated = _state.value.settings.copy(shuffleEnabled = !_state.value.settings.shuffleEnabled)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun cycleRepeatMode() {
        val next = when (_state.value.settings.repeatMode) {
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
            RepeatMode.OFF -> RepeatMode.ALL
        }
        val updated = _state.value.settings.copy(repeatMode = next)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun setVolume(v: Float) {
        val clamped = v.coerceIn(0f, 1f)
        audioEngine.setVolume(clamped)
        val updated = _state.value.settings.copy(volume = clamped)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        audioEngine.setSpeed(clamped, _progress.value.positionMs)
        val updated = _state.value.settings.copy(playbackSpeed = clamped)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun updateEq(eq: EqSettings) {
        audioEngine.setEq(eq)
        val updated = _state.value.settings.copy(eq = eq)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun toggleMinimizeToTray(enabled: Boolean) {
        val updated = _state.value.settings.copy(minimizeToTrayOnClose = enabled)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun toggleStarsBackground(enabled: Boolean) {
        val updated = _state.value.settings.copy(showStarsBackground = enabled)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun toggleFavorite(track: TrackEntity) {
        val lib = _state.value.library
        val updatedTracks = lib.tracks.map { if (it.id == track.id) it.copy(isFavorite = !it.isFavorite) else it }
        val newLib = lib.copy(tracks = updatedTracks)
        val newCur = _state.value.currentTrack?.let { c -> if (c.id == track.id) c.copy(isFavorite = !c.isFavorite) else c }
        _state.update { it.copy(library = newLib, currentTrack = newCur, queue = it.queue.map { q -> if (q.id == track.id) q.copy(isFavorite = !q.isFavorite) else q }) }
        scope.launch { storage.saveLibrary(newLib) }
    }

    fun addMusicFolder(path: String) {
        val cur = _state.value.settings
        if (path.isBlank() || path in cur.musicFolders) return
        val updated = cur.copy(musicFolders = cur.musicFolders + path)
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
        rescanFolders()
    }

    fun removeMusicFolder(path: String) {
        val updated = _state.value.settings.copy(musicFolders = _state.value.settings.musicFolders.filterNot { it == path })
        _state.update { it.copy(settings = updated) }
        storage.saveSettings(updated)
    }

    fun rescanFolders(silent: Boolean = false) {
        if (_state.value.isScanning) return
        val folders = _state.value.settings.musicFolders
        _state.update { it.copy(isScanning = true, statusMessage = if (silent) it.statusMessage else "Сканирование папок...") }
        scope.launch {
            val (newLib, report) = library.scanFolders(_state.value.library, folders) { msg ->
                if (!silent) _state.update { it.copy(statusMessage = msg) }
            }
            storage.saveLibrary(newLib)
            val summary = when {
                report.added > 0 || report.removedMissing > 0 || report.mergedDuplicates > 0 ->
                    "Добавлено: ${report.added} • убрано: ${report.removedMissing} • слито копий: ${report.mergedDuplicates}"
                silent -> null
                else -> "Медиатека актуальна"
            }
            _state.update { it.copy(library = newLib, isScanning = false, statusMessage = summary) }
        }
    }

    fun removeDuplicates() {
        scope.launch {
            val (newLib, count) = library.removeDuplicates(_state.value.library, deleteFiles = true)
            storage.saveLibrary(newLib)
            _state.update {
                it.copy(
                    library = newLib,
                    statusMessage = if (count > 0) "Удалено копий: $count" else "Копий не найдено",
                )
            }
        }
    }

    fun mergeArtists(sourceNames: Set<String>, targetName: String) {
        val (newLib, count) = library.mergeArtists(_state.value.library, sourceNames, targetName)
        if (count > 0) {
            storage.saveLibrary(newLib)
            _state.update { it.copy(library = newLib, statusMessage = "Объединено треков: $count → «${targetName.trim()}»") }
        }
    }

    fun deleteTrack(track: TrackEntity, fromDisk: Boolean) {
        if (fromDisk) {
            val ok = library.deleteTrackFromDisk(track)
            if (!ok) {
                _state.update { it.copy(statusMessage = "Не удалось удалить файл с диска") }
                return
            }
        }
        val wasCurrent = _state.value.currentTrack?.id == track.id
        if (wasCurrent) {
            audioEngine.stop()
            flushSession(endedEarly = true)
        }
        val lib = _state.value.library
        val newLib = lib.copy(
            tracks = lib.tracks.filterNot { it.id == track.id },
            playlistTracks = lib.playlistTracks.filterNot { it.trackId == track.id },
        )
        storage.saveLibrary(newLib)
        val newQueue = _state.value.queue.filterNot { it.id == track.id }
        if (wasCurrent) {
            _progress.value = DesktopPlaybackProgress()
        }
        _state.update {
            it.copy(
                library = newLib,
                queue = newQueue,
                currentTrack = if (wasCurrent) null else it.currentTrack,
                isPlaying = if (wasCurrent) false else it.isPlaying,
                statusMessage = if (fromDisk) "Трек «${track.title}» удалён в корзину / с диска" else "Трек убран из списка",
            )
        }
    }

    fun createPlaylist(name: String) {
        val clean = name.trim()
        if (clean.isBlank()) return
        val lib = _state.value.library
        val pl = PlaylistEntity(id = lib.nextPlaylistId, name = clean)
        val newLib = lib.copy(nextPlaylistId = lib.nextPlaylistId + 1L, playlists = lib.playlists + pl)
        storage.saveLibrary(newLib)
        _state.update { it.copy(library = newLib, statusMessage = "Создан плейлист «$clean»") }
    }

    fun deletePlaylist(playlistId: Long) {
        val lib = _state.value.library
        val newLib = lib.copy(
            playlists = lib.playlists.filterNot { it.id == playlistId },
            playlistTracks = lib.playlistTracks.filterNot { it.playlistId == playlistId },
        )
        storage.saveLibrary(newLib)
        _state.update { it.copy(library = newLib, selectedPlaylistId = null) }
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: Long) {
        val lib = _state.value.library
        if (lib.playlistTracks.any { it.playlistId == playlistId && it.trackId == trackId }) return
        val pos = lib.playlistTracks.count { it.playlistId == playlistId }
        val newLib = lib.copy(playlistTracks = lib.playlistTracks + PlaylistTrackRef(playlistId, trackId, pos))
        storage.saveLibrary(newLib)
        _state.update { it.copy(library = newLib, statusMessage = "Добавлено в плейлист") }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) {
        val lib = _state.value.library
        val newLib = lib.copy(playlistTracks = lib.playlistTracks.filterNot { it.playlistId == playlistId && it.trackId == trackId })
        storage.saveLibrary(newLib)
        _state.update { it.copy(library = newLib) }
    }

    fun setStatsPeriod(period: StatsPeriod) = _state.update { it.copy(statsPeriod = period, statsOffset = 0) }
    fun stepStatsPeriod(delta: Int) = _state.update {
        if (it.statsPeriod == StatsPeriod.ALL) it else it.copy(statsOffset = (it.statsOffset + delta).coerceAtMost(0))
    }
    fun openArtistTracks(artist: String) {
        val st = _state.value
        val list = DesktopStats.loadArtistTracks(st.library, artist, st.statsPeriod, st.statsOffset)
        _state.update { it.copy(selectedArtist = artist, selectedArtistTracks = list) }
    }
    fun closeArtistTracks() = _state.update { it.copy(selectedArtist = null, selectedArtistTracks = emptyList()) }

    fun importPhoneBackup(file: File) {
        scope.launch {
            runCatching {
                val raw = file.readText(Charsets.UTF_8)
                storage.mergeBackup(_state.value.library, raw)
            }.onSuccess { (merged, report) ->
                storage.saveLibrary(merged)
                _state.update {
                    it.copy(
                        library = merged,
                        statusMessage = "Импорт завершён: +${report.sessionsAdded} прослуш. (дублей пропущено: ${report.sessionsSkippedDuplicates}), треков совпало: ${report.tracksMatched}",
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = "Ошибка импорта: ${err.localizedMessage}") }
            }
        }
    }

    fun exportBackup(file: File) {
        scope.launch {
            runCatching { storage.exportBackup(_state.value.library, file) }
                .onSuccess { _state.update { it.copy(statusMessage = "Бэкап сохранён: ${file.name}") } }
                .onFailure { err -> _state.update { it.copy(statusMessage = "Ошибка экспорта: ${err.localizedMessage}") } }
        }
    }

    fun exportCsv(file: File) {
        scope.launch {
            runCatching { storage.exportCsv(_state.value.library, file) }
                .onSuccess { _state.update { it.copy(statusMessage = "CSV сохранён: ${file.name}") } }
                .onFailure { err -> _state.update { it.copy(statusMessage = "Ошибка CSV: ${err.localizedMessage}") } }
        }
    }

    fun enqueueDownload(url: String, format: DownloadFormat) {
        val isVk = vkClient.isVkUrl(url)
        if (!isVk && !downloader.isAvailable()) {
            _state.update { it.copy(statusMessage = "yt-dlp.exe не найден в папке bin") }
            return
        }
        val ok = downloader.enqueue(url, format)
        _state.update {
            it.copy(
                statusMessage = if (ok) "Добавлено в очередь загрузки" else "Вставьте корректную ссылку (http:// или https://)",
            )
        }
    }

    fun isVkConnected(): Boolean = vkClient.hasAuthToken(_state.value.settings.vkCookies)

    fun saveVkCookies(rawText: String) {
        val parsed = vkClient.parseCookiesFromText(rawText)
        vkClient.resetViewerCache()
        val updated = _state.value.settings.copy(vkCookies = parsed)
        _state.update {
            it.copy(
                settings = updated,
                statusMessage = if (vkClient.hasAuthToken(parsed)) {
                    "VK подключён ✓ (токен входа remixsid найден)"
                } else {
                    "Cookies сохранены, но remixsid не найден — проверьте, что вы скопировали Cookie с vk.ru"
                },
            )
        }
        storage.saveSettings(updated)
    }

    fun clearVkCookies() {
        vkClient.resetViewerCache()
        val updated = _state.value.settings.copy(vkCookies = "")
        _state.update { it.copy(settings = updated, statusMessage = "Сессия VK отключена") }
        storage.saveSettings(updated)
    }

    fun importVkFromBrowser(browserId: String) {
        _state.update { it.copy(statusMessage = "Чтение сессии VK из $browserId...") }
        downloader.extractVkCookiesFromBrowser(browserId) { result ->
            result.onSuccess { cookieHeader ->
                vkClient.resetViewerCache()
                val updated = _state.value.settings.copy(vkCookies = cookieHeader)
                storage.saveSettings(updated)
                _state.update {
                    it.copy(
                        settings = updated,
                        statusMessage = "VK автоматически подключён из $browserId ✓",
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(statusMessage = err.localizedMessage ?: "Не удалось получить cookies из $browserId")
                }
            }
        }
    }

    fun retryDownload(id: Long) = downloader.retry(id)
    fun retryAllFailedDownloads() = downloader.retryAllFailed()
    fun cancelDownload(id: Long) = downloader.cancel(id)
    fun cancelAllActiveDownloads() = downloader.cancelAllActive()
    fun updateYtDlp() {
        _state.update { it.copy(statusMessage = "Обновление yt-dlp...") }
        downloader.updateYtDlp { msg ->
            _state.update { it.copy(statusMessage = msg, ytDlpVersion = downloader.getVersion()) }
        }
    }

    fun shutdown() {
        downloader.cancelAllActive()
        val st = _state.value
        val curPos = _progress.value.positionMs
        st.currentTrack?.let { cur ->
            val updated = st.settings.copy(
                lastTrackId = cur.id,
                lastPositionMs = curPos.coerceAtLeast(0L),
                lastQueueIds = st.queue.map { it.id }.take(250),
            )
            runCatching { storage.saveSettings(updated) }
        }
        val flushedLib = flushSessionToLibrary(endedEarly = true)
        if (flushedLib != null) {
            runCatching { storage.saveLibrary(flushedLib) }
        }
        audioEngine.stop()
        scope.cancel()
    }

    private fun handleEnginePosition(posMs: Long) {
        if (System.currentTimeMillis() < pendingSeekUntil) return
        val dur = _state.value.currentTrack?.durationMs ?: _progress.value.durationMs
        _progress.value = DesktopPlaybackProgress(positionMs = posMs, durationMs = dur)
        val now = System.currentTimeMillis()
        if (now - lastSaveWall >= 5_000L) {
            lastSaveWall = now
            val st = _state.value
            st.currentTrack?.let { savePlaybackState(it.id, posMs, st.queue) }
        }
    }

    private fun handleTrackEnded() {
        synchronized(trackerLock) { reachedEnd = true }
        flushSession(endedEarly = false)
        skipNext(autoFromEnd = true)
    }

    private fun handleEngineError(msg: String) {
        _state.update { it.copy(isPlaying = false, statusMessage = msg) }
    }

    private fun savePlaybackState(trackId: Long, positionMs: Long, queue: List<TrackEntity>) {
        val updated = _state.value.settings.copy(
            lastTrackId = trackId,
            lastPositionMs = positionMs.coerceAtLeast(0L),
            lastQueueIds = queue.map { it.id }.take(250),
        )
        _state.update { it.copy(settings = updated) }
        scope.launch { storage.saveSettings(updated) }
    }

    private fun startSession(trackId: Long, durationMs: Long, playing: Boolean) {
        synchronized(trackerLock) {
            val now = System.currentTimeMillis()
            activeTrackId = trackId
            activeDurationMs = durationMs
            sessionStartWall = now
            accumulatedMs = 0L
            playingSinceWall = if (playing) now else null
            reachedEnd = false
        }
    }

    private fun setSessionPlaying(playing: Boolean) {
        synchronized(trackerLock) {
            val now = System.currentTimeMillis()
            if (playing && playingSinceWall == null && activeTrackId > 0L) {
                playingSinceWall = now
            } else if (!playing && playingSinceWall != null) {
                accumulatedMs += (now - playingSinceWall!!).coerceAtLeast(0L)
                playingSinceWall = null
            }
        }
    }

    private fun flushSessionToLibrary(endedEarly: Boolean): DesktopLibraryData? {
        val session = synchronized(trackerLock) {
            if (activeTrackId <= 0L) return@synchronized null
            val now = System.currentTimeMillis()
            playingSinceWall?.let { accumulatedMs += (now - it).coerceAtLeast(0L) }
            val listened = accumulatedMs
            val dur = activeDurationMs
            val tid = activeTrackId
            val started = sessionStartWall
            val completed = reachedEnd || (dur > 0L && listened >= (dur * 0.85f).toLong())
            val counted = listened >= 30_000L || (dur > 0L && listened >= (dur * 0.50f).toLong())
            val skipped = endedEarly && !counted && listened >= 3_000L && listened < 15_000L

            activeTrackId = -1L; activeDurationMs = 0L; accumulatedMs = 0L
            playingSinceWall = null; reachedEnd = false
            if (listened < 3_000L) null else PlaybackSessionEntity(
                trackId = tid,
                startedAt = started,
                endedAt = now,
                listenedMs = listened,
                trackDurationMs = dur,
                isCompleted = completed,
                countedAsPlay = counted,
                skippedEarly = skipped,
            )
        } ?: return null

        val lib = _state.value.library
        val newLib = lib.copy(
            nextSessionId = lib.nextSessionId + 1L,
            sessions = lib.sessions + session.copy(id = lib.nextSessionId),
        )
        _state.update { it.copy(library = newLib) }
        return newLib
    }

    private fun flushSession(endedEarly: Boolean) {
        val newLib = flushSessionToLibrary(endedEarly) ?: return
        scope.launch { storage.saveLibrary(newLib) }
    }
}
