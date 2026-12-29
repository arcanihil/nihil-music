package com.nihil.music.feature.library

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nihil.music.core.database.PlaylistDao
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.PlaylistTrackCrossRef
import com.nihil.music.core.database.StatsDao
import com.nihil.music.core.database.StatsMigrationHelper
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.feature.downloader.AudioTagger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val statsDao: StatsDao,
    private val statsMigrationHelper: StatsMigrationHelper,
    private val okHttpClient: OkHttpClient,
    private val audioTagger: AudioTagger,
) {
    private val playlistCoverTick = MutableStateFlow(0)
    // Avoid re-running MediaMetadataRetriever on the same unchanged file that has no embedded cover
    private val noEmbeddedCoverCache = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    val allTracks: Flow<List<TrackEntity>> = trackDao.observeAll()
    val favoriteTracks: Flow<List<TrackEntity>> = trackDao.observeFavorites()
    val playlists: Flow<List<PlaylistEntity>> = playlistDao.observeAll()
    val playlistCounts: Flow<Map<Long, Int>> = playlistDao.observeAllTrackCounts().map { rows ->
        rows.associate { it.playlistId to it.count }
    }
    val playlistCovers: Flow<Map<Long, List<String>>> = combine(
        playlistDao.observeAll(),
        playlistDao.observeAllPlaylistTrackCovers(),
        playlistCoverTick,
    ) { allPlaylists, rows, _ ->
        val grouped = rows.groupBy({ it.playlistId }, { it.coverUri })
        allPlaylists.associate { pl ->
            val explicit = getPlaylistCoverFileUri(pl.id)
            val covers = if (explicit != null) {
                listOf(explicit)
            } else {
                grouped[pl.id].orEmpty().distinct().take(4)
            }
            pl.id to covers
        }
    }
    val playCounts: Flow<Map<Long, Int>> = statsDao.observePlayCountsByTrack().map { rows ->
        rows.associate { it.trackId to it.playCount }
    }
    val trackCount: Flow<Int> = trackDao.observeCount()

    fun searchTracks(query: String): Flow<List<TrackEntity>> =
        if (query.isBlank()) trackDao.observeAll() else trackDao.search(query.trim())

    fun observePlaylistTracks(playlistId: Long): Flow<List<TrackEntity>> =
        playlistDao.observeTracksForPlaylist(playlistId)

    suspend fun toggleFavorite(trackId: Long, current: Boolean) = withContext(Dispatchers.IO) {
        trackDao.setFavorite(trackId, !current)
    }

    suspend fun updateTrackMetadata(id: Long, title: String, artist: String, album: String): TrackEntity? =
        updateTrackMetadataWithResult(id, title, artist, album).first

    suspend fun updateTrackMetadataWithResult(
        id: Long,
        title: String,
        artist: String,
        album: String,
    ): Pair<TrackEntity?, IntentSender?> = withContext(Dispatchers.IO) {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val cleanAlbum = album.trim()
        trackDao.updateMetadata(id, cleanTitle, cleanArtist, cleanAlbum)
        val updated = trackDao.getById(id) ?: return@withContext null to null
        val sender = embedMetadataToBackingFile(updated)
        (trackDao.getById(id) ?: updated) to sender
    }

    data class ArtistGroupInfo(
        val name: String,
        val trackCount: Int,
    )

    suspend fun getArtistGroups(): List<ArtistGroupInfo> = withContext(Dispatchers.IO) {
        trackDao.getAll()
            .map { it.artist.trim() }
            .filter { it.isNotBlank() }
            .groupBy { it }
            .map { (name, list) -> ArtistGroupInfo(name = name, trackCount = list.size) }
            .sortedWith(compareByDescending<ArtistGroupInfo> { it.trackCount }.thenBy { it.name.lowercase() })
    }

    /**
     * Merges multiple artist spellings into a single target artist name across all tracks in the library.
     * Both Media Library and Statistics update immediately.
     */
    suspend fun mergeArtists(sourceNames: Set<String>, targetName: String): Int = withContext(Dispatchers.IO) {
        val cleanTarget = targetName.trim()
        if (cleanTarget.isBlank() || sourceNames.isEmpty()) return@withContext 0
        val ruLocale = java.util.Locale.forLanguageTag("ru-RU")
        val normalizedSources = sourceNames.map { it.trim().lowercase(ruLocale) }.toSet()
        val all = trackDao.getAll()
        var updated = 0
        for (track in all) {
            val norm = track.artist.trim().lowercase(ruLocale)
            if (norm in normalizedSources && track.artist != cleanTarget) {
                trackDao.updateMetadata(track.id, track.title, cleanTarget, track.album)
                updated++
            }
        }
        updated
    }

    /**
     * Saves a user-picked image as a resized offline JPEG cover (<=800px) and updates the track record.
     */
    suspend fun updateTrackCover(trackId: Long, sourceImageUri: Uri): TrackEntity? =
        updateTrackCoverWithResult(trackId, sourceImageUri).first

    suspend fun updateTrackCoverWithResult(
        trackId: Long,
        sourceImageUri: Uri,
    ): Pair<TrackEntity?, IntentSender?> =
        withContext(Dispatchers.IO) {
            val track = trackDao.getById(trackId) ?: return@withContext null to null
            val rawBytes = context.contentResolver.openInputStream(sourceImageUri)?.use { it.readBytes() }
                ?: return@withContext null to null
            val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
            // Remove older custom cover for this track to avoid wasting storage
            coversDir.listFiles { f -> f.name.startsWith("custom_${trackId}_") }?.forEach { it.delete() }
            val outFile = File(coversDir, "custom_${trackId}_${System.currentTimeMillis()}.jpg")

            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            if (decoded != null) {
                val maxSide = 800
                val scaled = if (decoded.width > maxSide || decoded.height > maxSide) {
                    val ratio = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
                    Bitmap.createScaledBitmap(
                        decoded,
                        (decoded.width * ratio).toInt().coerceAtLeast(1),
                        (decoded.height * ratio).toInt().coerceAtLeast(1),
                        true,
                    )
                } else decoded
                outFile.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
            } else {
                outFile.writeBytes(rawBytes)
            }

            val updated = track.copy(coverUri = Uri.fromFile(outFile).toString())
            trackDao.update(updated)
            // Also embed the new cover directly into the audio file on disk so other apps see it!
            val sender = embedMetadataToBackingFile(updated, explicitCoverFile = outFile)
            (trackDao.getById(track.id) ?: updated) to sender
        }

    suspend fun retryEmbedMetadata(trackId: Long): Boolean = withContext(Dispatchers.IO) {
        val track = trackDao.getById(trackId) ?: return@withContext false
        embedMetadataToBackingFile(track) == null
    }

    private suspend fun embedMetadataToBackingFile(
        track: TrackEntity,
        explicitCoverFile: File? = null,
    ): IntentSender? {
        val rawPath = track.filePath ?: return null
        val file = File(rawPath)
        if (!file.exists() || !file.isFile) return null
        val downloadsRoot = runCatching { getDownloadsDirectory().canonicalPath.lowercase() }.getOrNull()
        val canon = runCatching { file.canonicalPath.lowercase() }.getOrDefault(rawPath.lowercase())
        val isInDownloads = (downloadsRoot != null && canon.startsWith(downloadsRoot)) ||
            canon.contains("/nihilmusic/") || canon.contains("\\nihilmusic\\")
        val coverFile = explicitCoverFile ?: track.coverUri?.takeIf { it.startsWith("file://") }?.let { cUri ->
            runCatching { Uri.parse(cUri).path?.let { File(it) } }.getOrNull()?.takeIf { it.exists() && it.length() > 0L }
        }
        val contentUri = if (track.uri.startsWith("content://")) runCatching { Uri.parse(track.uri) }.getOrNull() else null
        val res = runCatching {
            audioTagger.retagAndRenameDetailed(
                srcFile = file,
                title = track.title,
                artist = track.artist,
                album = track.album,
                coverFile = coverFile,
                outputDir = file.parentFile ?: getDownloadsDirectory(),
                keepOriginalName = !isInDownloads,
                contentUriFallback = contentUri,
            )
        }.getOrNull() ?: return null

        val newFile = res.file
        if (newFile.absolutePath != file.absolutePath) {
            val newUri = Uri.fromFile(newFile).toString()
            val conflict = trackDao.getByUri(newUri)
            if (conflict == null || conflict.id == track.id) {
                trackDao.update(track.copy(filePath = newFile.absolutePath, uri = newUri))
            }
        }
        return res.needsWritePermission
    }

    data class AudioFolderInfo(
        val name: String,
        val path: String,
        val trackIds: List<Long>,
        val coverUri: String?,
    )

    suspend fun getAudioFolders(): List<AudioFolderInfo> = withContext(Dispatchers.IO) {
        val all = trackDao.getAll()
        all.filter { !it.filePath.isNullOrBlank() }
            .groupBy { File(it.filePath!!).parentFile?.absolutePath.orEmpty() }
            .filterKeys { it.isNotBlank() }
            .map { (folderPath, tracks) ->
                val folderName = File(folderPath).name.ifBlank { "Папка" }
                AudioFolderInfo(
                    name = folderName,
                    path = folderPath,
                    trackIds = tracks.sortedBy { it.title.lowercase() }.map { it.id },
                    coverUri = tracks.firstNotNullOfOrNull { it.coverUri?.takeIf(String::isNotBlank) },
                )
            }
            .sortedByDescending { it.trackIds.size }
    }

    suspend fun importFolderAsPlaylist(folder: AudioFolderInfo): Long = withContext(Dispatchers.IO) {
        val playlistId = createPlaylist(folder.name)
        folder.trackIds.forEachIndexed { idx, trackId ->
            playlistDao.addTrackToPlaylist(
                PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackId, position = idx),
            )
        }
        playlistId
    }

    sealed interface DeleteFromDeviceResult {
        data object Deleted : DeleteFromDeviceResult
        data class NeedsConfirmation(val intentSender: IntentSender) : DeleteFromDeviceResult
        data class Failed(val reason: String) : DeleteFromDeviceResult
    }

    suspend fun deleteTrack(track: TrackEntity, deleteFile: Boolean = false) = withContext(Dispatchers.IO) {
        trackDao.deleteById(track.id)
        if (deleteFile && !track.filePath.isNullOrBlank()) {
            runCatching { File(track.filePath).delete() }
        }
    }

    /**
     * Deletes a track file from device storage using Android Scoped Storage APIs safely.
     * On Android 11+ (API 30+), returns [DeleteFromDeviceResult.NeedsConfirmation] when the system
     * requires explicit user approval via [MediaStore.createDeleteRequest].
     */
    suspend fun deleteTrackFromDevice(track: TrackEntity): DeleteFromDeviceResult = withContext(Dispatchers.IO) {
        val rawUri = track.uri
        if (rawUri.startsWith("file://")) {
            val path = runCatching { Uri.parse(rawUri).path }.getOrNull() ?: track.filePath
            if (path.isNullOrBlank()) {
                finishTrackDbDeletion(track)
                return@withContext DeleteFromDeviceResult.Deleted
            }
            val file = File(path)
            val ok = !file.exists() || runCatching { file.delete() }.getOrDefault(false)
            if (ok) {
                runCatching {
                    MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
                }
                finishTrackDbDeletion(track)
                return@withContext DeleteFromDeviceResult.Deleted
            }
            return@withContext DeleteFromDeviceResult.Failed("Не удалось удалить файл")
        }

        if (rawUri.startsWith("content://")) {
            val parsed = runCatching { Uri.parse(rawUri) }.getOrNull()
                ?: return@withContext DeleteFromDeviceResult.Failed("Некорректный адрес файла")

            // If file is already gone from device storage, just clean up DB
            if (!isTrackFileAccessible(track)) {
                finishTrackDbDeletion(track)
                return@withContext DeleteFromDeviceResult.Deleted
            }

            try {
                val rows = context.contentResolver.delete(parsed, null, null)
                if (rows > 0) {
                    finishTrackDbDeletion(track)
                    return@withContext DeleteFromDeviceResult.Deleted
                }
            } catch (sec: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    return@withContext runCatching {
                        val pi = MediaStore.createDeleteRequest(context.contentResolver, listOf(parsed))
                        DeleteFromDeviceResult.NeedsConfirmation(pi.intentSender)
                    }.getOrElse {
                        DeleteFromDeviceResult.Failed(it.localizedMessage ?: "Нет доступа на удаление")
                    }
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
                    return@withContext DeleteFromDeviceResult.NeedsConfirmation(
                        sec.userAction.actionIntent.intentSender,
                    )
                }
                return@withContext DeleteFromDeviceResult.Failed("Нет разрешения на удаление файла")
            }

            // On Android 11+, delete() may return 0 instead of throwing for non-owned items
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return@withContext runCatching {
                    val pi = MediaStore.createDeleteRequest(context.contentResolver, listOf(parsed))
                    DeleteFromDeviceResult.NeedsConfirmation(pi.intentSender)
                }.getOrElse {
                    DeleteFromDeviceResult.Failed(it.localizedMessage ?: "Не удалось запросить удаление")
                }
            }

            // Fallback to direct file deletion on older Android versions
            val fp = track.filePath
            if (!fp.isNullOrBlank()) {
                val f = File(fp)
                if (!f.exists() || runCatching { f.delete() }.getOrDefault(false)) {
                    runCatching { MediaScannerConnection.scanFile(context, arrayOf(fp), null, null) }
                    finishTrackDbDeletion(track)
                    return@withContext DeleteFromDeviceResult.Deleted
                }
            }
            return@withContext DeleteFromDeviceResult.Failed("Не удалось удалить файл с телефона")
        }

        finishTrackDbDeletion(track)
        DeleteFromDeviceResult.Deleted
    }

    suspend fun finishTrackDbDeletion(track: TrackEntity) = withContext(Dispatchers.IO) {
        trackDao.deleteById(track.id)
        // Remove any custom user cover belonging strictly to this track
        runCatching {
            val coversDir = File(context.filesDir, "covers")
            coversDir.listFiles { f -> f.name.startsWith("custom_${track.id}_") }?.forEach { it.delete() }
        }
    }

    suspend fun createPlaylist(name: String, description: String = ""): Long = withContext(Dispatchers.IO) {
        playlistDao.insert(PlaylistEntity(name = name.trim(), description = description.trim()))
    }

    suspend fun deletePlaylist(playlistId: Long) = withContext(Dispatchers.IO) {
        playlistDao.deleteById(playlistId)
        runCatching { playlistCoverFile(playlistId).delete() }
    }

    suspend fun savePlaylistCover(playlistId: Long, remoteCoverUrl: String?) = withContext(Dispatchers.IO) {
        if (remoteCoverUrl.isNullOrBlank() || !remoteCoverUrl.startsWith("http")) return@withContext
        runCatching {
            val req = Request.Builder().url(remoteCoverUrl).build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val bytes = resp.body.bytes()
                    if (bytes.isNotEmpty()) {
                        val file = playlistCoverFile(playlistId)
                        file.parentFile?.mkdirs()
                        file.writeBytes(bytes)
                        playlistCoverTick.value++
                    }
                }
            }
        }
    }

    private fun playlistCoverFile(playlistId: Long): File =
        File(File(context.filesDir, "covers"), "playlist_${playlistId}.jpg")

    private fun getPlaylistCoverFileUri(playlistId: Long): String? {
        val file = playlistCoverFile(playlistId)
        return if (file.exists() && file.length() > 0L) Uri.fromFile(file).toString() else null
    }

    suspend fun addTrackToPlaylist(playlistId: Long, trackId: Long) = withContext(Dispatchers.IO) {
        playlistDao.addTrackToPlaylist(PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackId))
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) = withContext(Dispatchers.IO) {
        playlistDao.removeTrackFromPlaylist(playlistId, trackId)
    }

    /**
     * Removes DB entries whose backing audio file was deleted from device storage.
     * Cascades cleanly to playlist references and playback sessions.
     */
    suspend fun removeMissingTracks(): Int = withContext(Dispatchers.IO) {
        val all = trackDao.getAll()
        var removed = 0
        val stalePaths = mutableListOf<String>()
        for (track in all) {
            if (!isTrackFileAccessible(track)) {
                trackDao.deleteById(track.id)
                track.filePath?.takeIf { it.isNotBlank() && it.contains("NihilMusic", ignoreCase = true) }?.let { stalePaths += it }
                removed++
            }
        }
        // Also clean matching stale MediaStore entries so other apps & next scan never see ghosts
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
        removed
    }

    private fun isTrackFileAccessible(track: TrackEntity): Boolean {
        val fp = track.filePath
        // If we have a concrete file path (especially inside NihilMusic/), trust the actual filesystem
        // over stale MediaStore cache rows left after rename/delete!
        if (!fp.isNullOrBlank()) {
            val f = File(fp)
            if (fp.contains("NihilMusic", ignoreCase = true)) {
                if (!f.exists() || f.length() <= 0L) return false
            }
        }
        val rawUri = track.uri
        if (rawUri.startsWith("file://")) {
            val path = runCatching { Uri.parse(rawUri).path }.getOrNull() ?: fp
            return !path.isNullOrBlank() && runCatching {
                val f = File(path)
                f.exists() && f.length() > 0L
            }.getOrDefault(true)
        }
        if (rawUri.startsWith("content://")) {
            val parsed = runCatching { Uri.parse(rawUri) }.getOrNull() ?: return false
            val inMediaStore = runCatching {
                context.contentResolver.query(
                    parsed,
                    arrayOf(MediaStore.MediaColumns._ID),
                    null,
                    null,
                    null,
                )?.use { it.moveToFirst() } ?: false
            }.getOrNull()
            if (inMediaStore == true) {
                // Extra guard: if DATA path is known and actually missing on disk, treat as ghost!
                if (!fp.isNullOrBlank() && !runCatching { File(fp).exists() && File(fp).length() > 0L }.getOrDefault(true)) {
                    return false
                }
                return true
            }
            return try {
                context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { fd ->
                    fd.length != 0L
                } ?: false
            } catch (_: java.io.FileNotFoundException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: Exception) {
                // Keep entry on transient I/O or temporary permission errors
                if (!fp.isNullOrBlank() && fp.contains("NihilMusic", ignoreCase = true)) {
                    File(fp).exists()
                } else {
                    true
                }
            }
        }
        return true
    }

    /**
     * Automatically fixes existing downloaded files inside Music/NihilMusic/ that still have
     * random hash filenames (e.g. `0hlcs-5Q3Jzmmyt7feAJ...m4a`) or missing `<unknown>` ID3/MP4 tags.
     * Idempotent: already-clean files are skipped in <1ms. Preserves track IDs, favorites, playlists & stats.
     */
    data class MigrationStats(
        val tagged: Int,
        val failed: Int,
        val lastError: String? = null,
    )

    suspend fun migrateDownloadedFilesMetadataDetailed(skipTrackId: Long? = null): MigrationStats = withContext(Dispatchers.IO) {
        val downloadsRoot = runCatching { getDownloadsDirectory().canonicalPath.lowercase() }.getOrNull()
            ?: return@withContext MigrationStats(0, 0)
        val allTracks = trackDao.getAll()
        var tagged = 0
        var failed = 0
        var lastErr: String? = null

        for (track in allTracks) {
            if (track.id == skipTrackId) continue
            val rawPath = track.filePath ?: continue
            val file = File(rawPath)
            if (!file.exists() || !file.isFile) continue
            val canon = runCatching { file.canonicalPath.lowercase() }.getOrDefault(rawPath.lowercase())
            val isInDownloads = canon.startsWith(downloadsRoot) ||
                canon.contains("/nihilmusic/") || canon.contains("\\nihilmusic\\")
            val hasCustomCover = track.coverUri?.contains("/custom_") == true
            // Always fix files in Music/NihilMusic/, AND also fix tracks where user explicitly set a custom cover!
            if (!isInDownloads && !hasCustomCover) continue
            if (!audioTagger.isUsableTitle(track.title)) continue

            val coverFile = track.coverUri?.takeIf { it.startsWith("file://") }?.let { cUri ->
                runCatching { Uri.parse(cUri).path?.let { File(it) } }.getOrNull()?.takeIf { it.exists() && it.length() > 0L }
            }
            val expectCover = coverFile != null && hasCustomCover
            if (!audioTagger.needsFix(file, track.title, track.artist, expectEmbeddedCover = expectCover, enforceCleanName = isInDownloads)) {
                continue
            }
            val contentUri = if (track.uri.startsWith("content://")) runCatching { Uri.parse(track.uri) }.getOrNull() else null
            val res = runCatching {
                audioTagger.retagAndRenameDetailed(
                    srcFile = file,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    coverFile = coverFile,
                    outputDir = file.parentFile ?: getDownloadsDirectory(),
                    keepOriginalName = !isInDownloads,
                    contentUriFallback = contentUri,
                )
            }.getOrNull() ?: continue

            val newFile = res.file
            val newUri = Uri.fromFile(newFile).toString()
            if (newFile.absolutePath != file.absolutePath) {
                val conflict = trackDao.getByUri(newUri)
                if (conflict == null || conflict.id == track.id) {
                    trackDao.update(
                        track.copy(
                            filePath = newFile.absolutePath,
                            uri = newUri,
                        ),
                    )
                }
            }
            if (res.embeddedOk) {
                tagged++
            } else {
                failed++
                if (!res.error.isNullOrBlank()) lastErr = res.error
            }
        }
        MigrationStats(tagged, failed, lastErr)
    }

    suspend fun migrateDownloadedFilesMetadata(skipTrackId: Long? = null): Int =
        migrateDownloadedFilesMetadataDetailed(skipTrackId).tagged

    /**
     * Scans device audio library via MediaStore and inserts missing tracks without overwriting existing data.
     * Also removes database entries for tracks deleted from storage.
     */
    suspend fun scanDeviceAudio(): Int = withContext(Dispatchers.IO) {
        val found = mutableListOf<TrackEntity>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DATE_ADDED,
        )
        val selection = "(${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.DURATION} >= 20000)"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC",
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)

                val albumArtBase = Uri.parse("content://media/external/audio/albumart")
                val validAlbumArtCache = mutableMapOf<Long, String?>()
                val albumIdByUri = mutableMapOf<String, Long>()
                val albumIdCounts = mutableMapOf<Long, Int>()

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    val rawTitle = cursor.getString(titleCol).orEmpty().ifBlank { "Без названия" }
                    val rawArtist = cursor.getString(artistCol).orEmpty()
                        .takeIf { it != "<unknown>" }.orEmpty()
                    val (parsedArtist, parsedTitle) = splitArtistAndTitle(rawArtist, rawTitle)
                    val rawAlbum = cursor.getString(albumCol).orEmpty()
                        .takeIf { it != "<unknown>" }.orEmpty()
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    if (duration < 5_000L) continue
                    val path = if (dataCol >= 0) cursor.getString(dataCol) else null
                    // Never import stale MediaStore ghost rows whose backing file no longer exists on disk!
                    if (!path.isNullOrBlank()) {
                        val backing = File(path)
                        if (!backing.exists() || backing.length() <= 0L) {
                            if (path.contains("NihilMusic", ignoreCase = true)) {
                                runCatching {
                                    context.contentResolver.delete(
                                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                        "${MediaStore.Audio.Media.DATA} = ?",
                                        arrayOf(path),
                                    )
                                }
                            }
                            continue
                        }
                    }
                    val albumId = cursor.getLong(albumIdCol)
                    albumIdByUri[contentUri.toString()] = albumId
                    albumIdCounts[albumId] = (albumIdCounts[albumId] ?: 0) + 1
                    val coverUri = validAlbumArtCache.getOrPut(albumId) {
                        val candidate = ContentUris.withAppendedId(albumArtBase, albumId)
                        runCatching {
                            context.contentResolver.openFileDescriptor(candidate, "r")?.use { candidate.toString() }
                        }.getOrNull()
                    }
                    val addedAt = cursor.getLong(addedCol) * 1000L

                    found += TrackEntity(
                        title = parsedTitle,
                        artist = parsedArtist,
                        album = rawAlbum,
                        durationMs = duration,
                        uri = contentUri.toString(),
                        filePath = path,
                        coverUri = coverUri,
                        sourceType = if (path?.contains("NihilMusic", ignoreCase = true) == true) {
                            TrackEntity.SOURCE_OTHER
                        } else {
                            TrackEntity.SOURCE_LOCAL
                        },
                        addedAt = if (addedAt > 0L) addedAt else System.currentTimeMillis(),
                    )
                }

                // Never blindly trust Android MediaStore's shared folder/album albumart cache:
                // songs sharing ALBUM="Download"/"NihilMusic" or the same album_id get ANOTHER song's cover!
                // Prefer each file's own embedded picture, and drop unsafe shared albumart URIs.
                val existingSnapshot = trackDao.getAll()
                val existingSnapByUri = existingSnapshot.associateBy { it.uri }
                val existingSnapByPath = existingSnapshot.filter { !it.filePath.isNullOrBlank() }
                    .associateBy { normalizePath(it.filePath!!) }
                for (i in found.indices) {
                    val item = found[i]
                    val existingSnap = existingSnapByUri[item.uri]
                        ?: item.filePath?.let { existingSnapByPath[normalizePath(it)] }
                    // Fast path: existing track already has a real local/custom/remote cover (not shared albumart)
                    if (existingSnap != null &&
                        hasReadableCover(existingSnap.coverUri) &&
                        !isSharedMediaStoreAlbumArt(existingSnap.coverUri)
                    ) {
                        continue
                    }
                    val backing = item.filePath?.let(::File)?.takeIf { it.exists() && it.isFile }
                    val embeddedCover = backing?.let(::extractEmbeddedCoverToCache)
                    val albumId = albumIdByUri[item.uri]
                    val isUnsafeSharedArt = isSharedMediaStoreAlbumArt(item.coverUri) && (
                        isGenericFolderAlbum(item.album) ||
                            (albumId != null && (albumIdCounts[albumId] ?: 0) > 1)
                        )
                    val safeCover = when {
                        embeddedCover != null -> embeddedCover
                        isUnsafeSharedArt -> null
                        else -> item.coverUri
                    }
                    if (safeCover != item.coverUri) {
                        found[i] = item.copy(coverUri = safeCover)
                    }
                }
            }
        }

        // Also scan our dedicated downloads directory in case MediaStore hasn't indexed fresh files yet
        val downloadDir = getDownloadsDirectory()
        downloadDir.listFiles { file ->
            file.isFile && file.extension.lowercase() in AUDIO_EXTENSIONS
        }?.forEach { file ->
            val fileUri = Uri.fromFile(file).toString()
            if (found.none { it.filePath == file.absolutePath || it.uri == fileUri }) {
                found += extractTrackFromFile(file, sourceUrl = null, sourceType = TrackEntity.SOURCE_OTHER)
            }
        }

        // 0) Relink MOVED files FIRST before deleting missing rows so moving a track between folders
        //    (e.g. Download/ -> Music/) preserves its track.id, 100% of stats, favorites, playlists & custom cover!
        val allBeforeCleanup = trackDao.getAll()
        val foundByUri = found.associateBy { it.uri }
        val foundByPath = found.filter { !it.filePath.isNullOrBlank() }
            .associateBy { normalizePath(it.filePath!!) }
        val takenCandidatePaths = mutableSetOf<String>()
        val missingCandidates = allBeforeCleanup.filter { !isTrackFileAccessible(it) }
        for (missing in missingCandidates) {
            val missingName = missing.filePath?.let { File(it).name }?.lowercase()
            val missingSongKey = songDedupeKey(missing)
            // Find an unlinked newly-discovered file matching either exact filename+duration OR songKey+duration
            val relocated = found.firstOrNull { cand ->
                val cPath = cand.filePath?.let(::normalizePath) ?: cand.uri
                if (cPath in takenCandidatePaths) return@firstOrNull false
                val alreadyInDb = allBeforeCleanup.any { existing ->
                    existing.id != missing.id && isTrackFileAccessible(existing) &&
                        (existing.uri == cand.uri || (existing.filePath != null && cand.filePath != null && normalizePath(existing.filePath) == normalizePath(cand.filePath)))
                }
                if (alreadyInDb) return@firstOrNull false
                val durOk = isCompatibleDuration(missing.durationMs, cand.durationMs)
                val sameFileName = !missingName.isNullOrBlank() &&
                    cand.filePath?.let { File(it).name.lowercase() } == missingName && durOk
                val sameSong = missingSongKey != null && songDedupeKey(cand) == missingSongKey && durOk
                sameFileName || sameSong
            }
            if (relocated != null) {
                val conflict = trackDao.getByUri(relocated.uri)
                if (conflict == null || conflict.id == missing.id) {
                    trackDao.update(
                        missing.copy(
                            uri = relocated.uri,
                            filePath = relocated.filePath,
                        ),
                    )
                    takenCandidatePaths += relocated.filePath?.let(::normalizePath) ?: relocated.uri
                }
            }
        }
        @Suppress("UNUSED_VARIABLE")
        val unused = foundByUri to foundByPath

        // Now safely delete genuinely missing tracks (no matching moved file exists anywhere on device)
        removeMissingTracks()

        // 1) Deduplicate any existing rows in DB (same filePath AND same normalized song)
        // without deleting physical files automatically during background scan.
        deduplicateExistingTracks()
        removeDuplicateTracks(deletePhysicalFiles = false)

        if (found.isEmpty()) return@withContext 0
        val existingAll = trackDao.getAll()
        val existingByUri = existingAll.associateBy { it.uri }.toMutableMap()
        val existingByPath = existingAll.filter { !it.filePath.isNullOrBlank() }
            .associateBy { normalizePath(it.filePath!!) }.toMutableMap()
        val existingBySongKey = mutableMapOf<String, MutableList<TrackEntity>>()
        existingAll.forEach { t ->
            val sk = songDedupeKey(t)
            if (sk != null) existingBySongKey.getOrPut(sk) { mutableListOf() } += t
        }
        val toInsert = mutableListOf<TrackEntity>()
        val pendingBySongKey = mutableMapOf<String, MutableList<TrackEntity>>()

        // Prefer candidates with real per-file cover art over shared MediaStore albumart
        val orderedFound = found.sortedByDescending { coverPriority(it.coverUri) }
        orderedFound.forEach { candidate ->
            val normPath = candidate.filePath?.let(::normalizePath)
            val sk = songDedupeKey(candidate)
            val existingByExact = existingByUri[candidate.uri] ?: normPath?.let { existingByPath[it] }
            val existingBySong = if (existingByExact == null && sk != null) {
                existingBySongKey[sk]?.firstOrNull { isCompatibleDuration(it.durationMs, candidate.durationMs) }
            } else null
            val existing = existingByExact ?: existingBySong

            if (existing == null) {
                val alreadyQueued = sk != null &&
                    pendingBySongKey[sk]?.any { isCompatibleDuration(it.durationMs, candidate.durationMs) } == true
                if (!alreadyQueued) {
                    toInsert += candidate
                    if (sk != null) pendingBySongKey.getOrPut(sk) { mutableListOf() } += candidate
                }
            } else {
                val needArtistFix = existing.artist.isBlank() && candidate.artist.isNotBlank()
                val existingIsSharedArt = isSharedMediaStoreAlbumArt(existing.coverUri)
                val needReplaceSharedWithReal = existingIsSharedArt &&
                    !candidate.coverUri.isNullOrBlank() &&
                    !isSharedMediaStoreAlbumArt(candidate.coverUri)
                val needCoverCleanup = existingByExact != null &&
                    existingIsSharedArt &&
                    candidate.coverUri == null
                val needBetterCover = !hasReadableCover(existing.coverUri) && hasReadableCover(candidate.coverUri)
                if (needArtistFix || needReplaceSharedWithReal || needCoverCleanup || needBetterCover) {
                    val upgraded = existing.copy(
                        title = if (needArtistFix) candidate.title else existing.title,
                        artist = if (needArtistFix) candidate.artist else existing.artist,
                        coverUri = when {
                            needReplaceSharedWithReal -> candidate.coverUri
                            needCoverCleanup -> null
                            needBetterCover -> candidate.coverUri
                            else -> existing.coverUri
                        },
                    )
                    trackDao.update(upgraded)
                    existingByUri[upgraded.uri] = upgraded
                    upgraded.filePath?.let { existingByPath[normalizePath(it)] = upgraded }
                    songDedupeKey(upgraded)?.let { k ->
                        existingBySongKey[k]?.let { list ->
                            val idx = list.indexOfFirst { it.id == upgraded.id }
                            if (idx >= 0) list[idx] = upgraded
                        }
                    }
                }
            }
        }
        // Final safety sweep: fix any remaining DB track still pointing at shared MediaStore albumart
        // (e.g. files whose backing path was updated or missed in the MediaStore cursor join).
        val postAll = trackDao.getAll()
        val albumArtCountsDb = postAll.filter { isSharedMediaStoreAlbumArt(it.coverUri) }
            .groupingBy { it.coverUri!! }.eachCount()
        for (track in postAll) {
            if (!isSharedMediaStoreAlbumArt(track.coverUri)) continue
            val backing = track.filePath?.let(::File)?.takeIf { it.exists() && it.isFile }
            val embedded = backing?.let(::extractEmbeddedCoverToCache)
            if (embedded != null) {
                trackDao.update(track.copy(coverUri = embedded))
            } else if (isGenericFolderAlbum(track.album) || (albumArtCountsDb[track.coverUri] ?: 0) > 1) {
                trackDao.update(track.copy(coverUri = null))
            }
        }
        if (toInsert.isEmpty()) return@withContext 0
        val inserted = trackDao.insertAll(toInsert)
        inserted.count { it != -1L }
    }

    /**
     * Scans all tracks in the library and removes duplicate entries (same file path or same normalized
     * artist + title + duration), keeping the best copy and merging favorites, covers, playlists, and stats.
     * When [deletePhysicalFiles] is true, also deletes redundant downloaded audio files inside NihilMusic
     * if a different physical copy exists.
     */
    suspend fun removeDuplicateTracks(deletePhysicalFiles: Boolean = true): Int = withContext(Dispatchers.IO) {
        var removedCount = 0

        // Pass 1: Exact same file path (never delete the underlying file)
        removedCount += deduplicateExistingTracks()

        // Pass 2: Same normalized (artist, title) with compatible duration
        val remaining = trackDao.getAll()
        val bySongKey = remaining.groupBy { track ->
            songDedupeKey(track) ?: "__unique_${track.id}"
        }

        val downloadsRoot = runCatching { getDownloadsDirectory().canonicalPath.lowercase() }.getOrNull()

        for ((key, group) in bySongKey) {
            if (key.startsWith("__unique_") || group.size < 2) continue

            // Sub-cluster by compatible duration (<= 4s difference, or unknown duration)
            val clusters = mutableListOf<MutableList<TrackEntity>>()
            for (track in group) {
                val target = clusters.firstOrNull { cluster ->
                    cluster.any { other -> isCompatibleDuration(track.durationMs, other.durationMs) }
                }
                if (target != null) target += track else clusters += mutableListOf(track)
            }

            for (cluster in clusters) {
                if (cluster.size < 2) continue
                val sorted = cluster.sortedWith(
                    compareByDescending<TrackEntity> { if (it.isFavorite) 1 else 0 }
                        .thenByDescending { coverPriority(it.coverUri) }
                        .thenByDescending { sourcePriority(it.sourceType) }
                        .thenByDescending { if (it.durationMs > 0L) 1 else 0 }
                        .thenBy { it.addedAt },
                )
                var keep = sorted.first()
                val keepPath = keep.filePath?.let(::normalizePath)
                val dupes = sorted.drop(1)

                val anyFav = dupes.any { it.isFavorite }
                val bestCandidateCover = (listOf(keep) + dupes)
                    .maxByOrNull { coverPriority(it.coverUri) }
                    ?.coverUri
                    ?.takeIf(::hasReadableCover)
                val bestCover = bestCandidateCover ?: keep.coverUri?.takeIf(::hasReadableCover)
                val bestAlbum = keep.album.ifBlank { dupes.firstNotNullOfOrNull { it.album.takeIf(String::isNotBlank) }.orEmpty() }
                if ((anyFav && !keep.isFavorite) || bestCover != keep.coverUri || bestAlbum != keep.album) {
                    keep = keep.copy(
                        isFavorite = keep.isFavorite || anyFav,
                        coverUri = bestCover,
                        album = bestAlbum,
                    )
                    trackDao.update(keep)
                }

                for (old in dupes) {
                    playlistDao.reassignTrackReferences(old.id, keep.id)
                    statsMigrationHelper.reassignTrackSessions(old.id, keep.id)
                    trackDao.deleteById(old.id)
                    removedCount++

                    // Delete redundant physical file ONLY on explicit user cleanup and ONLY inside NihilMusic
                    if (deletePhysicalFiles) {
                        val oldPathRaw = old.filePath
                        if (!oldPathRaw.isNullOrBlank() && downloadsRoot != null) {
                            val oldPathNorm = normalizePath(oldPathRaw)
                            if (oldPathNorm != keepPath && oldPathNorm.startsWith(downloadsRoot)) {
                                runCatching { File(oldPathRaw).delete() }
                            }
                        }
                    }
                }
            }
        }

        removedCount
    }

    private fun songDedupeKey(track: TrackEntity): String? {
        val (a, t) = splitArtistAndTitle(track.artist, track.title)
        val normTitle = normalizeKey(t)
        if (normTitle.isBlank() || normTitle == "без названия" || normTitle == "vk трек") return null
        return "${normalizeKey(a)}||$normTitle"
    }

    private fun isCompatibleDuration(aMs: Long, bMs: Long): Boolean =
        aMs == 0L || bMs == 0L || kotlin.math.abs(aMs - bMs) <= 4_000L

    private fun isSharedMediaStoreAlbumArt(coverUri: String?): Boolean =
        coverUri?.startsWith("content://media/external/audio/albumart") == true

    private fun isGenericFolderAlbum(album: String?): Boolean {
        val norm = album.orEmpty().trim().lowercase()
        return norm.isBlank() || norm in setOf(
            "download",
            "downloads",
            "music",
            "nihilmusic",
            "nihil music",
            "telegram",
            "telegram audio",
            "vk",
            "vkmusic",
            "vk music",
            "audio",
            "sound",
            "recordings",
            "unknown",
            "<unknown>",
            "загрузки",
            "музыка",
            "аудио",
        )
    }

    private fun coverPriority(coverUri: String?): Int {
        if (!hasReadableCover(coverUri)) return 0
        val uri = coverUri!!
        return when {
            uri.contains("/custom_") -> 3
            uri.startsWith("file://") || uri.startsWith("http") -> 2
            isSharedMediaStoreAlbumArt(uri) -> 1
            else -> 2
        }
    }

    private fun coverHashKey(file: File): String {
        val canon = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(canon.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    /**
     * Extracts the real cover art embedded inside a specific audio file into internal cache storage.
     * Uses a path-hash + lastModified filename so different songs never collide and Coil automatically
     * refreshes whenever the file is retagged on disk.
     */
    private fun extractEmbeddedCoverToCache(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        val mtime = file.lastModified()
        val hash = coverHashKey(file)
        val cacheKey = "$hash|$mtime|${file.length()}"
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        val targetFile = File(coversDir, "emb_${hash}_$mtime.jpg")
        if (targetFile.exists() && targetFile.length() > 0L) {
            return Uri.fromFile(targetFile).toString()
        }
        if (cacheKey in noEmbeddedCoverCache) return null

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val embeddedPic = retriever.embeddedPicture
            if (embeddedPic != null && embeddedPic.isNotEmpty()) {
                coversDir.listFiles { f -> f.name.startsWith("emb_${hash}_") }?.forEach { it.delete() }
                targetFile.writeBytes(embeddedPic)
                Uri.fromFile(targetFile).toString()
            } else {
                noEmbeddedCoverCache += cacheKey
                null
            }
        } catch (_: Exception) {
            noEmbeddedCoverCache += cacheKey
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun hasReadableCover(coverUri: String?): Boolean {
        if (coverUri.isNullOrBlank()) return false
        return when {
            coverUri.startsWith("file://") -> {
                val path = runCatching { Uri.parse(coverUri).path }.getOrNull() ?: return false
                runCatching { File(path).let { it.exists() && it.length() > 0L } }.getOrDefault(false)
            }
            coverUri.startsWith("content://") -> {
                runCatching {
                    context.contentResolver.openFileDescriptor(Uri.parse(coverUri), "r")?.use { true } ?: false
                }.getOrDefault(false)
            }
            else -> true
        }
    }

    private fun normalizeKey(raw: String): String {
        val ruLocale = java.util.Locale.forLanguageTag("ru-RU")
        return raw
            .replace(Regex("""[\u200B-\u200F\uFEFF\u00AD]"""), "")
            .replace('\u00A0', ' ')
            .lowercase(ruLocale)
            .replace('ё', 'е')
            .replace('—', '-')
            .replace('–', '-')
            // Fold Latin/Cyrillic homoglyphs strictly for duplicate matching
            .replace('a', 'а')
            .replace('b', 'в')
            .replace('c', 'с')
            .replace('e', 'е')
            .replace('h', 'н')
            .replace('k', 'к')
            .replace('m', 'м')
            .replace('o', 'о')
            .replace('p', 'р')
            .replace('t', 'т')
            .replace('x', 'х')
            .replace('y', 'у')
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '-', '.', ',', '!', '?')
    }

    private suspend fun deduplicateExistingTracks(): Int {
        var removed = 0
        val all = trackDao.getAll()
        val grouped = all.filter { !it.filePath.isNullOrBlank() }
            .groupBy { normalizePath(it.filePath!!) }
        for ((_, dupes) in grouped) {
            if (dupes.size < 2) continue
            // Prefer rich downloaded entries (YT / VK / direct) over generic WEB / local scans
            val sorted = dupes.sortedWith(
                compareByDescending<TrackEntity> { if (it.isFavorite) 1 else 0 }
                    .thenByDescending { coverPriority(it.coverUri) }
                    .thenByDescending { sourcePriority(it.sourceType) },
            )
            var keep = sorted.first()
            val rest = sorted.drop(1)
            val anyFav = rest.any { it.isFavorite }
            val bestCover = (listOf(keep) + rest)
                .maxByOrNull { coverPriority(it.coverUri) }
                ?.coverUri
                ?.takeIf(::hasReadableCover)
                ?: keep.coverUri?.takeIf(::hasReadableCover)
            if ((anyFav && !keep.isFavorite) || bestCover != keep.coverUri) {
                keep = keep.copy(isFavorite = keep.isFavorite || anyFav, coverUri = bestCover)
                trackDao.update(keep)
            }
            rest.forEach { old ->
                playlistDao.reassignTrackReferences(old.id, keep.id)
                statsMigrationHelper.reassignTrackSessions(old.id, keep.id)
                trackDao.deleteById(old.id)
                removed++
            }
        }
        return removed
    }

    private fun sourcePriority(sourceType: String): Int = when (sourceType) {
        TrackEntity.SOURCE_YOUTUBE -> 5
        TrackEntity.SOURCE_VK -> 4
        TrackEntity.SOURCE_DIRECT -> 3
        TrackEntity.SOURCE_OTHER -> 1
        else -> 2
    }

    private fun normalizePath(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path).lowercase()

    /**
     * Imports a newly downloaded audio file directly into Room and notifies MediaStore.
     */
    suspend fun importDownloadedFile(
        file: File,
        fallbackTitle: String,
        fallbackArtist: String,
        coverUri: String?,
        sourceUrl: String,
        sourceType: String,
    ): TrackEntity = withContext(Dispatchers.IO) {
        MediaScannerConnection.scanFile(
            context,
            arrayOf(file.absolutePath),
            arrayOf(guessMimeType(file.extension)),
            null,
        )

        val extracted = extractTrackFromFile(
            file = file,
            fallbackTitle = fallbackTitle,
            fallbackArtist = fallbackArtist,
            fallbackCoverUri = coverUri,
            sourceUrl = sourceUrl,
            sourceType = sourceType,
        )

        val existingByUri = trackDao.getByUri(extracted.uri)
        if (existingByUri != null) return@withContext existingByUri

        val existingByPath = trackDao.getByFilePath(file.absolutePath)
        if (existingByPath != null) {
            val upgraded = existingByPath.copy(
                title = extracted.title.ifBlank { existingByPath.title },
                artist = extracted.artist.ifBlank { existingByPath.artist },
                coverUri = extracted.coverUri ?: existingByPath.coverUri,
                sourceUrl = sourceUrl,
                sourceType = sourceType,
            )
            trackDao.update(upgraded)
            return@withContext upgraded
        }

        val newId = trackDao.insert(extracted)
        if (newId > 0L) {
            extracted.copy(id = newId)
        } else {
            trackDao.getByUri(extracted.uri) ?: extracted
        }
    }

    fun getDownloadsDirectory(): File {
        val publicMusic = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val dir = File(publicMusic, "NihilMusic")
        if (!dir.exists() && !dir.mkdirs()) {
            val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "NihilMusic")
            fallback.mkdirs()
            return fallback
        }
        return if (dir.canWrite()) dir else {
            val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "NihilMusic")
            fallback.mkdirs()
            fallback
        }
    }

    private fun extractTrackFromFile(
        file: File,
        fallbackTitle: String = file.nameWithoutExtension,
        fallbackArtist: String = "",
        fallbackCoverUri: String? = null,
        sourceUrl: String?,
        sourceType: String,
    ): TrackEntity {
        val retriever = MediaMetadataRetriever()
        var title = fallbackTitle
        var artist = fallbackArtist
        var album = ""
        var duration = 0L
        var coverUri = fallbackCoverUri

        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }?.let { title = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }?.let { artist = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.takeIf { it.isNotBlank() }?.let { album = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.let { duration = it }

            val embeddedUri = extractEmbeddedCoverToCache(file)
            if (embeddedUri != null) {
                coverUri = embeddedUri
            } else if (!fallbackCoverUri.isNullOrBlank() && fallbackCoverUri.startsWith("http")) {
                // Download remote cover art locally so it works 100% offline & in Media3 notifications
                runCatching {
                    val req = Request.Builder().url(fallbackCoverUri).build()
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bytes = resp.body.bytes()
                            if (bytes.isNotEmpty()) {
                                val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
                                val hash = coverHashKey(file)
                                val coverFile = File(coversDir, "dl_${hash}.jpg")
                                coverFile.writeBytes(bytes)
                                coverUri = Uri.fromFile(coverFile).toString()
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Keep fallbacks
        } finally {
            runCatching { retriever.release() }
        }

        return TrackEntity(
            title = title.ifBlank { file.nameWithoutExtension },
            artist = artist,
            album = album,
            durationMs = duration,
            uri = Uri.fromFile(file).toString(),
            filePath = file.absolutePath,
            coverUri = coverUri,
            sourceUrl = sourceUrl,
            sourceType = sourceType,
            addedAt = System.currentTimeMillis(),
        )
    }

    private fun splitArtistAndTitle(rawArtist: String, rawTitle: String): Pair<String, String> {
        if (rawArtist.isNotBlank()) return rawArtist.trim() to rawTitle.trim()
        val separators = listOf(" — ", " – ", " - ")
        for (sep in separators) {
            val idx = rawTitle.indexOf(sep)
            if (idx in 1 until rawTitle.length - sep.length) {
                val a = rawTitle.substring(0, idx).trim()
                val t = rawTitle.substring(idx + sep.length).trim()
                if (a.isNotEmpty() && t.isNotEmpty()) return a to t
            }
        }
        return "" to rawTitle.trim()
    }

    private fun guessMimeType(ext: String): String = when (ext.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "audio/*"
    }

    companion object {
        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "webm")
    }
}
