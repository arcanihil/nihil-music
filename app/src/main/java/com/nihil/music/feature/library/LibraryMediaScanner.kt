package com.nihil.music.feature.library

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.shared.SongKey
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handles MediaStore & filesystem audio discovery, embedded cover extraction,
 * file accessibility checks, and track metadata extraction.
 */
@Singleton
class LibraryMediaScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
) {
    private val noEmbeddedCoverCache = Collections.synchronizedSet(mutableSetOf<String>())

    fun scanDeviceMediaStoreAndDownloads(existingSnapshot: List<TrackEntity>): List<TrackEntity> {
        val existingSnapByUri = existingSnapshot.associateBy { it.uri }
        val existingSnapByPath = existingSnapshot.filter { !it.filePath.isNullOrBlank() }
            .associateBy { normalizePath(it.filePath!!) }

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
                    val rawArtist = cursor.getString(artistCol).orEmpty().takeIf { it != "<unknown>" }.orEmpty()
                    val (parsedArtist, parsedTitle) = SongKey.splitArtistAndTitle(rawArtist, rawTitle)
                    val rawAlbum = cursor.getString(albumCol).orEmpty().takeIf { it != "<unknown>" }.orEmpty()
                    val duration = cursor.getLong(durCol).coerceAtLeast(0L)
                    if (duration < 5_000L) continue
                    val path = if (dataCol >= 0) cursor.getString(dataCol) else null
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

                for (i in found.indices) {
                    val item = found[i]
                    val existingSnap = existingSnapByUri[item.uri]
                        ?: item.filePath?.let { existingSnapByPath[normalizePath(it)] }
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
                        SongKey.isGenericFolderAlbum(item.album) ||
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

        val downloadDir = getDownloadsDirectory()
        downloadDir.listFiles { file ->
            file.isFile && file.extension.lowercase() in AUDIO_EXTENSIONS
        }?.forEach { file ->
            val fileUri = Uri.fromFile(file).toString()
            if (found.none { it.filePath == file.absolutePath || it.uri == fileUri }) {
                found += extractTrackFromFile(file, sourceUrl = null, sourceType = TrackEntity.SOURCE_OTHER)
            }
        }
        return found
    }

    fun isTrackFileAccessible(track: TrackEntity): Boolean {
        val fp = track.filePath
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
                if (!fp.isNullOrBlank() && fp.contains("NihilMusic", ignoreCase = true)) {
                    File(fp).exists()
                } else {
                    true
                }
            }
        }
        return true
    }

    fun extractTrackFromFile(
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

            val embeddedUri = extractEmbeddedCoverFromRetriever(retriever, file)
            if (embeddedUri != null) {
                coverUri = embeddedUri
            } else if (!fallbackCoverUri.isNullOrBlank() && fallbackCoverUri.startsWith("http")) {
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

    fun extractEmbeddedCoverToCache(file: File): String? {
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
            extractEmbeddedCoverFromRetriever(retriever, file, coversDir, targetFile, hash, cacheKey)
        } catch (_: Exception) {
            noEmbeddedCoverCache += cacheKey
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractEmbeddedCoverFromRetriever(
        retriever: MediaMetadataRetriever,
        file: File,
        coversDir: File = File(context.filesDir, "covers").apply { mkdirs() },
        targetFile: File? = null,
        hash: String = coverHashKey(file),
        cacheKey: String = "$hash|${file.lastModified()}|${file.length()}",
    ): String? {
        val outFile = targetFile ?: File(coversDir, "emb_${hash}_${file.lastModified()}.jpg")
        if (outFile.exists() && outFile.length() > 0L) {
            return Uri.fromFile(outFile).toString()
        }
        if (cacheKey in noEmbeddedCoverCache) return null
        val embeddedPic = runCatching { retriever.embeddedPicture }.getOrNull()
        return if (embeddedPic != null && embeddedPic.isNotEmpty()) {
            coversDir.listFiles { f -> f.name.startsWith("emb_${hash}_") }?.forEach { it.delete() }
            outFile.writeBytes(embeddedPic)
            Uri.fromFile(outFile).toString()
        } else {
            noEmbeddedCoverCache += cacheKey
            null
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

    fun hasReadableCover(coverUri: String?): Boolean {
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

    fun coverPriority(coverUri: String?): Int {
        if (!hasReadableCover(coverUri)) return 0
        val uri = coverUri!!
        return when {
            uri.contains("/custom_") -> 3
            uri.startsWith("file://") || uri.startsWith("http") -> 2
            isSharedMediaStoreAlbumArt(uri) -> 1
            else -> 2
        }
    }

    fun sourcePriority(sourceType: String): Int = when (sourceType) {
        TrackEntity.SOURCE_YOUTUBE -> 5
        TrackEntity.SOURCE_VK -> 4
        TrackEntity.SOURCE_DIRECT -> 3
        TrackEntity.SOURCE_OTHER -> 1
        else -> 2
    }

    fun isSharedMediaStoreAlbumArt(coverUri: String?): Boolean =
        coverUri?.startsWith("content://media/external/audio/albumart") == true

    fun normalizePath(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path).lowercase()

    fun guessMimeType(ext: String): String = when (ext.lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "opus", "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "audio/*"
    }

    private fun coverHashKey(file: File): String {
        val canon = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val digest = MessageDigest.getInstance("SHA-256").digest(canon.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    companion object {
        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "webm")
    }
}
