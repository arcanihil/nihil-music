package com.nihil.music.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["uri"], unique = true),
        Index(value = ["filePath"]),
        Index(value = ["artist"]),
        Index(value = ["title"]),
        Index(value = ["isFavorite"]),
        Index(value = ["addedAt"]),
    ],
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val uri: String,
    val filePath: String? = null,
    val coverUri: String? = null,
    val sourceUrl: String? = null,
    val sourceType: String = SOURCE_LOCAL,
    val addedAt: Long = System.currentTimeMillis(),
    val isFavorite: Boolean = false,
) {
    companion object {
        const val SOURCE_LOCAL = "local"
        const val SOURCE_YOUTUBE = "youtube"
        const val SOURCE_VK = "vk"
        const val SOURCE_DIRECT = "direct"
        const val SOURCE_OTHER = "other"
    }
}

@Serializable
@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(
    tableName = "playlist_tracks",
    primaryKeys = ["playlistId", "trackId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("trackId")],
)
data class PlaylistTrackCrossRef(
    val playlistId: Long,
    val trackId: Long,
    val position: Int = 0,
)

@Serializable
@Entity(
    tableName = "playback_sessions",
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = ["id"],
            childColumns = ["trackId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("trackId"),
        Index("startedAt"),
    ],
)
data class PlaybackSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: Long,
    val startedAt: Long,
    val endedAt: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    val isCompleted: Boolean,
    val countedAsPlay: Boolean,
    val skippedEarly: Boolean,
)

@Entity(
    tableName = "download_jobs",
    indices = [Index("createdAt")],
)
data class DownloadJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val url: String,
    val sourceLabel: String,
    val title: String,
    val artist: String = "",
    val coverUrl: String? = null,
    val format: String = "m4a",
    val status: String = STATUS_QUEUED,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val outputPath: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"
        const val STATUS_CANCELLED = "CANCELLED"
    }
}
