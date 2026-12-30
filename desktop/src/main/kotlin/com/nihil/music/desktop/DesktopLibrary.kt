package com.nihil.music.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.Desktop
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

data class ScanReport(
    val added: Int,
    val removedMissing: Int,
    val mergedDuplicates: Int,
)

class DesktopLibrary(
    private val storage: DesktopStorage,
    private val audioEngine: FfmpegAudioEngine,
) {
    private val probeJson = Json { ignoreUnknownKeys = true }

    fun scanFolders(
        current: DesktopLibraryData,
        folders: List<String>,
        onProgress: (String) -> Unit = {},
    ): Pair<DesktopLibraryData, ScanReport> {
        var nextTrackId = current.nextTrackId.coerceAtLeast((current.tracks.maxOfOrNull { it.id } ?: 0L) + 1L)
        val tracks = current.tracks.toMutableList()

        // 1. Remove missing local files (keep remote://backup metadata tracks so phone stats survive!)
        var removedMissing = 0
        val kept = mutableListOf<TrackEntity>()
        val removedIds = mutableSetOf<Long>()
        for (t in tracks) {
            val isRemoteMeta = t.uri.startsWith("remote://")
            if (isRemoteMeta) {
                kept += t
            } else {
                val fp = t.filePath
                if (!fp.isNullOrBlank() && File(fp).exists() && File(fp).length() > 0L) {
                    kept += t
                } else {
                    removedIds += t.id
                    removedMissing++
                }
            }
        }
        val cleanedPlaylistTracks = current.playlistTracks.filterNot { it.trackId in removedIds }
        val cleanedSessions = current.sessions.filterNot { it.trackId in removedIds }.toMutableList()

        // 2. Discover audio files across all watched folders
        val existingByPath = kept.filter { !it.filePath.isNullOrBlank() }
            .associateBy { SongKey.normalizePath(it.filePath!!) }.toMutableMap()
        val existingBySongKey = mutableMapOf<String, MutableList<TrackEntity>>()
        kept.forEach { t ->
            SongKey.dedupeKey(t)?.let { existingBySongKey.getOrPut(it) { mutableListOf() } += t }
        }

        val discovered = mutableListOf<File>()
        for (folderPath in folders) {
            val root = File(folderPath)
            if (!root.exists() || !root.isDirectory) continue
            root.walkTopDown()
                .maxDepth(6)
                .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in SongKey.audioExtensions }
                .forEach { discovered += it }
        }

        var added = 0
        var upgradedRemote = 0
        val total = discovered.size
        discovered.forEachIndexed { idx, file ->
            val normPath = SongKey.normalizePath(file.absolutePath)
            if (normPath in existingByPath) return@forEachIndexed

            if (idx % 10 == 0 || idx == total - 1) {
                onProgress("Сканирование: ${idx + 1}/$total — ${file.name}")
            }

            val meta = probeFileMetadata(file)
            val (artist, title) = SongKey.splitArtistAndTitle(meta.artist, meta.title.ifBlank { file.nameWithoutExtension })
            val coverPath = extractCoverArt(file, meta.durationMs)
            val sk = SongKey.dedupeKey(artist, title)

            // Check if a metadata-only backup track (from phone!) matches this file -> link it seamlessly!
            val matchedRemote = sk?.let { key ->
                existingBySongKey[key]?.firstOrNull { t ->
                    t.uri.startsWith("remote://") && SongKey.compatibleDuration(t.durationMs, meta.durationMs)
                }
            }
            if (matchedRemote != null) {
                val upgraded = matchedRemote.copy(
                    uri = file.toURI().toString(),
                    filePath = file.absolutePath,
                    coverUri = coverPath ?: matchedRemote.coverUri,
                    durationMs = if (meta.durationMs > 0L) meta.durationMs else matchedRemote.durationMs,
                    album = meta.album.ifBlank { matchedRemote.album },
                )
                val pos = kept.indexOfFirst { it.id == matchedRemote.id }
                if (pos >= 0) kept[pos] = upgraded
                existingByPath[normPath] = upgraded
                sk.let { k ->
                    existingBySongKey[k]?.let { list ->
                        val li = list.indexOfFirst { it.id == matchedRemote.id }
                        if (li >= 0) list[li] = upgraded
                    }
                }
                upgradedRemote++
                return@forEachIndexed
            }

            // Skip exact duplicate song already present locally
            val matchedLocal = sk?.let { key ->
                existingBySongKey[key]?.firstOrNull { t ->
                    !t.uri.startsWith("remote://") && SongKey.compatibleDuration(t.durationMs, meta.durationMs)
                }
            }
            if (matchedLocal != null) {
                if (!hasReadableCover(matchedLocal.coverUri) && coverPath != null) {
                    val upgraded = matchedLocal.copy(coverUri = coverPath)
                    val pos = kept.indexOfFirst { it.id == matchedLocal.id }
                    if (pos >= 0) kept[pos] = upgraded
                }
                return@forEachIndexed
            }

            val newTrack = TrackEntity(
                id = nextTrackId++,
                title = title.ifBlank { file.nameWithoutExtension },
                artist = artist,
                album = meta.album,
                durationMs = meta.durationMs,
                uri = file.toURI().toString(),
                filePath = file.absolutePath,
                coverUri = coverPath,
                sourceType = if (file.absolutePath.contains("NihilMusic", ignoreCase = true)) {
                    TrackEntity.SOURCE_OTHER
                } else TrackEntity.SOURCE_LOCAL,
                addedAt = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
            )
            kept += newTrack
            existingByPath[normPath] = newTrack
            sk?.let { existingBySongKey.getOrPut(it) { mutableListOf() } += newTrack }
            added++
        }

        val afterScan = current.copy(
            nextTrackId = nextTrackId,
            tracks = kept,
            playlistTracks = cleanedPlaylistTracks,
            sessions = cleanedSessions,
        )
        val (deduped, mergedDupes) = removeDuplicates(afterScan, deleteFiles = false)
        return deduped to ScanReport(added = added + upgradedRemote, removedMissing = removedMissing, mergedDuplicates = mergedDupes)
    }

    fun removeDuplicates(
        current: DesktopLibraryData,
        deleteFiles: Boolean = true,
    ): Pair<DesktopLibraryData, Int> {
        val tracks = current.tracks.toMutableList()
        val playlistRefs = current.playlistTracks.toMutableList()
        val sessions = current.sessions.toMutableList()
        var removedCount = 0

        val groups = tracks.groupBy { SongKey.dedupeKey(it) ?: "__unique_${it.id}" }
        val toRemoveIds = mutableSetOf<Long>()

        for ((key, group) in groups) {
            if (key.startsWith("__unique_") || group.size < 2) continue
            val clusters = mutableListOf<MutableList<TrackEntity>>()
            for (t in group) {
                val target = clusters.firstOrNull { cluster ->
                    cluster.any { SongKey.compatibleDuration(it.durationMs, t.durationMs) }
                }
                if (target != null) target += t else clusters += mutableListOf(t)
            }
            for (cluster in clusters) {
                if (cluster.size < 2) continue
                val sorted = cluster.sortedWith(
                    compareByDescending<TrackEntity> { if (!it.uri.startsWith("remote://")) 1 else 0 }
                        .thenByDescending { if (it.isFavorite) 1 else 0 }
                        .thenByDescending { if (hasReadableCover(it.coverUri)) 1 else 0 }
                        .thenByDescending { if (it.durationMs > 0L) 1 else 0 }
                        .thenBy { it.addedAt },
                )
                var keep = sorted.first()
                val dupes = sorted.drop(1)
                val anyFav = dupes.any { it.isFavorite }
                val bestCover = keep.coverUri?.takeIf(::hasReadableCover)
                    ?: dupes.firstNotNullOfOrNull { it.coverUri?.takeIf(::hasReadableCover) }
                val bestAlbum = keep.album.ifBlank { dupes.firstNotNullOfOrNull { it.album.takeIf(String::isNotBlank) }.orEmpty() }
                if ((anyFav && !keep.isFavorite) || bestCover != keep.coverUri || bestAlbum != keep.album) {
                    keep = keep.copy(isFavorite = keep.isFavorite || anyFav, coverUri = bestCover, album = bestAlbum)
                    val kIdx = tracks.indexOfFirst { it.id == keep.id }
                    if (kIdx >= 0) tracks[kIdx] = keep
                }

                for (old in dupes) {
                    // Reassign playlists
                    for (i in playlistRefs.indices) {
                        if (playlistRefs[i].trackId == old.id) {
                            playlistRefs[i] = playlistRefs[i].copy(trackId = keep.id)
                        }
                    }
                    // Reassign stats sessions
                    for (i in sessions.indices) {
                        if (sessions[i].trackId == old.id) {
                            sessions[i] = sessions[i].copy(trackId = keep.id)
                        }
                    }
                    toRemoveIds += old.id
                    removedCount++
                    if (deleteFiles && !old.filePath.isNullOrBlank() && old.filePath != keep.filePath) {
                        runCatching {
                            val f = File(old.filePath)
                            if (f.exists()) {
                                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)) {
                                    Desktop.getDesktop().moveToTrash(f)
                                } else {
                                    f.delete()
                                }
                            }
                        }
                    }
                }
            }
        }

        val finalTracks = tracks.filterNot { it.id in toRemoveIds }
        val finalRefs = playlistRefs.distinctBy { it.playlistId to it.trackId }
        return current.copy(
            tracks = finalTracks,
            playlistTracks = finalRefs,
            sessions = sessions,
        ) to removedCount
    }

    fun getArtistGroups(data: DesktopLibraryData): List<Pair<String, Int>> =
        data.tracks
            .filter { !it.uri.startsWith("remote://") }
            .map { it.artist.trim() }
            .filter { it.isNotBlank() }
            .groupBy { it }
            .map { (name, list) -> name to list.size }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.lowercase(SongKey.ruLocale) })

    fun mergeArtists(
        data: DesktopLibraryData,
        sourceNames: Set<String>,
        targetName: String,
    ): Pair<DesktopLibraryData, Int> {
        val clean = targetName.trim()
        if (clean.isBlank() || sourceNames.isEmpty()) return data to 0
        val normalized = sourceNames.map { it.trim().lowercase(SongKey.ruLocale) }.toSet()
        var changed = 0
        val updated = data.tracks.map { t ->
            if (t.artist.trim().lowercase(SongKey.ruLocale) in normalized && t.artist != clean) {
                changed++
                t.copy(artist = clean)
            } else t
        }
        return data.copy(tracks = updated) to changed
    }

    fun deleteTrackFromDisk(track: TrackEntity): Boolean {
        val fp = track.filePath ?: return true
        val file = File(fp)
        if (!file.exists()) return true
        return runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH)) {
                Desktop.getDesktop().moveToTrash(file)
            } else {
                file.delete()
            }
        }.getOrDefault(false)
    }

    fun hasReadableCover(coverUri: String?): Boolean {
        if (coverUri.isNullOrBlank()) return false
        val file = if (coverUri.startsWith("file:")) {
            runCatching { File(java.net.URI(coverUri)) }.getOrNull()
        } else {
            File(coverUri)
        }
        return file != null && file.exists() && file.length() > 0L
    }

    private data class ProbedMeta(
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L,
    )

    private fun probeFileMetadata(file: File): ProbedMeta = runCatching {
        val proc = ProcessBuilder(
            audioEngine.ffprobeBinary,
            "-v", "quiet",
            "-print_format", "json",
            "-show_format",
            file.absolutePath,
        ).redirectErrorStream(false).start()
        try {
            val errDrain = thread(isDaemon = true) {
                runCatching { proc.errorStream.bufferedReader(Charsets.UTF_8).use { while (it.readLine() != null) {} } }
            }
            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            if (!proc.waitFor(12, TimeUnit.SECONDS)) {
                proc.destroyForcibly()
                return ProbedMeta()
            }
            runCatching { errDrain.join(100L) }
            if (output.isBlank()) return ProbedMeta()
            val root = probeJson.parseToJsonElement(output).jsonObject
            val format = root["format"]?.jsonObject ?: return ProbedMeta()
            val durSec = format["duration"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0
            val tags = format["tags"]?.jsonObject
            fun tag(vararg keys: String): String {
                if (tags == null) return ""
                for ((k, v) in tags.entries) {
                    if (keys.any { k.equals(it, ignoreCase = true) }) {
                        val str = v.jsonPrimitive.content.trim()
                        if (str.isNotBlank()) return str
                    }
                }
                return ""
            }
            ProbedMeta(
                title = tag("title"),
                artist = tag("artist", "album_artist"),
                album = tag("album"),
                durationMs = (durSec * 1000.0).toLong().coerceAtLeast(0L),
            )
        } finally {
            runCatching { if (proc.isAlive) proc.destroyForcibly() }
        }
    }.getOrDefault(ProbedMeta())

    private fun extractCoverArt(file: File, durationMs: Long): String? {
        val key = SongKey.normalizePath(file.absolutePath).hashCode().toUInt().toString(16)
        val out = File(storage.coversDir, "cover_${key}_$durationMs.jpg")
        if (out.exists() && out.length() > 0L) return out.absolutePath
        return runCatching {
            val proc = ProcessBuilder(
                audioEngine.ffmpegBinary,
                "-v", "quiet",
                "-y",
                "-i", file.absolutePath,
                "-an",
                "-vcodec", "mjpeg",
                "-frames:v", "1",
                "-vf", "scale='min(480,iw)':-1",
                out.absolutePath,
            ).redirectErrorStream(true).start()
            try {
                proc.inputStream.bufferedReader(Charsets.UTF_8).use { while (it.readLine() != null) {} }
                if (!proc.waitFor(15, TimeUnit.SECONDS)) {
                    proc.destroyForcibly()
                }
            } finally {
                runCatching { if (proc.isAlive) proc.destroyForcibly() }
            }
            if (out.exists() && out.length() > 0L) out.absolutePath else {
                out.delete()
                null
            }
        }.getOrNull()
    }
}
