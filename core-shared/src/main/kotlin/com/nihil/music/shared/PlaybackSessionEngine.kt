package com.nihil.music.shared

data class PlaybackSessionResult(
    val trackId: Long,
    val startedAt: Long,
    val endedAt: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    val isCompleted: Boolean,
    val countedAsPlay: Boolean,
    val skippedEarly: Boolean,
)

/**
 * Pure-Kotlin listening session accumulator using monotonic clock deltas
 * so wall-clock adjustments cannot corrupt listening statistics.
 */
class PlaybackSessionEngine(
    private val nowWallMs: () -> Long = { System.currentTimeMillis() },
    private val nowMonoMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lock = Any()

    private var activeTrackId: Long = -1L
    private var activeDurationMs: Long = 0L
    private var sessionStartedAtWall: Long = 0L
    private var accumulatedPlayMs: Long = 0L
    private var playingSinceMono: Long? = null
    private var reachedEnd: Boolean = false

    fun onTrackChanged(newTrackId: Long, durationMs: Long, isPlayingNow: Boolean): PlaybackSessionResult? {
        synchronized(lock) {
            val toFlush = buildSessionAndResetLocked(endedEarly = true)
            if (newTrackId > 0L) {
                activeTrackId = newTrackId
                activeDurationMs = durationMs.coerceAtLeast(0L)
                sessionStartedAtWall = nowWallMs()
                accumulatedPlayMs = 0L
                playingSinceMono = if (isPlayingNow) nowMonoMs() else null
                reachedEnd = false
            }
            return toFlush
        }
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
            val nowMono = nowMonoMs()
            if (isPlaying) {
                if (activeTrackId <= 0L && currentTrackId > 0L) {
                    activeTrackId = currentTrackId
                    activeDurationMs = durationMs.coerceAtLeast(0L)
                    sessionStartedAtWall = nowWallMs()
                    accumulatedPlayMs = 0L
                    playingSinceMono = nowMono
                    reachedEnd = false
                } else if (activeTrackId > 0L && playingSinceMono == null) {
                    playingSinceMono = nowMono
                }
            } else if (activeTrackId > 0L) {
                accumulateLocked(nowMono)
                playingSinceMono = null
            }
        }
    }

    fun onTrackEnded(): PlaybackSessionResult? = synchronized(lock) {
        reachedEnd = true
        buildSessionAndResetLocked(endedEarly = false)
    }

    fun flush(): PlaybackSessionResult? = synchronized(lock) {
        buildSessionAndResetLocked(endedEarly = true)
    }

    private fun accumulateLocked(nowMono: Long) {
        val started = playingSinceMono ?: return
        val delta = (nowMono - started).coerceAtLeast(0L)
        if (delta in 1..MAX_SINGLE_TICK_MS) {
            accumulatedPlayMs += delta
        }
    }

    private fun buildSessionAndResetLocked(endedEarly: Boolean): PlaybackSessionResult? {
        if (activeTrackId <= 0L) return null
        val nowMono = nowMonoMs()
        val nowWall = nowWallMs()
        accumulateLocked(nowMono)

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
        playingSinceMono = null
        reachedEnd = false

        if (listened < MIN_SESSION_MS) return null

        return PlaybackSessionResult(
            trackId = trackId,
            startedAt = startedAt,
            endedAt = nowWall,
            listenedMs = listened,
            trackDurationMs = duration,
            isCompleted = completed,
            countedAsPlay = counted,
            skippedEarly = skippedEarly,
        )
    }

    companion object {
        private const val MIN_SESSION_MS = 3_000L
        private const val MIN_COUNT_PLAY_MS = 30_000L
        private const val SKIP_EARLY_THRESHOLD_MS = 15_000L
        private const val MAX_SINGLE_TICK_MS = 6L * 60L * 60L * 1000L
    }
}
