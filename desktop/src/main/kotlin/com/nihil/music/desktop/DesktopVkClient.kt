package com.nihil.music.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

data class VkPlaylistTrackItem(
    val url: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val coverUrl: String? = null,
)

data class VkPlaylistResult(
    val title: String,
    val coverUrl: String? = null,
    val items: List<VkPlaylistTrackItem>,
)

private data class VkPlaylistRef(
    val ownerId: String,
    val playlistId: String,
    val accessHash: String,
)

private data class CachedVkMeta(
    val ownerId: String,
    val audioId: String,
    val reloadId: String,
    val streamUrl: String?,
    val title: String,
    val artist: String,
    val coverUrl: String?,
)

class DesktopVkClient(
    private val audioEngine: FfmpegAudioEngine,
    private val coversDir: File,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    private val trackMetaCache = ConcurrentHashMap<String, CachedVkMeta>()
    @Volatile private var cachedViewerUserId: Long = 0L

    fun isVkUrl(url: String): Boolean {
        val l = url.lowercase()
        return l.contains("vk.com/") || l.contains("vk.ru/")
    }

    fun isVkPlaylistUrl(url: String): Boolean =
        parsePlaylistRef(url) != null ||
            url.lowercase().contains("/music/playlist") ||
            url.lowercase().contains("/music/album") ||
            url.lowercase().contains("audio_playlist")

    fun isVkAudioUrl(url: String): Boolean {
        val l = url.lowercase()
        return l.contains("/audio") || l.contains("/music/")
    }

    fun hasAuthToken(cookieHeader: String): Boolean =
        listOf("remixsid=", "remixnsid=", "remixdsid=").any { m ->
            cookieHeader.contains(m) && !cookieHeader.contains("${m}deleted") && !cookieHeader.contains("$m;")
        }

    fun parseCookiesFromText(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        // Detect Netscape cookies.txt format (tab-separated)
        if (trimmed.contains("\t") && (trimmed.contains("vk.ru") || trimmed.contains("vk.com"))) {
            val pairs = linkedMapOf<String, String>()
            trimmed.lineSequence().forEach { line ->
                val l = line.trim()
                if (l.isEmpty() || l.startsWith("#")) return@forEach
                val parts = l.split('\t')
                if (parts.size >= 7) {
                    val domain = parts[0].lowercase()
                    if (domain.contains("vk.ru") || domain.contains("vk.com")) {
                        val name = parts[5].trim()
                        val value = parts[6].trim()
                        if (name.isNotBlank()) pairs[name] = value
                    }
                }
            }
            if (pairs.isNotEmpty()) {
                return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
            }
        }
        return trimmed.removePrefix("Cookie:").removePrefix("cookie:").trim()
    }

    fun resetViewerCache() {
        cachedViewerUserId = 0L
    }

    fun fetchPlaylist(url: String, cookieHeader: String): VkPlaylistResult {
        if (cookieHeader.isBlank()) {
            error("Для скачивания плейлиста VK сначала подключите VK (cookies) в разделе «Настройки»")
        }
        if (!hasAuthToken(cookieHeader)) {
            error("В cookies VK не найден токен входа (remixsid). Обновите cookies в «Настройках».")
        }

        val ref = parsePlaylistRef(url)
        val collected = linkedMapOf<String, VkPlaylistTrackItem>()
        var playlistTitle = "Плейлист VK"
        var playlistCover: String? = null
        val diag = mutableListOf<String>()

        if (ref != null) {
            val hosts = if (url.contains("vk.ru")) listOf("https://vk.ru", "https://vk.com")
            else listOf("https://vk.com", "https://vk.ru")
            for (host in hosts) {
                if (collected.isNotEmpty()) break
                runCatching {
                    loadPlaylistViaApi(
                        host = host,
                        ref = ref,
                        cookieHeader = cookieHeader,
                        onTitle = { if (it.isNotBlank()) playlistTitle = it },
                        onCover = { if (playlistCover.isNullOrBlank() && it.isNotBlank()) playlistCover = it },
                    )
                }.onSuccess { list ->
                    list.forEach { collected[it.url] = it }
                }.onFailure { err ->
                    diag += "$host: ${err.localizedMessage?.take(80)}"
                }
            }
        }

        // Mobile HTML fallback
        if (collected.isEmpty()) {
            val mobileUrls = listOf(
                toMobileVkUrl(url),
                toMobileVkUrl(url).replace("m.vk.com", "m.vk.ru"),
            ).distinct()
            for (mUrl in mobileUrls) {
                if (collected.isNotEmpty()) break
                val html = httpGet(mUrl, cookieHeader, MOBILE_UA)
                if (html.isNotBlank()) {
                    extractOgTitle(html)?.let { playlistTitle = it }
                    if (playlistCover.isNullOrBlank()) extractOgImage(html)?.let { playlistCover = it }
                    parseAudioItemsFromHtml(html).forEach { collected.putIfAbsent(it.url, it) }
                }
            }
        }

        if (collected.isEmpty()) {
            val details = diag.joinToString(" | ").ifBlank { "пустой ответ VK" }
            error("Не удалось получить треки плейлиста VK ($details). Проверьте доступ к плейлисту и обновите cookies VK.")
        }

        return VkPlaylistResult(
            title = cleanHtmlText(playlistTitle).ifBlank { "Плейлист VK" },
            coverUrl = playlistCover,
            items = collected.values.toList(),
        )
    }

    fun downloadTrack(
        trackUrl: String,
        outputDir: File,
        format: DownloadFormat,
        cookieHeader: String,
        hintTitle: String? = null,
        hintArtist: String? = null,
        hintCoverUrl: String? = null,
        onProgress: (Float, String) -> Unit,
        onProcessStarted: (Process) -> Unit = {},
        onProcessFinished: (Process) -> Unit = {},
    ): File {
        if (cookieHeader.isBlank()) {
            error("Для скачивания музыки VK сначала подключите VK (cookies) в разделе «Настройки»")
        }

        val viewerUserId = resolveViewerUserId(cookieHeader)
        val cached = trackMetaCache[trackUrl]
        var metaTitle = cached?.title?.takeIf { it.isNotBlank() } ?: hintTitle.orEmpty()
        var metaArtist = cached?.artist?.takeIf { it.isNotBlank() } ?: hintArtist.orEmpty()
        var metaCover = cached?.coverUrl ?: hintCoverUrl

        val idMatch = Regex("""audio(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?(?:_([a-zA-Z0-9]+))?""").find(trackUrl)
        val parsedOwnerId = cached?.ownerId ?: idMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        val parsedAudioId = cached?.audioId ?: idMatch?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
        val ownerIdForDecode = parsedOwnerId?.toLongOrNull() ?: 0L
        val decodeUserId = if (viewerUserId != 0L) viewerUserId else ownerIdForDecode

        var streamUrl: String? = cached?.streamUrl?.let { decodeIfNeeded(it, decodeUserId, ownerIdForDecode) }
        val triedReloadIds = mutableSetOf<String>()
        val diag = mutableListOf<String>()

        val urlReloadId = if (parsedOwnerId != null && parsedAudioId != null) {
            buildString {
                append(parsedOwnerId).append("_").append(parsedAudioId)
                idMatch?.groupValues?.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { append("_").append(it) }
                idMatch?.groupValues?.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { append("_").append(it) }
            }
        } else null

        val reloadCandidates = listOfNotNull(cached?.reloadId, urlReloadId)
            .distinct()
            .sortedByDescending { it.split("_").size }

        if (streamUrl.isNullOrBlank()) {
            onProgress(0.15f, "Запрос потока VK...")
            for (cand in reloadCandidates) {
                if (!streamUrl.isNullOrBlank()) break
                triedReloadIds += cand
                val reloaded = tryReloadAudio(cand, cookieHeader, decodeUserId, ownerIdForDecode) { diag += it }
                if (reloaded != null) {
                    streamUrl = reloaded.streamUrl
                    if (!reloaded.title.isNullOrBlank()) metaTitle = reloaded.title
                    if (!reloaded.artist.isNullOrBlank()) metaArtist = reloaded.artist
                    if (!reloaded.coverUrl.isNullOrBlank()) metaCover = reloaded.coverUrl
                }
            }
        }

        // Recovery via owner's audio list (playlist_id=-1)
        if (streamUrl.isNullOrBlank() && !parsedOwnerId.isNullOrBlank() && !parsedAudioId.isNullOrBlank()) {
            onProgress(0.25f, "Поиск свежих ключей VK...")
            val ownerMeta = lookupTrackInOwnerAudios(parsedOwnerId, parsedAudioId, cookieHeader)
            if (ownerMeta != null) {
                if (ownerMeta.title.isNotBlank()) metaTitle = ownerMeta.title
                if (ownerMeta.artist.isNotBlank()) metaArtist = ownerMeta.artist
                if (!ownerMeta.coverUrl.isNullOrBlank()) metaCover = ownerMeta.coverUrl
                streamUrl = ownerMeta.streamUrl?.let { decodeIfNeeded(it, decodeUserId, ownerIdForDecode) }
                if (streamUrl.isNullOrBlank() && ownerMeta.reloadId !in triedReloadIds) {
                    triedReloadIds += ownerMeta.reloadId
                    val reloaded = tryReloadAudio(ownerMeta.reloadId, cookieHeader, decodeUserId, ownerIdForDecode) { diag += it }
                    if (reloaded != null) {
                        streamUrl = reloaded.streamUrl
                        if (!reloaded.title.isNullOrBlank()) metaTitle = reloaded.title
                        if (!reloaded.artist.isNullOrBlank()) metaArtist = reloaded.artist
                        if (!reloaded.coverUrl.isNullOrBlank()) metaCover = reloaded.coverUrl
                    }
                }
            }
        }

        // Mobile HTML fallback
        if (streamUrl.isNullOrBlank()) {
            onProgress(0.32f, "Чтение страницы VK...")
            val html = httpGet(toMobileVkUrl(trackUrl), cookieHeader, MOBILE_UA)
            if (html.isNotBlank()) {
                val fresh = parseAudioItemsFromHtml(html)
                val match = fresh.mapNotNull { trackMetaCache[it.url] }
                    .firstOrNull { parsedAudioId == null || it.audioId == parsedAudioId }
                if (match != null) {
                    if (match.title.isNotBlank()) metaTitle = match.title
                    if (match.artist.isNotBlank()) metaArtist = match.artist
                    if (!match.coverUrl.isNullOrBlank()) metaCover = match.coverUrl
                    streamUrl = match.streamUrl?.let { decodeIfNeeded(it, decodeUserId, ownerIdForDecode) }
                    if (streamUrl.isNullOrBlank() && match.reloadId !in triedReloadIds) {
                        val reloaded = tryReloadAudio(match.reloadId, cookieHeader, decodeUserId, ownerIdForDecode) { diag += it }
                        if (reloaded != null) streamUrl = reloaded.streamUrl
                    }
                }
            }
        }

        val finalUrl = streamUrl ?: error("VK не отдал поток (uid=$decodeUserId): ${diag.takeLast(2).joinToString(" | ").ifBlank { "пустой URL" }}")

        // Download optional cover art locally so ffmpeg embeds it cleanly offline
        val coverFile = metaCover?.takeIf { it.startsWith("http") }?.let { downloadTempCover(it) }

        val safeArtist = sanitizeFileName(metaArtist.ifBlank { "VK" })
        val safeTitle = sanitizeFileName(metaTitle.ifBlank { "VK Track" })
        val suffix = parsedAudioId?.takeLast(6) ?: System.currentTimeMillis().toString().takeLast(6)
        outputDir.mkdirs()
        val outFile = File(outputDir, "$safeArtist - $safeTitle [$suffix].${format.ext}")

        onProgress(0.45f, "Загрузка и обработка аудио...")
        try {
            val cmd = buildList {
                add(audioEngine.ffmpegBinary)
                add("-v"); add("error")
                add("-y")
                add("-headers"); add("Referer: https://vk.ru/\r\nOrigin: https://vk.ru\r\nUser-Agent: $DESKTOP_UA\r\nCookie: $cookieHeader\r\n")
                add("-i"); add(finalUrl)
                if (coverFile != null && format != DownloadFormat.OPUS) {
                    add("-i"); add(coverFile.absolutePath)
                    add("-map"); add("0:a")
                    add("-map"); add("1:v")
                    add("-c:v"); add("mjpeg")
                    add("-disposition:v"); add("attached_pic")
                } else {
                    add("-vn")
                }
                when (format) {
                    DownloadFormat.MP3 -> { add("-c:a"); add("libmp3lame"); add("-q:a"); add("0") }
                    DownloadFormat.M4A -> { add("-c:a"); add("aac"); add("-b:a"); add("256k") }
                    DownloadFormat.OPUS -> { add("-c:a"); add("libopus"); add("-b:a"); add("160k") }
                    DownloadFormat.FLAC -> { add("-c:a"); add("flac") }
                }
                if (metaTitle.isNotBlank()) { add("-metadata"); add("title=$metaTitle") }
                if (metaArtist.isNotBlank()) { add("-metadata"); add("artist=$metaArtist") }
                add(outFile.absolutePath)
            }
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            onProcessStarted(proc)
            try {
                val errOut = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
                val code = proc.waitFor()
                if (code != 0 || !outFile.exists() || outFile.length() == 0L) {
                    outFile.delete()
                    error("ffmpeg ошибка ($code): ${errOut.takeLast(300)}")
                }
            } finally {
                onProcessFinished(proc)
                runCatching { if (proc.isAlive) proc.destroyForcibly() }
            }
            onProgress(1f, "Готово")
            return outFile
        } finally {
            coverFile?.delete()
        }
    }

    private fun downloadTempCover(url: String): File? = runCatching {
        val req = HttpRequest.newBuilder(URI(url))
            .header("User-Agent", DESKTOP_UA)
            .timeout(Duration.ofSeconds(10))
            .GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if (resp.statusCode() in 200..299 && resp.body().isNotEmpty()) {
            val f = File.createTempFile("nihil_vk_cov_", ".jpg", coversDir)
            f.writeBytes(resp.body())
            f
        } else null
    }.getOrNull()

    private fun parsePlaylistRef(url: String): VkPlaylistRef? {
        val patterns = listOf(
            Regex("""/music/(?:playlist|album)/(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
            Regex("""audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
            Regex("""/audios(-?\d+)\?.*?z=audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
        )
        for (p in patterns) {
            val m = p.find(url) ?: continue
            val g = m.groupValues
            return if (g.size >= 5 && p.pattern.contains("/audios")) {
                VkPlaylistRef(g[2], g[3], g[4])
            } else {
                VkPlaylistRef(g[1], g[2], g.getOrElse(3) { "" })
            }
        }
        return null
    }

    private fun loadPlaylistViaApi(
        host: String,
        ref: VkPlaylistRef,
        cookieHeader: String,
        onTitle: (String) -> Unit,
        onCover: (String) -> Unit,
    ): List<VkPlaylistTrackItem> {
        val result = mutableListOf<VkPlaylistTrackItem>()
        val seen = mutableSetOf<String>()
        var offset = 0
        var page = 0
        while (page < 25) {
            page++
            val raw = httpPostForm(
                url = "$host/al_audio.php",
                cookieHeader = cookieHeader,
                referer = "$host/music/playlist/${ref.ownerId}_${ref.playlistId}_${ref.accessHash}",
                origin = host,
                fields = mapOf(
                    "act" to "load_section",
                    "al" to "1",
                    "claim" to "0",
                    "offset" to offset.toString(),
                    "owner_id" to ref.ownerId,
                    "playlist_id" to ref.playlistId,
                    "type" to "playlist",
                    "track_type" to "default",
                    "access_hash" to ref.accessHash,
                ),
            )
            val payload = parseVkPayloadObject(raw) ?: error(
                if (raw.contains("login", true) || raw.contains("security_check", true)) "VK запросил повторный вход"
                else "неожиданный ответ (${raw.take(60)})",
            )
            payload["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(onTitle)
            extractPlaylistCover(payload)?.let(onCover)
            val list = payload["list"]?.jsonArray ?: break
            if (list.isEmpty()) break
            var added = 0
            for (el in list) {
                val arr = el as? JsonArray ?: continue
                val item = parseAudioTuple(arr) ?: continue
                if (seen.add(item.url)) {
                    result += item
                    added++
                }
            }
            val hasMore = payload["hasMore"]?.jsonPrimitive?.let { it.booleanOrNull ?: (it.intOrNull == 1) } ?: false
            val nextOffset = payload["nextOffset"]?.jsonPrimitive?.intOrNull ?: (offset + list.size)
            if (!hasMore || nextOffset <= offset || added == 0) break
            offset = nextOffset
        }
        return result
    }

    private fun lookupTrackInOwnerAudios(ownerId: String, targetAudioId: String, cookieHeader: String): CachedVkMeta? {
        for (host in listOf("https://vk.ru", "https://vk.com")) {
            var offset = 0
            var page = 0
            while (page < 6) {
                page++
                val raw = runCatching {
                    httpPostForm(
                        url = "$host/al_audio.php",
                        cookieHeader = cookieHeader,
                        referer = "$host/audios$ownerId",
                        origin = host,
                        fields = mapOf(
                            "act" to "load_section",
                            "al" to "1",
                            "claim" to "0",
                            "offset" to offset.toString(),
                            "owner_id" to ownerId,
                            "playlist_id" to "-1",
                            "type" to "playlist",
                            "track_type" to "default",
                        ),
                    )
                }.getOrDefault("")
                if (raw.isBlank()) break
                val payload = parseVkPayloadObject(raw) ?: break
                val list = payload["list"]?.jsonArray ?: break
                if (list.isEmpty()) break
                for (el in list) {
                    val arr = el as? JsonArray ?: continue
                    val item = parseAudioTuple(arr) ?: continue
                    val meta = trackMetaCache[item.url] ?: continue
                    if (meta.audioId == targetAudioId) return meta
                }
                val hasMore = payload["hasMore"]?.jsonPrimitive?.let { it.booleanOrNull ?: (it.intOrNull == 1) } ?: false
                val nextOffset = payload["nextOffset"]?.jsonPrimitive?.intOrNull ?: (offset + list.size)
                if (!hasMore || nextOffset <= offset) break
                offset = nextOffset
            }
        }
        return null
    }

    private data class ReloadedVk(val streamUrl: String, val title: String?, val artist: String?, val coverUrl: String?)

    private fun tryReloadAudio(
        fullAudioId: String,
        cookieHeader: String,
        primaryUid: Long,
        fallbackOwnerId: Long,
        onDiag: (String) -> Unit,
    ): ReloadedVk? {
        val endpoints = listOf(
            "https://vk.ru/al_audio.php" to "https://vk.ru",
            "https://vk.com/al_audio.php" to "https://vk.com",
        )
        for ((ep, host) in endpoints) {
            val found = runCatching {
                val raw = httpPostForm(
                    url = ep,
                    cookieHeader = cookieHeader,
                    referer = "$host/audio",
                    origin = host,
                    fields = mapOf("act" to "reload_audio", "al" to "1", "ids" to fullAudioId),
                )
                val cleaned = raw.removePrefix("<!--").trim()
                val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
                val tuple = root?.let(::findAudioTupleRecursive)
                val rawUrl = tuple?.getOrNull(2)?.primitiveString() ?: extractStreamUrl(cleaned)
                val direct = rawUrl?.let { decodeIfNeeded(it, primaryUid, fallbackOwnerId) }
                if (direct == null) {
                    if (cleaned.contains("bad_hash")) { onDiag("bad_hash id=$fullAudioId"); return null }
                    onDiag("$host resp=${cleaned.replace("\n", " ").take(60)}")
                    return@runCatching null
                }
                ReloadedVk(direct, tuple?.getOrNull(3)?.primitiveString(), tuple?.getOrNull(4)?.primitiveString(), tuple?.let(::extractCoverFromTuple))
            }.onFailure { onDiag("$host err=${it.localizedMessage?.take(40)}") }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun resolveViewerUserId(cookieHeader: String): Long {
        if (cachedViewerUserId != 0L) return cachedViewerUserId
        val patterns = listOf(
            Regex(""""user_id"\s*:\s*(\d{5,12})"""),
            Regex("""vk\.id\s*=\s*(\d{5,12})"""),
            Regex(""""id"\s*:\s*(\d{5,12})\s*,\s*"first_name""""),
            Regex("""data-user-id=["'](\d{5,12})["']"""),
        )
        for (url in listOf("https://vk.ru/feed", "https://vk.com/feed", "https://m.vk.ru/audio")) {
            val html = httpGet(url, cookieHeader, DESKTOP_UA)
            val id = patterns.firstNotNullOfOrNull { p ->
                p.find(html)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
            } ?: 0L
            if (id > 0L) {
                cachedViewerUserId = id
                return id
            }
        }
        return 0L
    }

    private fun parseVkPayloadObject(raw: String): JsonObject? {
        val cleaned = raw.removePrefix("<!--").trim()
        val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() as? JsonObject ?: return null
        val payload = root["payload"] as? JsonArray ?: return null
        val inner = payload.getOrNull(1) as? JsonArray ?: return null
        val first = inner.firstOrNull() ?: return null
        return when (first) {
            is JsonObject -> first
            is JsonPrimitive -> runCatching { json.parseToJsonElement(first.content) as? JsonObject }.getOrNull()
            else -> null
        }
    }

    private fun parseAudioTuple(arr: JsonArray): VkPlaylistTrackItem? {
        if (arr.size < 6) return null
        val audioId = arr[0].primitiveString() ?: return null
        val ownerId = arr[1].primitiveString() ?: return null
        val title = cleanHtmlText(arr[3].primitiveString().orEmpty())
        val artist = cleanHtmlText(arr[4].primitiveString().orEmpty())
        val durationSec = arr[5].primitiveString()?.toLongOrNull() ?: 0L
        val hashParts = arr.getOrNull(13)?.primitiveString().orEmpty().split("/")
        val actionHash = hashParts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: hashParts.getOrNull(0)?.takeIf { it.isNotBlank() }.orEmpty()
        val urlHash = hashParts.getOrNull(5)?.takeIf { it.isNotBlank() }.orEmpty()
        val reloadId = buildString {
            append(ownerId).append("_").append(audioId)
            if (actionHash.isNotBlank()) append("_").append(actionHash)
            if (urlHash.isNotBlank()) append("_").append(urlHash)
        }
        val trackUrl = when {
            actionHash.isNotBlank() && urlHash.isNotBlank() -> "https://vk.ru/audio${ownerId}_${audioId}_${actionHash}_$urlHash"
            actionHash.isNotBlank() -> "https://vk.ru/audio${ownerId}_${audioId}_$actionHash"
            else -> "https://vk.ru/audio${ownerId}_$audioId"
        }
        val rawStream = arr.getOrNull(2)?.primitiveString()?.takeIf { it.startsWith("http") }
        val coverUrl = extractCoverFromTuple(arr)
        trackMetaCache[trackUrl] = CachedVkMeta(ownerId, audioId, reloadId, rawStream, title.ifBlank { "VK Трек" }, artist, coverUrl)
        if (title.isBlank() && artist.isBlank()) return null
        return VkPlaylistTrackItem(trackUrl, title.ifBlank { "VK Трек" }, artist, durationSec, coverUrl)
    }

    private fun parseAudioItemsFromHtml(html: String): List<VkPlaylistTrackItem> {
        val out = mutableListOf<VkPlaylistTrackItem>()
        for (regex in listOf(Regex("""data-audio="(\[[^"]+])""""), Regex("""data-audio='(\[[^']+])'"""))) {
            for (m in regex.findAll(html)) {
                val jsonStr = m.groupValues[1]
                    .replace("&quot;", "\"").replace("&#34;", "\"").replace("&#39;", "'")
                    .replace("&amp;", "&").replace("\\/", "/")
                val arr = runCatching { json.parseToJsonElement(jsonStr) as? JsonArray }.getOrNull() ?: continue
                parseAudioTuple(arr)?.let { out += it }
            }
            if (out.isNotEmpty()) return out
        }
        return out
    }

    private fun findAudioTupleRecursive(elem: JsonElement): JsonArray? {
        if (elem is JsonArray) {
            if (elem.size >= 6) {
                val id0 = elem[0].primitiveString()
                val id1 = elem[1].primitiveString()
                val url2 = elem[2].primitiveString()
                if (id0 != null && id0.all(Char::isDigit) && id1 != null && id1.matches(Regex("-?\\d+")) && url2 != null && url2.startsWith("http")) {
                    return elem
                }
            }
            for (c in elem) findAudioTupleRecursive(c)?.let { return it }
        } else if (elem is JsonObject) {
            for (v in elem.values) findAudioTupleRecursive(v)?.let { return it }
        }
        return null
    }

    private fun decodeIfNeeded(rawUrl: String, primaryUid: Long, fallbackOwnerId: Long): String? = when {
        rawUrl.contains("audio_api_unavailable.mp3?extra=") ->
            decodeVkAudioUrl(rawUrl, primaryUid)
                ?: if (fallbackOwnerId != 0L && fallbackOwnerId != primaryUid) decodeVkAudioUrl(rawUrl, fallbackOwnerId) else null
        rawUrl.startsWith("http") -> rawUrl
        else -> null
    }

    private fun decodeVkAudioUrl(encodedUrl: String, userId: Long): String? = runCatching {
        val extra = encodedUrl.substringAfter("extra=").substringBefore("&")
        val parts = extra.split("#")
        if (parts.size < 2) return null
        val alpha = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/="
        fun b64(input: String): String {
            val sb = StringBuilder(); var bits = 0; var acc = 0
            for (ch in input) {
                val idx = alpha.indexOf(ch); if (idx == -1) continue
                acc = if (bits % 4 != 0) acc * 64 + idx else idx
                if (bits++ % 4 != 0) {
                    val code = 255 and (acc shr (-2 * bits and 6))
                    if (code != 0) sb.append(code.toChar())
                }
            }
            return sb.toString()
        }
        var decoded = b64(parts[0])
        for (op in b64(parts[1]).split('\t').reversed()) {
            val tokens = op.split('\u000b')
            when (tokens.firstOrNull()) {
                "v" -> decoded = decoded.reversed()
                "r" -> {
                    val shift = tokens.getOrNull(1)?.toIntOrNull() ?: continue
                    val dbl = alpha + alpha
                    decoded = buildString { for (c in decoded) { val i = dbl.indexOf(c); append(if (i != -1) dbl[(i - shift).coerceAtLeast(0)] else c) } }
                }
                "x" -> {
                    val key = tokens.getOrNull(1)?.firstOrNull()?.code ?: continue
                    decoded = buildString { for (c in decoded) append((c.code xor key).toChar()) }
                }
                "s", "i" -> {
                    val seedRaw = tokens.getOrNull(1)?.toIntOrNull() ?: continue
                    val seed = if (tokens.firstOrNull() == "i") seedRaw xor userId.toInt() else seedRaw
                    val chars = decoded.toCharArray(); val len = chars.size; val map = IntArray(len)
                    var s = abs(seed)
                    for (i in len - 1 downTo 0) { s = (len * (i + 1) xor (s + i)) % len; map[i] = s }
                    for (i in 1 until len) { val j = map[len - 1 - i]; val t = chars[i]; chars[i] = chars[j]; chars[j] = t }
                    decoded = String(chars)
                }
            }
        }
        decoded.takeIf { it.startsWith("http") }
    }.getOrNull()

    private fun extractCoverFromTuple(arr: JsonArray): String? {
        val elem = arr.getOrNull(14) ?: return null
        return when (elem) {
            is JsonPrimitive -> elem.contentOrNull?.replace("\\/", "/")?.split(",")?.map { it.trim() }?.lastOrNull { it.startsWith("http") }
            is JsonObject -> {
                val th = elem["thumb"] as? JsonObject ?: elem
                listOf("photo_1200", "photo_600", "photo_300", "photo_270", "photo_135").firstNotNullOfOrNull { th[it]?.primitiveString()?.takeIf { u -> u.startsWith("http") } }
            }
            is JsonArray -> elem.mapNotNull { it.primitiveString()?.replace("\\/", "/") }.lastOrNull { it.startsWith("http") }
        }
    }

    private fun extractPlaylistCover(obj: JsonObject): String? {
        obj["coverUrl"]?.primitiveString()?.replace("\\/", "/")?.takeIf { it.startsWith("http") }?.let { return it }
        (obj["photo"] as? JsonObject)?.let { p ->
            listOf("photo_1200", "photo_600", "photo_300", "photo_270").firstNotNullOfOrNull { p[it]?.primitiveString()?.replace("\\/", "/")?.takeIf { u -> u.startsWith("http") } }?.let { return it }
        }
        (obj["thumbs"] as? JsonArray)?.firstOrNull()?.let { f ->
            if (f is JsonObject) listOf("photo_1200", "photo_600", "photo_300").firstNotNullOfOrNull { f[it]?.primitiveString()?.replace("\\/", "/")?.takeIf { u -> u.startsWith("http") } }?.let { return it }
        }
        return (obj["gridCovers"] as? JsonArray)?.mapNotNull { it.primitiveString()?.replace("\\/", "/") }?.firstOrNull { it.startsWith("http") }
    }

    private fun extractStreamUrl(raw: String): String? {
        val u = raw.replace("\\/", "/")
        return Regex("""https?://[^\s"'<>]+?\.mp3[^\s"'<>]*""", RegexOption.IGNORE_CASE).find(u)?.value
            ?: Regex("""https?://[^\s"'<>]+?\.m3u8[^\s"'<>]*""", RegexOption.IGNORE_CASE).find(u)?.value
            ?: Regex("""https?://[^\s"'<>]*audio_api_unavailable\.mp3\?extra=[^\s"'<>]+""").find(u)?.value
    }

    private fun extractOgImage(html: String): String? =
        Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.startsWith("http") }

    private fun extractOgTitle(html: String): String? =
        Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?.replace(" | ВКонтакте", "")?.replace(" — ВКонтакте", "")?.takeIf { it.isNotBlank() }

    private fun decodeResponseBody(resp: HttpResponse<ByteArray>): String {
        val bytes = resp.body()
        if (bytes.isEmpty()) return ""
        val ct = resp.headers().firstValue("Content-Type").orElse("")
        val charsetMatch = Regex("""charset\s*=\s*["']?([a-zA-Z0-9._-]+)""", RegexOption.IGNORE_CASE).find(ct)
        if (charsetMatch != null) {
            val csName = charsetMatch.groupValues[1]
            runCatching { java.nio.charset.Charset.forName(csName) }.getOrNull()?.let { cs ->
                return String(bytes, cs)
            }
        }
        // Fallback: strict UTF-8 check, otherwise windows-1251 (used by VK al_audio.php!)
        return runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrElse {
            String(bytes, java.nio.charset.Charset.forName("windows-1251"))
        }
    }

    private fun httpGet(url: String, cookieHeader: String, ua: String): String = runCatching {
        val req = HttpRequest.newBuilder(URI(url))
            .header("Cookie", cookieHeader)
            .header("User-Agent", ua)
            .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            .timeout(Duration.ofSeconds(15))
            .GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if (resp.statusCode() in 200..299) decodeResponseBody(resp) else ""
    }.getOrDefault("")

    private fun httpPostForm(
        url: String,
        cookieHeader: String,
        referer: String,
        origin: String,
        fields: Map<String, String>,
    ): String {
        val form = fields.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        val req = HttpRequest.newBuilder(URI(url))
            .header("Cookie", cookieHeader)
            .header("User-Agent", DESKTOP_UA)
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Origin", origin)
            .header("Referer", referer)
            .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
            .timeout(Duration.ofSeconds(20))
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if (resp.statusCode() !in 200..299) error("HTTP ${resp.statusCode()}")
        return decodeResponseBody(resp)
    }

    private fun toMobileVkUrl(url: String): String = url
        .replace("://vk.com", "://m.vk.com").replace("://vk.ru", "://m.vk.ru")
        .replace("://www.vk.com", "://m.vk.com").replace("://www.vk.ru", "://m.vk.ru")

    private fun cleanHtmlText(raw: String): String = raw
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&#34;", "\"").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace(Regex("<[^>]+>"), "").trim()

    private fun sanitizeFileName(raw: String): String = raw
        .replace(Regex("""[\\/:*?"<>|]"""), "_")
        .replace(Regex("""\s+"""), " ")
        .trim().take(80)

    private fun JsonElement.primitiveString(): String? = (this as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val MOBILE_UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }
}
