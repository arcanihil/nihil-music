package com.nihil.music.feature.stats

import com.nihil.music.core.database.PlaybackSessionEntity
import com.nihil.music.core.database.StatsDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks real elapsed listening time per track play session.
 * Seeking forward does NOT inflate listening time; only actual playback ticks count.
 */
@Singleton
class PlaybackTracker @Inject constructor(
    private val statsDao: StatsDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private var activeTrackId: Long = -1L
    private var activeDurationMs: Long = 0L
    private var sessionStartedAtWall: Long = 0L
    private var accumulatedPlayMs: Long = 0L
    private var playingSinceWall: Long? = null
    private var reachedEnd: Boolean = false

    fun onTrackChanged(newTrackId: Long, durationMs: Long, isPlayingNow: Boolean) {
        val toFlush: PlaybackSessionEntity?
        synchronized(lock) {
            toFlush = buildSessionAndResetLocked(endedEarly = true)
            if (newTrackId > 0L) {
                val now = System.currentTimeMillis()
                activeTrackId = newTrackId
                activeDurationMs = durationMs.coerceAtLeast(0L)
                sessionStartedAtWall = now
                accumulatedPlayMs = 0L
                playingSinceWall = if (isPlayingNow) now else null
                reachedEnd = false
            }
        }
        persist(toFlush)
    }

    fun updateDuration(trackId: Long, durationMs: Long) {
        if (trackId <= 0L || durationMs <= 0L) return
        synchronized(lock) {
            if (activeTrackId == trackId) {
                activeDurationMs = durationMs
            }
        }
    }

    fun onIsPlayingChanged(
        isPlaying: Boolean,
        currentTrackId: Long = -1L,
        durationMs: Long = 0L,
    ) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (isPlaying) {
                // Replaying the same track after STATE_ENDED / flush must start a fresh tracking session!
                if (activeTrackId <= 0L && currentTrackId > 0L) {
                    activeTrackId = currentTrackId
                    activeDurationMs = durationMs.coerceAtLeast(0L)
                    sessionStartedAtWall = now
                    accumulatedPlayMs = 0L
                    playingSinceWall = now
                    reachedEnd = false
                } else if (activeTrackId > 0L && playingSinceWall == null) {
                    playingSinceWall = now
                }
            } else if (activeTrackId > 0L) {
                accumulateLocked(now)
                playingSinceWall = null
            }
        }
    }

    fun onTrackEnded() {
        val toFlush: PlaybackSessionEntity?
        synchronized(lock) {
            reachedEnd = true
            toFlush = buildSessionAndResetLocked(endedEarly = false)
        }
        persist(toFlush)
    }

    fun flush() {
        val toFlush: PlaybackSessionEntity?
        synchronized(lock) {
            toFlush = buildSessionAndResetLocked(endedEarly = true)
        }
        persist(toFlush)
    }

    private fun accumulateLocked(now: Long) {
        val started = playingSinceWall ?: return
        val delta = (now - started).coerceAtLeast(0L)
        // Guard against clock jumps or sleeping device glitches
        if (delta in 1..MAX_SINGLE_TICK_MS) {
            accumulatedPlayMs += delta
        }
    }

    private fun buildSessionAndResetLocked(endedEarly: Boolean): PlaybackSessionEntity? {
        if (activeTrackId <= 0L) return null
        val now = System.currentTimeMillis()
        accumulateLocked(now)

        val listened = accumulatedPlayMs
        val duration = activeDurationMs
        val trackId = activeTrackId
        val startedAt = sessionStartedAtWall
        val completed = reachedEnd || (duration > 0L && listened >= (duration * 0.85f).toLong())
        val counted = listened >= MIN_COUNT_PLAY_MS || (duration > 0L && listened >= (duration * 0.50f).toLong())
        val skippedEarly = endedEarly && !counted && listened >= MIN_SESSION_MS && listened < SKIP_EARLY_THRESHOLD_MS

        activeTrackId = -1L
        activeDurationMs = 0L
        sessionStartedAtWall = 0L
        accumulatedPlayMs = 0L
        playingSinceWall = null
        reachedEnd = false

        if (listened < MIN_SESSION_MS) return null

        return PlaybackSessionEntity(
            trackId = trackId,
            startedAt = startedAt,
            endedAt = now,
            listenedMs = listened,
            trackDurationMs = duration,
            isCompleted = completed,
            countedAsPlay = counted,
            skippedEarly = skippedEarly,
        )
    }

    private fun persist(session: PlaybackSessionEntity?) {
        if (session == null) return
        scope.launch {
            runCatching { statsDao.insertSession(session) }
        }
    }

    companion object {
        private const val MIN_SESSION_MS = 3_000L
        private const val MIN_COUNT_PLAY_MS = 30_000L
        private const val SKIP_EARLY_THRESHOLD_MS = 15_000L
        private const val MAX_SINGLE_TICK_MS = 6L * 60L * 60L * 1000L
    }
}
