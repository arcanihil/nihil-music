package com.nihil.music.feature.stats

import android.os.SystemClock
import com.nihil.music.core.database.PlaybackSessionEntity
import com.nihil.music.core.database.StatsDao
import com.nihil.music.shared.PlaybackSessionEngine
import com.nihil.music.shared.PlaybackSessionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks real elapsed listening time per track play session via shared monotonic [PlaybackSessionEngine].
 */
@Singleton
class PlaybackTracker @Inject constructor(
    private val statsDao: StatsDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val engine = PlaybackSessionEngine(
        nowWallMs = { System.currentTimeMillis() },
        nowMonoMs = { SystemClock.elapsedRealtime() },
    )

    fun onTrackChanged(newTrackId: Long, durationMs: Long, isPlayingNow: Boolean) {
        persist(engine.onTrackChanged(newTrackId, durationMs, isPlayingNow))
    }

    fun updateDuration(trackId: Long, durationMs: Long) {
        engine.updateDuration(trackId, durationMs)
    }

    fun onIsPlayingChanged(
        isPlaying: Boolean,
        currentTrackId: Long = -1L,
        durationMs: Long = 0L,
    ) {
        engine.onIsPlayingChanged(isPlaying, currentTrackId, durationMs)
    }

    fun onTrackEnded() {
        persist(engine.onTrackEnded())
    }

    fun flush() {
        persist(engine.flush())
    }

    private fun persist(result: PlaybackSessionResult?) {
        if (result == null) return
        val entity = PlaybackSessionEntity(
            trackId = result.trackId,
            startedAt = result.startedAt,
            endedAt = result.endedAt,
            listenedMs = result.listenedMs,
            trackDurationMs = result.trackDurationMs,
            isCompleted = result.isCompleted,
            countedAsPlay = result.countedAsPlay,
            skippedEarly = result.skippedEarly,
        )
        scope.launch {
            runCatching { statsDao.insertSession(entity) }
        }
    }
}
