package com.nihil.music.feature.downloader

import android.annotation.SuppressLint
import android.content.Context
import android.text.Html
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.core.settings.AudioOutputFormat
import com.nihil.music.core.settings.AudioQuality
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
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
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class VkPlaylistData(
    val title: String,
    val items: List<PlaylistPreviewItem>,
    val coverUrl: String? = null,
)

private data class VkPlaylistRef(
    val ownerId: String,
    val playlistId: String,
    val accessHash: String,
)

/**
 * Isolated VK Music / VK Video extractor supporting both single tracks
 * and full VK playlists (e.g. https://vk.ru/music/playlist/851758483_10_179cee5ad5ef22c9bb).
 */
@Singleton
class VkAudioExtractor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appSettings: AppSettings,
    private val ytDlpEngine: YtDlpEngine,
    private val directHttpEngine: DirectHttpEngine,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
) {
    private data class CachedTrackMeta(
        val ownerId: String,
        val audioId: String,
        val reloadId: String,
        val hashShape: String,
        val streamUrl: String?,
        val title: String,
        val artist: String,
        val coverUrl: String?,
    )

    private val trackMetaCache = ConcurrentHashMap<String, CachedTrackMeta>()
    @Volatile
    private var cachedViewerUserId: Long = 0L

    fun isVkUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("vk.com/") || lower.contains("vk.ru/") || lower.contains("vkvideo.ru/")
    }

    fun isVkAudioTrackUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/audio") || lower.contains("/music/")
    }

    fun isVkPlaylistUrl(url: String): Boolean = parsePlaylistRef(url) != null ||
        url.lowercase().contains("/music/playlist") ||
        url.lowercase().contains("/music/album") ||
        url.lowercase().contains("audio_playlist")

    private fun parsePlaylistRef(url: String): VkPlaylistRef? {
        val patterns = listOf(
            Regex("""/music/(?:playlist|album)/(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
            Regex("""audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
            Regex("""/audios(-?\d+)\?.*?z=audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
        )
        for (p in patterns) {
            val m = p.find(url) ?: continue
            val groups = m.groupValues
            return if (groups.size >= 5 && p.pattern.contains("/audios")) {
                VkPlaylistRef(groups[2], groups[3], groups[4])
            } else {
                VkPlaylistRef(groups[1], groups[2], groups.getOrElse(3) { "" })
            }
        }
        return null
    }

    suspend fun fetchPlaylist(url: String): VkPlaylistData = withContext(Dispatchers.IO) {
        val cookieHeader = appSettings.getVkCookies()
        if (cookieHeader.isNullOrBlank()) {
            error("Для скачивания плейлиста VK сначала войдите в аккаунт VK в разделе «Настройки»")
        }
        val hasAuth = listOf("remixsid=", "remixnsid=", "remixdsid=").any { m ->
            cookieHeader.contains(m) && !cookieHeader.contains("${m}deleted") && !cookieHeader.contains("$m;")
        }
        if (!hasAuth) {
            error(
                "В сохранённых cookies нет токена входа VK (remixsid). " +
                    "Зайдите в «Настройки → Войти в VK → Сменить» и завершите вход (или вставьте Cookie вручную).",
            )
        }

        val ref = parsePlaylistRef(url)
        val collected = linkedMapOf<String, PlaylistPreviewItem>()
        var playlistTitle = "Плейлист VK"
        var playlistCoverUrl: String? = null
        val diagNotes = mutableListOf<String>()

        // 1) Primary: VK internal paginated al_audio.php?act=load_section on BOTH vk.ru & vk.com
        if (ref != null) {
            val preferredHosts = if (url.contains("vk.ru")) {
                listOf("https://vk.ru", "https://vk.com")
            } else {
                listOf("https://vk.com", "https://vk.ru")
            }
            for (host in preferredHosts) {
                if (collected.isNotEmpty()) break
                val apiResult = runCatching {
                    loadPlaylistViaApi(
                        host = host,
                        ref = ref,
                        cookieHeader = cookieHeader,
                        onTitle = { title -> if (title.isNotBlank()) playlistTitle = title },
                        onCover = { cover -> if (playlistCoverUrl.isNullOrBlank() && cover.isNotBlank()) playlistCoverUrl = cover },
                    )
                }
                apiResult.onSuccess { list ->
                    list.forEach { item -> collected[item.url] = item }
                }.onFailure { err ->
                    diagNotes += "$host: ${err.localizedMessage?.take(80)}"
                }
            }
        }

        // 2) Fallback: mobile HTML page parsing (m.vk.ru / m.vk.com)
        if (collected.isEmpty()) {
            val mobileUrls = listOf(
                toMobileVkUrl(url),
                toMobileVkUrl(url).replace("m.vk.com", "m.vk.ru"),
            ).distinct()
            for (mobileUrl in mobileUrls) {
                if (collected.isNotEmpty()) break
                val html = runCatching {
                    val req = Request.Builder()
                        .url(mobileUrl)
                        .header("Cookie", cookieHeader)
                        .header("User-Agent", MOBILE_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                        .header("Sec-Fetch-Dest", "document")
                        .header("Sec-Fetch-Mode", "navigate")
                        .header("Sec-Fetch-Site", "same-origin")
                        .build()
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body.string() else {
                            diagNotes += "HTML HTTP ${resp.code}"
                            ""
                        }
                    }
                }.getOrDefault("")

                if (html.isNotBlank()) {
                    extractOgTitle(html)?.let { playlistTitle = it }
                    if (playlistCoverUrl.isNullOrBlank()) {
                        extractOgImage(html)?.let { playlistCoverUrl = it }
                    }
                    parseAudioItemsFromHtml(html).forEach { item ->
                        collected.putIfAbsent(item.url, item)
                    }
                }
            }
        }

        // 3) Fallback: yt-dlp flat-playlist with VK cookies
        if (collected.isEmpty()) {
            val cookiesFile = appSettings.writeVkCookiesNetscapeFile()
            val ytItems = runCatching {
                ytDlpEngine.fetchPlaylistEntries(url, cookiesFile)
            }.onFailure { err ->
                diagNotes += "yt-dlp: ${err.localizedMessage?.take(80)}"
            }.getOrDefault(emptyList())
            ytItems.forEach { collected.putIfAbsent(it.url, it) }
        }

        if (collected.isEmpty()) {
            val details = diagNotes.joinToString(" | ").ifBlank { "пустой ответ VK" }
            error("Не удалось получить треки плейлиста VK ($details). Проверьте доступ к плейлисту и обновите вход в VK.")
        }

        VkPlaylistData(
            title = cleanHtmlText(playlistTitle).ifBlank { "Плейлист VK" },
            items = collected.values.toList(),
            coverUrl = playlistCoverUrl,
        )
    }

    private fun loadPlaylistViaApi(
        host: String,
        ref: VkPlaylistRef,
        cookieHeader: String,
        onTitle: (String) -> Unit,
        onCover: (String) -> Unit,
    ): List<PlaylistPreviewItem> {
        val result = mutableListOf<PlaylistPreviewItem>()
        val seenIds = mutableSetOf<String>()
        var offset = 0
        var page = 0
        val maxPages = 25 // safety guard up to ~2500 tracks

        while (page < maxPages) {
            page++
            val body = FormBody.Builder()
                .add("act", "load_section")
                .add("al", "1")
                .add("claim", "0")
                .add("offset", offset.toString())
                .add("owner_id", ref.ownerId)
                .add("playlist_id", ref.playlistId)
                .add("type", "playlist")
                .add("track_type", "default")
                .add("access_hash", ref.accessHash)
                .build()

            val req = Request.Builder()
                .url("$host/al_audio.php")
                .post(body)
                .header("Cookie", cookieHeader)
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "*/*")
                .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Origin", host)
                .header("Referer", "$host/music/playlist/${ref.ownerId}_${ref.playlistId}_${ref.accessHash}")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-origin")
                .build()

            val raw = okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body.string()
            }

            val payloadObj = parseVkPayloadObject(raw)
                ?: error(
                    if (raw.contains("login", ignoreCase = true) || raw.contains("security_check", ignoreCase = true)) {
                        "VK запросил повторный вход"
                    } else {
                        "неожиданный ответ (${raw.take(60)})"
                    },
                )
            payloadObj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(onTitle)
            extractPlaylistCover(payloadObj)?.let(onCover)

            val list = payloadObj["list"]?.jsonArray ?: break
            if (list.isEmpty()) break

            var addedThisPage = 0
            for (elem in list) {
                val arr = elem as? JsonArray ?: continue
                val item = parseAudioTuple(arr) ?: continue
                if (seenIds.add(item.url)) {
                    result += item
                    addedThisPage++
                }
            }

            val hasMore = payloadObj["hasMore"]?.jsonPrimitive?.let { p ->
                p.booleanOrNull ?: (p.intOrNull == 1)
            } ?: false
            val nextOffset = payloadObj["nextOffset"]?.jsonPrimitive?.intOrNull ?: (offset + list.size)

            if (!hasMore || nextOffset <= offset || addedThisPage == 0) break
            offset = nextOffset
        }

        return result
    }

    private fun parseVkPayloadObject(raw: String): JsonObject? {
        val cleaned = raw.removePrefix("<!--").trim()
        val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() as? JsonObject ?: return null
        val payload = root["payload"] as? JsonArray ?: return null
        val inner = payload.getOrNull(1) as? JsonArray ?: return null
        val first = inner.firstOrNull() ?: return null
        return when (first) {
            is JsonObject -> first
            is JsonPrimitive -> runCatching {
                json.parseToJsonElement(first.content) as? JsonObject
            }.getOrNull()
            else -> null
        }
    }

    /**
     * Parses a VK audio tuple:
     * [0]=audioId, [1]=ownerId, [2]=url, [3]=title, [4]=artist, [5]=duration, ..., [13]=hashes ("addHash/editHash/actionHash/...")
     */
    private fun parseAudioTuple(arr: JsonArray): PlaylistPreviewItem? {
        if (arr.size < 6) return null
        val audioId = arr[0].primitiveString() ?: return null
        val ownerId = arr[1].primitiveString() ?: return null
        val title = cleanHtmlText(arr[3].primitiveString().orEmpty())
        val artist = cleanHtmlText(arr[4].primitiveString().orEmpty())
        val durationSec = arr[5].primitiveString()?.toLongOrNull() ?: 0L

        // Extract actionHash (index 2) and urlHash (index 5) from arr[13] ("add/edit/action/delete/track/url/...")
        val hashField = arr.getOrNull(13)?.primitiveString().orEmpty()
        val hashParts = hashField.split("/")
        val hashShape = hashParts.mapIndexedNotNull { idx, part ->
            if (part.isNotBlank()) "$idx:${part.length}" else null
        }.joinToString(",")
        val actionHash = hashParts.getOrNull(2)?.takeIf { it.isNotBlank() }
            ?: hashParts.getOrNull(0)?.takeIf { it.isNotBlank() }
            ?: ""
        val urlHash = hashParts.getOrNull(5)?.takeIf { it.isNotBlank() } ?: ""
        val reloadId = buildString {
            append(ownerId).append("_").append(audioId)
            if (actionHash.isNotBlank()) append("_").append(actionHash)
            if (urlHash.isNotBlank()) append("_").append(urlHash)
        }

        // Persist BOTH hashes (actionHash + urlHash) inside trackUrl so retries & restarts NEVER get bad_hash!
        val trackUrl = when {
            actionHash.isNotBlank() && urlHash.isNotBlank() ->
                "https://vk.ru/audio${ownerId}_${audioId}_${actionHash}_$urlHash"
            actionHash.isNotBlank() ->
                "https://vk.ru/audio${ownerId}_${audioId}_$actionHash"
            else ->
                "https://vk.ru/audio${ownerId}_$audioId"
        }

        val rawStreamUrl = arr.getOrNull(2)?.primitiveString()?.takeIf { it.startsWith("http") }
        val coverUrl = extractCoverFromTuple(arr)
        if (title.isNotBlank() || artist.isNotBlank()) {
            trackMetaCache[trackUrl] = CachedTrackMeta(
                ownerId = ownerId,
                audioId = audioId,
                reloadId = reloadId,
                hashShape = hashShape,
                streamUrl = rawStreamUrl,
                title = title.ifBlank { "VK Трек" },
                artist = artist,
                coverUrl = coverUrl,
            )
        }

        if (title.isBlank() && artist.isBlank()) return null
        return PlaylistPreviewItem(
            url = trackUrl,
            title = title.ifBlank { "VK Трек" },
            uploader = artist,
            durationSec = durationSec,
        )
    }

    private fun parseAudioItemsFromHtml(html: String): List<PlaylistPreviewItem> {
        val out = mutableListOf<PlaylistPreviewItem>()

        // Match data-audio BEFORE unescaping &quot; so embedded JSON quotes don't truncate the regex!
        val rawAttrRegexes = listOf(
            Regex("""data-audio="(\[[^"]+])""""),
            Regex("""data-audio='(\[[^']+])'"""),
        )
        for (regex in rawAttrRegexes) {
            for (m in regex.findAll(html)) {
                val jsonStr = m.groupValues[1]
                    .replace("&quot;", "\"")
                    .replace("&#34;", "\"")
                    .replace("&#39;", "'")
                    .replace("&amp;", "&")
                    .replace("\\/", "/")
                val arr = runCatching { json.parseToJsonElement(jsonStr) as? JsonArray }.getOrNull() ?: continue
                parseAudioTuple(arr)?.let { out += it }
            }
            if (out.isNotEmpty()) return out
        }

        val unescaped = html.replace("&quot;", "\"").replace("\\/", "/")

        // Fallback: collect direct /audio<owner>_<id>_<hash> links
        val idRegex = Regex("""/audio(-?\d+_\d+(?:_[a-zA-Z0-9]+){0,2})""")
        val seen = mutableSetOf<String>()
        for (m in idRegex.findAll(unescaped)) {
            val id = m.groupValues[1]
            if (seen.add(id)) {
                out += PlaylistPreviewItem(
                    url = "https://vk.ru/audio$id",
                    title = "VK Трек $id",
                )
            }
        }
        return out
    }

    suspend fun download(
        url: String,
        outputDir: File,
        format: AudioOutputFormat,
        quality: AudioQuality,
        embedCoverAndTags: Boolean,
        processId: String,
        onProgress: (Float, String) -> Unit,
    ): DownloadedAudioResult = withContext(Dispatchers.IO) {
        val cookiesFile = appSettings.writeVkCookiesNetscapeFile()
        val cookieHeader = appSettings.getVkCookies()

        if (isVkAudioTrackUrl(url) && cookieHeader.isNullOrBlank()) {
            error("Для скачивания музыки из VK сначала войдите в аккаунт VK в разделе «Настройки»")
        }

        // Only run yt-dlp directly on VK Video / clip URLs (NOT vk.ru/audio... — saves huge CPU & heat!)
        val isVideoUrl = url.lowercase().let {
            it.contains("/video") || it.contains("/clip") || it.contains("vkvideo.ru")
        }
        if (isVideoUrl) {
            val ytAttempt = runCatching {
                onProgress(0.05f, "Обработка видео VK...")
                ytDlpEngine.downloadAudio(
                    url = url,
                    outputDir = outputDir,
                    format = format,
                    quality = quality,
                    embedCoverAndTags = embedCoverAndTags,
                    cookiesFile = cookiesFile,
                    processId = processId,
                    onProgress = onProgress,
                )
            }
            if (ytAttempt.isSuccess) return@withContext ytAttempt.getOrThrow()
        }

        if (cookieHeader.isNullOrBlank()) {
            error("Для скачивания музыки из VK сначала войдите в аккаунт VK в разделе «Настройки»")
        }

        // 1) Resolve viewer's real VK userId once (required for VK "i" opcode stream decoding!)
        val viewerUserId = resolveViewerUserId(cookieHeader)

        // 2) Check cached metadata/stream from playlist loader
        val cached = trackMetaCache[url]
        var parsedMetaTitle: String? = cached?.title
        var parsedMetaArtist: String? = cached?.artist
        var parsedMetaCover: String? = cached?.coverUrl
        val ownerIdForDecode = cached?.ownerId?.toLongOrNull()
            ?: Regex("""audio(-?\d+)_""").find(url)?.groupValues?.getOrNull(1)?.toLongOrNull()
            ?: 0L
        val decodeUserId = if (viewerUserId != 0L) viewerUserId else ownerIdForDecode
        val cachedStream = cached?.streamUrl
        var streamUrl: String? = when {
            cachedStream != null && cachedStream.contains("audio_api_unavailable.mp3?extra=") -> {
                decodeVkAudioUrl(cachedStream, decodeUserId)
                    ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                        decodeVkAudioUrl(cachedStream, ownerIdForDecode)
                    } else null
            }
            cachedStream != null && cachedStream.startsWith("http") -> cachedStream
            else -> null
        }

        // 3) Try VK al_audio.php?act=reload_audio with full owner_audio_actionHash_urlHash ID
        val vkAudioIdMatch = Regex("""audio(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?(?:_([a-zA-Z0-9]+))?""").find(url)
        val parsedOwnerId = cached?.ownerId ?: vkAudioIdMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        val parsedAudioId = cached?.audioId ?: vkAudioIdMatch?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
        val urlExtractedId = if (parsedOwnerId != null && parsedAudioId != null) {
            buildString {
                append(parsedOwnerId).append("_").append(parsedAudioId)
                vkAudioIdMatch?.groupValues?.getOrNull(3)?.takeIf { it.isNotBlank() }?.let { append("_").append(it) }
                vkAudioIdMatch?.groupValues?.getOrNull(4)?.takeIf { it.isNotBlank() }?.let { append("_").append(it) }
            }
        } else null
        val reloadCandidates = listOfNotNull(
            cached?.reloadId,
            urlExtractedId,
        ).distinct()
            .sortedByDescending { it.split("_").size } // Try 4-part (with h2 + h5) first

        val triedReloadIds = mutableSetOf<String>()
        val diagNotes = mutableListOf<String>()
        var lastHashShape = cached?.hashShape.orEmpty()

        if (streamUrl.isNullOrBlank() && reloadCandidates.isNotEmpty()) {
            onProgress(0.15f, "Запрос аудиопотока VK...")
            for (candId in reloadCandidates) {
                if (!streamUrl.isNullOrBlank()) break
                triedReloadIds += candId
                val reloaded = tryReloadAudio(candId, cookieHeader, decodeUserId, ownerIdForDecode, lastHashShape) { note ->
                    diagNotes += note
                }
                if (reloaded != null) {
                    streamUrl = reloaded.streamUrl
                    if (!reloaded.title.isNullOrBlank()) parsedMetaTitle = reloaded.title
                    if (!reloaded.artist.isNullOrBlank()) parsedMetaArtist = reloaded.artist
                    if (!reloaded.coverUrl.isNullOrBlank()) parsedMetaCover = reloaded.coverUrl
                }
            }
        }

        // 4) Auto-recovery for single-hash links / retried old jobs:
        //    look up the track inside the owner's VK audio list (playlist_id=-1) to get fresh h2 + h5 hashes & cover!
        if (streamUrl.isNullOrBlank() && !parsedOwnerId.isNullOrBlank() && !parsedAudioId.isNullOrBlank()) {
            onProgress(0.19f, "Поиск свежих ключей трека в VK...")
            val ownerMeta = lookupTrackInOwnerAudios(parsedOwnerId, parsedAudioId, cookieHeader)
            if (ownerMeta != null) {
                if (ownerMeta.hashShape.isNotBlank()) lastHashShape = ownerMeta.hashShape
                if (!ownerMeta.title.isNullOrBlank()) parsedMetaTitle = ownerMeta.title
                if (!ownerMeta.artist.isNullOrBlank()) parsedMetaArtist = ownerMeta.artist
                if (!ownerMeta.coverUrl.isNullOrBlank()) parsedMetaCover = ownerMeta.coverUrl
                val ownerStream = ownerMeta.streamUrl
                if (!ownerStream.isNullOrBlank()) {
                    streamUrl = if (ownerStream.contains("audio_api_unavailable.mp3?extra=")) {
                        decodeVkAudioUrl(ownerStream, decodeUserId)
                            ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                decodeVkAudioUrl(ownerStream, ownerIdForDecode)
                            } else null
                    } else {
                        ownerStream
                    }
                }
                if (streamUrl.isNullOrBlank() && ownerMeta.reloadId !in triedReloadIds) {
                    triedReloadIds += ownerMeta.reloadId
                    val reloaded = tryReloadAudio(ownerMeta.reloadId, cookieHeader, decodeUserId, ownerIdForDecode, lastHashShape) { note ->
                        diagNotes += note
                    }
                    if (reloaded != null) {
                        streamUrl = reloaded.streamUrl
                        if (!reloaded.title.isNullOrBlank()) parsedMetaTitle = reloaded.title
                        if (!reloaded.artist.isNullOrBlank()) parsedMetaArtist = reloaded.artist
                        if (!reloaded.coverUrl.isNullOrBlank()) parsedMetaCover = reloaded.coverUrl
                    }
                }
            }
        }

        // 5) Fallback: fetch mobile & desktop VK page HTML to grab fresh data-audio hashes (h2 + h5) or direct URL
        val mobileUrl = toMobileVkUrl(url)
        var html = ""
        if (streamUrl.isNullOrBlank()) {
            onProgress(0.22f, "Чтение страницы VK Музыки...")
            val htmlCandidates = listOf(
                mobileUrl to MOBILE_UA,
                url.replace("://m.vk.", "://vk.") to DESKTOP_UA,
            ).distinctBy { it.first }

            for ((pageUrl, ua) in htmlCandidates) {
                if (!streamUrl.isNullOrBlank()) break
                val req = Request.Builder()
                    .url(pageUrl)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", ua)
                    .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                    .header("Referer", if (pageUrl.contains("m.vk.")) "https://m.vk.ru/audio" else "https://vk.ru/audio")
                    .build()

                val pageHtml = runCatching {
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body.string() else ""
                    }
                }.getOrDefault("")

                if (pageHtml.isBlank()) continue
                if (html.isBlank()) html = pageHtml

                val freshItems = parseAudioItemsFromHtml(pageHtml)
                val matchedMeta = freshItems
                    .mapNotNull { trackMetaCache[it.url] }
                    .firstOrNull { parsedAudioId == null || it.audioId == parsedAudioId }
                    ?: freshItems.firstOrNull()?.let { trackMetaCache[it.url] }

                if (matchedMeta != null) {
                    if (matchedMeta.hashShape.isNotBlank()) lastHashShape = matchedMeta.hashShape
                    if (!matchedMeta.title.isNullOrBlank()) parsedMetaTitle = matchedMeta.title
                    if (!matchedMeta.artist.isNullOrBlank()) parsedMetaArtist = matchedMeta.artist
                    if (!matchedMeta.coverUrl.isNullOrBlank()) parsedMetaCover = matchedMeta.coverUrl

                    val freshStream = matchedMeta.streamUrl
                    if (!freshStream.isNullOrBlank()) {
                        streamUrl = if (freshStream.contains("audio_api_unavailable.mp3?extra=")) {
                            decodeVkAudioUrl(freshStream, decodeUserId)
                        } else {
                            freshStream
                        }
                    }
                    if (streamUrl.isNullOrBlank() && matchedMeta.reloadId !in triedReloadIds) {
                        triedReloadIds += matchedMeta.reloadId
                        val reloaded = tryReloadAudio(matchedMeta.reloadId, cookieHeader, decodeUserId, ownerIdForDecode, lastHashShape) { note ->
                            diagNotes += note
                        }
                        if (reloaded != null) {
                            streamUrl = reloaded.streamUrl
                            if (!reloaded.title.isNullOrBlank()) parsedMetaTitle = reloaded.title
                            if (!reloaded.artist.isNullOrBlank()) parsedMetaArtist = reloaded.artist
                            if (!reloaded.coverUrl.isNullOrBlank()) parsedMetaCover = reloaded.coverUrl
                        }
                    }
                }

                if (streamUrl.isNullOrBlank()) {
                    val foundRaw = extractStreamUrl(pageHtml)
                    streamUrl = if (foundRaw != null && foundRaw.contains("audio_api_unavailable.mp3?extra=")) {
                        decodeVkAudioUrl(foundRaw, decodeUserId)
                    } else {
                        foundRaw
                    }
                }
            }
        }

        // 6) Ultimate fallback: intercept the real .m3u8/.mp3 audio request in a transient WebView
        if (streamUrl.isNullOrBlank()) {
            onProgress(0.26f, "Перехват аудиопотока VK через WebView...")
            streamUrl = extractStreamViaWebView(mobileUrl, cookieHeader)
        }

        val finalStreamUrl = streamUrl ?: run {
            val diag = diagNotes.takeLast(2).joinToString(" | ").ifBlank { "пустой URL потока" }
            error("VK не отдал поток (uid=$decodeUserId): $diag")
        }

        val ogTitle = extractOgTitle(html)
        val coverUrl = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()

        onProgress(0.32f, "Загрузка аудиопотока VK...")
        val prelimParts = ogTitle?.split(" — ", " - ", limit = 2)
        val prelimTitle = parsedMetaTitle?.takeIf { it.isNotBlank() }
            ?: prelimParts?.getOrNull(1)?.trim()
            ?: ogTitle?.takeIf { it.isNotBlank() }
        val prelimArtist = parsedMetaArtist?.takeIf { it.isNotBlank() }
            ?: (if (prelimParts?.size == 2) prelimParts[0].trim() else null)
        val result = if (finalStreamUrl.contains(".m3u8")) {
            ytDlpEngine.downloadAudio(
                url = finalStreamUrl,
                outputDir = outputDir,
                format = format,
                quality = quality,
                embedCoverAndTags = embedCoverAndTags,
                cookiesFile = cookiesFile,
                processId = processId,
                extraHeaders = mapOf(
                    "Referer" to "https://vk.ru/",
                    "Origin" to "https://vk.ru",
                    "User-Agent" to DESKTOP_UA,
                ),
                preferredTitle = prelimTitle?.let(::cleanHtmlText),
                preferredArtist = prelimArtist?.let(::cleanHtmlText),
                onProgress = onProgress,
            )
        } else {
            directHttpEngine.download(
                url = finalStreamUrl,
                outputDir = outputDir,
                cookiesHeader = cookieHeader,
                onProgress = onProgress,
            )
        }

        val fallbackParts = ogTitle?.split(" — ", " - ", limit = 2)
        val finalTitle = parsedMetaTitle?.takeIf { it.isNotBlank() }
            ?: fallbackParts?.getOrNull(1)?.trim()
            ?: ogTitle?.takeIf { it.isNotBlank() }
            ?: result.title
        val finalArtist = parsedMetaArtist?.takeIf { it.isNotBlank() }
            ?: (if (fallbackParts?.size == 2) fallbackParts[0].trim() else result.artist)

        result.copy(
            title = cleanHtmlText(finalTitle).ifBlank { result.title },
            artist = cleanHtmlText(finalArtist).ifBlank { result.artist },
            coverUrl = parsedMetaCover ?: coverUrl ?: result.coverUrl,
        )
    }

    private data class ReloadedAudio(
        val streamUrl: String,
        val title: String?,
        val artist: String?,
        val coverUrl: String?,
    )

    private fun resolveViewerUserId(cookieHeader: String): Long {
        if (cachedViewerUserId != 0L) return cachedViewerUserId
        val pages = listOf("https://vk.ru/feed", "https://vk.com/feed", "https://m.vk.ru/audio", "https://m.vk.com/audio")
        val patterns = listOf(
            Regex(""""user_id"\s*:\s*(\d{5,12})"""),
            Regex("""vk\.id\s*=\s*(\d{5,12})"""),
            Regex(""""vk"\s*:\s*\{[^}]{0,200}"id"\s*:\s*(\d{5,12})"""),
            Regex(""""id"\s*:\s*(\d{5,12})\s*,\s*"first_name""""),
            Regex("""data-user-id=["'](\d{5,12})["']"""),
        )
        for (url in pages) {
            val found = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", DESKTOP_UA)
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use 0L
                    val html = resp.body.string()
                    patterns.firstNotNullOfOrNull { p ->
                        p.find(html)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
                    } ?: 0L
                }
            }.getOrDefault(0L)
            if (found > 0L) {
                cachedViewerUserId = found
                return found
            }
        }
        return 0L
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun extractStreamViaWebView(trackUrl: String, cookieHeader: String): String? =
        withTimeoutOrNull(14_000L) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { cont ->
                    val wv = WebView(context)
                    var finished = false
                    fun done(url: String?) {
                        if (!finished) {
                            finished = true
                            wv.stopLoading()
                            wv.destroy()
                            if (cont.isActive) cont.resume(url)
                        }
                    }

                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(wv, true)
                    // Ensure cookies are active inside this WebView for both vk.ru & vk.com
                    cookieHeader.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
                        cm.setCookie("https://vk.ru", pair)
                        cm.setCookie("https://m.vk.ru", pair)
                        cm.setCookie("https://vk.com", pair)
                        cm.setCookie("https://m.vk.com", pair)
                    }
                    cm.flush()

                    wv.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                    }

                    wv.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString().orEmpty()
                            val lower = reqUrl.lowercase()
                            val isAudioStream = (lower.contains(".m3u8") || lower.contains(".mp3")) &&
                                !lower.contains("audio_api_unavailable") &&
                                (lower.contains("vkuseraudio") || lower.contains("userapi") || lower.contains("vkcdn") || lower.contains("mycdn") || lower.contains(".m3u8"))
                            if (isAudioStream) {
                                wv.post { done(reqUrl) }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            // Trigger playback inside VK mobile audio card (including VKUI buttons) so the player requests the real stream
                            view?.evaluateJavascript(
                                """
                                (function(){
                                  function tryPlay(){
                                    var selectors = [
                                      '.ai_play',
                                      '[data-testid="audio-play"]',
                                      '.audio_row__play_btn',
                                      '.AudioPlayerMini__playBtn',
                                      'button[aria-label*="Слушать"]',
                                      'button[aria-label*="Воспроизвести"]',
                                      'button[aria-label*="Play"]',
                                      '[data-audio] button'
                                    ];
                                    for (var i = 0; i < selectors.length; i++) {
                                      var btn = document.querySelector(selectors[i]);
                                      if (btn) { btn.click(); return; }
                                    }
                                    var a = document.querySelector('audio');
                                    if (a && a.play) { a.play().catch(function(){}); }
                                  }
                                  tryPlay();
                                  setTimeout(tryPlay, 1200);
                                  setTimeout(tryPlay, 2600);
                                })();
                                """.trimIndent(),
                                null,
                            )
                        }
                    }

                    cont.invokeOnCancellation {
                        wv.post { done(null) }
                    }
                    wv.loadUrl(trackUrl)
                }
            }
        }

    private fun lookupTrackInOwnerAudios(
        ownerId: String,
        targetAudioId: String,
        cookieHeader: String,
    ): CachedTrackMeta? {
        val hosts = listOf("https://vk.ru", "https://vk.com")
        for (host in hosts) {
            var offset = 0
            var page = 0
            val maxPages = 6 // up to ~600 tracks to stay fast & cool
            while (page < maxPages) {
                page++
                val body = FormBody.Builder()
                    .add("act", "load_section")
                    .add("al", "1")
                    .add("claim", "0")
                    .add("offset", offset.toString())
                    .add("owner_id", ownerId)
                    .add("playlist_id", "-1")
                    .add("type", "playlist")
                    .add("track_type", "default")
                    .build()
                val req = Request.Builder()
                    .url("$host/al_audio.php")
                    .post(body)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", DESKTOP_UA)
                    .header("Accept", "*/*")
                    .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Origin", host)
                    .header("Referer", "$host/audios$ownerId")
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")
                    .build()
                val raw = runCatching {
                    okHttpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) resp.body.string() else ""
                    }
                }.getOrDefault("")
                if (raw.isBlank()) break
                val payloadObj = parseVkPayloadObject(raw) ?: break
                val list = payloadObj["list"]?.jsonArray ?: break
                if (list.isEmpty()) break
                for (elem in list) {
                    val arr = elem as? JsonArray ?: continue
                    val item = parseAudioTuple(arr) ?: continue
                    val meta = trackMetaCache[item.url] ?: continue
                    if (meta.audioId == targetAudioId) return meta
                }
                val hasMore = payloadObj["hasMore"]?.jsonPrimitive?.let { p ->
                    p.booleanOrNull ?: (p.intOrNull == 1)
                } ?: false
                val nextOffset = payloadObj["nextOffset"]?.jsonPrimitive?.intOrNull ?: (offset + list.size)
                if (!hasMore || nextOffset <= offset) break
                offset = nextOffset
            }
        }
        return null
    }

    private fun tryReloadAudio(
        fullAudioId: String,
        cookieHeader: String,
        primaryDecodeUserId: Long,
        fallbackOwnerId: Long,
        hashShape: String,
        onDiag: (String) -> Unit,
    ): ReloadedAudio? {
        val endpoints = listOf(
            "https://vk.ru/al_audio.php" to "https://vk.ru",
            "https://vk.com/al_audio.php" to "https://vk.com",
            "https://m.vk.ru/audio" to "https://m.vk.ru",
            "https://m.vk.com/audio" to "https://m.vk.com",
        )
        val body = FormBody.Builder()
            .add("act", "reload_audio")
            .add("al", "1")
            .add("ids", fullAudioId)
            .build()
        for ((endpoint, host) in endpoints) {
            val found = runCatching {
                val req = Request.Builder()
                    .url(endpoint)
                    .post(body)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", DESKTOP_UA)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Origin", host)
                    .header("Referer", "$host/audio")
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        onDiag("$host HTTP ${resp.code}")
                        return@use null
                    }
                    val raw = resp.body.string()
                    val cleaned = raw.removePrefix("<!--").trim()
                    val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
                    val foundTuple = root?.let(::findAudioTupleRecursive)

                    val rawUrl = foundTuple?.getOrNull(2)?.primitiveString()
                        ?: extractUnavailableUrl(cleaned)
                        ?: extractStreamUrl(cleaned)

                    val directUrl = when {
                        rawUrl != null && rawUrl.contains("audio_api_unavailable.mp3?extra=") -> {
                            decodeVkAudioUrl(rawUrl, primaryDecodeUserId)
                                ?: if (fallbackOwnerId != 0L && fallbackOwnerId != primaryDecodeUserId) {
                                    decodeVkAudioUrl(rawUrl, fallbackOwnerId)
                                } else null
                        }
                        rawUrl != null && rawUrl.startsWith("http") -> rawUrl
                        else -> null
                    }
                    if (directUrl == null) {
                        if (cleaned.contains("bad_hash")) {
                            val shapeInfo = if (hashShape.isNotBlank()) " h=[$hashShape]" else ""
                            onDiag("bad_hash id=$fullAudioId$shapeInfo")
                            return null
                        } else {
                            onDiag("$host resp=${cleaned.replace("\n", " ").take(65)}")
                        }
                        return@use null
                    }

                    val title = foundTuple?.getOrNull(3)?.primitiveString()
                    val artist = foundTuple?.getOrNull(4)?.primitiveString()
                    val coverUrl = foundTuple?.let(::extractCoverFromTuple)
                    ReloadedAudio(directUrl, title, artist, coverUrl)
                }
            }.onFailure { err ->
                onDiag("$host err=${err.localizedMessage?.take(40)}")
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun findAudioTupleRecursive(elem: JsonElement): JsonArray? {
        if (elem is JsonArray) {
            if (elem.size >= 6) {
                val id0 = elem[0].primitiveString()
                val id1 = elem[1].primitiveString()
                val url2 = elem[2].primitiveString()
                if (id0 != null && id0.all { it.isDigit() } &&
                    id1 != null && id1.matches(Regex("-?\\d+")) &&
                    url2 != null && url2.startsWith("http")
                ) {
                    return elem
                }
            }
            for (child in elem) {
                findAudioTupleRecursive(child)?.let { return it }
            }
        } else if (elem is JsonObject) {
            for (v in elem.values) {
                findAudioTupleRecursive(v)?.let { return it }
            }
        }
        return null
    }

    private fun extractUnavailableUrl(raw: String): String? {
        val unescaped = raw.replace("\\/", "/")
        return Regex("""https?://[^\s"'<>]*audio_api_unavailable\.mp3\?extra=[^\s"'<>]+""")
            .find(unescaped)?.value
    }

    /**
     * Decodes VK's obfuscated "audio_api_unavailable.mp3?extra=..." stream URL locally in <1ms.
     */
    private fun decodeVkAudioUrl(encodedUrl: String, userId: Long): String? = runCatching {
        val extra = encodedUrl.substringAfter("extra=").substringBefore("&")
        val parts = extra.split("#")
        if (parts.size < 2) return null

        val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/="
        fun vkBase64Decode(input: String): String {
            val sb = StringBuilder()
            var bits = 0
            var acc = 0
            for (ch in input) {
                val idx = alphabet.indexOf(ch)
                if (idx == -1) continue
                acc = if (bits % 4 != 0) acc * 64 + idx else idx
                if (bits++ % 4 != 0) {
                    val code = 255 and (acc shr (-2 * bits and 6))
                    if (code != 0) sb.append(code.toChar())
                }
            }
            return sb.toString()
        }

        var decoded = vkBase64Decode(parts[0])
        val ops = vkBase64Decode(parts[1]).split('\t').reversed()
        for (op in ops) {
            val tokens = op.split('\u000b')
            val cmd = tokens.firstOrNull() ?: continue
            when (cmd) {
                "v" -> decoded = decoded.reversed()
                "r" -> {
                    val shift = tokens.getOrNull(1)?.toIntOrNull() ?: continue
                    val doubleAlpha = alphabet + alphabet
                    decoded = buildString {
                        for (c in decoded) {
                            val idx = doubleAlpha.indexOf(c)
                            append(if (idx != -1) doubleAlpha[(idx - shift).coerceAtLeast(0)] else c)
                        }
                    }
                }
                "x" -> {
                    val key = tokens.getOrNull(1)?.firstOrNull()?.code ?: continue
                    decoded = buildString {
                        for (c in decoded) append((c.code xor key).toChar())
                    }
                }
                "s" -> {
                    val seed = tokens.getOrNull(1)?.toIntOrNull() ?: continue
                    val chars = decoded.toCharArray()
                    val len = chars.size
                    val map = IntArray(len)
                    var s = kotlin.math.abs(seed)
                    for (i in len - 1 downTo 0) {
                        s = (len * (i + 1) xor (s + i)) % len
                        map[i] = s
                    }
                    for (i in 1 until len) {
                        val j = map[len - 1 - i]
                        val tmp = chars[i]
                        chars[i] = chars[j]
                        chars[j] = tmp
                    }
                    decoded = String(chars)
                }
                "i" -> {
                    val salt = tokens.getOrNull(1)?.toIntOrNull() ?: continue
                    val combined = salt xor userId.toInt()
                    val chars = decoded.toCharArray()
                    val len = chars.size
                    val map = IntArray(len)
                    var s = kotlin.math.abs(combined)
                    for (i in len - 1 downTo 0) {
                        s = (len * (i + 1) xor (s + i)) % len
                        map[i] = s
                    }
                    for (i in 1 until len) {
                        val j = map[len - 1 - i]
                        val tmp = chars[i]
                        chars[i] = chars[j]
                        chars[j] = tmp
                    }
                    decoded = String(chars)
                }
            }
        }
        decoded.takeIf { it.startsWith("http") }
    }.getOrNull()

    /**
     * Extracts the highest-resolution album cover URL from VK audio tuple element [14].
     */
    private fun extractCoverFromTuple(arr: JsonArray): String? {
        val elem = arr.getOrNull(14) ?: return null
        return when (elem) {
            is JsonPrimitive -> {
                val raw = elem.contentOrNull?.replace("\\/", "/") ?: return null
                raw.split(",")
                    .map { it.trim() }
                    .filter { it.startsWith("http") }
                    .lastOrNull()
            }
            is JsonObject -> {
                val thumb = elem["thumb"] as? JsonObject ?: elem
                listOf("photo_1200", "photo_600", "photo_300", "photo_270", "photo_135", "photo_68")
                    .firstNotNullOfOrNull { key ->
                        thumb[key]?.primitiveString()?.takeIf { it.startsWith("http") }
                    }
            }
            is JsonArray -> {
                elem.mapNotNull { it.primitiveString()?.replace("\\/", "/") }
                    .filter { it.startsWith("http") }
                    .lastOrNull()
            }
        }
    }

    private fun extractStreamUrl(html: String): String? {
        val unescaped = html.replace("\\/", "/")
        val mp3Match = Regex("""https?://[^\s"'<>]+?\.mp3[^\s"'<>]*""", RegexOption.IGNORE_CASE)
            .find(unescaped)?.value
        if (!mp3Match.isNullOrBlank()) return mp3Match

        val hlsMatch = Regex("""https?://[^\s"'<>]+?\.m3u8[^\s"'<>]*""", RegexOption.IGNORE_CASE)
            .find(unescaped)?.value
        if (!hlsMatch.isNullOrBlank()) return hlsMatch

        return null
    }

    private fun extractPlaylistCover(payloadObj: JsonObject): String? {
        payloadObj["coverUrl"]?.primitiveString()?.replace("\\/", "/")?.takeIf { it.startsWith("http") }?.let { return it }
        (payloadObj["photo"] as? JsonObject)?.let { photo ->
            listOf("photo_1200", "photo_600", "photo_300", "photo_270", "photo_135", "photo_68")
                .firstNotNullOfOrNull { key ->
                    photo[key]?.primitiveString()?.replace("\\/", "/")?.takeIf { it.startsWith("http") }
                }?.let { return it }
        }
        (payloadObj["thumbs"] as? JsonArray)?.firstOrNull()?.let { first ->
            if (first is JsonObject) {
                listOf("photo_1200", "photo_600", "photo_300", "photo_270", "photo_135", "photo_68")
                    .firstNotNullOfOrNull { key ->
                        first[key]?.primitiveString()?.replace("\\/", "/")?.takeIf { it.startsWith("http") }
                    }?.let { return it }
            }
        }
        (payloadObj["gridCovers"] as? JsonArray)
            ?.mapNotNull { it.primitiveString()?.replace("\\/", "/") }
            ?.firstOrNull { it.startsWith("http") }
            ?.let { return it }
        return null
    }

    private fun extractOgImage(html: String): String? =
        Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.startsWith("http") }

    private fun extractOgTitle(html: String): String? =
        Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.trim()
            ?.replace(" | ВКонтакте", "")
            ?.replace(" — ВКонтакте", "")
            ?.takeIf { it.isNotBlank() }

    private fun toMobileVkUrl(url: String): String = url
        .replace("://vk.com", "://m.vk.com")
        .replace("://vk.ru", "://m.vk.ru")
        .replace("://www.vk.com", "://m.vk.com")
        .replace("://www.vk.ru", "://m.vk.ru")

    private fun cleanHtmlText(raw: String): String =
        Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim()

    private fun JsonElement.primitiveString(): String? = (this as? JsonPrimitive)?.contentOrNull

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }
}
