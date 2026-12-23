package com.nihil.music.core.database

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackCrossRef::class,
        PlaybackSessionEntity::class,
        DownloadJobEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class NihilDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun statsDao(): StatsDao
    abstract fun downloadDao(): DownloadDao
    abstract fun statsMigrationHelper(): StatsMigrationHelper
}
