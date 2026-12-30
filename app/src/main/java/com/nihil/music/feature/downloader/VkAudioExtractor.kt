package com.nihil.music.feature.downloader

import android.text.Html
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.core.settings.AudioOutputFormat
import com.nihil.music.core.settings.AudioQuality
import com.nihil.music.shared.SongKey
import com.nihil.music.shared.VkAudioCodec
import com.nihil.music.shared.VkAudioCodec.primitiveString
import com.nihil.music.shared.VkPlaylistRef
import com.nihil.music.shared.VkTrackMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class VkPlaylistData(
    val title: String,
    val items: List<PlaylistPreviewItem>,
    val coverUrl: String? = null,
)

/**
 * Isolated VK Music / VK Video extractor supporting both single tracks
 * and full VK playlists using shared [VkAudioCodec] parsing & deobfuscation.
 */
@Singleton
class VkAudioExtractor @Inject constructor(
    private val appSettings: AppSettings,
    private val ytDlpEngine: YtDlpEngine,
    private val directHttpEngine: DirectHttpEngine,
    private val webViewInterceptor: VkWebViewStreamInterceptor,
    private val okHttpClient: OkHttpClient,
    private val json: Json,
) {
    private val trackMetaCache = ConcurrentHashMap<String, VkTrackMeta>()
    @Volatile
    private var cachedViewerUserId: Long = 0L
    @Volatile
    private var cachedViewerCookieHash: Int = 0

    private suspend fun executeCancellable(request: Request): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val call = okHttpClient.newCall(request)
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { resp ->
                        val code = resp.code
                        val bodyStr = runCatching { decodeResponseBody(resp) }.getOrDefault("")
                        if (cont.isActive) cont.resume(code to bodyStr)
                    }
                }
            })
        }

    private fun decodeResponseBody(resp: Response): String {
        val bytes = resp.body.bytes()
        if (bytes.isEmpty()) return ""
        val ct = resp.header("Content-Type").orEmpty()
        val charsetMatch = Regex("""charset\s*=\s*["']?([a-zA-Z0-9._-]+)""", RegexOption.IGNORE_CASE).find(ct)
        if (charsetMatch != null) {
            runCatching { java.nio.charset.Charset.forName(charsetMatch.groupValues[1]) }.getOrNull()?.let { cs ->
                return String(bytes, cs)
            }
        }
        // Strict UTF-8 check, fallback to windows-1251 (used by VK al_audio.php!)
        return runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrElse {
            String(bytes, java.nio.charset.Charset.forName("windows-1251"))
        }
    }

    private fun putTrackMeta(url: String, meta: VkTrackMeta) {
        if (trackMetaCache.size >= 500) {
            trackMetaCache.clear()
        }
        trackMetaCache[url] = meta
    }

    private fun VkTrackMeta.toPreviewItem(): PlaylistPreviewItem? {
        if (title.isBlank() && artist.isBlank()) return null
        return PlaylistPreviewItem(
            url = trackUrl,
            title = title.ifBlank { "VK Трек" },
            uploader = artist,
            durationSec = durationSec,
        )
    }

    fun isVkUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("vk.com/") || lower.contains("vk.ru/") || lower.contains("vkvideo.ru/")
    }

    fun isVkAudioTrackUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("/audio") || lower.contains("/music/")
    }

    fun isVkPlaylistUrl(url: String): Boolean = VkAudioCodec.parsePlaylistRef(url) != null ||
        url.lowercase().contains("/music/playlist") ||
        url.lowercase().contains("/music/album") ||
        url.lowercase().contains("audio_playlist")

    suspend fun fetchPlaylist(url: String): VkPlaylistData = withContext(Dispatchers.IO) {
        val cookieHeader = appSettings.getVkCookies()
        if (cookieHeader.isNullOrBlank()) {
            error("Для скачивания плейлиста VK сначала войдите в аккаунт VK в разделе «Настройки»")
        }
        if (!SongKey.hasVkAuthCookie(cookieHeader)) {
            error(
                "В сохранённых cookies нет токена входа VK (remixsid). " +
                    "Зайдите в «Настройки → Войти в VK → Сменить» и завершите вход (или вставьте Cookie вручную).",
            )
        }

        val ref = VkAudioCodec.parsePlaylistRef(url)
        val collected = linkedMapOf<String, PlaylistPreviewItem>()
        var playlistTitle = "Плейлист VK"
        var playlistCoverUrl: String? = null
        val diagNotes = mutableListOf<String>()

        if (ref != null) {
            val preferredHosts = if (url.contains("vk.ru")) {
                listOf("https://vk.ru", "https://vk.com")
            } else {
                listOf("https://vk.com", "https://vk.ru")
            }
            for (host in preferredHosts) {
                if (collected.isNotEmpty()) break
                currentCoroutineContext().ensureActive()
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
                    if (err is CancellationException) throw err
                    diagNotes += "$host: ${err.localizedMessage?.take(80)}"
                }
            }
        }

        if (collected.isEmpty()) {
            val mobileUrls = listOf(
                VkAudioCodec.toMobileVkUrl(url),
                VkAudioCodec.toMobileVkUrl(url).replace("m.vk.com", "m.vk.ru"),
            ).distinct()
            for (mobileUrl in mobileUrls) {
                if (collected.isNotEmpty()) break
                currentCoroutineContext().ensureActive()
                val html = try {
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
                    val (code, bodyStr) = executeCancellable(req)
                    if (code in 200..299) bodyStr else {
                        diagNotes += "HTML HTTP $code"
                        ""
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    diagNotes += "HTML err=${e.localizedMessage?.take(40)}"
                    ""
                }

                if (html.isNotBlank()) {
                    VkAudioCodec.extractOgTitle(html)?.let { playlistTitle = it }
                    if (playlistCoverUrl.isNullOrBlank()) {
                        VkAudioCodec.extractOgImage(html)?.let { playlistCoverUrl = it }
                    }
                    parseAndCacheHtmlItems(html).forEach { item ->
                        collected.putIfAbsent(item.url, item)
                    }
                }
            }
        }

        if (collected.isEmpty()) {
            currentCoroutineContext().ensureActive()
            val cookiesFile = appSettings.writeVkCookiesNetscapeFile()
            try {
                val ytItems = runCatching {
                    ytDlpEngine.fetchPlaylistEntries(url, cookiesFile)
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    diagNotes += "yt-dlp: ${err.localizedMessage?.take(80)}"
                }.getOrDefault(emptyList())
                ytItems.forEach { collected.putIfAbsent(it.url, it) }
            } finally {
                runCatching { cookiesFile?.delete() }
            }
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

    private fun parseAndCacheHtmlItems(html: String): List<PlaylistPreviewItem> {
        val metas = VkAudioCodec.parseAudioItemsFromHtml(html, json, ::cleanHtmlText)
        return metas.mapNotNull { meta ->
            if (meta.title.isNotBlank() || meta.artist.isNotBlank()) {
                putTrackMeta(meta.trackUrl, meta)
            }
            meta.toPreviewItem()
        }
    }

    private suspend fun loadPlaylistViaApi(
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
        val maxPages = 25

        while (page < maxPages) {
            currentCoroutineContext().ensureActive()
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

            val (code, raw) = executeCancellable(req)
            if (code !in 200..299) error("HTTP $code")

            val payloadObj = VkAudioCodec.parseVkPayloadObject(raw, json)
                ?: error(
                    if (raw.contains("login", ignoreCase = true) || raw.contains("security_check", ignoreCase = true)) {
                        "VK запросил повторный вход"
                    } else {
                        "неожиданный ответ (${raw.take(60)})"
                    },
                )
            payloadObj["title"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let(onTitle)
            VkAudioCodec.extractPlaylistCover(payloadObj)?.let(onCover)

            val list = payloadObj["list"]?.jsonArray ?: break
            if (list.isEmpty()) break

            var addedThisPage = 0
            for (elem in list) {
                val arr = elem as? JsonArray ?: continue
                val meta = VkAudioCodec.parseAudioTuple(arr, ::cleanHtmlText) ?: continue
                if (meta.title.isNotBlank() || meta.artist.isNotBlank()) {
                    putTrackMeta(meta.trackUrl, meta)
                }
                val item = meta.toPreviewItem() ?: continue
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

    suspend fun download(
        url: String,
        outputDir: File,
        format: AudioOutputFormat,
        quality: AudioQuality,
        embedCoverAndTags: Boolean,
        processId: String,
        onProgress: (Float, String) -> Unit,
    ): DownloadedAudioResult = withContext(Dispatchers.IO) {
        val cookieHeader = appSettings.getVkCookies()

        if (isVkAudioTrackUrl(url) && cookieHeader.isNullOrBlank()) {
            error("Для скачивания музыки из VK сначала войдите в аккаунт VK в разделе «Настройки»")
        }

        val cookiesFile = appSettings.writeVkCookiesNetscapeFile()
        try {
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
                if (ytAttempt.exceptionOrNull() is CancellationException) throw ytAttempt.exceptionOrNull()!!
            }

            if (cookieHeader.isNullOrBlank()) {
                error("Для скачивания музыки из VK сначала войдите в аккаунт VK в разделе «Настройки»")
            }

            val viewerUserId = resolveViewerUserId(cookieHeader)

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
                    VkAudioCodec.decodeVkAudioUrl(cachedStream, decodeUserId)
                        ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                            VkAudioCodec.decodeVkAudioUrl(cachedStream, ownerIdForDecode)
                        } else null
                }
                cachedStream != null && cachedStream.startsWith("http") -> cachedStream
                else -> null
            }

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
            ).distinct().sortedByDescending { it.split("_").size }

            val triedReloadIds = mutableSetOf<String>()
            val diagStages = mutableListOf<String>()
            val diagNotes = mutableListOf<String>()
            var lastHashShape = cached?.hashShape.orEmpty()

            if (streamUrl.isNullOrBlank() && reloadCandidates.isNotEmpty()) {
                onProgress(0.15f, "Запрос аудиопотока VK...")
                var reloadStatus = ""
                for (candId in reloadCandidates) {
                    if (!streamUrl.isNullOrBlank()) break
                    triedReloadIds += candId
                    val reloaded = tryReloadAudio(candId, cookieHeader, decodeUserId, ownerIdForDecode, lastHashShape) { note ->
                        reloadStatus = note
                        diagNotes += note
                    }
                    if (reloaded != null) {
                        streamUrl = reloaded.streamUrl
                        if (!reloaded.title.isNullOrBlank()) parsedMetaTitle = reloaded.title
                        if (!reloaded.artist.isNullOrBlank()) parsedMetaArtist = reloaded.artist
                        if (!reloaded.coverUrl.isNullOrBlank()) parsedMetaCover = reloaded.coverUrl
                    }
                }
                if (streamUrl.isNullOrBlank() && reloadStatus.isNotBlank()) {
                    diagStages += "reload=${reloadStatus.take(40)}"
                }
            }

            if (streamUrl.isNullOrBlank() && !parsedOwnerId.isNullOrBlank() && !parsedAudioId.isNullOrBlank()) {
                onProgress(0.19f, "Поиск свежих ключей трека в VK...")
                val ownerIdsToCheck = buildList {
                    add(parsedOwnerId)
                    if (viewerUserId > 0L && viewerUserId.toString() != parsedOwnerId) {
                        add(viewerUserId.toString())
                    }
                }
                var ownerMeta: VkTrackMeta? = null
                var ownerDiag = "miss"
                for (oid in ownerIdsToCheck) {
                    if (ownerMeta != null) break
                    ownerMeta = lookupTrackInOwnerAudios(oid, parsedAudioId, cookieHeader) { status ->
                        if (oid == parsedOwnerId) ownerDiag = status
                    }
                }
                if (ownerMeta == null) {
                    diagStages += "owner=$ownerDiag"
                } else {
                    if (ownerMeta.hashShape.isNotBlank()) lastHashShape = ownerMeta.hashShape
                    if (ownerMeta.title.isNotBlank()) parsedMetaTitle = ownerMeta.title
                    if (ownerMeta.artist.isNotBlank()) parsedMetaArtist = ownerMeta.artist
                    if (!ownerMeta.coverUrl.isNullOrBlank()) parsedMetaCover = ownerMeta.coverUrl
                    val ownerStream = ownerMeta.streamUrl
                    if (!ownerStream.isNullOrBlank()) {
                        streamUrl = if (ownerStream.contains("audio_api_unavailable.mp3?extra=")) {
                            VkAudioCodec.decodeVkAudioUrl(ownerStream, decodeUserId)
                                ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                    VkAudioCodec.decodeVkAudioUrl(ownerStream, ownerIdForDecode)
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
                    if (streamUrl.isNullOrBlank()) {
                        diagStages += "owner=found-no-url"
                    }
                }
            }

            val mobileUrl = VkAudioCodec.toMobileVkUrl(url)
            var html = ""
            if (streamUrl.isNullOrBlank()) {
                onProgress(0.22f, "Чтение страницы VK Музыки...")
                val htmlCandidates = listOf(
                    mobileUrl to MOBILE_UA,
                    url.replace("://m.vk.", "://vk.") to DESKTOP_UA,
                ).distinctBy { it.first }
                val htmlStats = mutableListOf<String>()

                for ((pageUrl, ua) in htmlCandidates) {
                    if (!streamUrl.isNullOrBlank()) break
                    val hostTag = if (pageUrl.contains("://m.vk.")) "m" else "d"
                    val req = Request.Builder()
                        .url(pageUrl)
                        .header("Cookie", cookieHeader)
                        .header("User-Agent", ua)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                        .header("Referer", if (pageUrl.contains("m.vk.")) "https://m.vk.ru/audio" else "https://vk.ru/audio")
                        .build()

                    val (httpCode, pageHtml) = try {
                        executeCancellable(req)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Exception) {
                        htmlStats += "$hostTag:err"
                        0 to ""
                    }

                    if (httpCode !in 200..299 || pageHtml.isBlank()) {
                        if (httpCode != 0) htmlStats += "$hostTag:$httpCode(${pageHtml.length})"
                        continue
                    }
                    if (html.isBlank()) html = pageHtml

                    val freshItems = parseAndCacheHtmlItems(pageHtml)
                    htmlStats += "$hostTag:${pageHtml.length / 1024}k/${freshItems.size}i"
                    val matchedMeta = freshItems
                        .mapNotNull { trackMetaCache[it.url] }
                        .firstOrNull { parsedAudioId == null || it.audioId == parsedAudioId }
                        ?: freshItems.firstOrNull()?.let { trackMetaCache[it.url] }

                    if (matchedMeta != null) {
                        if (matchedMeta.hashShape.isNotBlank()) lastHashShape = matchedMeta.hashShape
                        if (matchedMeta.title.isNotBlank()) parsedMetaTitle = matchedMeta.title
                        if (matchedMeta.artist.isNotBlank()) parsedMetaArtist = matchedMeta.artist
                        if (!matchedMeta.coverUrl.isNullOrBlank()) parsedMetaCover = matchedMeta.coverUrl

                        val freshStream = matchedMeta.streamUrl
                        if (!freshStream.isNullOrBlank()) {
                            streamUrl = if (freshStream.contains("audio_api_unavailable.mp3?extra=")) {
                                VkAudioCodec.decodeVkAudioUrl(freshStream, decodeUserId)
                                    ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                        VkAudioCodec.decodeVkAudioUrl(freshStream, ownerIdForDecode)
                                    } else null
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

                    // Check inline <script> JSON tuples matching [audioId, ownerId, ...] even when url is empty
                    if (streamUrl.isNullOrBlank() && !parsedAudioId.isNullOrBlank() && !parsedOwnerId.isNullOrBlank()) {
                        val inlineMeta = VkAudioCodec.findInlineTrackMeta(pageHtml, parsedAudioId, parsedOwnerId, json, ::cleanHtmlText)
                        if (inlineMeta != null) {
                            if (inlineMeta.hashShape.isNotBlank()) lastHashShape = inlineMeta.hashShape
                            if (inlineMeta.title.isNotBlank()) parsedMetaTitle = inlineMeta.title
                            if (inlineMeta.artist.isNotBlank()) parsedMetaArtist = inlineMeta.artist
                            if (!inlineMeta.coverUrl.isNullOrBlank()) parsedMetaCover = inlineMeta.coverUrl
                            val inlineStream = inlineMeta.streamUrl
                            if (!inlineStream.isNullOrBlank()) {
                                streamUrl = if (inlineStream.contains("audio_api_unavailable.mp3?extra=")) {
                                    VkAudioCodec.decodeVkAudioUrl(inlineStream, decodeUserId)
                                        ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                            VkAudioCodec.decodeVkAudioUrl(inlineStream, ownerIdForDecode)
                                        } else null
                                } else {
                                    inlineStream
                                }
                            }
                            if (streamUrl.isNullOrBlank() && inlineMeta.reloadId !in triedReloadIds) {
                                triedReloadIds += inlineMeta.reloadId
                                val reloaded = tryReloadAudio(inlineMeta.reloadId, cookieHeader, decodeUserId, ownerIdForDecode, lastHashShape) { note ->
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

                    if (streamUrl.isNullOrBlank()) {
                        val foundUnavail = VkAudioCodec.extractUnavailableUrl(pageHtml)
                        if (foundUnavail != null) {
                            streamUrl = VkAudioCodec.decodeVkAudioUrl(foundUnavail, decodeUserId)
                                ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                    VkAudioCodec.decodeVkAudioUrl(foundUnavail, ownerIdForDecode)
                                } else null
                        }
                    }
                    if (streamUrl.isNullOrBlank()) {
                        streamUrl = VkAudioCodec.extractStreamUrl(pageHtml)
                    }
                    if (streamUrl.isNullOrBlank() && !parsedAudioId.isNullOrBlank()) {
                        val hasId = pageHtml.contains(parsedAudioId)
                        htmlStats[htmlStats.lastIndex] = htmlStats.last() + (if (hasId) "+id" else "-id")
                    }
                }
                if (streamUrl.isNullOrBlank() && htmlStats.isNotEmpty()) {
                    diagStages += "html=${htmlStats.joinToString(",")}"
                }
            }

            if (streamUrl.isNullOrBlank()) {
                onProgress(0.26f, "Перехват аудиопотока VK через WebView...")
                val wvRes = webViewInterceptor.extractStreamUrlDetailed(mobileUrl, cookieHeader)
                val wvUrl = wvRes.streamUrl
                if (!wvUrl.isNullOrBlank()) {
                    streamUrl = if (wvUrl.contains("audio_api_unavailable.mp3?extra=")) {
                        VkAudioCodec.decodeVkAudioUrl(wvUrl, decodeUserId)
                            ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                VkAudioCodec.decodeVkAudioUrl(wvUrl, ownerIdForDecode)
                            } else null
                    } else {
                        wvUrl
                    }
                }
                // If WebView captured a hydrated data-audio JSON tuple, decode/reload it cleanly!
                if (streamUrl.isNullOrBlank() && !wvRes.dataAudioJson.isNullOrBlank()) {
                    val daArr = runCatching { json.parseToJsonElement(wvRes.dataAudioJson) as? JsonArray }.getOrNull()
                    val daMeta = daArr?.let { VkAudioCodec.parseAudioTuple(it, ::cleanHtmlText) }
                    if (daMeta != null) {
                        if (daMeta.title.isNotBlank()) parsedMetaTitle = daMeta.title
                        if (daMeta.artist.isNotBlank()) parsedMetaArtist = daMeta.artist
                        if (!daMeta.coverUrl.isNullOrBlank()) parsedMetaCover = daMeta.coverUrl
                        val ds = daMeta.streamUrl
                        if (!ds.isNullOrBlank()) {
                            streamUrl = if (ds.contains("audio_api_unavailable.mp3?extra=")) {
                                VkAudioCodec.decodeVkAudioUrl(ds, decodeUserId)
                                    ?: if (ownerIdForDecode != 0L && ownerIdForDecode != decodeUserId) {
                                        VkAudioCodec.decodeVkAudioUrl(ds, ownerIdForDecode)
                                    } else null
                            } else ds
                        }
                        if (streamUrl.isNullOrBlank() && daMeta.reloadId !in triedReloadIds) {
                            triedReloadIds += daMeta.reloadId
                            val reloaded = tryReloadAudio(daMeta.reloadId, cookieHeader, decodeUserId, ownerIdForDecode, daMeta.hashShape) { note ->
                                diagNotes += note
                            }
                            if (reloaded != null) streamUrl = reloaded.streamUrl
                        }
                    }
                }
                if (streamUrl.isNullOrBlank()) {
                    diagStages += wvRes.diag
                }
            }

            val finalStreamUrl = streamUrl ?: run {
                val diag = diagStages.ifEmpty { diagNotes.take(2) }.joinToString(" | ").ifBlank { "пустой URL потока" }
                error("VK не отдал поток (uid=$decodeUserId): $diag")
            }

            val ogTitle = VkAudioCodec.extractOgTitle(html)
            val coverUrl = VkAudioCodec.extractOgImage(html)

            onProgress(0.32f, "Загрузка аудиопотока VK...")
            val prelimParts = ogTitle?.split(" — ", " - ", limit = 2)
            val prelimTitle = parsedMetaTitle?.takeIf { it.isNotBlank() }
                ?: prelimParts?.getOrNull(1)?.trim()
                ?: ogTitle?.takeIf { it.isNotBlank() }
            val prelimArtist = parsedMetaArtist?.takeIf { it.isNotBlank() }
                ?: (if (prelimParts?.size == 2) prelimParts[0].trim() else null)
            val result = downloadStreamInternal(
                finalStreamUrl = finalStreamUrl,
                cookieHeader = cookieHeader,
                cookiesFile = cookiesFile,
                outputDir = outputDir,
                format = format,
                quality = quality,
                embedCoverAndTags = embedCoverAndTags,
                processId = processId,
                preferredTitle = prelimTitle,
                preferredArtist = prelimArtist,
                onProgress = onProgress,
            )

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
        } finally {
            runCatching { cookiesFile?.delete() }
        }
    }

    /**
     * Downloads a VK audio stream captured directly from [VkTrackCaptureActivity] (WebView Play tap).
     */
    suspend fun downloadCapturedStream(
        streamUrl: String,
        preferredTitle: String?,
        preferredArtist: String?,
        coverUrl: String?,
        outputDir: File,
        format: AudioOutputFormat,
        quality: AudioQuality,
        embedCoverAndTags: Boolean,
        processId: String,
        onProgress: (Float, String) -> Unit,
    ): DownloadedAudioResult = withContext(Dispatchers.IO) {
        val cookieHeader = appSettings.getVkCookies().orEmpty()
        val cookiesFile = appSettings.writeVkCookiesNetscapeFile()
        try {
            onProgress(0.18f, "Загрузка перехваченного потока VK...")
            val result = downloadStreamInternal(
                finalStreamUrl = streamUrl,
                cookieHeader = cookieHeader,
                cookiesFile = cookiesFile,
                outputDir = outputDir,
                format = format,
                quality = quality,
                embedCoverAndTags = embedCoverAndTags,
                processId = processId,
                preferredTitle = preferredTitle?.takeIf { it.isNotBlank() },
                preferredArtist = preferredArtist?.takeIf { it.isNotBlank() },
                onProgress = onProgress,
            )
            val cleanPrefTitle = preferredTitle?.takeIf { it.isNotBlank() }?.let(::cleanHtmlText)
            var resolvedTitle = when {
                !cleanPrefTitle.isNullOrBlank() -> cleanPrefTitle
                result.title.length >= 16 && !result.title.contains(' ') -> "VK Трек"
                else -> result.title
            }
            var resolvedArtist = preferredArtist?.takeIf { it.isNotBlank() }?.let(::cleanHtmlText) ?: result.artist
            var resolvedCover = coverUrl?.takeIf { it.startsWith("http") } ?: result.coverUrl

            // If artist or high-res cover wasn't captured from the WebView DOM, look up official metadata via VK search API!
            if (cookieHeader.isNotBlank() && resolvedTitle != "VK Трек" && (resolvedCover.isNullOrBlank() || resolvedArtist.isBlank())) {
                val foundMeta = lookupMetadataBySearch(
                    queryTitle = resolvedTitle,
                    preferredArtist = resolvedArtist.takeIf { it.isNotBlank() },
                    cookieHeader = cookieHeader,
                )
                if (foundMeta != null) {
                    if (resolvedArtist.isBlank() && foundMeta.artist.isNotBlank()) {
                        resolvedArtist = cleanHtmlText(foundMeta.artist)
                    }
                    if (foundMeta.title.isNotBlank() && resolvedTitle.equals(foundMeta.title, ignoreCase = true)) {
                        resolvedTitle = cleanHtmlText(foundMeta.title)
                    }
                    if (resolvedCover.isNullOrBlank() && !foundMeta.coverUrl.isNullOrBlank()) {
                        resolvedCover = foundMeta.coverUrl
                    }
                }
            }

            result.copy(
                title = resolvedTitle,
                artist = resolvedArtist,
                coverUrl = resolvedCover,
            )
        } finally {
            runCatching { cookiesFile?.delete() }
        }
    }

    private suspend fun downloadStreamInternal(
        finalStreamUrl: String,
        cookieHeader: String,
        cookiesFile: File?,
        outputDir: File,
        format: AudioOutputFormat,
        quality: AudioQuality,
        embedCoverAndTags: Boolean,
        processId: String,
        preferredTitle: String?,
        preferredArtist: String?,
        onProgress: (Float, String) -> Unit,
    ): DownloadedAudioResult = if (finalStreamUrl.contains(".m3u8")) {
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
            preferredTitle = preferredTitle?.let(::cleanHtmlText),
            preferredArtist = preferredArtist?.let(::cleanHtmlText),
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

    private data class ReloadedAudio(
        val streamUrl: String,
        val title: String?,
        val artist: String?,
        val coverUrl: String?,
    )

    private suspend fun resolveViewerUserId(cookieHeader: String): Long {
        val cookieHash = cookieHeader.hashCode()
        if (cachedViewerCookieHash == cookieHash && cachedViewerUserId != 0L) {
            return cachedViewerUserId
        }
        if (cachedViewerCookieHash != cookieHash) {
            cachedViewerUserId = 0L
            cachedViewerCookieHash = cookieHash
        }
        val pages = listOf("https://vk.ru/feed", "https://vk.com/feed", "https://m.vk.ru/audio", "https://m.vk.com/audio")
        val patterns = listOf(
            Regex(""""user_id"\s*:\s*(\d{5,12})"""),
            Regex("""vk\.id\s*=\s*(\d{5,12})"""),
            Regex(""""vk"\s*:\s*\{[^}]{0,200}"id"\s*:\s*(\d{5,12})"""),
            Regex(""""id"\s*:\s*(\d{5,12})\s*,\s*"first_name""""),
            Regex("""data-user-id=["'](\d{5,12})["']"""),
        )
        for (url in pages) {
            currentCoroutineContext().ensureActive()
            val found = try {
                val req = Request.Builder()
                    .url(url)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", DESKTOP_UA)
                    .build()
                val (code, html) = executeCancellable(req)
                if (code !in 200..299) 0L else {
                    patterns.firstNotNullOfOrNull { p ->
                        p.find(html)?.groupValues?.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0L }
                    } ?: 0L
                }
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                0L
            }
            if (found > 0L) {
                cachedViewerUserId = found
                cachedViewerCookieHash = cookieHash
                return found
            }
        }
        return 0L
    }

    private suspend fun lookupTrackInOwnerAudios(
        ownerId: String,
        targetAudioId: String,
        cookieHeader: String,
        onStatus: (String) -> Unit = {},
    ): VkTrackMeta? {
        val hosts = listOf("https://vk.ru", "https://vk.com")
        var lastStatus = "empty"
        for (host in hosts) {
            var offset = 0
            var page = 0
            val maxPages = 6
            while (page < maxPages) {
                currentCoroutineContext().ensureActive()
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
                val raw = try {
                    val (code, bodyStr) = executeCancellable(req)
                    if (code in 200..299) bodyStr else {
                        lastStatus = "http$code"
                        ""
                    }
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    lastStatus = "neterr"
                    ""
                }
                if (raw.isBlank()) break
                val payloadObj = VkAudioCodec.parseVkPayloadObject(raw, json) ?: run {
                    lastStatus = "nopayload:${raw.removePrefix("<!--").trim().replace("\n", " ").take(42)}"
                    break
                }
                val list = payloadObj["list"]?.jsonArray ?: run {
                    lastStatus = "nolist"
                    break
                }
                if (list.isEmpty()) {
                    lastStatus = "0t"
                    break
                }
                lastStatus = "${page}p/${offset + list.size}t"
                for (elem in list) {
                    val arr = elem as? JsonArray ?: continue
                    val meta = VkAudioCodec.parseAudioTuple(arr, ::cleanHtmlText) ?: continue
                    if (meta.title.isNotBlank() || meta.artist.isNotBlank()) {
                        putTrackMeta(meta.trackUrl, meta)
                    }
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
        onStatus(lastStatus)
        return null
    }

    private suspend fun tryReloadAudio(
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
        )
        val body = FormBody.Builder()
            .add("act", "reload_audio")
            .add("al", "1")
            .add("ids", fullAudioId)
            .build()
        for ((endpoint, host) in endpoints) {
            currentCoroutineContext().ensureActive()
            val ua = if (host.contains("://m.vk.")) MOBILE_UA else DESKTOP_UA
            val found = try {
                val req = Request.Builder()
                    .url(endpoint)
                    .post(body)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", ua)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Origin", host)
                    .header("Referer", "$host/audio")
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")
                    .build()
                val (code, raw) = executeCancellable(req)
                if (code !in 200..299) {
                    onDiag("$host HTTP $code")
                    null
                } else {
                    val cleaned = raw.removePrefix("<!--").trim()
                    val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
                    val foundTuple = root?.let(VkAudioCodec::findAudioTupleRecursive)

                    val rawUrl = foundTuple?.getOrNull(2)?.primitiveString()
                        ?: VkAudioCodec.extractUnavailableUrl(cleaned)
                        ?: VkAudioCodec.extractStreamUrl(cleaned)

                    val directUrl = when {
                        rawUrl != null && rawUrl.contains("audio_api_unavailable.mp3?extra=") -> {
                            VkAudioCodec.decodeVkAudioUrl(rawUrl, primaryDecodeUserId)
                                ?: if (fallbackOwnerId != 0L && fallbackOwnerId != primaryDecodeUserId) {
                                    VkAudioCodec.decodeVkAudioUrl(rawUrl, fallbackOwnerId)
                                } else null
                        }
                        rawUrl != null && rawUrl.startsWith("http") -> rawUrl
                        else -> null
                    }
                    if (directUrl == null) {
                        if (cleaned.contains("bad_hash")) {
                            val shapeInfo = if (hashShape.isNotBlank()) " h=[$hashShape]" else ""
                            onDiag("$host bad_hash id=$fullAudioId$shapeInfo")
                        } else {
                            onDiag("$host resp=${cleaned.replace("\n", " ").take(65)}")
                        }
                        null
                    } else {
                        val title = foundTuple?.getOrNull(3)?.primitiveString()
                        val artist = foundTuple?.getOrNull(4)?.primitiveString()
                        val coverUrl = foundTuple?.let(VkAudioCodec::extractCoverFromTuple)
                        ReloadedAudio(directUrl, title, artist, coverUrl)
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (err: Exception) {
                onDiag("$host err=${err.localizedMessage?.take(40)}")
                null
            }
            if (found != null) return found
        }
        return null
    }

    private suspend fun lookupMetadataBySearch(
        queryTitle: String,
        preferredArtist: String?,
        cookieHeader: String,
    ): VkTrackMeta? {
        val viewerId = resolveViewerUserId(cookieHeader)
        val q = if (!preferredArtist.isNullOrBlank()) "$preferredArtist $queryTitle" else queryTitle
        val normTitle = SongKey.normalizeKey(queryTitle)
        val normArtist = preferredArtist?.let(SongKey::normalizeKey).orEmpty()
        val encodedQ = java.net.URLEncoder.encode(q, "UTF-8")

        // Try both VK al_audio.php search formats:
        // 1) act=load_section (type=search, search_q + q)
        // 2) act=section (section=search, q)
        for (host in listOf("https://vk.ru", "https://vk.com")) {
            val formBodies = listOf(
                FormBody.Builder()
                    .add("act", "section")
                    .add("al", "1")
                    .add("claim", "0")
                    .add("is_loading_all", "1")
                    .add("offset", "0")
                    .add("owner_id", if (viewerId > 0L) viewerId.toString() else "0")
                    .add("q", q)
                    .add("section", "search")
                    .build(),
                FormBody.Builder()
                    .add("act", "load_section")
                    .add("al", "1")
                    .add("claim", "0")
                    .add("offset", "0")
                    .add("owner_id", if (viewerId > 0L) viewerId.toString() else "0")
                    .add("playlist_id", "-1")
                    .add("type", "search")
                    .add("search_q", q)
                    .add("q", q)
                    .add("track_type", "default")
                    .build(),
            )
            for (body in formBodies) {
                val req = Request.Builder()
                    .url("$host/al_audio.php")
                    .post(body)
                    .header("Cookie", cookieHeader)
                    .header("User-Agent", DESKTOP_UA)
                    .header("Accept", "*/*")
                    .header("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.8")
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Origin", host)
                    .header("Referer", "$host/audio?q=$encodedQ")
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")
                    .build()
                val raw = try {
                    val (code, text) = executeCancellable(req)
                    if (code in 200..299) text else ""
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Exception) {
                    ""
                }
                if (raw.isBlank()) continue
                val payloadObj = VkAudioCodec.parseVkPayloadObject(raw, json) ?: continue
                val list = payloadObj["list"]?.jsonArray ?: continue
                val candidates = list.mapNotNull { (it as? JsonArray)?.let { arr -> VkAudioCodec.parseAudioTuple(arr, ::cleanHtmlText) } }
                if (candidates.isEmpty()) continue
                val matched = candidates.firstOrNull { m ->
                    val tOk = SongKey.normalizeKey(m.title) == normTitle || SongKey.normalizeKey(m.title).contains(normTitle)
                    val aOk = normArtist.isBlank() || SongKey.normalizeKey(m.artist).contains(normArtist)
                    tOk && aOk && !m.coverUrl.isNullOrBlank()
                } ?: candidates.firstOrNull { m ->
                    SongKey.normalizeKey(m.title) == normTitle && !m.coverUrl.isNullOrBlank()
                } ?: candidates.firstOrNull { m ->
                    SongKey.normalizeKey(m.title).contains(normTitle) && (m.artist.isNotBlank() || !m.coverUrl.isNullOrBlank())
                } ?: candidates.firstOrNull { !it.coverUrl.isNullOrBlank() }
                if (matched != null) return matched
            }
        }
        return null
    }

    private fun cleanHtmlText(raw: String): String =
        Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim()

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }
}
