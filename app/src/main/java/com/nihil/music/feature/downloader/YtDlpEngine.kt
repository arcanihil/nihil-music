package com.nihil.music.feature.downloader

import android.content.Context
import android.util.Log
import com.nihil.music.core.settings.AudioOutputFormat
import com.nihil.music.core.settings.AudioQuality
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadedAudioResult(
    val file: File,
    val title: String,
    val artist: String,
    val coverUrl: String?,
)

@Serializable
data class PlaylistPreviewItem(
    val url: String,
    val title: String,
    val uploader: String = "",
    val durationSec: Long = 0L,
)

@Serializable
private data class YtDlpInfoJson(
    val title: String? = null,
    val track: String? = null,
    val artist: String? = null,
    val uploader: String? = null,
    val creator: String? = null,
    val thumbnail: String? = null,
    val duration: Double? = null,
    val webpage_url: String? = null,
    val url: String? = null,
)

@Singleton
class YtDlpEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val json: Json,
) {
    private val initMutex = Mutex()
    @Volatile
    private var initialized = false

    suspend fun ensureInitialized() = withContext(Dispatchers.IO) {
        if (initialized) return@withContext
        initMutex.withLock {
            if (initialized) return@withLock
            YoutubeDL.getInstance().init(context)
            runCatching { FFmpeg.getInstance().init(context) }
                .onFailure { Log.w(TAG, "FFmpeg init warning", it) }
            runCatching { Aria2c.getInstance().init(context) }
                .onFailure { Log.w(TAG, "Aria2c init warning", it) }
            initialized = true
        }
    }

    suspend fun getVersion(): String = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()
            YoutubeDL.getInstance().version(context) ?: "Встроенный"
        }.getOrDefault("Ошибка инициализации")
    }

    suspend fun updateEngine(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            ensureInitialized()
            val status = YoutubeDL.getInstance().updateYoutubeDL(
                context,
                YoutubeDL.UpdateChannel._STABLE,
            )
            val version = YoutubeDL.getInstance().version(context) ?: "Обновлено"
            when (status) {
                YoutubeDL.UpdateStatus.DONE -> "Обновлено до $version"
                YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Актуальная версия ($version)"
                else -> version
            }
        }
    }

    /**
     * Fetches lightweight metadata entries for a playlist URL so the user can pick tracks.
     */
    suspend fun fetchPlaylistEntries(
        url: String,
        cookiesFile: File? = null,
    ): List<PlaylistPreviewItem> = withContext(Dispatchers.IO) {
        ensureInitialized()
        val request = YoutubeDLRequest(url).apply {
            addOption("--flat-playlist")
            addOption("--yes-playlist")
            addOption("-j")
            addOption("--socket-timeout", "20")
            addOption("--no-warnings")
            cookiesFile?.takeIf { it.exists() }?.let {
                addOption("--cookies", it.absolutePath)
            }
        }
        val response = YoutubeDL.getInstance().execute(request)
        response.out
            .lineSequence()
            .mapNotNull { line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("{")) return@mapNotNull null
                runCatching { json.decodeFromString<YtDlpInfoJson>(trimmed) }.getOrNull()
            }
            .mapNotNull { info ->
                val itemUrl = info.webpage_url ?: info.url ?: return@mapNotNull null
                val normalizedUrl = if (itemUrl.startsWith("http")) itemUrl else "https://www.youtube.com/watch?v=$itemUrl"
                PlaylistPreviewItem(
                    url = normalizedUrl,
                    title = info.track ?: info.title ?: "Трек",
                    uploader = info.artist ?: info.uploader ?: info.creator ?: "",
                    durationSec = info.duration?.toLong() ?: 0L,
                )
            }
            .toList()
    }

    suspend fun downloadAudio(
        url: String,
        outputDir: File,
        format: AudioOutputFormat,
        quality: AudioQuality,
        embedCoverAndTags: Boolean,
        cookiesFile: File? = null,
        processId: String,
        extraHeaders: Map<String, String> = emptyMap(),
        preferredTitle: String? = null,
        preferredArtist: String? = null,
        onProgress: (progress: Float, line: String) -> Unit,
    ): DownloadedAudioResult = withContext(Dispatchers.IO) {
        ensureInitialized()
        outputDir.mkdirs()

        val tempDir = File(context.cacheDir, "ytdl_$processId").apply {
            deleteRecursively()
            mkdirs()
        }

        try {
            val baseResult = runCatching {
                executeDownload(
                    url = url,
                    tempDir = tempDir,
                    outputDir = outputDir,
                    format = format,
                    quality = quality,
                    embedCoverAndTags = embedCoverAndTags,
                    cookiesFile = cookiesFile,
                    processId = processId,
                    extraHeaders = extraHeaders,
                    youtubeClientOverride = null,
                    preferredTitle = preferredTitle,
                    preferredArtist = preferredArtist,
                    onProgress = onProgress,
                )
            }
            if (baseResult.isSuccess) return@withContext baseResult.getOrThrow()

            val firstErr = baseResult.exceptionOrNull()!!
            if (firstErr is kotlinx.coroutines.CancellationException) throw firstErr
            currentCoroutineContext().ensureActive()
            val firstMsg = firstErr.localizedMessage.orEmpty()
            val isYouTube = url.lowercase().let { it.contains("youtube.com") || it.contains("youtu.be") }
            val shouldRetryAltClient = isYouTube && (
                firstMsg.contains("not a bot", ignoreCase = true) ||
                    firstMsg.contains("No title found", ignoreCase = true) ||
                    firstMsg.contains("LOGIN_REQUIRED", ignoreCase = true) ||
                    firstMsg.contains("403", ignoreCase = true) ||
                    firstMsg.contains("Requested format is not available", ignoreCase = true)
                )
            if (shouldRetryAltClient) {
                onProgress(0.08f, "Повтор через альтернативный клиент YouTube...")
                tempDir.listFiles()?.forEach { it.deleteRecursively() }
                val altResult = runCatching {
                    executeDownload(
                        url = url,
                        tempDir = tempDir,
                        outputDir = outputDir,
                        format = format,
                        quality = quality,
                        embedCoverAndTags = embedCoverAndTags,
                        cookiesFile = cookiesFile,
                        processId = processId,
                        extraHeaders = extraHeaders,
                        youtubeClientOverride = "android_vr,ios,tv_embedded",
                        preferredTitle = preferredTitle,
                        preferredArtist = preferredArtist,
                        onProgress = onProgress,
                    )
                }
                if (altResult.isSuccess) return@withContext altResult.getOrThrow()
                throw IllegalStateException(formatFriendlyError(altResult.exceptionOrNull()!!))
            }
            throw IllegalStateException(formatFriendlyError(firstErr))
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun executeDownload(
        url: String,
        tempDir: File,
        outputDir: File,
        format: AudioOutputFormat,
        quality: AudioQuality,
        embedCoverAndTags: Boolean,
        cookiesFile: File?,
        processId: String,
        extraHeaders: Map<String, String>,
        youtubeClientOverride: String?,
        preferredTitle: String?,
        preferredArtist: String?,
        onProgress: (progress: Float, line: String) -> Unit,
    ): DownloadedAudioResult {
        val request = YoutubeDLRequest(url).apply {
            addOption("-f", "bestaudio/best")
            addOption("-x")
            addOption("--audio-format", format.extension)
            addOption("--audio-quality", quality.ytDlpQuality)
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("--no-warnings")
            addOption("--socket-timeout", "20")
            addOption("--retries", "2")
            addOption("--fragment-retries", "2")
            addOption("--write-info-json")
            addOption("-o", "${tempDir.absolutePath}/%(title).80s.%(ext)s")
            if (embedCoverAndTags) {
                addOption("--embed-metadata")
                if (format != AudioOutputFormat.OPUS) {
                    addOption("--embed-thumbnail")
                }
            }
            if (!youtubeClientOverride.isNullOrBlank()) {
                addOption("--extractor-args", "youtube:player_client=$youtubeClientOverride")
            }
            cookiesFile?.takeIf { it.exists() }?.let {
                addOption("--cookies", it.absolutePath)
            }
            extraHeaders.forEach { (k, v) ->
                addOption("--add-header", "$k: $v")
            }
        }

        YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, line ->
            val normalized = (progress / 100f).coerceIn(0f, 0.99f)
            val msg = when {
                etaInSeconds > 0 -> "${progress.toInt()}% • ~${etaInSeconds}с"
                line.contains("ExtractAudio", ignoreCase = true) -> "Извлечение аудио..."
                line.contains("EmbedThumbnail", ignoreCase = true) -> "Встраивание обложки..."
                line.contains("Metadata", ignoreCase = true) -> "Запись тегов..."
                else -> line.take(60)
            }
            onProgress(normalized, msg)
        }

        val infoFile = tempDir.listFiles()?.firstOrNull { it.name.endsWith(".info.json") }
        val info = infoFile?.let {
            runCatching { json.decodeFromString<YtDlpInfoJson>(it.readText()) }.getOrNull()
        }

        val audioFile = tempDir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in AUDIO_EXTS }
            ?.maxByOrNull { it.lastModified() }
            ?: error("Не удалось найти извлечённый аудиофайл")

        val rawTitle = preferredTitle?.takeIf { it.isNotBlank() }
            ?: (info?.track ?: info?.title ?: audioFile.nameWithoutExtension).trim()
        val rawArtist = preferredArtist?.takeIf { it.isNotBlank() }
            ?: (info?.artist ?: info?.creator ?: info?.uploader ?: "").trim()
        val safeName = sanitizeFilename(
            if (rawArtist.isNotBlank() && !rawTitle.contains(rawArtist, ignoreCase = true)) {
                "$rawArtist - $rawTitle"
            } else {
                rawTitle
            },
        )

        var destFile = File(outputDir, "$safeName.${audioFile.extension}")
        var suffix = 1
        while (destFile.exists()) {
            destFile = File(outputDir, "${safeName}_$suffix.${audioFile.extension}")
            suffix++
        }
        try {
            audioFile.copyTo(destFile, overwrite = true)
        } catch (t: Throwable) {
            runCatching { destFile.delete() }
            throw t
        }

        return DownloadedAudioResult(
            file = destFile,
            title = rawTitle.ifBlank { destFile.nameWithoutExtension },
            artist = rawArtist,
            coverUrl = info?.thumbnail,
        )
    }

    private fun formatFriendlyError(err: Throwable): String {
        val raw = err.localizedMessage.orEmpty()
        // Pick the actual ERROR: line rather than preceding WARNING: lines
        val errorLine = raw.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("ERROR:", ignoreCase = true) }
            ?: raw.lineSequence().map { it.trim() }.lastOrNull { it.isNotBlank() }
            ?: "Ошибка загрузки"

        return when {
            raw.contains("Sign in to confirm you're not a bot", ignoreCase = true) ||
                raw.contains("LOGIN_REQUIRED", ignoreCase = true) ->
                "YouTube заблокировал IP как бота (проверка «не робот»). Смените сервер VPN или обновите yt-dlp в Настройках."
            raw.contains("Sign in to confirm your age", ignoreCase = true) ->
                "Видео с возрастным ограничением — YouTube требует вход."
            raw.contains("Video unavailable", ignoreCase = true) ||
                raw.contains("Private video", ignoreCase = true) ->
                "Видео недоступно, удалено или скрыто."
            raw.contains("timed out", ignoreCase = true) ||
                raw.contains("Unable to resolve host", ignoreCase = true) ||
                raw.contains("Connection reset", ignoreCase = true) ->
                "Нет ответа от сайта — проверьте интернет / VPN."
            else -> errorLine.removePrefix("ERROR:").trim().take(220)
        }
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    private fun sanitizeFilename(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(100)
            .ifBlank { "track_${System.currentTimeMillis()}" }

    companion object {
        private const val TAG = "YtDlpEngine"
        private val AUDIO_EXTS = setOf("m4a", "mp3", "opus", "ogg", "flac", "wav", "aac", "webm")
    }
}
