package com.nihil.music.core.di

import android.content.Context
import androidx.room.Room
import com.nihil.music.core.database.DownloadDao
import com.nihil.music.core.database.NihilDatabase
import com.nihil.music.core.database.PlaylistDao
import com.nihil.music.core.database.StatsDao
import com.nihil.music.core.database.TrackDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): NihilDatabase =
        Room.databaseBuilder(context, NihilDatabase::class.java, "nihil_music.db")
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun provideTrackDao(db: NihilDatabase): TrackDao = db.trackDao()

    @Provides
    fun providePlaylistDao(db: NihilDatabase): PlaylistDao = db.playlistDao()

    @Provides
    fun provideStatsDao(db: NihilDatabase): StatsDao = db.statsDao()

    @Provides
    fun provideDownloadDao(db: NihilDatabase): DownloadDao = db.downloadDao()

    @Provides
    fun provideStatsMigrationHelper(db: NihilDatabase): com.nihil.music.core.database.StatsMigrationHelper =
        db.statsMigrationHelper()

    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
}
