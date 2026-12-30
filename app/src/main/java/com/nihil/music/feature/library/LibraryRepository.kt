package com.nihil.music.feature.library

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.room.withTransaction
import com.nihil.music.core.database.NihilDatabase
import com.nihil.music.core.database.PlaylistDao
import com.nihil.music.core.database.PlaylistEntity
import com.nihil.music.core.database.PlaylistTrackCrossRef
import com.nihil.music.core.database.StatsDao
import com.nihil.music.core.database.TrackDao
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.feature.downloader.AudioTagger
import com.nihil.music.shared.SongKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LibraryRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: NihilDatabase,
    private val trackDao: TrackDao,
    private val playlistDao: PlaylistDao,
    private val statsDao: StatsDao,
    private val okHttpClient: OkHttpClient,
    private val audioTagger: AudioTagger,
    private val scanner: LibraryMediaScanner,
    private val deduplicator: LibraryDeduplicator,
) {
    private val playlistCoverTick = MutableStateFlow(0)
    private val scanAndDedupeMutex = Mutex()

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
    }.flowOn(Dispatchers.IO)

    val playCounts: Flow<Map<Long, Int>> = statsDao.observePlayCountsByTrack().map { rows ->
        rows.associate { it.trackId to it.playCount }
    }
    val trackCount: Flow<Int> = trackDao.observeCount()

    fun searchTracks(query: String): Flow<List<TrackEntity>> =
        if (query.isBlank()) trackDao.observeAll() else trackDao.search(query.trim())

    fun observePlaylistTracks(playlistId: Long): Flow<List<TrackEntity>> =
        playlistDao.observeTracksForPlaylist(playlistId)

    fun getDownloadsDirectory(): File = scanner.getDownloadsDirectory()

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

    suspend fun mergeArtists(sourceNames: Set<String>, targetName: String): Int = withContext(Dispatchers.IO) {
        val cleanTarget = targetName.trim()
        if (cleanTarget.isBlank() || sourceNames.isEmpty()) return@withContext 0
        val ruLocale = Locale.forLanguageTag("ru-RU")
        val normalizedSources = sourceNames.map { it.trim().lowercase(ruLocale) }.toSet()
        val matchingIds = trackDao.getAll()
            .filter { track ->
                val norm = track.artist.trim().lowercase(ruLocale)
                norm in normalizedSources && track.artist != cleanTarget
            }
            .map { it.id }
        if (matchingIds.isEmpty()) return@withContext 0
        db.withTransaction {
            matchingIds.chunked(500).forEach { chunk ->
                trackDao.updateArtistForIds(chunk, cleanTarget)
            }
        }
        matchingIds.size
    }

    suspend fun updateTrackCover(trackId: Long, sourceImageUri: Uri): TrackEntity? =
        updateTrackCoverWithResult(trackId, sourceImageUri).first

    suspend fun updateTrackCoverWithResult(
        trackId: Long,
        sourceImageUri: Uri,
    ): Pair<TrackEntity?, IntentSender?> = withContext(Dispatchers.IO) {
        val track = trackDao.getById(trackId) ?: return@withContext null to null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(sourceImageUri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val coversDir = File(context.filesDir, "covers").apply { mkdirs() }
        coversDir.listFiles { f -> f.name.startsWith("custom_${trackId}_") }?.forEach { it.delete() }
        val outFile = File(coversDir, "custom_${trackId}_${System.currentTimeMillis()}.jpg")

        val maxSide = 800
        var sampleSize = 1
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val maxOrig = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxOrig / (sampleSize * 2) >= maxSide) {
                sampleSize *= 2
            }
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = context.contentResolver.openInputStream(sourceImageUri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        }
        if (decoded != null) {
            val scaled = if (decoded.width > maxSide || decoded.height > maxSide) {
                val ratio = maxSide.toFloat() / maxOf(decoded.width, decoded.height)
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * ratio).toInt().coerceAtLeast(1),
                    (decoded.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else decoded
            try {
                outFile.outputStream().use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
            } finally {
                if (scaled !== decoded) scaled.recycle()
                decoded.recycle()
            }
        } else {
            context.contentResolver.openInputStream(sourceImageUri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return@withContext null to null
        }

        val updated = track.copy(coverUri = Uri.fromFile(outFile).toString())
        trackDao.update(updated)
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
        trackDao.getAll()
            .filter { !it.filePath.isNullOrBlank() }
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
        db.withTransaction {
            val playlistId = playlistDao.insert(PlaylistEntity(name = folder.name.trim()))
            if (folder.trackIds.isNotEmpty()) {
                val refs = folder.trackIds.mapIndexed { idx, trackId ->
                    PlaylistTrackCrossRef(playlistId = playlistId, trackId = trackId, position = idx)
                }
                playlistDao.addTracksToPlaylist(refs)
            }
            playlistId
        }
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
                runCatching { MediaScannerConnection.scanFile(context, arrayOf(path), null, null) }
                finishTrackDbDeletion(track)
                return@withContext DeleteFromDeviceResult.Deleted
            }
            return@withContext DeleteFromDeviceResult.Failed("Не удалось удалить файл")
        }

        if (rawUri.startsWith("content://")) {
            val parsed = runCatching { Uri.parse(rawUri) }.getOrNull()
                ?: return@withContext DeleteFromDeviceResult.Failed("Некорректный адрес файла")

            if (!scanner.isTrackFileAccessible(track)) {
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

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                return@withContext runCatching {
                    val pi = MediaStore.createDeleteRequest(context.contentResolver, listOf(parsed))
                    DeleteFromDeviceResult.NeedsConfirmation(pi.intentSender)
                }.getOrElse {
                    DeleteFromDeviceResult.Failed(it.localizedMessage ?: "Не удалось запросить удаление")
                }
            }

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

    suspend fun addTracksToPlaylist(playlistId: Long, trackIds: List<Long>) = withContext(Dispatchers.IO) {
        if (trackIds.isEmpty()) return@withContext
        db.withTransaction {
            playlistDao.addTracksToPlaylist(
                trackIds.map { tid -> PlaylistTrackCrossRef(playlistId = playlistId, trackId = tid) },
            )
        }
    }

    suspend fun removeTrackFromPlaylist(playlistId: Long, trackId: Long) = withContext(Dispatchers.IO) {
        playlistDao.removeTrackFromPlaylist(playlistId, trackId)
    }

    suspend fun removeMissingTracks(): Int = withContext(Dispatchers.IO) {
        deduplicator.removeMissingTracksLocked(trackDao.getAll())
    }

    data class MigrationStats(
        val tagged: Int,
        val failed: Int,
        val lastError: String? = null,
    )

    suspend fun migrateDownloadedFilesMetadataDetailed(skipTrackId: Long? = null): MigrationStats = withContext(Dispatchers.IO) {
        scanAndDedupeMutex.withLock {
            val downloadsRoot = runCatching { getDownloadsDirectory().canonicalPath.lowercase() }.getOrNull()
                ?: return@withLock MigrationStats(0, 0)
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
                        trackDao.update(track.copy(filePath = newFile.absolutePath, uri = newUri))
                    }
                }
                if (res.embeddedOk) tagged++ else {
                    failed++
                    if (!res.error.isNullOrBlank()) lastErr = res.error
                }
            }
            MigrationStats(tagged, failed, lastErr)
        }
    }

    suspend fun migrateDownloadedFilesMetadata(skipTrackId: Long? = null): Int =
        migrateDownloadedFilesMetadataDetailed(skipTrackId).tagged

    suspend fun scanDeviceAudio(): Int = withContext(Dispatchers.IO) {
        scanAndDedupeMutex.withLock { scanDeviceAudioLocked() }
    }

    private suspend fun scanDeviceAudioLocked(): Int {
        val existingSnapshot = trackDao.getAll()
        val existingSnapByUri = existingSnapshot.associateBy { it.uri }
        val found = scanner.scanDeviceMediaStoreAndDownloads(existingSnapshot)

        val takenCandidatePaths = mutableSetOf<String>()
        val accessibleDbUris = HashSet<String>(existingSnapshot.size)
        val accessibleDbPaths = HashSet<String>(existingSnapshot.size)
        val missingCandidates = mutableListOf<TrackEntity>()
        val currentSnapshot = existingSnapshot.toMutableList()
        for (t in existingSnapshot) {
            if (scanner.isTrackFileAccessible(t)) {
                accessibleDbUris += t.uri
                t.filePath?.let { accessibleDbPaths += scanner.normalizePath(it) }
            } else {
                missingCandidates += t
            }
        }

        val relinkUpdates = mutableListOf<TrackEntity>()
        for (missing in missingCandidates) {
            val missingName = missing.filePath?.let { File(it).name }?.lowercase()
            val missingSongKey = SongKey.dedupeKey(missing.artist, missing.title)
            val relocated = found.firstOrNull { cand ->
                val cNormPath = cand.filePath?.let(scanner::normalizePath)
                val cKey = cNormPath ?: cand.uri
                if (cKey in takenCandidatePaths) return@firstOrNull false
                if (cand.uri in accessibleDbUris || (cNormPath != null && cNormPath in accessibleDbPaths)) {
                    return@firstOrNull false
                }
                val durOk = SongKey.isCompatibleDuration(missing.durationMs, cand.durationMs)
                val sameFileName = !missingName.isNullOrBlank() &&
                    cand.filePath?.let { File(it).name.lowercase() } == missingName && durOk
                val sameSong = missingSongKey != null && SongKey.dedupeKey(cand.artist, cand.title) == missingSongKey && durOk
                sameFileName || sameSong
            }
            if (relocated != null) {
                val conflict = existingSnapByUri[relocated.uri]
                if (conflict == null || conflict.id == missing.id) {
                    val updated = missing.copy(uri = relocated.uri, filePath = relocated.filePath)
                    relinkUpdates += updated
                    val idx = currentSnapshot.indexOfFirst { it.id == missing.id }
                    if (idx >= 0) currentSnapshot[idx] = updated
                    accessibleDbUris += relocated.uri
                    relocated.filePath?.let { accessibleDbPaths += scanner.normalizePath(it) }
                    takenCandidatePaths += relocated.filePath?.let(scanner::normalizePath) ?: relocated.uri
                }
            }
        }

        if (relinkUpdates.isNotEmpty()) {
            db.withTransaction { trackDao.updateAll(relinkUpdates) }
        }

        deduplicator.removeMissingTracksLocked(currentSnapshot)
        deduplicator.removeDuplicateTracksLocked(deletePhysicalFiles = false)

        if (found.isEmpty()) return 0
        val existingAll = trackDao.getAll()
        val existingByUri = existingAll.associateBy { it.uri }.toMutableMap()
        val existingByPath = existingAll.filter { !it.filePath.isNullOrBlank() }
            .associateBy { scanner.normalizePath(it.filePath!!) }.toMutableMap()
        val existingBySongKey = mutableMapOf<String, MutableList<TrackEntity>>()
        existingAll.forEach { t ->
            SongKey.dedupeKey(t.artist, t.title)?.let { sk ->
                existingBySongKey.getOrPut(sk) { mutableListOf() } += t
            }
        }
        val toInsert = mutableListOf<TrackEntity>()
        val toUpdate = mutableMapOf<Long, TrackEntity>()
        val pendingBySongKey = mutableMapOf<String, MutableList<TrackEntity>>()

        val orderedFound = found.sortedByDescending { scanner.coverPriority(it.coverUri) }
        orderedFound.forEach { candidate ->
            val normPath = candidate.filePath?.let(scanner::normalizePath)
            val sk = SongKey.dedupeKey(candidate.artist, candidate.title)
            val existingByExact = existingByUri[candidate.uri] ?: normPath?.let { existingByPath[it] }
            val existingBySong = if (existingByExact == null && sk != null) {
                existingBySongKey[sk]?.firstOrNull { SongKey.isCompatibleDuration(it.durationMs, candidate.durationMs) }
            } else null
            val existing = existingByExact ?: existingBySong

            if (existing == null) {
                val alreadyQueued = sk != null &&
                    pendingBySongKey[sk]?.any { SongKey.isCompatibleDuration(it.durationMs, candidate.durationMs) } == true
                if (!alreadyQueued) {
                    toInsert += candidate
                    if (sk != null) pendingBySongKey.getOrPut(sk) { mutableListOf() } += candidate
                }
            } else {
                val needArtistFix = existing.artist.isBlank() && candidate.artist.isNotBlank()
                val existingIsSharedArt = scanner.isSharedMediaStoreAlbumArt(existing.coverUri)
                val needReplaceSharedWithReal = existingIsSharedArt &&
                    !candidate.coverUri.isNullOrBlank() &&
                    !scanner.isSharedMediaStoreAlbumArt(candidate.coverUri)
                val needCoverCleanup = existingByExact != null &&
                    existingIsSharedArt &&
                    candidate.coverUri == null
                val needBetterCover = !scanner.hasReadableCover(existing.coverUri) && scanner.hasReadableCover(candidate.coverUri)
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
                    toUpdate[upgraded.id] = upgraded
                    existingByUri[upgraded.uri] = upgraded
                    upgraded.filePath?.let { existingByPath[scanner.normalizePath(it)] = upgraded }
                    SongKey.dedupeKey(upgraded.artist, upgraded.title)?.let { k ->
                        existingBySongKey[k]?.let { list ->
                            val idx = list.indexOfFirst { it.id == upgraded.id }
                            if (idx >= 0) list[idx] = upgraded
                        }
                    }
                }
            }
        }

        val workingAll = existingByUri.values.toList()
        val albumArtCountsDb = workingAll.filter { scanner.isSharedMediaStoreAlbumArt(it.coverUri) }
            .groupingBy { it.coverUri!! }.eachCount()
        for (track in workingAll) {
            if (!scanner.isSharedMediaStoreAlbumArt(track.coverUri)) continue
            val backing = track.filePath?.let(::File)?.takeIf { it.exists() && it.isFile }
            val embedded = backing?.let(scanner::extractEmbeddedCoverToCache)
            if (embedded != null) {
                toUpdate[track.id] = track.copy(coverUri = embedded)
            } else if (SongKey.isGenericFolderAlbum(track.album) || (albumArtCountsDb[track.coverUri] ?: 0) > 1) {
                toUpdate[track.id] = track.copy(coverUri = null)
            }
        }

        var insertedCount = 0
        if (toUpdate.isNotEmpty() || toInsert.isNotEmpty()) {
            db.withTransaction {
                if (toUpdate.isNotEmpty()) {
                    trackDao.updateAll(toUpdate.values.toList())
                }
                if (toInsert.isNotEmpty()) {
                    val inserted = trackDao.insertAll(toInsert)
                    insertedCount = inserted.count { it != -1L }
                }
            }
        }
        return insertedCount
    }

    suspend fun removeDuplicateTracks(deletePhysicalFiles: Boolean = true): Int = withContext(Dispatchers.IO) {
        scanAndDedupeMutex.withLock { deduplicator.removeDuplicateTracksLocked(deletePhysicalFiles) }
    }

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
            arrayOf(scanner.guessMimeType(file.extension)),
            null,
        )

        val extracted = scanner.extractTrackFromFile(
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
        if (newId > 0L) extracted.copy(id = newId) else (trackDao.getByUri(extracted.uri) ?: extracted)
    }
}
