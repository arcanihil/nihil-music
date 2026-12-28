package com.nihil.music.desktop

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

enum class StatsPeriod(val label: String) {
    DAY("День"),
    WEEK("Неделя"),
    MONTH("Месяц"),
    ALL("Всё время"),
}

data class ChartBucket(
    val label: String,
    val listenedMinutes: Float,
    val plays: Int,
)

data class TopTrackStat(
    val track: TrackEntity,
    val playCount: Int,
    val totalListenedMs: Long,
)

data class TopArtistStat(
    val artist: String,
    val playCount: Int,
    val totalListenedMs: Long,
    val uniqueTracks: Int,
)

data class StatsSnapshot(
    val period: StatsPeriod,
    val periodTitle: String,
    val totalListenedMs: Long,
    val totalPlays: Int,
    val uniqueTracks: Int,
    val completionRatePercent: Int,
    val skippedEarlyCount: Int,
    val deltaPercent: Int?,
    val streakDays: Int,
    val chartBuckets: List<ChartBucket>,
    val topTracks: List<TopTrackStat>,
    val topArtists: List<TopArtistStat>,
)

object DesktopStats {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val ruLocale = SongKey.ruLocale

    fun compute(data: DesktopLibraryData, period: StatsPeriod, offset: Int): StatsSnapshot {
        val today = LocalDate.now(zone)
        val bounds = computeBounds(period, offset, today)
        val trackMap = data.tracks.associateBy { it.id }

        val sessions = data.sessions.filter { it.startedAt in bounds.fromMs until bounds.toMs }
        val prevMs = if (period != StatsPeriod.ALL) {
            data.sessions.filter { it.startedAt in bounds.prevFromMs until bounds.prevToMs }.sumOf { it.listenedMs }
        } else 0L

        val totalMs = sessions.sumOf { it.listenedMs }
        val totalPlays = sessions.count { it.countedAsPlay }
        val uniqueTracks = sessions.filter { it.countedAsPlay }.map { it.trackId }.toSet().size
        val completed = sessions.count { it.isCompleted }
        val skippedEarly = sessions.count { it.skippedEarly }

        val deltaPercent = when {
            period == StatsPeriod.ALL -> null
            prevMs <= 0L && totalMs > 0L -> 100
            prevMs <= 0L -> null
            else -> (((totalMs - prevMs).toFloat() / prevMs) * 100f).toInt()
        }
        val completionRate = if (totalPlays > 0) {
            ((completed.toFloat() / totalPlays) * 100f).toInt().coerceIn(0, 100)
        } else 0

        // Top tracks: playCount DESC, totalListenedMs DESC
        val trackPlays = mutableMapOf<Long, Int>()
        val trackMs = mutableMapOf<Long, Long>()
        for (s in sessions) {
            if (s.listenedMs <= 0L) continue
            if (s.countedAsPlay) trackPlays[s.trackId] = (trackPlays[s.trackId] ?: 0) + 1
            trackMs[s.trackId] = (trackMs[s.trackId] ?: 0L) + s.listenedMs
        }
        val topTracks = trackMs.entries
            .mapNotNull { (tid, ms) ->
                val tr = trackMap[tid] ?: return@mapNotNull null
                TopTrackStat(track = tr, playCount = trackPlays[tid] ?: 0, totalListenedMs = ms)
            }
            .sortedWith(compareByDescending<TopTrackStat> { it.playCount }.thenByDescending { it.totalListenedMs })
            .take(12)

        // Top artists: Cyrillic case-insensitive grouping
        data class ArtistAgg(
            val nameCounts: MutableMap<String, Int> = mutableMapOf(),
            var playCount: Int = 0,
            var totalMs: Long = 0L,
            val uniqueIds: MutableSet<Long> = mutableSetOf(),
        )
        val aggMap = mutableMapOf<String, ArtistAgg>()
        for (s in sessions) {
            if (s.listenedMs <= 0L) continue
            val track = trackMap[s.trackId] ?: continue
            val rawName = track.artist.trim().ifBlank { "Неизвестный исполнитель" }
            val key = rawName.lowercase(ruLocale)
            val agg = aggMap.getOrPut(key) { ArtistAgg() }
            agg.nameCounts[rawName] = (agg.nameCounts[rawName] ?: 0) + 1
            if (s.countedAsPlay) agg.playCount++
            agg.totalMs += s.listenedMs
            agg.uniqueIds += s.trackId
        }
        val topArtists = aggMap.values
            .filter { it.totalMs > 0L }
            .map { agg ->
                TopArtistStat(
                    artist = agg.nameCounts.maxByOrNull { it.value }?.key ?: "Неизвестный исполнитель",
                    playCount = agg.playCount,
                    totalListenedMs = agg.totalMs,
                    uniqueTracks = agg.uniqueIds.size,
                )
            }
            .sortedWith(compareByDescending<TopArtistStat> { it.totalListenedMs }.thenByDescending { it.playCount })
            .take(12)

        return StatsSnapshot(
            period = period,
            periodTitle = bounds.title,
            totalListenedMs = totalMs,
            totalPlays = totalPlays,
            uniqueTracks = uniqueTracks,
            completionRatePercent = completionRate,
            skippedEarlyCount = skippedEarly,
            deltaPercent = deltaPercent,
            streakDays = calculateStreakDays(data.sessions, today),
            chartBuckets = buildBuckets(period, bounds.fromMs, sessions),
            topTracks = topTracks,
            topArtists = topArtists,
        )
    }

    fun loadArtistTracks(
        data: DesktopLibraryData,
        artistName: String,
        period: StatsPeriod,
        offset: Int,
    ): List<TopTrackStat> {
        val today = LocalDate.now(zone)
        val bounds = computeBounds(period, offset, today)
        val targetKey = artistName.trim().lowercase(ruLocale)
        val isUnknown = targetKey == "неизвестный исполнитель"

        val matching = data.tracks.filter { t ->
            val raw = t.artist.trim()
            if (isUnknown) raw.isBlank() || raw.lowercase(ruLocale) == targetKey
            else raw.lowercase(ruLocale) == targetKey
        }
        val sessions = data.sessions.filter { it.startedAt in bounds.fromMs until bounds.toMs }
        val plays = mutableMapOf<Long, Int>()
        val ms = mutableMapOf<Long, Long>()
        for (s in sessions) {
            if (s.listenedMs <= 0L) continue
            if (s.countedAsPlay) plays[s.trackId] = (plays[s.trackId] ?: 0) + 1
            ms[s.trackId] = (ms[s.trackId] ?: 0L) + s.listenedMs
        }
        return matching
            .map { t -> TopTrackStat(t, plays[t.id] ?: 0, ms[t.id] ?: 0L) }
            .sortedWith(
                compareByDescending<TopTrackStat> { it.playCount }
                    .thenByDescending { it.totalListenedMs }
                    .thenBy { it.track.title.lowercase(ruLocale) },
            )
    }

    private data class Bounds(
        val fromMs: Long,
        val toMs: Long,
        val prevFromMs: Long,
        val prevToMs: Long,
        val title: String,
    )

    private fun computeBounds(period: StatsPeriod, offset: Int, today: LocalDate): Bounds {
        val dayFmt = DateTimeFormatter.ofPattern("d MMMM yyyy", ruLocale)
        val shortFmt = DateTimeFormatter.ofPattern("d MMM", ruLocale)
        val monthFmt = DateTimeFormatter.ofPattern("LLLL yyyy", ruLocale)
        return when (period) {
            StatsPeriod.DAY -> {
                val target = today.plusDays(offset.toLong())
                val start = target.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = target.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val prev = target.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val label = when (offset) {
                    0 -> "Сегодня • ${target.format(shortFmt)}"
                    -1 -> "Вчера • ${target.format(shortFmt)}"
                    else -> target.format(dayFmt)
                }
                Bounds(start, end, prev, start, label)
            }
            StatsPeriod.WEEK -> {
                val ws = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(offset.toLong())
                val we = ws.plusDays(7)
                val prev = ws.minusWeeks(1)
                val startMs = ws.atStartOfDay(zone).toInstant().toEpochMilli()
                val endMs = we.atStartOfDay(zone).toInstant().toEpochMilli()
                val prevMs = prev.atStartOfDay(zone).toInstant().toEpochMilli()
                Bounds(startMs, endMs, prevMs, startMs, "${ws.format(shortFmt)} — ${we.minusDays(1).format(shortFmt)}")
            }
            StatsPeriod.MONTH -> {
                val ym = YearMonth.from(today).plusMonths(offset.toLong())
                val first = ym.atDay(1)
                val next = ym.plusMonths(1).atDay(1)
                val prev = ym.minusMonths(1).atDay(1)
                val label = first.format(monthFmt).replaceFirstChar { it.titlecase(ruLocale) }
                Bounds(
                    first.atStartOfDay(zone).toInstant().toEpochMilli(),
                    next.atStartOfDay(zone).toInstant().toEpochMilli(),
                    prev.atStartOfDay(zone).toInstant().toEpochMilli(),
                    first.atStartOfDay(zone).toInstant().toEpochMilli(),
                    label,
                )
            }
            StatsPeriod.ALL -> Bounds(0L, Long.MAX_VALUE / 2, 0L, 0L, "За всё время")
        }
    }

    private fun buildBuckets(
        period: StatsPeriod,
        fromMs: Long,
        sessions: List<PlaybackSessionEntity>,
    ): List<ChartBucket> = when (period) {
        StatsPeriod.DAY -> {
            val ms = LongArray(24); val plays = IntArray(24)
            sessions.forEach {
                val h = Instant.ofEpochMilli(it.startedAt).atZone(zone).hour
                ms[h] += it.listenedMs; if (it.countedAsPlay) plays[h]++
            }
            (0 until 24 step 2).map { h ->
                ChartBucket(
                    label = if (h % 4 == 0) String.format(Locale.US, "%02d", h) else "",
                    listenedMinutes = (ms[h] + ms[h + 1]) / 60_000f,
                    plays = plays[h] + plays[h + 1],
                )
            }
        }
        StatsPeriod.WEEK -> {
            val labels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
            val ms = LongArray(7); val plays = IntArray(7)
            sessions.forEach {
                val i = Instant.ofEpochMilli(it.startedAt).atZone(zone).dayOfWeek.value - 1
                ms[i] += it.listenedMs; if (it.countedAsPlay) plays[i]++
            }
            labels.mapIndexed { i, lbl -> ChartBucket(lbl, ms[i] / 60_000f, plays[i]) }
        }
        StatsPeriod.MONTH -> {
            val startDate = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate()
            val days = startDate.lengthOfMonth()
            val ms = LongArray(days); val plays = IntArray(days)
            sessions.forEach {
                val i = Instant.ofEpochMilli(it.startedAt).atZone(zone).dayOfMonth - 1
                if (i in 0 until days) {
                    ms[i] += it.listenedMs; if (it.countedAsPlay) plays[i]++
                }
            }
            (0 until days).map { i ->
                val d = i + 1
                ChartBucket(if (d == 1 || d % 5 == 0 || d == days) d.toString() else "", ms[i] / 60_000f, plays[i])
            }
        }
        StatsPeriod.ALL -> {
            val fmt = DateTimeFormatter.ofPattern("MMM", ruLocale)
            val grouped = sessions.groupBy { YearMonth.from(Instant.ofEpochMilli(it.startedAt).atZone(zone)) }.toSortedMap()
            grouped.entries.toList().takeLast(12).map { (ym, list) ->
                ChartBucket(ym.atDay(1).format(fmt).take(3), list.sumOf { it.listenedMs } / 60_000f, list.count { it.countedAsPlay })
            }
        }
    }

    private fun calculateStreakDays(sessions: List<PlaybackSessionEntity>, today: LocalDate): Int {
        val days = sessions.filter { it.listenedMs >= 10_000L }
            .map { Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() }
            .toSet()
        if (days.isEmpty()) return 0
        var cursor = if (today in days) today else today.minusDays(1)
        var streak = 0
        while (cursor in days) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }
}
