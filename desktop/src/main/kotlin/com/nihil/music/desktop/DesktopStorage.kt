package com.nihil.music.desktop

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class MergeReport(
    val tracksMatched: Int,
    val tracksAddedAsMetadataOnly: Int,
    val playlistsMerged: Int,
    val sessionsAdded: Int,
    val sessionsSkippedDuplicates: Int,
)

class DesktopStorage {
    val appDir: File = run {
        val appData = System.getenv("APPDATA")
        val base = if (!appData.isNullOrBlank()) File(appData, "NihilMusic")
        else File(System.getProperty("user.home"), ".nihil-music")
        base.apply { mkdirs() }
    }

    val coversDir: File = File(appDir, "covers").apply { mkdirs() }
    private val libraryFile = File(appDir, "library.json")
    private val settingsFile = File(appDir, "settings.json")

    val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    fun loadLibrary(): DesktopLibraryData = synchronized(lock) {
        if (!libraryFile.exists()) return DesktopLibraryData()
        runCatching {
            json.decodeFromString<DesktopLibraryData>(libraryFile.readText(Charsets.UTF_8))
        }.getOrElse { DesktopLibraryData() }
    }

    fun saveLibrary(data: DesktopLibraryData) = synchronized(lock) {
        atomicWrite(libraryFile, json.encodeToString(data))
    }

    fun loadSettings(): DesktopSettings = synchronized(lock) {
        if (!settingsFile.exists()) {
            val defaultMusic = defaultMusicFolders()
            return DesktopSettings(musicFolders = defaultMusic)
        }
        runCatching {
            json.decodeFromString<DesktopSettings>(settingsFile.readText(Charsets.UTF_8))
        }.getOrElse { DesktopSettings(musicFolders = defaultMusicFolders()) }
    }

    fun saveSettings(settings: DesktopSettings) = synchronized(lock) {
        atomicWrite(settingsFile, json.encodeToString(settings))
    }

    fun defaultMusicFolders(): List<String> {
        val home = System.getProperty("user.home")
        val candidates = listOf(
            File(home, "Music"),
            File(home, "Music/NihilMusic"),
        )
        return candidates.filter { it.exists() && it.isDirectory }.map { it.absolutePath }.distinct()
    }

    /**
     * Exports a standard NihilBackupData JSON file 100% readable by Android Nihil Music.
     */
    fun exportBackup(library: DesktopLibraryData, destFile: File) {
        val backup = NihilBackupData(
            exportedAt = System.currentTimeMillis(),
            tracks = library.tracks,
            playlists = library.playlists,
            sessions = library.sessions,
        )
        destFile.parentFile?.mkdirs()
        destFile.writeText(json.encodeToString(backup), Charsets.UTF_8)
    }

    fun exportCsv(library: DesktopLibraryData, destFile: File) {
        val tracksById = library.tracks.associateBy { it.id }
        val zone = ZoneId.systemDefault()
        val fmt = DateTimeFormatter.ISO_OFFSET_DATE_TIME
        val sb = StringBuilder("started_at,track,artist,listened_sec,duration_sec,counted_play,completed\n")
        for (s in library.sessions) {
            val track = tracksById[s.trackId]
            val dateStr = Instant.ofEpochMilli(s.startedAt).atZone(zone).format(fmt)
            val title = (track?.title ?: "ID:${s.trackId}").replace("\"", "\"\"")
            val artist = (track?.artist ?: "").replace("\"", "\"\"")
            sb.append("$dateStr,\"$title\",\"$artist\",${s.listenedMs / 1000},${s.trackDurationMs / 1000},${s.countedAsPlay},${s.isCompleted}\n")
        }
        destFile.parentFile?.mkdirs()
        destFile.writeText(sb.toString(), Charsets.UTF_8)
    }

    /**
     * Smart cross-device merge: imports an Android/Desktop NihilBackupData JSON into [current],
     * matching tracks by normalized (artist, title, duration ±4s) and deduplicating listening sessions
     * by (songKey, startedAt, listenedMs) so re-importing the same backup NEVER double-counts stats!
     */
    fun mergeBackup(
        current: DesktopLibraryData,
        rawJson: String,
    ): Pair<DesktopLibraryData, MergeReport> {
        val backup = json.decodeFromString<NihilBackupData>(rawJson)
        val tracks = current.tracks.toMutableList()
        var nextTrackId = current.nextTrackId.coerceAtLeast((tracks.maxOfOrNull { it.id } ?: 0L) + 1L)
        val playlists = current.playlists.toMutableList()
        var nextPlaylistId = current.nextPlaylistId.coerceAtLeast((playlists.maxOfOrNull { it.id } ?: 0L) + 1L)
        val sessions = current.sessions.toMutableList()
        var nextSessionId = current.nextSessionId.coerceAtLeast((sessions.maxOfOrNull { it.id } ?: 0L) + 1L)

        // Index local tracks by songKey
        val byKey = mutableMapOf<String, MutableList<Int>>() // key -> indices in tracks
        tracks.forEachIndexed { idx, t ->
            SongKey.dedupeKey(t)?.let { byKey.getOrPut(it) { mutableListOf() } += idx }
        }

        val remoteIdToLocalId = mutableMapOf<Long, Long>()
        var tracksMatched = 0
        var tracksAddedMeta = 0

        for (rt in backup.tracks) {
            val rk = SongKey.dedupeKey(rt)
            val matchIdx = rk?.let { k ->
                byKey[k]?.firstOrNull { idx -> SongKey.compatibleDuration(tracks[idx].durationMs, rt.durationMs) }
            }
            if (matchIdx != null) {
                val existing = tracks[matchIdx]
                if (rt.isFavorite && !existing.isFavorite) {
                    tracks[matchIdx] = existing.copy(isFavorite = true)
                }
                remoteIdToLocalId[rt.id] = existing.id
                tracksMatched++
            } else {
                // Keep as metadata-only entry so historical phone stats still appear in Хроники
                // even before the user copies the audio file over!
                val assignedId = nextTrackId++
                val metaTrack = rt.copy(
                    id = assignedId,
                    uri = "remote://backup/${rt.id}",
                    filePath = null,
                    coverUri = null,
                )
                val newIdx = tracks.size
                tracks += metaTrack
                rk?.let { byKey.getOrPut(it) { mutableListOf() } += newIdx }
                remoteIdToLocalId[rt.id] = assignedId
                tracksAddedMeta++
            }
        }

        // Merge playlists by normalized name
        var playlistsMerged = 0
        val existingPlaylistNames = playlists.map { SongKey.normalize(it.name) }.toMutableSet()
        for (rp in backup.playlists) {
            val norm = SongKey.normalize(rp.name)
            if (norm.isNotBlank() && norm !in existingPlaylistNames) {
                playlists += rp.copy(id = nextPlaylistId++)
                existingPlaylistNames += norm
                playlistsMerged++
            }
        }

        // Build deduplication set for existing sessions: (songKeyOrId, startedAt, listenedMs)
        val localTracksById = tracks.associateBy { it.id }
        fun sessionFingerprint(s: PlaybackSessionEntity): String {
            val t = localTracksById[s.trackId]
            val key = t?.let { SongKey.dedupeKey(it) } ?: "id:${s.trackId}"
            return "$key|${s.startedAt}|${s.listenedMs}"
        }
        val existingSessionKeys = sessions.map(::sessionFingerprint).toHashSet()

        var sessionsAdded = 0
        var sessionsSkipped = 0
        for (rs in backup.sessions) {
            val mappedTrackId = remoteIdToLocalId[rs.trackId] ?: continue
            val candidate = rs.copy(id = nextSessionId, trackId = mappedTrackId)
            val fp = sessionFingerprint(candidate)
            if (existingSessionKeys.add(fp)) {
                sessions += candidate
                nextSessionId++
                sessionsAdded++
            } else {
                sessionsSkipped++
            }
        }

        val updated = current.copy(
            nextTrackId = nextTrackId,
            nextPlaylistId = nextPlaylistId,
            nextSessionId = nextSessionId,
            tracks = tracks,
            playlists = playlists,
            sessions = sessions,
        )
        return updated to MergeReport(
            tracksMatched = tracksMatched,
            tracksAddedAsMetadataOnly = tracksAddedMeta,
            playlistsMerged = playlistsMerged,
            sessionsAdded = sessionsAdded,
            sessionsSkippedDuplicates = sessionsSkipped,
        )
    }

    fun suggestBackupFileName(): String = "nihil_music_pc_backup_${LocalDate.now()}.json"
    fun suggestCsvFileName(): String = "nihil_stats_pc_${LocalDate.now()}.csv"

    private fun atomicWrite(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        runCatching {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.onFailure {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
