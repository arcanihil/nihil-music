package com.nihil.music.feature.downloader

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.nihil.music.core.database.DownloadDao
import com.nihil.music.core.database.DownloadJobEntity
import com.nihil.music.core.database.TrackEntity
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.feature.library.LibraryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class DownloadSourceInfo(
    val label: String,
    val type: String,
)

@Singleton
class DownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadDao: DownloadDao,
    private val appSettings: AppSettings,
    private val libraryRepository: LibraryRepository,
    private val ytDlpEngine: YtDlpEngine,
    private val vkAudioExtractor: VkAudioExtractor,
    private val directHttpEngine: DirectHttpEngine,
    private val audioTagger: AudioTagger,
    private val okHttpClient: OkHttpClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<Long>()
    private val targetPlaylistByJobId = ConcurrentHashMap<Long, Long>()
    private val capturedVkStreams = ConcurrentHashMap<Long, CapturedVkTrack>()
    private val fallbackSemaphore = Semaphore(1)

    data class CapturedVkTrack(
        val streamUrl: String,
        val title: String? = null,
        val artist: String? = null,
        val coverUrl: String? = null,
    )

    val jobs: Flow<List<DownloadJobEntity>> = downloadDao.observeAll()

    fun classifySource(url: String): DownloadSourceInfo {
        val lower = url.lowercase()
        return when {
            lower.contains("music.youtube.com") -> DownloadSourceInfo("YouTube Music", TrackEntity.SOURCE_YOUTUBE)
            lower.contains("youtube.com") || lower.contains("youtu.be") -> DownloadSourceInfo("YouTube", TrackEntity.SOURCE_YOUTUBE)
            vkAudioExtractor.isVkUrl(url) -> DownloadSourceInfo("VK Музыка", TrackEntity.SOURCE_VK)
            lower.contains("soundcloud.com") -> DownloadSourceInfo("SoundCloud", TrackEntity.SOURCE_OTHER)
            lower.contains("tiktok.com") -> DownloadSourceInfo("TikTok", TrackEntity.SOURCE_OTHER)
            lower.contains("rutube.ru") -> DownloadSourceInfo("Rutube", TrackEntity.SOURCE_OTHER)
            directHttpEngine.isLikelyDirectAudioUrl(url) -> DownloadSourceInfo("Прямая ссылка", TrackEntity.SOURCE_DIRECT)
            else -> DownloadSourceInfo("Веб-ресурс", TrackEntity.SOURCE_OTHER)
        }
    }

    fun isPlaylistUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (vkAudioExtractor.isVkPlaylistUrl(url)) return true
        val listParam = Regex("""[?&]list=([^&]+)""").find(lower)?.groupValues?.getOrNull(1)
        val isAutoMix = listParam != null && (listParam.startsWith("rd") || listParam == "wl")
        if (isAutoMix) return false
        return listParam != null ||
            lower.contains("/playlist") ||
            lower.contains("/sets/") ||
            lower.contains("/music/playlist")
    }

    suspend fun loadPlaylistPreview(url: String): Result<VkPlaylistData> = runCatching {
        if (vkAudioExtractor.isVkUrl(url) && vkAudioExtractor.isVkPlaylistUrl(url)) {
            vkAudioExtractor.fetchPlaylist(url)
        } else {
            val cookies = if (vkAudioExtractor.isVkUrl(url)) appSettings.writeVkCookiesNetscapeFile() else null
            try {
                val items = ytDlpEngine.fetchPlaylistEntries(url, cookies)
                VkPlaylistData(title = "Плейлист", items = items)
            } finally {
                runCatching { cookies?.delete() }
            }
        }
    }

    fun enqueue(url: String, customTitle: String? = null, targetPlaylistId: Long? = null) {
        val trimmed = extractFirstUrl(url) ?: return
        scope.launch {
            val prefs = appSettings.preferences.first()
            val source = classifySource(trimmed)
            val jobId = downloadDao.insert(
                DownloadJobEntity(
                    url = trimmed,
                    sourceLabel = source.label,
                    title = customTitle?.takeIf { it.isNotBlank() } ?: trimmed,
                    format = prefs.audioFormat.extension,
                    status = DownloadJobEntity.STATUS_QUEUED,
                    statusMessage = "В очереди...",
                ),
            )
            if (targetPlaylistId != null && targetPlaylistId > 0L) {
                targetPlaylistByJobId[jobId] = targetPlaylistId
            }
            startDownloadService(jobId)
        }
    }

    fun retry(job: DownloadJobEntity) {
        cancelledIds.remove(job.id)
        scope.launch {
            downloadDao.updateProgress(
                id = job.id,
                status = DownloadJobEntity.STATUS_QUEUED,
                progress = 0f,
                message = "Повтор загрузки...",
            )
            startDownloadService(job.id)
        }
    }

    fun retryWithCapturedVkStream(
        oldJobId: Long,
        sourceUrl: String,
        captured: CapturedVkTrack,
    ) {
        scope.launch {
            val prefs = appSettings.preferences.first()
            val label = when {
                !captured.artist.isNullOrBlank() && !captured.title.isNullOrBlank() ->
                    "${captured.artist} — ${captured.title}"
                !captured.title.isNullOrBlank() -> captured.title
                else -> sourceUrl
            }
            val newJob = DownloadJobEntity(
                url = sourceUrl,
                sourceLabel = "VK Музыка",
                title = label,
                artist = captured.artist.orEmpty(),
                coverUrl = captured.coverUrl,
                format = prefs.audioFormat.extension,
                status = DownloadJobEntity.STATUS_QUEUED,
                statusMessage = "В очереди (из VK)...",
            )
            val newId = downloadDao.insert(newJob)
            capturedVkStreams[newId] = captured
            if (oldJobId > 0L) downloadDao.deleteById(oldJobId)
            startDownloadService(newId)
        }
    }

    fun cancel(jobId: Long) {
        cancelledIds.add(jobId)
        targetPlaylistByJobId.remove(jobId)
        ytDlpEngine.cancel("job_$jobId")
        activeJobs.remove(jobId)?.cancel()
        scope.launch {
            downloadDao.markFailed(
                id = jobId,
                status = DownloadJobEntity.STATUS_CANCELLED,
                error = "Отменено пользователем",
                message = "Отменено",
            )
        }
    }

    fun cancelAllActive() {
        scope.launch {
            val activeIds = (downloadDao.getActiveIds() + activeJobs.keys).distinct()
            activeIds.forEach { id ->
                cancelledIds.add(id)
                targetPlaylistByJobId.remove(id)
                ytDlpEngine.cancel("job_$id")
                activeJobs.remove(id)?.cancel()
            }
            downloadDao.cancelAllActive()
        }
    }

    fun registerActiveJob(jobId: Long, job: Job) {
        activeJobs[jobId] = job
        job.invokeOnCompletion { activeJobs.remove(jobId) }
    }

    fun isCancelled(jobId: Long): Boolean = cancelledIds.contains(jobId)

    fun deleteJob(jobId: Long) {
        scope.launch { downloadDao.deleteById(jobId) }
    }

    fun clearFinished() {
        scope.launch { downloadDao.clearFinished() }
    }

    internal suspend fun executeJob(
        jobId: Long,
        onNotificationUpdate: (title: String, message: String, progress: Int) -> Unit,
    ) {
        if (isCancelled(jobId)) return
        val job = downloadDao.getById(jobId) ?: return
        if (job.status == DownloadJobEntity.STATUS_CANCELLED) return
        val prefs = appSettings.preferences.first()
        val source = classifySource(job.url)
        val outputDir = libraryRepository.getDownloadsDirectory()
        val processId = "job_$jobId"

        downloadDao.updateProgress(jobId, DownloadJobEntity.STATUS_RUNNING, 0.02f, "Подготовка...")
        onNotificationUpdate("Загрузка: ${source.label}", "Подготовка...", 2)

        val progressChannel = Channel<Pair<Float, String>>(Channel.CONFLATED)
        var downloadedResult: DownloadedAudioResult? = null
        var taggedFileToCleanup: File? = null

        try {
            coroutineScope {
                val progressWriter = launch {
                    for ((prog, msg) in progressChannel) {
                        if (!isCancelled(jobId)) {
                            downloadDao.updateProgress(jobId, DownloadJobEntity.STATUS_RUNNING, prog, msg)
                        }
                    }
                }

                try {
                    val lastDbUpdateMs = AtomicLong(0L)
                    val onProgress: (Float, String) -> Unit = { progress, line ->
                        if (!isCancelled(jobId)) {
                            val now = System.currentTimeMillis()
                            val prev = lastDbUpdateMs.get()
                            // Throttle DB + notification writes to ~2.5Hz to keep CPU cool and UI silky smooth
                            if ((now - prev >= 400L || progress >= 0.99f) && lastDbUpdateMs.compareAndSet(prev, now)) {
                                val pct = (progress * 100).toInt().coerceIn(0, 99)
                                progressChannel.trySend(progress to line)
                                onNotificationUpdate("Загрузка: ${job.title.take(36)}", line, pct)
                            }
                        }
                    }

                    val capturedVk = capturedVkStreams.remove(jobId)
                    val downloaded = when {
                        capturedVk != null -> {
                            vkAudioExtractor.downloadCapturedStream(
                                streamUrl = capturedVk.streamUrl,
                                preferredTitle = capturedVk.title,
                                preferredArtist = capturedVk.artist,
                                coverUrl = capturedVk.coverUrl,
                                outputDir = outputDir,
                                format = prefs.audioFormat,
                                quality = prefs.audioQuality,
                                embedCoverAndTags = prefs.embedCoverAndTags,
                                processId = processId,
                                onProgress = onProgress,
                            )
                        }
                        vkAudioExtractor.isVkUrl(job.url) -> {
                            vkAudioExtractor.download(
                                url = job.url,
                                outputDir = outputDir,
                                format = prefs.audioFormat,
                                quality = prefs.audioQuality,
                                embedCoverAndTags = prefs.embedCoverAndTags,
                                processId = processId,
                                onProgress = onProgress,
                            )
                        }
                        directHttpEngine.isLikelyDirectAudioUrl(job.url) -> {
                            directHttpEngine.download(
                                url = job.url,
                                outputDir = outputDir,
                                onProgress = onProgress,
                            )
                        }
                        else -> {
                            val isKnownMediaSite = source.type == TrackEntity.SOURCE_YOUTUBE ||
                                source.label in setOf("SoundCloud", "TikTok", "Rutube")
                            val ytRes = runCatching {
                                ytDlpEngine.downloadAudio(
                                    url = job.url,
                                    outputDir = outputDir,
                                    format = prefs.audioFormat,
                                    quality = prefs.audioQuality,
                                    embedCoverAndTags = prefs.embedCoverAndTags,
                                    processId = processId,
                                    onProgress = onProgress,
                                )
                            }
                            if (ytRes.isSuccess) {
                                ytRes.getOrThrow()
                            } else {
                                val ex = ytRes.exceptionOrNull()!!
                                if (ex is CancellationException) throw ex
                                if (isKnownMediaSite) {
                                    throw ex
                                } else {
                                    directHttpEngine.download(
                                        url = job.url,
                                        outputDir = outputDir,
                                        onProgress = onProgress,
                                    )
                                }
                            }
                        }
                    }
                    downloadedResult = downloaded

                    // Drain and close progressChannel BEFORE terminal DB writes (zero status race!)
                    progressChannel.close()
                    progressWriter.join()

                    val taggedFile = if (prefs.embedCoverAndTags) {
                        onProgressOrSilent(jobId, 0.96f, "Запись имени и тегов...")
                        val tempCover = downloaded.coverUrl?.takeIf { it.startsWith("http") }?.let { url ->
                            downloadCoverToTemp(jobId, url)
                        }
                        try {
                            audioTagger.retagAndRename(
                                srcFile = downloaded.file,
                                title = downloaded.title,
                                artist = downloaded.artist,
                                coverFile = tempCover,
                                outputDir = outputDir,
                            )
                        } finally {
                            tempCover?.delete()
                        }
                    } else {
                        audioTagger.retagAndRename(
                            srcFile = downloaded.file,
                            title = downloaded.title,
                            artist = downloaded.artist,
                            coverFile = null,
                            outputDir = outputDir,
                        )
                    }
                    taggedFileToCleanup = taggedFile

                    val track = libraryRepository.importDownloadedFile(
                        file = taggedFile,
                        fallbackTitle = downloaded.title,
                        fallbackArtist = downloaded.artist,
                        coverUri = downloaded.coverUrl,
                        sourceUrl = job.url,
                        sourceType = source.type,
                    )
                    targetPlaylistByJobId.remove(jobId)?.let { playlistId ->
                        libraryRepository.addTrackToPlaylist(playlistId, track.id)
                    }
                    taggedFileToCleanup = null
                    downloadedResult = null
                    downloadDao.markCompleted(
                        id = jobId,
                        outputPath = taggedFile.absolutePath,
                        title = track.title,
                        artist = track.artist,
                        coverUrl = track.coverUri ?: downloaded.coverUrl,
                    )
                    onNotificationUpdate("Готово: ${track.title}", "Добавлено в медиатеку", 100)
                } finally {
                    progressChannel.close()
                    progressWriter.join()
                }
            }
        } catch (err: Throwable) {
            runCatching { taggedFileToCleanup?.delete() }
            runCatching { downloadedResult?.file?.delete() }
            if (err is CancellationException || isCancelled(jobId)) {
                downloadDao.markFailed(
                    id = jobId,
                    status = DownloadJobEntity.STATUS_CANCELLED,
                    error = "Отменено пользователем",
                    message = "Отменено",
                )
            } else {
                val current = downloadDao.getById(jobId)
                if (current?.status != DownloadJobEntity.STATUS_CANCELLED) {
                    val message = err.localizedMessage?.take(220) ?: "Неизвестная ошибка загрузки"
                    downloadDao.markFailed(id = jobId, error = message)
                }
            }
        } finally {
            cancelledIds.remove(jobId)
            targetPlaylistByJobId.remove(jobId)
        }
    }

    private fun downloadCoverToTemp(jobId: Long, url: String): File? = runCatching {
        val req = Request.Builder().url(url).build()
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val bytes = resp.body.bytes()
            if (bytes.isEmpty()) return@use null
            val tmp = File(context.cacheDir, "cov_${jobId}_${System.nanoTime()}.jpg")
            tmp.writeBytes(bytes)
            tmp.takeIf { it.exists() && it.length() > 0L }
        }
    }.getOrNull()

    private suspend fun onProgressOrSilent(jobId: Long, progress: Float, message: String) {
        if (!isCancelled(jobId)) {
            downloadDao.updateProgress(jobId, DownloadJobEntity.STATUS_RUNNING, progress, message)
        }
    }

    private fun startDownloadService(jobId: Long) {
        val intent = Intent(context, DownloadService::class.java).apply {
            action = DownloadService.ACTION_START_JOB
            putExtra(DownloadService.EXTRA_JOB_ID, jobId)
        }
        runCatching {
            ContextCompat.startForegroundService(context, intent)
        }.onFailure {
            // Fallback in case background start restriction triggers
            val job = scope.launch {
                fallbackSemaphore.withPermit {
                    executeJob(jobId) { _, _, _ -> }
                }
            }
            registerActiveJob(jobId, job)
        }
    }

    companion object {
        private val URL_REGEX = Regex("""https?://[^\s"'<>]+""")
        fun extractFirstUrl(text: String): String? {
            val found = URL_REGEX.find(text.trim())?.value ?: return null
            // Unwrap VK external redirect links like https://vk.ru/away.php?to=https%3A%2F%2Fyoutu.be%2F...
            if (found.contains("/away.php", ignoreCase = true)) {
                val encodedTarget = Regex("""[?&]to=([^&]+)""").find(found)?.groupValues?.getOrNull(1)
                if (!encodedTarget.isNullOrBlank()) {
                    val decoded = runCatching { java.net.URLDecoder.decode(encodedTarget, "UTF-8") }.getOrNull()
                    if (!decoded.isNullOrBlank() && decoded.startsWith("http")) return decoded
                }
            }
            return found
        }
    }
}
