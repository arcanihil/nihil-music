package com.nihil.music.feature.stats

import android.content.Context
import androidx.room.withTransaction
import com.nihil.music.core.database.NihilDatabase
import com.nihil.music.core.database.PlaybackSessionEntity
import com.nihil.music.core.database.PlaylistDao
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.PlaylistTrackCrossRef
import com.nihil.music.core.database.StatsDao
import com.nihil.music.core.database.TopArtistStat
import com.nihil.music.core.database.TopTrackStat
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.shared.StatsCalculations
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

typealias StatsPeriod = com.nihil.music.shared.StatsPeriod
typealias ChartBucket = com.nihil.music.shared.ChartBucket

data class ArtistTrackItem(
    val track: TrackEntity,
    val playCount: Int,
    val totalListenedMs: Long,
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

@Serializable
data class NihilBackupData(
    val exportedAt: Long,
    val tracks: List<TrackEntity>,
    val playlists: List<PlaylistEntity>,
    val sessions: List<PlaybackSessionEntity>,
    val playlistTracks: List<PlaylistTrackCrossRef> = emptyList(),
)

@Singleton
class StatsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: NihilDatabase,
    private val statsDao: StatsDao,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val json: Json,
) {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val ruLocale = Locale.forLanguageTag("ru-RU")

    suspend fun loadStats(period: StatsPeriod, offset: Int): StatsSnapshot = withContext(Dispatchers.IO) {
        val today = LocalDate.now(zone)
        val (fromMs, toMs, prevFromMs, prevToMs, title) = computeBounds(period, offset, today)

        val raw = statsDao.getSummaryRaw(fromMs, toMs)
        val prevRaw = if (period != StatsPeriod.ALL) statsDao.getSummaryRaw(prevFromMs, prevToMs) else null

        val totalMs = raw.totalListenedMs ?: 0L
        val totalPlays = raw.totalPlays ?: 0
        val completed = raw.completedPlays ?: 0
        val prevMs = prevRaw?.totalListenedMs ?: 0L

        val deltaPercent = StatsCalculations.computeDeltaPercent(period, totalMs, prevMs)
        val completionRate = StatsCalculations.computeCompletionRate(totalPlays, completed)

        val sessions = statsDao.getSessionsInRange(fromMs, toMs)
        val buckets = buildBuckets(period, fromMs, toMs, sessions)
        val topTracks = statsDao.getTopTracks(fromMs, toMs, limit = 10)
        // Group artists case-insensitively in Kotlin because SQLite LOWER() is ASCII-only (misses Cyrillic like Арктида/АрктидА!)
        val aggregates = statsDao.getTrackAggregatesInRange(fromMs, toMs)
        val trackMap = trackDao.getAll().associateBy { it.id }
        data class ArtistAgg(
            val nameCounts: MutableMap<String, Int> = mutableMapOf(),
            var playCount: Int = 0,
            var totalMs: Long = 0L,
            val uniqueIds: MutableSet<Long> = mutableSetOf(),
        )
        val artistAggMap = mutableMapOf<String, ArtistAgg>()
        for (aggRow in aggregates) {
            if (aggRow.totalListenedMs <= 0L) continue
            val track = trackMap[aggRow.trackId] ?: continue
            val rawName = track.artist.trim().ifBlank { "Неизвестный исполнитель" }
            val key = rawName.lowercase(ruLocale)
            val agg = artistAggMap.getOrPut(key) { ArtistAgg() }
            agg.nameCounts[rawName] = (agg.nameCounts[rawName] ?: 0) + 1
            agg.playCount += aggRow.playCount
            agg.totalMs += aggRow.totalListenedMs
            agg.uniqueIds += aggRow.trackId
        }
        val topArtists = artistAggMap.values
            .filter { it.totalMs > 0L }
            .map { agg ->
                val displayName = agg.nameCounts.maxByOrNull { it.value }?.key ?: "Неизвестный исполнитель"
                TopArtistStat(
                    artist = displayName,
                    playCount = agg.playCount,
                    totalListenedMs = agg.totalMs,
                    uniqueTracks = agg.uniqueIds.size,
                )
            }
            .sortedWith(compareByDescending<TopArtistStat> { it.totalListenedMs }.thenByDescending { it.playCount })
            .take(10)
        val streak = calculateStreakDays(today)

        StatsSnapshot(
            period = period,
            periodTitle = title,
            totalListenedMs = totalMs,
            totalPlays = totalPlays,
            uniqueTracks = raw.uniqueTracks ?: 0,
            completionRatePercent = completionRate,
            skippedEarlyCount = raw.skippedEarlyCount ?: 0,
            deltaPercent = deltaPercent,
            streakDays = streak,
            chartBuckets = buckets,
            topTracks = topTracks,
            topArtists = topArtists,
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
                val prevStart = target.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val label = when (offset) {
                    0 -> "Сегодня • ${target.format(shortFmt)}"
                    -1 -> "Вчера • ${target.format(shortFmt)}"
                    else -> target.format(dayFmt)
                }
                Bounds(start, end, prevStart, start, label)
            }
            StatsPeriod.WEEK -> {
                val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    .plusWeeks(offset.toLong())
                val weekEnd = weekStart.plusDays(7)
                val prevStart = weekStart.minusWeeks(1)
                val startMs = weekStart.atStartOfDay(zone).toInstant().toEpochMilli()
                val endMs = weekEnd.atStartOfDay(zone).toInstant().toEpochMilli()
                val prevMs = prevStart.atStartOfDay(zone).toInstant().toEpochMilli()
                val label = "${weekStart.format(shortFmt)} — ${weekEnd.minusDays(1).format(shortFmt)}"
                Bounds(startMs, endMs, prevMs, startMs, label)
            }
            StatsPeriod.MONTH -> {
                val ym = YearMonth.from(today).plusMonths(offset.toLong())
                val first = ym.atDay(1)
                val next = ym.plusMonths(1).atDay(1)
                val prev = ym.minusMonths(1).atDay(1)
                val rawLabel = first.format(monthFmt).replaceFirstChar { it.titlecase(ruLocale) }
                Bounds(
                    first.atStartOfDay(zone).toInstant().toEpochMilli(),
                    next.atStartOfDay(zone).toInstant().toEpochMilli(),
                    prev.atStartOfDay(zone).toInstant().toEpochMilli(),
                    first.atStartOfDay(zone).toInstant().toEpochMilli(),
                    rawLabel,
                )
            }
            StatsPeriod.ALL -> {
                Bounds(0L, Long.MAX_VALUE / 2, 0L, 0L, "За всё время")
            }
        }
    }

    private fun buildBuckets(
        period: StatsPeriod,
        fromMs: Long,
        toMs: Long,
        sessions: List<PlaybackSessionEntity>,
    ): List<ChartBucket> = when (period) {
        StatsPeriod.DAY -> {
            val msByHour = LongArray(24)
            val playsByHour = IntArray(24)
            sessions.forEach { s ->
                val hour = Instant.ofEpochMilli(s.startedAt).atZone(zone).hour
                msByHour[hour] += s.listenedMs
                if (s.countedAsPlay) playsByHour[hour]++
            }
            // Group into 12 clean 2-hour intervals for readable bar charts
            (0 until 24 step 2).map { h ->
                val ms = msByHour[h] + msByHour[h + 1]
                val plays = playsByHour[h] + playsByHour[h + 1]
                ChartBucket(
                    label = if (h % 4 == 0) String.format(Locale.US, "%02d", h) else "",
                    listenedMinutes = ms / 60_000f,
                    plays = plays,
                )
            }
        }
        StatsPeriod.WEEK -> {
            val labels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
            val msByDay = LongArray(7)
            val playsByDay = IntArray(7)
            sessions.forEach { s ->
                val idx = Instant.ofEpochMilli(s.startedAt).atZone(zone).dayOfWeek.value - 1
                msByDay[idx] += s.listenedMs
                if (s.countedAsPlay) playsByDay[idx]++
            }
            labels.mapIndexed { idx, label ->
                ChartBucket(label = label, listenedMinutes = msByDay[idx] / 60_000f, plays = playsByDay[idx])
            }
        }
        StatsPeriod.MONTH -> {
            val startDate = Instant.ofEpochMilli(fromMs).atZone(zone).toLocalDate()
            val daysInMonth = startDate.lengthOfMonth()
            val msByDay = LongArray(daysInMonth)
            val playsByDay = IntArray(daysInMonth)
            sessions.forEach { s ->
                val dayIdx = Instant.ofEpochMilli(s.startedAt).atZone(zone).dayOfMonth - 1
                if (dayIdx in 0 until daysInMonth) {
                    msByDay[dayIdx] += s.listenedMs
                    if (s.countedAsPlay) playsByDay[dayIdx]++
                }
            }
            (0 until daysInMonth).map { i ->
                val d = i + 1
                ChartBucket(
                    label = if (d == 1 || (d % 5 == 0 && d < daysInMonth - 1) || d == daysInMonth) d.toString() else "",
                    listenedMinutes = msByDay[i] / 60_000f,
                    plays = playsByDay[i],
                )
            }
        }
        StatsPeriod.ALL -> {
            val monthFmt = DateTimeFormatter.ofPattern("MMM", ruLocale)
            val grouped = sessions.groupBy {
                YearMonth.from(Instant.ofEpochMilli(it.startedAt).atZone(zone))
            }.toSortedMap()
            grouped.entries.toList().takeLast(12).map { (ym, list) ->
                ChartBucket(
                    label = ym.atDay(1).format(monthFmt).take(3),
                    listenedMinutes = list.sumOf { it.listenedMs } / 60_000f,
                    plays = list.count { it.countedAsPlay },
                )
            }
        }
    }

    private suspend fun calculateStreakDays(today: LocalDate): Int {
        val dayStrings = statsDao.getListeningDaysLocal()
        if (dayStrings.isEmpty()) return 0
        val days = dayStrings.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
        var cursor = if (today in days) today else today.minusDays(1)
        var streak = 0
        while (cursor in days) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }

    suspend fun loadArtistTracks(
        artistName: String,
        period: StatsPeriod,
        offset: Int,
    ): List<ArtistTrackItem> = withContext(Dispatchers.IO) {
        val today = LocalDate.now(zone)
        val (fromMs, toMs, _, _, _) = computeBounds(period, offset, today)
        val targetKey = artistName.trim().lowercase(ruLocale)
        val isUnknownBucket = targetKey == "неизвестный исполнитель"

        val matchingTracks = trackDao.getAll().filter { track ->
            val raw = track.artist.trim()
            if (isUnknownBucket) {
                raw.isBlank() || raw.lowercase(ruLocale) == targetKey
            } else {
                raw.lowercase(ruLocale) == targetKey
            }
        }
        if (matchingTracks.isEmpty()) return@withContext emptyList()

        val aggByTrack = statsDao.getTrackAggregatesInRange(fromMs, toMs).associateBy { it.trackId }

        matchingTracks
            .map { track ->
                val agg = aggByTrack[track.id]
                ArtistTrackItem(
                    track = track,
                    playCount = agg?.playCount ?: 0,
                    totalListenedMs = agg?.totalListenedMs ?: 0L,
                )
            }
            .sortedWith(
                compareByDescending<ArtistTrackItem> { it.playCount }
                    .thenByDescending { it.totalListenedMs }
                    .thenBy { it.track.title.lowercase(ruLocale) },
            )
    }

    suspend fun exportJsonBackup(): File = withContext(Dispatchers.IO) {
        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(exportsDir, "nihil_music_backup_${LocalDate.now(zone)}.json")
        val payload = NihilBackupData(
            exportedAt = System.currentTimeMillis(),
            tracks = trackDao.getAll(),
            playlists = playlistDao.getAll(),
            sessions = statsDao.getAllSessions(),
            playlistTracks = playlistDao.getAllCrossRefs(),
        )
        file.writeText(json.encodeToString(payload))
        file
    }

    private fun csvSafeCell(raw: String): String {
        val clean = raw.replace('\r', ' ').replace('\n', ' ')
        val neutralized = if (clean.isNotEmpty() && clean[0] in charArrayOf('=', '+', '-', '@', '\t')) {
            "'$clean"
        } else {
            clean
        }
        return neutralized.replace("\"", "\"\"")
    }

    suspend fun exportSessionsCsv(): File = withContext(Dispatchers.IO) {
        val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(exportsDir, "nihil_stats_${LocalDate.now(zone)}.csv")
        val tracksById = trackDao.getAll().associateBy { it.id }
        val sessions = statsDao.getAllSessions()
        val fmt = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        file.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write("started_at,track,artist,listened_sec,duration_sec,counted_play,completed\n")
            sessions.forEach { s ->
                val track = tracksById[s.trackId]
                val dateStr = Instant.ofEpochMilli(s.startedAt).atZone(zone).format(fmt)
                val title = csvSafeCell(track?.title ?: "ID:${s.trackId}")
                val artist = csvSafeCell(track?.artist ?: "")
                writer.write("$dateStr,\"$title\",\"$artist\",${s.listenedMs / 1000},${s.trackDurationMs / 1000},${s.countedAsPlay},${s.isCompleted}\n")
            }
        }
        file
    }

    suspend fun importJsonBackup(rawJson: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val backup = json.decodeFromString<NihilBackupData>(rawJson)
            db.withTransaction {
                trackDao.insertAll(backup.tracks)
                playlistDao.insertAll(backup.playlists)
                if (backup.playlistTracks.isNotEmpty()) {
                    playlistDao.insertAllCrossRefs(backup.playlistTracks)
                }
                statsDao.insertSessionsIgnore(backup.sessions)
            }
            backup.sessions.size
        }
    }
}
