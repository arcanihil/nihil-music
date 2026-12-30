package com.nihil.music.feature.library

import android.content.Context
import android.provider.MediaStore
import androidx.room.withTransaction
import com.nihil.music.core.database.NihilDatabase
import com.nihil.music.core.database.PlaylistDao
import com.nihil.music.core.database.StatsMigrationHelper
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.shared.SongKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles transactional removal of missing tracks and merging of duplicate tracks
 * (by file path or normalized artist+title+duration), preserving playlists, covers, favorites, and stats.
 */
@Singleton
class LibraryDeduplicator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: NihilDatabase,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val statsMigrationHelper: StatsMigrationHelper,
    private val scanner: LibraryMediaScanner,
) {
    suspend fun removeMissingTracksLocked(snapshot: List<TrackEntity>): Int {
        val missingIds = mutableListOf<Long>()
        val stalePaths = mutableListOf<String>()
        for (track in snapshot) {
            if (!scanner.isTrackFileAccessible(track)) {
                missingIds += track.id
                track.filePath?.takeIf { it.isNotBlank() && it.contains("NihilMusic", ignoreCase = true) }?.let { stalePaths += it }
            }
        }
        if (missingIds.isNotEmpty()) {
            db.withTransaction {
                missingIds.chunked(500).forEach { chunk ->
                    trackDao.deleteByIds(chunk)
                }
            }
        }
        if (stalePaths.isNotEmpty()) {
            for (path in stalePaths.distinct()) {
                runCatching {
                    context.contentResolver.delete(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        "${MediaStore.Audio.Media.DATA} = ?",
                        arrayOf(path),
                    )
                }
            }
        }
        return missingIds.size
    }

    suspend fun deduplicateExistingTracks(): Int {
        val all = trackDao.getAll()
        val grouped = all.filter { !it.filePath.isNullOrBlank() }
            .groupBy { scanner.normalizePath(it.filePath!!) }
        val toUpdate = mutableListOf<TrackEntity>()
        val reassignments = mutableListOf<Pair<Long, Long>>()
        for ((_, dupes) in grouped) {
            if (dupes.size < 2) continue
            val sorted = dupes.sortedWith(
                compareByDescending<TrackEntity> { if (it.isFavorite) 1 else 0 }
                    .thenByDescending { scanner.coverPriority(it.coverUri) }
                    .thenByDescending { scanner.sourcePriority(it.sourceType) },
            )
            var keep = sorted.first()
            val rest = sorted.drop(1)
            val anyFav = rest.any { it.isFavorite }
            val bestCover = (listOf(keep) + rest)
                .maxByOrNull { scanner.coverPriority(it.coverUri) }
                ?.coverUri
                ?.takeIf(scanner::hasReadableCover)
                ?: keep.coverUri?.takeIf(scanner::hasReadableCover)
            if ((anyFav && !keep.isFavorite) || bestCover != keep.coverUri) {
                keep = keep.copy(isFavorite = keep.isFavorite || anyFav, coverUri = bestCover)
                toUpdate += keep
            }
            rest.forEach { old -> reassignments += old.id to keep.id }
        }
        if (toUpdate.isEmpty() && reassignments.isEmpty()) return 0
        db.withTransaction {
            if (toUpdate.isNotEmpty()) trackDao.updateAll(toUpdate)
            reassignments.forEach { (oldId, keepId) ->
                playlistDao.reassignTrackReferences(oldId, keepId)
                statsMigrationHelper.reassignTrackSessions(oldId, keepId)
            }
            reassignments.map { it.first }.chunked(500).forEach { chunk ->
                trackDao.deleteByIds(chunk)
            }
        }
        return reassignments.size
    }

    suspend fun removeDuplicateTracksLocked(deletePhysicalFiles: Boolean): Int {
        var removedCount = deduplicateExistingTracks()

        val remaining = trackDao.getAll()
        val bySongKey = remaining.groupBy { track ->
            SongKey.dedupeKey(track.artist, track.title) ?: "__unique_${track.id}"
        }
        val downloadsRoot = runCatching { scanner.getDownloadsDirectory().canonicalPath.lowercase() }.getOrNull()

        val toUpdate = mutableListOf<TrackEntity>()
        val reassignments = mutableListOf<Pair<Long, Long>>()
        val filesToDelete = mutableListOf<String>()

        for ((key, group) in bySongKey) {
            if (key.startsWith("__unique_") || group.size < 2) continue

            val clusters = mutableListOf<MutableList<TrackEntity>>()
            for (track in group) {
                val target = clusters.firstOrNull { cluster ->
                    cluster.any { other -> SongKey.isCompatibleDuration(track.durationMs, other.durationMs) }
                }
                if (target != null) target += track else clusters += mutableListOf(track)
            }

            for (cluster in clusters) {
                if (cluster.size < 2) continue
                val sorted = cluster.sortedWith(
                    compareByDescending<TrackEntity> { if (it.isFavorite) 1 else 0 }
                        .thenByDescending { scanner.coverPriority(it.coverUri) }
                        .thenByDescending { scanner.sourcePriority(it.sourceType) }
                        .thenByDescending { if (it.durationMs > 0L) 1 else 0 }
                        .thenBy { it.addedAt },
                )
                var keep = sorted.first()
                val keepPath = keep.filePath?.let(scanner::normalizePath)
                val dupes = sorted.drop(1)

                val anyFav = dupes.any { it.isFavorite }
                val bestCover = (listOf(keep) + dupes)
                    .maxByOrNull { scanner.coverPriority(it.coverUri) }
                    ?.coverUri
                    ?.takeIf(scanner::hasReadableCover)
                    ?: keep.coverUri?.takeIf(scanner::hasReadableCover)
                val bestAlbum = keep.album.ifBlank { dupes.firstNotNullOfOrNull { it.album.takeIf(String::isNotBlank) }.orEmpty() }
                if ((anyFav && !keep.isFavorite) || bestCover != keep.coverUri || bestAlbum != keep.album) {
                    keep = keep.copy(
                        isFavorite = keep.isFavorite || anyFav,
                        coverUri = bestCover,
                        album = bestAlbum,
                    )
                    toUpdate += keep
                }

                for (old in dupes) {
                    reassignments += old.id to keep.id
                    if (deletePhysicalFiles) {
                        val oldPathRaw = old.filePath
                        if (!oldPathRaw.isNullOrBlank() && downloadsRoot != null) {
                            val oldPathNorm = scanner.normalizePath(oldPathRaw)
                            if (oldPathNorm != keepPath && oldPathNorm.startsWith(downloadsRoot)) {
                                filesToDelete += oldPathRaw
                            }
                        }
                    }
                }
            }
        }

        if (toUpdate.isNotEmpty() || reassignments.isNotEmpty()) {
            db.withTransaction {
                if (toUpdate.isNotEmpty()) trackDao.updateAll(toUpdate)
                reassignments.forEach { (oldId, keepId) ->
                    playlistDao.reassignTrackReferences(oldId, keepId)
                    statsMigrationHelper.reassignTrackSessions(oldId, keepId)
                }
                reassignments.map { it.first }.chunked(500).forEach { chunk ->
                    trackDao.deleteByIds(chunk)
                }
            }
            removedCount += reassignments.size
        }

        filesToDelete.forEach { path ->
            runCatching { File(path).delete() }
        }
        return removedCount
    }
}
