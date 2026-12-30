package com.nihil.music.feature.player

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.settings.AppSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class PlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
)

@Immutable
data class PlayerUiState(
    val currentTrack: TrackEntity? = null,
    val queue: List<TrackEntity> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_ALL,
    val shuffleEnabled: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val sleepTimerMinutesLeft: Int? = null,
    val isFullPlayerVisible: Boolean = false,
)

@Singleton
class PlayerController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val trackDao: TrackDao,
    private val appSettings: AppSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: MediaController? = null
    private var progressJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var lastSaveTickMs = 0L
    private var pendingRepeatMode: Int? = null
    private var pendingRepeatUntilMs: Long = 0L
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekUntilMs: Long = 0L

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress: StateFlow<PlaybackProgress> = _progress.asStateFlow()

    private val trackCache = ConcurrentHashMap<Long, TrackEntity>()
    private val playRequestSeq = AtomicLong(0L)

    init {
        connectToService()
    }

    private fun connectToService() {
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        future.addListener(
            {
                runCatching { future.get() }.onSuccess { mc ->
                    controller = mc
                    attachListener(mc)
                    syncFromController(mc)
                    updateProgressTicker(mc.isPlaying)
                    restoreLastPlaybackIfIdle(mc)
                }
            },
            MoreExecutors.directExecutor(),
        )
    }

    private fun attachListener(mc: MediaController) {
        mc.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                syncFromController(mc)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updateProgressTicker(isPlaying)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                if (pendingRepeatMode == repeatMode || System.currentTimeMillis() > pendingRepeatUntilMs) {
                    pendingRepeatMode = null
                }
                _state.update { it.copy(repeatMode = repeatMode) }
            }

            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(mc, error)
            }
        })
    }

    private fun handlePlaybackError(mc: MediaController, error: PlaybackException) {
        val currentId = mc.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        val currentIndex = mc.currentMediaItemIndex
        val currentTrack = trackCache[currentId] ?: _state.value.queue.firstOrNull { it.id == currentId }
        scope.launch {
            val isFileMissing = error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                withContext(Dispatchers.IO) { isUriMissing(currentTrack) }
            if (!isFileMissing) return@launch

            // Remove dead entry from DB & active queue, then continue to next track cleanly
            trackCache.remove(currentId)
            launch(Dispatchers.IO) {
                runCatching { trackDao.deleteById(currentId) }
            }
            val hasAnotherItem = mc.mediaItemCount > 1
            if (currentIndex in 0 until mc.mediaItemCount &&
                mc.getMediaItemAt(currentIndex).mediaId == currentId.toString()
            ) {
                mc.removeMediaItem(currentIndex)
            }
            _state.update { prev ->
                val newQueue = prev.queue.filterNot { it.id == currentId }
                val nextIdx = if (hasAnotherItem) currentIndex.coerceAtMost(newQueue.lastIndex) else -1
                val nextTrack = if (hasAnotherItem) newQueue.getOrNull(nextIdx) else null
                _progress.value = PlaybackProgress(0L, nextTrack?.durationMs ?: 0L)
                prev.copy(
                    queue = newQueue,
                    currentTrack = nextTrack,
                    currentIndex = nextIdx,
                    isPlaying = hasAnotherItem && prev.isPlaying,
                )
            }
            if (hasAnotherItem) {
                mc.prepare()
                mc.play()
            } else {
                mc.stop()
            }
        }
    }

    private fun isUriMissing(track: TrackEntity?): Boolean {
        track ?: return false
        return if (track.uri.startsWith("file://")) {
            val path = runCatching { Uri.parse(track.uri).path }.getOrNull() ?: track.filePath
            path.isNullOrBlank() || !java.io.File(path).exists()
        } else if (track.uri.startsWith("content://")) {
            try {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(track.uri), "r")?.use { false } ?: true
            } catch (_: java.io.FileNotFoundException) {
                true
            } catch (_: IllegalArgumentException) {
                true
            } catch (_: Exception) {
                false
            }
        } else {
            false
        }
    }

    private fun resolveDisplayedPosition(rawPosMs: Long): Long {
        val target = pendingSeekTargetMs
        if (target != null && System.currentTimeMillis() < pendingSeekUntilMs) {
            if (kotlin.math.abs(rawPosMs - target) < 1_500L) {
                pendingSeekTargetMs = null
                return rawPosMs
            }
            return target
        }
        pendingSeekTargetMs = null
        return rawPosMs
    }

    private fun syncFromController(mc: MediaController) {
        val currentId = mc.currentMediaItem?.mediaId?.toLongOrNull()
        val index = mc.currentMediaItemIndex
        val duration = mc.duration.takeIf { it > 0L } ?: 0L
        val rawPos = mc.currentPosition.coerceAtLeast(0L)
        val pos = resolveDisplayedPosition(rawPos)

        val effectiveRepeat = if (pendingRepeatMode != null && System.currentTimeMillis() < pendingRepeatUntilMs) {
            pendingRepeatMode!!
        } else {
            pendingRepeatMode = null
            mc.repeatMode
        }

        val resolvedTrack = currentId?.let { id ->
            trackCache[id] ?: _state.value.queue.firstOrNull { it.id == id }
        } ?: _state.value.currentTrack
        val effectiveDuration = if (duration > 0L) duration else (resolvedTrack?.durationMs ?: 0L)
        _progress.value = PlaybackProgress(positionMs = pos, durationMs = effectiveDuration)

        _state.update { prev ->
            prev.copy(
                currentTrack = resolvedTrack,
                currentIndex = index,
                isPlaying = mc.isPlaying,
                repeatMode = effectiveRepeat,
                shuffleEnabled = mc.shuffleModeEnabled,
                playbackSpeed = mc.playbackParameters.speed,
            )
        }

        if (currentId != null && !trackCache.containsKey(currentId)) {
            scope.launch(Dispatchers.IO) {
                val dbTrack = trackDao.getById(currentId)
                if (dbTrack != null) {
                    trackCache[currentId] = dbTrack
                    _state.update { cur ->
                        if (cur.currentTrack?.id == currentId || cur.currentTrack == null) {
                            cur.copy(currentTrack = dbTrack)
                        } else {
                            cur
                        }
                    }
                }
            }
        }

        if (!mc.isPlaying && currentId != null && pos > 0L && pendingSeekTargetMs == null) {
            scope.launch(Dispatchers.IO) {
                runCatching { appSettings.saveLastPlayback(currentId, pos) }
            }
        }
    }

    private fun restoreLastPlaybackIfIdle(mc: MediaController) {
        if (mc.mediaItemCount > 0 || mc.isPlaying) return
        scope.launch(Dispatchers.IO) {
            val snap = runCatching { appSettings.getLastPlayback() }.getOrNull() ?: return@launch
            val savedTrackId = snap.trackId
            if (savedTrackId <= 0L) return@launch

            val allById = trackDao.getAll().associateBy { it.id }
            val restoredQueue = snap.queueIds
                .mapNotNull { allById[it] }
                .filter { !isUriMissing(it) }
                .ifEmpty {
                    listOfNotNull(allById[savedTrackId]?.takeIf { !isUriMissing(it) })
                }
            if (restoredQueue.isEmpty()) return@launch

            val startIndex = restoredQueue.indexOfFirst { it.id == savedTrackId }.coerceAtLeast(0)
            val targetTrack = restoredQueue[startIndex]
            val maxSafePos = if (targetTrack.durationMs > 2_000L) targetTrack.durationMs - 1_500L else Long.MAX_VALUE
            val savedPos = snap.positionMs.coerceIn(0L, maxSafePos)
            val mediaItems = restoredQueue.map { MediaArtworkHelper.buildTrackMediaItem(context, it) }

            withContext(Dispatchers.Main.immediate) {
                if (mc.mediaItemCount > 0 || mc.isPlaying) return@withContext
                restoredQueue.forEach { trackCache[it.id] = it }
                _progress.value = PlaybackProgress(positionMs = savedPos, durationMs = targetTrack.durationMs)
                _state.update {
                    it.copy(
                        currentTrack = targetTrack,
                        queue = restoredQueue,
                        currentIndex = startIndex,
                        isPlaying = false,
                    )
                }
                mc.setMediaItems(mediaItems, startIndex, savedPos)
                mc.prepare()
            }
        }
    }

    private fun persistQueueSnapshot(trackId: Long, positionMs: Long, queue: List<TrackEntity>) {
        val ids = queue.map { it.id }
        scope.launch(Dispatchers.IO) {
            runCatching { appSettings.saveLastPlayback(trackId, positionMs, ids) }
        }
    }

    private fun updateProgressTicker(isPlaying: Boolean) {
        if (!isPlaying) {
            progressJob?.cancel()
            progressJob = null
            return
        }
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (true) {
                val mc = controller
                if (mc != null && mc.isPlaying) {
                    val pos = resolveDisplayedPosition(mc.currentPosition.coerceAtLeast(0L))
                    val dur = mc.duration.takeIf { it > 0L } ?: _progress.value.durationMs
                    _progress.value = PlaybackProgress(positionMs = pos, durationMs = dur)

                    val now = System.currentTimeMillis()
                    if (now - lastSaveTickMs >= 5_000L) {
                        lastSaveTickMs = now
                        val id = mc.currentMediaItem?.mediaId?.toLongOrNull() ?: -1L
                        if (id > 0L) {
                            launch(Dispatchers.IO) {
                                runCatching { appSettings.saveLastPlayback(id, pos) }
                            }
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    fun playTrack(track: TrackEntity, queue: List<TrackEntity> = listOf(track), startPositionMs: Long = 0L) {
        pendingSeekTargetMs = null
        val reqId = playRequestSeq.incrementAndGet()
        val effectiveQueue = if (queue.any { it.id == track.id }) queue else listOf(track) + queue
        effectiveQueue.forEach { trackCache[it.id] = it }
        val startIndex = effectiveQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)

        _progress.value = PlaybackProgress(positionMs = startPositionMs, durationMs = track.durationMs)
        _state.update {
            it.copy(
                currentTrack = track,
                queue = effectiveQueue,
                currentIndex = startIndex,
            )
        }

        val mc = controller ?: return
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                effectiveQueue.map { MediaArtworkHelper.buildTrackMediaItem(context, it) }
            }
            if (playRequestSeq.get() != reqId) return@launch
            mc.setMediaItems(items, startIndex, startPositionMs)
            mc.prepare()
            mc.play()
            persistQueueSnapshot(track.id, startPositionMs, effectiveQueue)
        }
    }

    fun addToQueue(track: TrackEntity) {
        trackCache[track.id] = track
        val mc = controller ?: return
        if (mc.mediaItemCount == 0) {
            playTrack(track)
            return
        }
        val updated = _state.value.queue + track
        _state.update { it.copy(queue = updated) }
        scope.launch {
            val item = withContext(Dispatchers.IO) {
                MediaArtworkHelper.buildTrackMediaItem(context, track)
            }
            mc.addMediaItem(item)
            _state.value.currentTrack?.let { persistQueueSnapshot(it.id, _progress.value.positionMs, updated) }
        }
    }

    fun playNext(track: TrackEntity) {
        trackCache[track.id] = track
        val mc = controller ?: return
        if (mc.mediaItemCount == 0) {
            playTrack(track)
            return
        }
        val insertIndex = (mc.currentMediaItemIndex + 1).coerceAtMost(mc.mediaItemCount)
        val updatedQueue = _state.value.queue.toMutableList().apply {
            add(insertIndex.coerceAtMost(size), track)
        }
        _state.update { it.copy(queue = updatedQueue) }
        scope.launch {
            val item = withContext(Dispatchers.IO) {
                MediaArtworkHelper.buildTrackMediaItem(context, track)
            }
            val safeIdx = (mc.currentMediaItemIndex + 1).coerceAtMost(mc.mediaItemCount)
            mc.addMediaItem(safeIdx, item)
            _state.value.currentTrack?.let { persistQueueSnapshot(it.id, _progress.value.positionMs, updatedQueue) }
        }
    }

    fun removeFromQueue(index: Int) {
        val mc = controller ?: return
        val currentQueue = _state.value.queue
        if (index !in currentQueue.indices) return
        mc.removeMediaItem(index)
        val updated = currentQueue.toMutableList().apply { removeAt(index) }
        _state.update { it.copy(queue = updated, currentIndex = mc.currentMediaItemIndex) }
        _state.value.currentTrack?.let { persistQueueSnapshot(it.id, _progress.value.positionMs, updated) }
    }

    fun removeTrackById(trackId: Long) {
        trackCache.remove(trackId)
        scope.launch(Dispatchers.Main.immediate) {
            val mc = controller
            val wasCurrent = _state.value.currentTrack?.id == trackId
            if (mc != null) {
                for (i in mc.mediaItemCount - 1 downTo 0) {
                    if (mc.getMediaItemAt(i).mediaId == trackId.toString()) {
                        mc.removeMediaItem(i)
                    }
                }
                if (mc.mediaItemCount == 0) {
                    mc.stop()
                }
            }
            _state.update { prev ->
                val newQueue = prev.queue.filterNot { it.id == trackId }
                val nextIndex = if (newQueue.isEmpty()) -1 else (mc?.currentMediaItemIndex ?: 0).coerceIn(0, newQueue.lastIndex)
                val nextTrack = if (wasCurrent) {
                    val activeId = mc?.currentMediaItem?.mediaId?.toLongOrNull()
                    newQueue.firstOrNull { it.id == activeId } ?: newQueue.getOrNull(nextIndex)
                } else prev.currentTrack
                if (wasCurrent) {
                    _progress.value = PlaybackProgress(0L, nextTrack?.durationMs ?: 0L)
                }
                prev.copy(
                    queue = newQueue,
                    currentTrack = nextTrack,
                    currentIndex = nextIndex,
                    isPlaying = newQueue.isNotEmpty() && (mc?.isPlaying ?: false),
                )
            }
            val current = _state.value.currentTrack
            if (current != null) {
                persistQueueSnapshot(current.id, _progress.value.positionMs, _state.value.queue)
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val mc = controller ?: return
        val currentQueue = _state.value.queue
        if (fromIndex !in currentQueue.indices || toIndex !in currentQueue.indices || fromIndex == toIndex) return
        mc.moveMediaItem(fromIndex, toIndex)
        val updated = currentQueue.toMutableList().apply {
            val item = removeAt(fromIndex)
            add(toIndex, item)
        }
        _state.update { it.copy(queue = updated, currentIndex = mc.currentMediaItemIndex) }
        _state.value.currentTrack?.let { persistQueueSnapshot(it.id, _progress.value.positionMs, updated) }
    }

    fun togglePlayPause() {
        val mc = controller ?: return
        if (mc.isPlaying) {
            mc.pause()
        } else {
            if (mc.mediaItemCount == 0) {
                val track = _state.value.currentTrack ?: return
                playTrack(track, _state.value.queue.ifEmpty { listOf(track) }, _progress.value.positionMs)
            } else {
                if (mc.playbackState == Player.STATE_ENDED) {
                    mc.seekTo(0L)
                }
                mc.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        val mc = controller ?: return
        val maxDur = _progress.value.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val safe = positionMs.coerceIn(0L, maxDur)
        pendingSeekTargetMs = safe
        pendingSeekUntilMs = System.currentTimeMillis() + 750L
        mc.seekTo(safe)
        _progress.update { it.copy(positionMs = safe) }
    }

    fun seekBy(deltaMs: Long) {
        val prog = _progress.value
        val target = (prog.positionMs + deltaMs).coerceIn(0L, prog.durationMs.coerceAtLeast(0L))
        seekTo(target)
    }

    fun skipNext() {
        val mc = controller ?: return
        pendingSeekTargetMs = null
        if (mc.hasNextMediaItem()) {
            mc.seekToNextMediaItem()
        } else if (mc.mediaItemCount > 0) {
            mc.seekTo(0, 0L)
        }
    }

    fun skipPrevious() {
        val mc = controller ?: return
        pendingSeekTargetMs = null
        if (mc.currentPosition > 4_000L) {
            seekTo(0L)
        } else if (mc.hasPreviousMediaItem()) {
            mc.seekToPreviousMediaItem()
        } else if (mc.mediaItemCount > 0) {
            seekTo(0L)
        }
    }

    fun toggleShuffle() {
        val mc = controller ?: return
        mc.shuffleModeEnabled = !mc.shuffleModeEnabled
        _state.update { it.copy(shuffleEnabled = mc.shuffleModeEnabled) }
    }

    fun cycleRepeatMode() {
        val mc = controller ?: return
        val current = _state.value.repeatMode
        val next = when (current) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
        pendingRepeatMode = next
        pendingRepeatUntilMs = System.currentTimeMillis() + 800L
        mc.repeatMode = next
        _state.update { it.copy(repeatMode = next) }
    }

    fun setPlaybackSpeed(speed: Float) {
        scope.launch(Dispatchers.IO) {
            appSettings.setPlaybackSpeed(speed)
        }
        _state.update { it.copy(playbackSpeed = speed) }
    }

    fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _state.update { it.copy(sleepTimerMinutesLeft = null) }
            return
        }
        sleepTimerJob = scope.launch {
            for (remaining in minutes downTo 1) {
                _state.update { it.copy(sleepTimerMinutesLeft = remaining) }
                delay(60_000L)
            }
            _state.update { it.copy(sleepTimerMinutesLeft = null) }
            controller?.pause()
        }
    }

    fun openFullPlayer() = _state.update { it.copy(isFullPlayerVisible = true) }
    fun closeFullPlayer() = _state.update { it.copy(isFullPlayerVisible = false) }

    fun notifyTrackUpdated(track: TrackEntity) {
        val prev = trackCache[track.id] ?: _state.value.currentTrack?.takeIf { it.id == track.id }
        val metadataChanged = prev == null ||
            prev.title != track.title ||
            prev.artist != track.artist ||
            prev.album != track.album ||
            prev.coverUri != track.coverUri

        trackCache[track.id] = track
        _state.update { state ->
            state.copy(
                currentTrack = if (state.currentTrack?.id == track.id) track else state.currentTrack,
                queue = state.queue.map { if (it.id == track.id) track else it },
            )
        }

        // Only push updates to Media3 when title/artist/album/cover actually changed (not on favorite toggle!),
        // and ALWAYS access MediaController on the Main thread to prevent wrong-thread crashes.
        if (!metadataChanged) return
        scope.launch(Dispatchers.IO) {
            val item = MediaArtworkHelper.buildTrackMediaItem(context, track)
            withContext(Dispatchers.Main.immediate) {
                val mc = controller ?: return@withContext
                val idx = (0 until mc.mediaItemCount).firstOrNull {
                    mc.getMediaItemAt(it).mediaId == track.id.toString()
                }
                if (idx != null) {
                    mc.replaceMediaItem(idx, item)
                }
            }
        }
    }
}
