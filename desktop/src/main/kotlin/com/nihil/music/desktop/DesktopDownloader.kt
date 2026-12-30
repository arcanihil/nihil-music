package com.nihil.music.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class DownloadFormat(val label: String, val ext: String) {
    M4A("M4A", "m4a"),
    MP3("MP3", "mp3"),
    OPUS("OPUS", "opus"),
    FLAC("FLAC", "flac"),
}

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class DesktopDownloadJob(
    val id: Long,
    val url: String,
    val sourceLabel: String,
    val format: DownloadFormat,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Float = 0f,
    val statusMessage: String = "В очереди",
    val friendlyError: String? = null,
    val rawError: String? = null,
    val outputPath: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val coverUrl: String? = null,
    val targetPlaylistId: Long? = null,
)

class DesktopDownloader(
    private val audioEngine: FfmpegAudioEngine,
    private val vkClient: DesktopVkClient,
    private val getVkCookies: () -> String,
    private val onEnsurePlaylist: (String, String?) -> Long,
    private val onFileDownloaded: (File, String, String, Long?) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextId = AtomicLong(1L)
    private val activeProcesses = ConcurrentHashMap<Long, Process>()
    private val activeJobs = ConcurrentHashMap<Long, Job>()

    private val _jobs = MutableStateFlow<List<DesktopDownloadJob>>(emptyList())
    val jobs: StateFlow<List<DesktopDownloadJob>> = _jobs.asStateFlow()

    val ytDlpBinary: String by lazy { locateYtDlp() }

    val downloadsDir: File
        get() = File(System.getProperty("user.home"), "Music/NihilMusic").apply { mkdirs() }

    fun isAvailable(): Boolean {
        val f = File(ytDlpBinary)
        if (f.exists()) return true
        return runCatching {
            val p = ProcessBuilder(ytDlpBinary, "--version").redirectErrorStream(true).start()
            p.waitFor() == 0
        }.getOrDefault(false)
    }

    fun getVersion(): String = runCatching {
        val p = ProcessBuilder(ytDlpBinary, "--version").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        out.ifBlank { "не установлен" }
    }.getOrDefault("не установлен")

    fun updateYtDlp(onDone: (String) -> Unit) {
        scope.launch {
            runCatching {
                val p = ProcessBuilder(ytDlpBinary, "-U").redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader(Charsets.UTF_8).readText().trim()
                val code = p.waitFor()
                if (code == 0) "yt-dlp обновлён (${getVersion()})"
                else "Ошибка обновления yt-dlp: ${out.lines().lastOrNull().orEmpty()}"
            }.onSuccess(onDone).onFailure { onDone("Ошибка обновления: ${it.localizedMessage}") }
        }
    }

    /**
     * Reads VK cookies from a user-selected local browser via yt-dlp's documented
     * `--cookies-from-browser` flag and returns only the VK cookie header string.
     */
    fun extractVkCookiesFromBrowser(browserId: String, onDone: (Result<String>) -> Unit) {
        scope.launch {
            val tmpFile = File.createTempFile("nihil_vk_imp_", ".txt")
            try {
                val p = ProcessBuilder(
                    ytDlpBinary,
                    "--no-warnings",
                    "--cookies-from-browser", browserId,
                    "--cookies", tmpFile.absolutePath,
                    "--skip-download",
                    "--simulate",
                    "https://vk.ru/robots.txt",
                ).redirectErrorStream(true).start()
                val log = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
                p.waitFor()

                if (tmpFile.exists() && tmpFile.length() > 0L) {
                    val raw = tmpFile.readText(Charsets.UTF_8)
                    val parsed = vkClient.parseCookiesFromText(raw)
                    if (vkClient.hasAuthToken(parsed)) {
                        onDone(Result.success(parsed))
                        return@launch
                    }
                    if (parsed.isNotBlank()) {
                        onDone(Result.failure(IllegalStateException("В браузере $browserId найден vk.ru, но нет токена входа (remixsid) — войдите в VK в этом браузере")))
                        return@launch
                    }
                }
                val hint = when {
                    log.contains("Could not copy Chrome cookie", true) || log.contains("database is locked", true) ->
                        "Закройте $browserId и нажмите ещё раз (база cookies заблокирована браузером)"
                    log.contains("DPAPI", true) || log.contains("decrypt", true) ->
                        "Браузер $browserId защитил cookies (App-Bound Encryption). Скопируйте заголовок Cookie из DevTools → Заголовки запросов или используйте Firefox."
                    else -> "Не удалось прочитать cookies из $browserId (попробуйте закрыть браузер или скопировать Cookie вручную)"
                }
                onDone(Result.failure(IllegalStateException(hint)))
            } catch (ex: Exception) {
                onDone(Result.failure(ex))
            } finally {
                tmpFile.delete()
            }
        }
    }

    fun enqueue(rawInput: String, format: DownloadFormat): Boolean {
        val url = extractCleanUrl(rawInput) ?: return false
        if (vkClient.isVkPlaylistUrl(url)) {
            enqueueVkPlaylist(url, format)
            return true
        }
        val id = nextId.getAndIncrement()
        val sourceLabel = detectSourceLabel(url)
        val job = DesktopDownloadJob(
            id = id,
            url = url,
            sourceLabel = sourceLabel,
            format = format,
        )
        _jobs.update { listOf(job) + it }
        launchJob(job)
        return true
    }

    private fun enqueueVkPlaylist(playlistUrl: String, format: DownloadFormat) {
        val placeholderId = nextId.getAndIncrement()
        val placeholder = DesktopDownloadJob(
            id = placeholderId,
            url = playlistUrl,
            sourceLabel = "VK Плейлист",
            format = format,
            status = DownloadStatus.RUNNING,
            progress = 0.05f,
            statusMessage = "Загрузка списка треков из VK...",
        )
        _jobs.update { listOf(placeholder) + it }

        val corJob = scope.launch {
            runCatching {
                vkClient.fetchPlaylist(playlistUrl, getVkCookies())
            }.onSuccess { result ->
                val targetPlId = onEnsurePlaylist(result.title, result.coverUrl)
                _jobs.update { list -> list.filterNot { it.id == placeholderId } }
                val newJobs = result.items.map { item ->
                    DesktopDownloadJob(
                        id = nextId.getAndIncrement(),
                        url = item.url,
                        sourceLabel = "VK Музыка",
                        format = format,
                        status = DownloadStatus.QUEUED,
                        statusMessage = "В очереди (${result.title})",
                        title = item.title,
                        artist = item.artist,
                        coverUrl = item.coverUrl,
                        targetPlaylistId = targetPlId,
                    )
                }
                _jobs.update { newJobs + it }
                // Download sequentially (1-at-a-time) to avoid VK rate limits & keep CPU cool
                for (j in newJobs) {
                    val stillExists = _jobs.value.any { it.id == j.id }
                    if (!stillExists) continue
                    runJobSync(j)
                }
            }.onFailure { err ->
                updateJob(
                    placeholder.copy(
                        status = DownloadStatus.FAILED,
                        statusMessage = "Ошибка загрузки плейлиста VK",
                        friendlyError = err.localizedMessage ?: "Не удалось загрузить плейлист VK",
                        rawError = err.stackTraceToString().take(800),
                    ),
                )
            }
            activeJobs.remove(placeholderId)
        }
        activeJobs[placeholderId] = corJob
    }

    fun retry(jobId: Long) {
        val existing = _jobs.value.firstOrNull { it.id == jobId } ?: return
        val reset = existing.copy(
            status = DownloadStatus.QUEUED,
            progress = 0f,
            statusMessage = "Повторная попытка...",
            friendlyError = null,
            rawError = null,
        )
        updateJob(reset)
        launchJob(reset)
    }

    fun retryAllFailed() {
        _jobs.value.filter { it.status == DownloadStatus.FAILED }.forEach { retry(it.id) }
    }

    fun cancel(jobId: Long) {
        activeProcesses.remove(jobId)?.destroyForcibly()
        activeJobs.remove(jobId)?.cancel()
        _jobs.update { list -> list.filterNot { it.id == jobId } }
    }

    fun cancelAllActive() {
        val ids = _jobs.value.filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.RUNNING }.map { it.id }
        ids.forEach { id ->
            activeProcesses.remove(id)?.destroyForcibly()
            activeJobs.remove(id)?.cancel()
        }
        _jobs.update { list -> list.filterNot { it.id in ids } }
    }

    private fun launchJob(job: DesktopDownloadJob) {
        val corJob = scope.launch {
            runJobSync(job)
            activeJobs.remove(job.id)
        }
        activeJobs[job.id] = corJob
    }

    private fun runJobSync(job: DesktopDownloadJob) {
        updateJob(job.copy(status = DownloadStatus.RUNNING, statusMessage = "Подготовка...", progress = 0.02f))

        // Direct native VK audio extractor (single tracks & playlist items)
        if (vkClient.isVkUrl(job.url) && vkClient.isVkAudioUrl(job.url) && !vkClient.isVkPlaylistUrl(job.url)) {
            val vkAttempt = runCatching {
                vkClient.downloadTrack(
                    trackUrl = job.url,
                    outputDir = downloadsDir,
                    format = job.format,
                    cookieHeader = getVkCookies(),
                    hintTitle = job.title,
                    hintArtist = job.artist,
                    hintCoverUrl = job.coverUrl,
                    onProgress = { pct, msg ->
                        _jobs.update { list ->
                            list.map { if (it.id == job.id) it.copy(status = DownloadStatus.RUNNING, progress = pct, statusMessage = msg) else it }
                        }
                    },
                    onProcessStarted = { proc -> activeProcesses[job.id] = proc },
                    onProcessFinished = { proc -> activeProcesses.remove(job.id, proc) },
                )
            }
            vkAttempt.onSuccess { outFile ->
                _jobs.update { list -> list.filterNot { it.id == job.id } }
                onFileDownloaded(outFile, job.url, TrackEntity.SOURCE_VK, job.targetPlaylistId)
            }.onFailure { err ->
                val cur = _jobs.value.firstOrNull { it.id == job.id } ?: return
                if (cur.status == DownloadStatus.CANCELLED) return
                updateJob(
                    cur.copy(
                        status = DownloadStatus.FAILED,
                        statusMessage = "Ошибка загрузки VK",
                        friendlyError = err.localizedMessage ?: "Не удалось скачать трек из VK",
                        rawError = err.toString().take(800),
                    ),
                )
            }
            return
        }

        val isYoutube = job.url.contains("youtube.com", true) || job.url.contains("youtu.be", true)
        val result = executeYtDlp(job, useAltClient = false)
        val finalResult = if (!result.success && isYoutube && isBotOrClientError(result.rawLog)) {
            updateJob(job.copy(status = DownloadStatus.RUNNING, statusMessage = "Повтор через альтернативный клиент...", progress = 0.05f))
            executeYtDlp(job, useAltClient = true)
        } else result

        if (finalResult.success && finalResult.outputFile != null && finalResult.outputFile.exists()) {
            val outFile = finalResult.outputFile
            _jobs.update { list -> list.filterNot { it.id == job.id } }
            onFileDownloaded(outFile, job.url, detectSourceType(job.url), job.targetPlaylistId)
        } else {
            val current = _jobs.value.firstOrNull { it.id == job.id } ?: return
            if (current.status == DownloadStatus.CANCELLED) return
            val friendly = buildFriendlyError(job.url, finalResult.rawLog)
            updateJob(
                current.copy(
                    status = DownloadStatus.FAILED,
                    statusMessage = "Ошибка загрузки",
                    friendlyError = friendly,
                    rawError = finalResult.rawLog.takeLast(1200).ifBlank { "Код выхода: ${finalResult.exitCode}" },
                ),
            )
        }
    }

    private data class RunResult(
        val success: Boolean,
        val exitCode: Int,
        val outputFile: File?,
        val rawLog: String,
    )

    private fun executeYtDlp(job: DesktopDownloadJob, useAltClient: Boolean): RunResult {
        val targetDir = downloadsDir
        val ffmpegDir = File(audioEngine.ffmpegBinary).parentFile?.absolutePath
        val outTemplate = File(targetDir, "%(artist,uploader,channel|)s - %(title).120s [%(id)s].%(ext)s").absolutePath
        val progressRegex = Regex("""\[download]\s+(\d+(?:\.\d+)?)%""")
        val beforeFiles = targetDir.listFiles()?.map { it.absolutePath }?.toSet().orEmpty()
        var printedPath: String? = null
        val logBuf = StringBuilder()

        val cmd = buildList {
            add(ytDlpBinary)
            add("--no-warnings")
            add("--newline")
            add("--no-mtime")
            add("--extract-audio")
            add("--audio-format"); add(job.format.ext)
            add("--audio-quality"); add("0")
            add("--embed-thumbnail")
            add("--embed-metadata")
            if (ffmpegDir != null && File(audioEngine.ffmpegBinary).exists()) {
                add("--ffmpeg-location"); add(ffmpegDir)
            }
            if (useAltClient) {
                add("--extractor-args"); add("youtube:player_client=android_vr,ios,tv_embedded")
            }
            add("--print"); add("after_move:filepath")
            add("-o"); add(outTemplate)
            add(job.url)
        }

        return try {
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            activeProcesses[job.id] = proc
            proc.inputStream.bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val trimmed = line.trim()
                    if (trimmed.isBlank()) continue
                    val match = progressRegex.find(trimmed)
                    if (match != null) {
                        val pct = (match.groupValues[1].toFloatOrNull() ?: 0f) / 100f
                        _jobs.update { list ->
                            list.map {
                                if (it.id == job.id) it.copy(
                                    status = DownloadStatus.RUNNING,
                                    progress = pct.coerceIn(0f, 0.96f),
                                    statusMessage = "Скачивание ${(pct * 100).toInt()}%",
                                ) else it
                            }
                        }
                    } else if (File(trimmed).exists() && File(trimmed).isFile) {
                        printedPath = trimmed
                    } else if (trimmed.startsWith("[ExtractAudio]") || trimmed.startsWith("[EmbedThumbnail]") || trimmed.startsWith("[Metadata]")) {
                        _jobs.update { list ->
                            list.map {
                                if (it.id == job.id) it.copy(progress = 0.97f, statusMessage = "Обработка аудио и обложки...") else it
                            }
                        }
                    } else {
                        logBuf.appendLine(trimmed)
                    }
                }
            }
            val exitCode = proc.waitFor()
            activeProcesses.remove(job.id)
            val resolvedFile = printedPath?.let { File(it) }?.takeIf { it.exists() }
                ?: targetDir.listFiles()
                    ?.filter { it.isFile && it.absolutePath !in beforeFiles && it.extension.lowercase() in SongKey.audioExtensions }
                    ?.maxByOrNull { it.lastModified() }
            RunResult(exitCode == 0 && resolvedFile != null, exitCode, resolvedFile, logBuf.toString())
        } catch (ex: Exception) {
            activeProcesses.remove(job.id)
            RunResult(false, -1, null, ex.localizedMessage ?: "Ошибка запуска yt-dlp")
        }
    }

    private fun updateJob(updated: DesktopDownloadJob) {
        _jobs.update { list -> list.map { if (it.id == updated.id) updated else it } }
    }

    private fun extractCleanUrl(raw: String): String? {
        val urlRegex = Regex("""https?://[^\s<>"]+""")
        val first = urlRegex.find(raw.trim())?.value ?: return null
        // Unwrap vk.ru/away.php?to=... redirect links
        if (first.contains("away.php", ignoreCase = true) && first.contains("to=", ignoreCase = true)) {
            runCatching {
                val query = URI(first).rawQuery.orEmpty()
                val toParam = query.split("&").firstOrNull { it.startsWith("to=") }?.removePrefix("to=")
                if (!toParam.isNullOrBlank()) return URLDecoder.decode(toParam, "UTF-8")
            }
        }
        return first
    }

    private fun detectSourceLabel(url: String): String = when {
        url.contains("music.youtube", true) -> "YouTube Music"
        url.contains("youtube.com", true) || url.contains("youtu.be", true) -> "YouTube"
        url.contains("vk.com", true) || url.contains("vk.ru", true) -> "VK"
        url.contains("soundcloud.com", true) -> "SoundCloud"
        url.contains("tiktok.com", true) -> "TikTok"
        url.contains("rutube.ru", true) -> "Rutube"
        else -> "Сайт"
    }

    private fun detectSourceType(url: String): String = when {
        url.contains("youtube.com", true) || url.contains("youtu.be", true) -> TrackEntity.SOURCE_YOUTUBE
        url.contains("vk.com", true) || url.contains("vk.ru", true) -> TrackEntity.SOURCE_VK
        else -> TrackEntity.SOURCE_OTHER
    }

    private fun isBotOrClientError(log: String): Boolean =
        log.contains("Sign in to confirm", true) ||
            log.contains("bot", true) ||
            log.contains("HTTP Error 403", true) ||
            log.contains("player response", true)

    private fun buildFriendlyError(url: String, raw: String): String = when {
        raw.contains("Sign in to confirm", true) ->
            "YouTube просит подтвердить, что вы не бот (часто из-за VPN или IP). Попробуйте другой сервер или повторите позже."
        raw.contains("Private video", true) -> "Видео закрытое или доступно только по подписке."
        raw.contains("Video unavailable", true) -> "Видео недоступно или удалено."
        raw.contains("Unsupported URL", true) -> "Этот сайт или ссылка пока не поддерживается yt-dlp."
        url.contains("vk.", true) -> "VK не отдал аудиопоток (для закрытых треков VK на ПК нужна авторизация/cookies)."
        raw.contains("Connection", true) || raw.contains("timed out", true) -> "Проблема с сетью или сайтом — попробуйте повторить загрузку."
        else -> "Не удалось скачать аудио. Раскройте «Подробнее», чтобы увидеть техническую причину."
    }

    private fun locateYtDlp(): String {
        val name = if (System.getProperty("os.name").lowercase().contains("win")) "yt-dlp.exe" else "yt-dlp"
        val appDir = File(System.getProperty("user.dir"))
        val jarDir = runCatching {
            File(DesktopDownloader::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        }.getOrNull()
        val appData = System.getenv("APPDATA")?.let { File(it, "NihilMusic/bin/$name") }
        val candidates = listOfNotNull(
            jarDir?.let { File(it, "bin/$name") },
            jarDir?.parentFile?.let { File(it, "bin/$name") },
            File(appDir, "bin/$name"),
            File(appDir, "desktop/tools/bin/$name"),
            File(appDir, "../bin/$name"),
            appData,
            File("C:/Users/Arcanihil/Desktop/Nihil_music/desktop/tools/bin/$name"),
        )
        return candidates.firstOrNull { it.exists() && it.isFile }?.absolutePath ?: name
    }
}
