package com.nihil.music.feature.downloader

import android.app.RecoverableSecurityException
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class TagResult(
    val file: File,
    val embeddedOk: Boolean,
    val error: String? = null,
    val needsWritePermission: IntentSender? = null,
)

/**
 * Losslessly rewrites audio container metadata tags (title, artist, album, optional cover art)
 * via the bundled youtubedl-android ffmpeg binary, renames files cleanly to `Artist - Title.<ext>`,
 * and immediately updates Android MediaStore TITLE/ARTIST columns so Telegram, Huawei Music,
 * and file managers show the real artist instead of `<unknown>`.
 */
@Singleton
class AudioTagger @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val initMutex = Mutex()
    @Volatile
    private var ffmpegReady = false

    @Volatile
    var lastError: String? = null
        private set

    private suspend fun ensureFfmpeg(): File? = withContext(Dispatchers.IO) {
        if (!ffmpegReady) {
            initMutex.withLock {
                if (!ffmpegReady) {
                    runCatching { YoutubeDL.getInstance().init(context) }
                    runCatching { FFmpeg.getInstance().init(context) }
                    ffmpegReady = true
                }
            }
        }
        val candidates = listOf(
            File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so"),
            File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/bin/ffmpeg"),
        )
        val found = candidates.firstOrNull { it.exists() && it.canExecute() }
            ?: candidates.firstOrNull { it.exists() }
        if (found == null) {
            lastError = "libffmpeg.so не найден"
        }
        found
    }

    private fun buildLdLibraryPath(): String {
        val pkgs = File(context.noBackupFilesDir, "youtubedl-android/packages")
        return listOf(
            File(pkgs, "ffmpeg/usr/lib").absolutePath,
            File(pkgs, "python/usr/lib").absolutePath,
            File(pkgs, "aria2c/usr/lib").absolutePath,
            context.applicationInfo.nativeLibraryDir,
        ).distinct().joinToString(":")
    }

    fun buildCleanBaseName(artist: String, title: String): String {
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val combined = if (cleanArtist.isNotBlank() && !cleanTitle.contains(cleanArtist, ignoreCase = true)) {
            "$cleanArtist - $cleanTitle"
        } else {
            cleanTitle
        }
        return sanitizeFilename(combined)
    }

    fun isUsableTitle(title: String?): Boolean {
        if (title.isNullOrBlank()) return false
        val t = title.trim()
        val lower = t.lowercase()
        if (lower in setOf("<unknown>", "unknown", "без названия", "vk трек", "audio", "index", "track")) return false
        if (looksLikeRandomToken(t)) return false
        return true
    }

    fun looksLikeRandomToken(name: String): Boolean {
        val s = name.trim()
        if (s.length < 14 || s.contains(' ')) return false
        val alnumDash = s.count { it.isLetterOrDigit() || it == '-' || it == '_' } == s.length
        val hasDigits = s.any { it.isDigit() }
        val hasUpper = s.any { it.isUpperCase() }
        val hasLower = s.any { it.isLowerCase() }
        return alnumDash && hasDigits && (hasUpper && hasLower)
    }

    fun needsFix(
        file: File,
        expectedTitle: String,
        expectedArtist: String,
        expectEmbeddedCover: Boolean = false,
        enforceCleanName: Boolean = true,
    ): Boolean {
        if (!file.exists() || !isUsableTitle(expectedTitle)) return false
        if (enforceCleanName) {
            val expectedBase = buildCleanBaseName(expectedArtist, expectedTitle)
            val curName = file.nameWithoutExtension
            val nameLooksBad = looksLikeRandomToken(curName) ||
                (curName != expectedBase && !curName.startsWith("$expectedBase (") && !curName.contains(expectedTitle.take(18), ignoreCase = true))
            if (nameLooksBad) return true
        }

        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val embeddedTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty().trim()
            val embeddedArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty().trim()
            val titleMissing = embeddedTitle.isBlank() ||
                embeddedTitle.equals("<unknown>", ignoreCase = true) ||
                looksLikeRandomToken(embeddedTitle)
            val artistMissing = expectedArtist.isNotBlank() &&
                (embeddedArtist.isBlank() || embeddedArtist.equals("<unknown>", ignoreCase = true))
            val coverMissing = expectEmbeddedCover && retriever.embeddedPicture == null
            titleMissing || artistMissing || coverMissing
        } catch (_: Exception) {
            true
        } finally {
            runCatching { retriever.release() }
        }
    }

    suspend fun retagAndRename(
        srcFile: File,
        title: String,
        artist: String,
        album: String = "",
        coverFile: File? = null,
        outputDir: File = srcFile.parentFile ?: srcFile,
    ): File = retagAndRenameDetailed(srcFile, title, artist, album, coverFile, outputDir).file

    /**
     * Writes embedded title/artist/album (and optional cover art) into a temp file inside internal
     * `cacheDir` first (avoids Scoped Storage ffmpeg quirks), replaces/renames cleanly into
     * `Artist - Title.<ext>`, and updates Android MediaStore TITLE + ARTIST columns immediately.
     */
    suspend fun retagAndRenameDetailed(
        srcFile: File,
        title: String,
        artist: String,
        album: String = "",
        coverFile: File? = null,
        outputDir: File = srcFile.parentFile ?: srcFile,
        keepOriginalName: Boolean = false,
        contentUriFallback: android.net.Uri? = null,
    ): TagResult = withContext(Dispatchers.IO) {
        if (!srcFile.exists() || !isUsableTitle(title)) {
            return@withContext TagResult(srcFile, embeddedOk = false)
        }

        outputDir.mkdirs()
        val ext = srcFile.extension.lowercase().ifBlank { "m4a" }
        val baseName = buildCleanBaseName(artist, title)
        val targetFile = if (keepOriginalName) {
            srcFile
        } else {
            uniqueTargetFile(outputDir, baseName, ext, excluding = srcFile)
        }

        // Work inside app cacheDir so ffmpeg never hits external storage temp/rename restrictions
        val workDir = File(context.cacheDir, "tagger").apply { mkdirs() }
        val tmpSrc = File(workDir, "in_${System.nanoTime()}.$ext")
        val tmpOut = File(workDir, "out_${System.nanoTime()}.$ext")

        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        val cleanAlbum = album.trim()
        val ffmpegBin = ensureFfmpeg()
        var taggedOk = false
        var errMsg: String? = lastError

        try {
            if (ffmpegBin != null) {
                srcFile.copyTo(tmpSrc, overwrite = true)

                val canEmbedCover = coverFile != null && coverFile.exists() && coverFile.length() > 0L &&
                    ext in setOf("mp3", "m4a", "mp4", "flac")
                if (canEmbedCover) {
                    val (ok, err) = runFfmpegTag(
                        ffmpegBin = ffmpegBin,
                        src = tmpSrc,
                        dst = tmpOut,
                        ext = ext,
                        title = cleanTitle,
                        artist = cleanArtist,
                        album = cleanAlbum,
                        cover = coverFile,
                    )
                    taggedOk = ok
                    if (!ok) errMsg = err
                }
                if (!taggedOk) {
                    tmpOut.delete()
                    val (ok, err) = runFfmpegTag(
                        ffmpegBin = ffmpegBin,
                        src = tmpSrc,
                        dst = tmpOut,
                        ext = ext,
                        title = cleanTitle,
                        artist = cleanArtist,
                        album = cleanAlbum,
                        cover = null,
                    )
                    taggedOk = ok
                    if (!ok) errMsg = err
                }
            }

            val finalFile: File
            if (taggedOk && tmpOut.exists() && tmpOut.length() > 0L) {
                // Verify target copy succeeds BEFORE deleting source!
                val directSwapped = runCatching {
                    val stageDest = File(outputDir, ".nihil_swap_${System.nanoTime()}.$ext")
                    tmpOut.copyTo(stageDest, overwrite = true)
                    val samePath = targetFile.canonicalPath == srcFile.canonicalPath
                    val backupFile = if (samePath && srcFile.exists()) {
                        File(outputDir, ".nihil_bak_${System.nanoTime()}.$ext")
                    } else null
                    val backedUp = backupFile == null || srcFile.renameTo(backupFile)
                    if (!backedUp) {
                        stageDest.delete()
                        return@runCatching false
                    }
                    if (!samePath && targetFile.exists()) targetFile.delete()
                    val moved = stageDest.renameTo(targetFile) || runCatching {
                        stageDest.copyTo(targetFile, overwrite = true)
                        stageDest.delete()
                        true
                    }.getOrDefault(false)
                    val ok = moved && targetFile.exists() && targetFile.length() > 0L
                    if (ok) {
                        backupFile?.delete()
                        if (!samePath && srcFile.exists()) srcFile.delete()
                    } else {
                        stageDest.delete()
                        if (backupFile != null && backupFile.exists() && !srcFile.exists()) {
                            backupFile.renameTo(srcFile)
                        }
                    }
                    ok
                }.getOrDefault(false)

                var writePermissionSender: IntentSender? = null
                val fallbackOk = if (!directSwapped && contentUriFallback != null) {
                    try {
                        context.contentResolver.openOutputStream(contentUriFallback, "rwt")?.use { out ->
                            tmpOut.inputStream().use { inp -> inp.copyTo(out) }
                        } != null
                    } catch (sec: SecurityException) {
                        writePermissionSender = when {
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> runCatching {
                                MediaStore.createWriteRequest(context.contentResolver, listOf(contentUriFallback)).intentSender
                            }.getOrNull()
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException ->
                                sec.userAction.actionIntent.intentSender
                            else -> null
                        }
                        false
                    } catch (_: Exception) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            writePermissionSender = runCatching {
                                MediaStore.createWriteRequest(context.contentResolver, listOf(contentUriFallback)).intentSender
                            }.getOrNull()
                        }
                        false
                    }
                } else false

                finalFile = if (directSwapped) targetFile else srcFile
                if (!directSwapped && !fallbackOk) {
                    taggedOk = false
                    errMsg = if (writePermissionSender != null) "Требуется разрешение на изменение файла" else "Нет доступа на запись в файл"
                    if (writePermissionSender != null) {
                        return@withContext TagResult(
                            file = srcFile,
                            embeddedOk = false,
                            error = errMsg,
                            needsWritePermission = writePermissionSender,
                        )
                    }
                }
            } else {
                // Record error for visibility, still keep filename clean
                if (!errMsg.isNullOrBlank()) lastError = errMsg
                finalFile = if (targetFile.canonicalPath != srcFile.canonicalPath) {
                    if (srcFile.renameTo(targetFile)) {
                        targetFile
                    } else {
                        runCatching {
                            srcFile.copyTo(targetFile, overwrite = true)
                            srcFile.delete()
                            targetFile
                        }.getOrDefault(srcFile)
                    }
                } else {
                    srcFile
                }
            }

            // Purge stale old path from MediaStore immediately
            if (srcFile.absolutePath != finalFile.absolutePath) {
                runCatching {
                    context.contentResolver.delete(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        "${MediaStore.Audio.Media.DATA} = ?",
                        arrayOf(srcFile.absolutePath),
                    )
                }
            }

            // Trigger MediaScanner AND immediately patch MediaStore TITLE + ARTIST columns so
            // Telegram, Huawei Music, and other players NEVER show `<unknown>`!
            runCatching {
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(finalFile.absolutePath),
                    null,
                ) { _, uri ->
                    if (uri != null) {
                        runCatching {
                            val cv = ContentValues().apply {
                                put(MediaStore.Audio.Media.TITLE, cleanTitle)
                                if (cleanArtist.isNotBlank()) put(MediaStore.Audio.Media.ARTIST, cleanArtist)
                                if (cleanAlbum.isNotBlank()) put(MediaStore.Audio.Media.ALBUM, cleanAlbum)
                            }
                            context.contentResolver.update(uri, cv, null, null)
                        }
                    }
                }
            }
            // Also update existing MediaStore row synchronously by DATA path (in case callback lags)
            runCatching {
                val cv = ContentValues().apply {
                    put(MediaStore.Audio.Media.TITLE, cleanTitle)
                    if (cleanArtist.isNotBlank()) put(MediaStore.Audio.Media.ARTIST, cleanArtist)
                    if (cleanAlbum.isNotBlank()) put(MediaStore.Audio.Media.ALBUM, cleanAlbum)
                }
                context.contentResolver.update(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    cv,
                    "${MediaStore.Audio.Media.DATA} = ?",
                    arrayOf(finalFile.absolutePath),
                )
            }

            TagResult(finalFile, embeddedOk = taggedOk, error = if (taggedOk) null else errMsg)
        } finally {
            tmpSrc.delete()
            tmpOut.delete()
        }
    }

    private fun runFfmpegTag(
        ffmpegBin: File,
        src: File,
        dst: File,
        ext: String,
        title: String,
        artist: String,
        album: String,
        cover: File?,
    ): Pair<Boolean, String?> = try {
        val cmd = buildList {
            add(ffmpegBin.absolutePath)
            add("-v"); add("error")
            add("-y")
            add("-i"); add(src.absolutePath)
            if (cover != null) {
                add("-i"); add(cover.absolutePath)
                add("-map"); add("0:a")
                add("-map"); add("1:v")
                add("-c:a"); add("copy")
                add("-c:v"); add(if (ext == "mp3") "mjpeg" else "copy")
                add("-disposition:v"); add("attached_pic")
            } else {
                add("-map"); add("0:a")
                add("-c:a"); add("copy")
            }
            if (ext == "mp3") {
                add("-id3v2_version"); add("3")
            }
            if (ext == "m4a" || ext == "mp4") {
                add("-movflags"); add("+faststart")
            }
            add("-metadata"); add("title=$title")
            if (artist.isNotBlank()) {
                add("-metadata"); add("artist=$artist")
            }
            if (album.isNotBlank()) {
                add("-metadata"); add("album=$album")
            }
            add(dst.absolutePath)
        }
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        pb.environment()["LD_LIBRARY_PATH"] = buildLdLibraryPath()
        pb.environment()["TMPDIR"] = context.cacheDir.absolutePath
        pb.directory(context.cacheDir)
        val proc = pb.start()
        val err = proc.inputStream.bufferedReader().readText().trim()
        val code = proc.waitFor()
        if (code != 0) {
            Log.w(TAG, "ffmpeg tag failed ($code) for ${src.name}: ${err.take(240)}")
            false to "ffmpeg($code): ${err.take(120)}"
        } else if (!dst.exists() || dst.length() == 0L) {
            false to "ffmpeg пустой выход"
        } else {
            true to null
        }
    } catch (ex: Exception) {
        Log.w(TAG, "ffmpeg tag exception for ${src.name}", ex)
        false to (ex.localizedMessage ?: ex.javaClass.simpleName)
    }

    private fun uniqueTargetFile(outputDir: File, baseName: String, ext: String, excluding: File): File {
        val exclCanon = runCatching { excluding.canonicalPath }.getOrDefault(excluding.absolutePath)
        var candidate = File(outputDir, "$baseName.$ext")
        var idx = 2
        while (candidate.exists()) {
            val candCanon = runCatching { candidate.canonicalPath }.getOrDefault(candidate.absolutePath)
            if (candCanon == exclCanon) return candidate
            candidate = File(outputDir, "$baseName ($idx).$ext")
            idx++
        }
        return candidate
    }

    private fun sanitizeFilename(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '.')
            .take(100)
            .ifBlank { "track_${System.currentTimeMillis()}" }

    companion object {
        private const val TAG = "AudioTagger"
    }
}
