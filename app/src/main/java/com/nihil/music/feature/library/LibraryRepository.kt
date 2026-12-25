package com.nihil.music.feature.library

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.nihil.music.core.database.PlaylistDao
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.PlaylistTrackCrossRef
import com.nihil.music.core.database.StatsDao
import com.nihil.music.core.database.StatsMigrationHelper
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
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
) {
    private val playlistCoverTick = MutableStateFlow(0)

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
        withContext(Dispatchers.IO) {
            trackDao.updateMetadata(id, title.trim(), artist.trim(), album.trim())
            trackDao.getById(id)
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
        withContext(Dispatchers.IO) {
            val track = trackDao.getById(trackId) ?: return@withContext null
            val rawBytes = context.contentResolver.openInputStream(sourceImageUri)?.use { it.readBytes() }
                ?: return@withContext null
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
            updated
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

    suspend fun deleteTrack(track: TrackEntity, deleteFile: Boolean = false) = withContext(Dispatchers.IO) {
        trackDao.deleteById(track.id)
        if (deleteFile && !track.filePath.isNullOrBlank()) {
            runCatching { File(track.filePath).delete() }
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
        for (track in all) {
            if (!isTrackFileAccessible(track)) {
                trackDao.deleteById(track.id)
                removed++
            }
        }
        removed
    }

    private fun isTrackFileAccessible(track: TrackEntity): Boolean {
        val rawUri = track.uri
        if (rawUri.startsWith("file://")) {
            val path = runCatching { Uri.parse(rawUri).path }.getOrNull() ?: track.filePath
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
            if (inMediaStore == true) return true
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
                val fp = track.filePath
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
     * Scans device audio library via MediaStore and inserts missing tracks without overwriting existing data.
     * Also removes database entries for tracks deleted from storage.
     */
    suspend fun scanDeviceAudio(): Int = withContext(Dispatchers.IO) {
        removeMissingTracks()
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
                    val albumId = cursor.getLong(albumIdCol)
                    val coverUri = validAlbumArtCache.getOrPut(albumId) {
                        val candidate = ContentUris.withAppendedId(albumArtBase, albumId)
                        runCatching {
                            context.contentResolver.openFileDescriptor(candidate, "r")?.use { candidate.toString() }
                        }.getOrNull()
                    }
                    val path = if (dataCol >= 0) cursor.getString(dataCol) else null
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

        // 1) Deduplicate any existing rows in DB that point to the exact same filePath
        // (e.g., file:// YT row + content:// WEB row created by MediaStore scan)
        deduplicateExistingTracks()

        if (found.isEmpty()) return@withContext 0
        val existingAll = trackDao.getAll()
        val existingByUri = existingAll.associateBy { it.uri }
        val existingByPath = existingAll.filter { !it.filePath.isNullOrBlank() }
            .associateBy { normalizePath(it.filePath!!) }
        val toInsert = mutableListOf<TrackEntity>()
        found.forEach { candidate ->
            val normPath = candidate.filePath?.let(::normalizePath)
            val existing = existingByUri[candidate.uri] ?: normPath?.let { existingByPath[it] }
            if (existing == null) {
                toInsert += candidate
            } else {
                val needArtistFix = existing.artist.isBlank() && candidate.artist.isNotBlank()
                val needCoverCleanup = existing.coverUri != null &&
                    existing.coverUri.startsWith("content://media/external/audio/albumart") &&
                    candidate.coverUri == null
                val needBetterCover = existing.coverUri.isNullOrBlank() && !candidate.coverUri.isNullOrBlank()
                if (needArtistFix || needCoverCleanup || needBetterCover) {
                    trackDao.update(
                        existing.copy(
                            title = if (needArtistFix) candidate.title else existing.title,
                            artist = if (needArtistFix) candidate.artist else existing.artist,
                            coverUri = when {
                                needCoverCleanup -> null
                                needBetterCover -> candidate.coverUri
                                else -> existing.coverUri
                            },
                        ),
                    )
                }
            }
        }
        if (toInsert.isEmpty()) return@withContext 0
        val inserted = trackDao.insertAll(toInsert)
        inserted.count { it != -1L }
    }

    /**
     * Scans all tracks in the library and removes duplicate entries (same file path or same normalized
     * artist + title + duration), keeping the best copy and merging favorites, covers, playlists, and stats.
     * Also deletes redundant downloaded audio files inside NihilMusic if a different physical copy exists.
     */
    suspend fun removeDuplicateTracks(): Int = withContext(Dispatchers.IO) {
        var removedCount = 0

        // Pass 1: Exact same file path (never delete the underlying file)
        removedCount += deduplicateExistingTracks()

        // Pass 2: Same normalized (artist, title) with compatible duration
        val remaining = trackDao.getAll()
        val bySongKey = remaining.groupBy { track ->
            val (a, t) = splitArtistAndTitle(track.artist, track.title)
            val normTitle = normalizeKey(t)
            if (normTitle.isBlank() || normTitle == "без названия" || normTitle == "vk трек") {
                "__unique_${track.id}"
            } else {
                "${normalizeKey(a)}||$normTitle"
            }
        }

        val downloadsRoot = runCatching { getDownloadsDirectory().canonicalPath.lowercase() }.getOrNull()

        for ((key, group) in bySongKey) {
            if (key.startsWith("__unique_") || group.size < 2) continue

            // Sub-cluster by compatible duration (<= 4s difference, or unknown duration)
            val clusters = mutableListOf<MutableList<TrackEntity>>()
            for (track in group) {
                val target = clusters.firstOrNull { cluster ->
                    cluster.any { other ->
                        track.durationMs == 0L || other.durationMs == 0L ||
                            kotlin.math.abs(track.durationMs - other.durationMs) <= 4_000L
                    }
                }
                if (target != null) target += track else clusters += mutableListOf(track)
            }

            for (cluster in clusters) {
                if (cluster.size < 2) continue
                val sorted = cluster.sortedWith(
                    compareByDescending<TrackEntity> { if (it.isFavorite) 1 else 0 }
                        .thenByDescending { if (!it.coverUri.isNullOrBlank()) 1 else 0 }
                        .thenByDescending { sourcePriority(it.sourceType) }
                        .thenByDescending { if (it.durationMs > 0L) 1 else 0 }
                        .thenBy { it.addedAt },
                )
                var keep = sorted.first()
                val keepPath = keep.filePath?.let(::normalizePath)
                val dupes = sorted.drop(1)

                val anyFav = dupes.any { it.isFavorite }
                val bestCover = keep.coverUri?.takeIf { it.isNotBlank() }
                    ?: dupes.firstNotNullOfOrNull { it.coverUri?.takeIf { c -> c.isNotBlank() } }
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

                    // Delete redundant physical file ONLY if it's a different file inside NihilMusic downloads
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

        removedCount
    }

    private fun normalizeKey(raw: String): String = raw
        .lowercase()
        .replace('ё', 'е')
        .replace('—', '-')
        .replace('–', '-')
        .replace(Regex("""\s+"""), " ")
        .trim()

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
                    .thenByDescending { if (!it.coverUri.isNullOrBlank()) 1 else 0 }
                    .thenByDescending { sourcePriority(it.sourceType) },
            )
            var keep = sorted.first()
            val rest = sorted.drop(1)
            val anyFav = rest.any { it.isFavorite }
            val bestCover = keep.coverUri?.takeIf { it.isNotBlank() }
                ?: rest.firstNotNullOfOrNull { it.coverUri?.takeIf { c -> c.isNotBlank() } }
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

            val embeddedPic = retriever.embeddedPicture
            if (embeddedPic != null && embeddedPic.isNotEmpty()) {
                val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
                val coverFile = File(coversDir, "${file.nameWithoutExtension.hashCode()}.jpg")
                coverFile.writeBytes(embeddedPic)
                coverUri = Uri.fromFile(coverFile).toString()
            } else if (!fallbackCoverUri.isNullOrBlank() && fallbackCoverUri.startsWith("http")) {
                // Download remote cover art locally so it works 100% offline & in Media3 notifications
                runCatching {
                    val req = Request.Builder().url(fallbackCoverUri).build()
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val bytes = resp.body.bytes()
                            if (bytes.isNotEmpty()) {
                                val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
                                val coverFile = File(coversDir, "${file.nameWithoutExtension.hashCode()}.jpg")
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
