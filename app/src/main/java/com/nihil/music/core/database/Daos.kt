package com.nihil.music.core.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class TopTrackStat(
    val trackId: Long,
    val title: String,
    val artist: String,
    val coverUri: String?,
    val playCount: Int,
    val totalListenedMs: Long,
)

data class TopArtistStat(
    val artist: String,
    val playCount: Int,
    val totalListenedMs: Long,
    val uniqueTracks: Int,
)

data class PeriodSummaryRaw(
    val totalListenedMs: Long?,
    val totalPlays: Int?,
    val uniqueTracks: Int?,
    val completedPlays: Int?,
    val skippedEarlyCount: Int?,
)

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks ORDER BY addedAt DESC")
    fun observeAll(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY addedAt DESC")
    suspend fun getAll(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE isFavorite = 1 ORDER BY addedAt DESC")
    fun observeFavorites(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE uri = :uri LIMIT 1")
    suspend fun getByUri(uri: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE filePath = :path LIMIT 1")
    suspend fun getByFilePath(path: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE title LIKE '%' || :query || '%' OR artist LIKE '%' || :query || '%' OR album LIKE '%' || :query || '%' ORDER BY title ASC")
    fun search(query: String): Flow<List<TrackEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(tracks: List<TrackEntity>): List<Long>

    @Update
    suspend fun update(track: TrackEntity)

    @Update
    suspend fun updateAll(tracks: List<TrackEntity>)

    @Query("UPDATE tracks SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE tracks SET title = :title, artist = :artist, album = :album WHERE id = :id")
    suspend fun updateMetadata(id: Long, title: String, artist: String, album: String)

    @Query("UPDATE tracks SET artist = :targetArtist WHERE id IN (:ids)")
    suspend fun updateArtistForIds(ids: List<Long>, targetArtist: String)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM tracks")
    fun observeCount(): Flow<Int>
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    suspend fun getAll(): List<PlaylistEntity>

    @Insert
    suspend fun insert(playlist: PlaylistEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(playlists: List<PlaylistEntity>)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addTrackToPlaylist(ref: PlaylistTrackCrossRef)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addTracksToPlaylist(refs: List<PlaylistTrackCrossRef>)

    @Query("SELECT * FROM playlist_tracks")
    suspend fun getAllCrossRefs(): List<PlaylistTrackCrossRef>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllCrossRefs(refs: List<PlaylistTrackCrossRef>)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long)

    @Query(
        """
        SELECT t.* FROM tracks t
        INNER JOIN playlist_tracks pt ON pt.trackId = t.id
        WHERE pt.playlistId = :playlistId
        ORDER BY pt.position ASC, t.title ASC
        """,
    )
    fun observeTracksForPlaylist(playlistId: Long): Flow<List<TrackEntity>>

    @Query("SELECT COUNT(*) FROM playlist_tracks WHERE playlistId = :playlistId")
    fun observeTrackCount(playlistId: Long): Flow<Int>

    @Query("SELECT playlistId, COUNT(*) AS count FROM playlist_tracks GROUP BY playlistId")
    fun observeAllTrackCounts(): Flow<List<PlaylistCountRow>>

    @Query(
        """
        SELECT pt.playlistId AS playlistId, t.coverUri AS coverUri
        FROM playlist_tracks pt
        INNER JOIN tracks t ON t.id = pt.trackId
        WHERE t.coverUri IS NOT NULL AND t.coverUri != ''
        ORDER BY pt.position ASC, t.addedAt DESC
        """,
    )
    fun observeAllPlaylistTrackCovers(): Flow<List<PlaylistCoverRow>>

    @Query("UPDATE OR IGNORE playlist_tracks SET trackId = :keepTrackId WHERE trackId = :oldTrackId")
    suspend fun reassignTrackReferences(oldTrackId: Long, keepTrackId: Long)
}

data class PlaylistCountRow(
    val playlistId: Long,
    val count: Int,
)

data class PlaylistCoverRow(
    val playlistId: Long,
    val coverUri: String,
)

@Dao
interface StatsMigrationHelper {
    @Query("UPDATE playback_sessions SET trackId = :keepTrackId WHERE trackId = :oldTrackId")
    suspend fun reassignTrackSessions(oldTrackId: Long, keepTrackId: Long)
}

data class TrackPlayCount(
    val trackId: Long,
    val playCount: Int,
)

data class TrackAggregateStat(
    val trackId: Long,
    val playCount: Int,
    val totalListenedMs: Long,
)

@Dao
interface StatsDao {
    @Insert
    suspend fun insertSession(session: PlaybackSessionEntity): Long

    @Insert
    suspend fun insertSessions(sessions: List<PlaybackSessionEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSessionsIgnore(sessions: List<PlaybackSessionEntity>)

    @Query("SELECT trackId, SUM(CASE WHEN countedAsPlay = 1 THEN 1 ELSE 0 END) AS playCount FROM playback_sessions GROUP BY trackId")
    fun observePlayCountsByTrack(): Flow<List<TrackPlayCount>>

    @Query("SELECT * FROM playback_sessions ORDER BY startedAt DESC")
    suspend fun getAllSessions(): List<PlaybackSessionEntity>

    @Query(
        """
        SELECT * FROM playback_sessions
        WHERE startedAt >= :fromMs AND startedAt < :toMs
        ORDER BY startedAt ASC
        """,
    )
    suspend fun getSessionsInRange(fromMs: Long, toMs: Long): List<PlaybackSessionEntity>

    @Query(
        """
        SELECT trackId,
               SUM(CASE WHEN countedAsPlay = 1 THEN 1 ELSE 0 END) AS playCount,
               SUM(listenedMs) AS totalListenedMs
        FROM playback_sessions
        WHERE startedAt >= :fromMs AND startedAt < :toMs AND listenedMs > 0
        GROUP BY trackId
        """,
    )
    suspend fun getTrackAggregatesInRange(fromMs: Long, toMs: Long): List<TrackAggregateStat>

    @Query(
        """
        SELECT * FROM playback_sessions
        WHERE startedAt >= :fromMs AND startedAt < :toMs
        ORDER BY startedAt ASC
        """,
    )
    fun observeSessionsInRange(fromMs: Long, toMs: Long): Flow<List<PlaybackSessionEntity>>

    @Query(
        """
        SELECT
            SUM(listenedMs) AS totalListenedMs,
            SUM(CASE WHEN countedAsPlay = 1 THEN 1 ELSE 0 END) AS totalPlays,
            COUNT(DISTINCT CASE WHEN countedAsPlay = 1 THEN trackId END) AS uniqueTracks,
            SUM(CASE WHEN isCompleted = 1 THEN 1 ELSE 0 END) AS completedPlays,
            SUM(CASE WHEN skippedEarly = 1 THEN 1 ELSE 0 END) AS skippedEarlyCount
        FROM playback_sessions
        WHERE startedAt >= :fromMs AND startedAt < :toMs
        """,
    )
    suspend fun getSummaryRaw(fromMs: Long, toMs: Long): PeriodSummaryRaw

    @Query(
        """
        SELECT
            t.id AS trackId,
            t.title AS title,
            t.artist AS artist,
            t.coverUri AS coverUri,
            SUM(CASE WHEN s.countedAsPlay = 1 THEN 1 ELSE 0 END) AS playCount,
            SUM(s.listenedMs) AS totalListenedMs
        FROM playback_sessions s
        INNER JOIN tracks t ON t.id = s.trackId
        WHERE s.startedAt >= :fromMs AND s.startedAt < :toMs
        GROUP BY t.id
        HAVING totalListenedMs > 0
        ORDER BY playCount DESC, totalListenedMs DESC
        LIMIT :limit
        """,
    )
    suspend fun getTopTracks(fromMs: Long, toMs: Long, limit: Int = 10): List<TopTrackStat>

    @Query(
        """
        SELECT
            CASE WHEN t.artist = '' THEN 'Неизвестный исполнитель' ELSE t.artist END AS artist,
            SUM(CASE WHEN s.countedAsPlay = 1 THEN 1 ELSE 0 END) AS playCount,
            SUM(s.listenedMs) AS totalListenedMs,
            COUNT(DISTINCT t.id) AS uniqueTracks
        FROM playback_sessions s
        INNER JOIN tracks t ON t.id = s.trackId
        WHERE s.startedAt >= :fromMs AND s.startedAt < :toMs
        GROUP BY artist
        HAVING totalListenedMs > 0
        ORDER BY totalListenedMs DESC, playCount DESC
        LIMIT :limit
        """,
    )
    suspend fun getTopArtists(fromMs: Long, toMs: Long, limit: Int = 8): List<TopArtistStat>

    @Query("SELECT DISTINCT date(startedAt / 1000, 'unixepoch', 'localtime') FROM playback_sessions WHERE listenedMs >= 10000 ORDER BY 1 DESC")
    suspend fun getListeningDaysLocal(): List<String>

    @Query("SELECT DISTINCT startedAt FROM playback_sessions WHERE listenedMs >= 10000 ORDER BY startedAt DESC")
    suspend fun getListeningTimestamps(): List<Long>
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download_jobs ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadJobEntity>>

    @Query("SELECT * FROM download_jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadJobEntity?

    @Insert
    suspend fun insert(job: DownloadJobEntity): Long

    @Update
    suspend fun update(job: DownloadJobEntity)

    @Query("UPDATE download_jobs SET status = :status, progress = :progress, statusMessage = :message WHERE id = :id")
    suspend fun updateProgress(id: Long, status: String, progress: Float, message: String)

    @Query("UPDATE download_jobs SET status = :status, progress = 1.0, statusMessage = :message, outputPath = :outputPath, title = :title, artist = :artist, coverUrl = :coverUrl WHERE id = :id")
    suspend fun markCompleted(
        id: Long,
        status: String = DownloadJobEntity.STATUS_COMPLETED,
        message: String = "Сохранено в медиатеку",
        outputPath: String,
        title: String,
        artist: String,
        coverUrl: String?,
    )

    @Query("UPDATE download_jobs SET status = :status, errorMessage = :error, statusMessage = :message WHERE id = :id")
    suspend fun markFailed(
        id: Long,
        status: String = DownloadJobEntity.STATUS_FAILED,
        error: String,
        message: String = "Ошибка загрузки",
    )

    @Query("SELECT id FROM download_jobs WHERE status IN ('QUEUED', 'RUNNING')")
    suspend fun getActiveIds(): List<Long>

    @Query("UPDATE download_jobs SET status = 'CANCELLED', errorMessage = 'Отменено пользователем', statusMessage = 'Отменено' WHERE status IN ('QUEUED', 'RUNNING')")
    suspend fun cancelAllActive()

    @Query("DELETE FROM download_jobs WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM download_jobs WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinished()
}
