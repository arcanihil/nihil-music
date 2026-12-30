package com.nihil.music.shared

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.abs

data class VkPlaylistRef(
    val ownerId: String,
    val playlistId: String,
    val accessHash: String,
)

data class VkTrackMeta(
    val ownerId: String,
    val audioId: String,
    val reloadId: String,
    val hashShape: String,
    val streamUrl: String?,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val coverUrl: String?,
    val trackUrl: String,
)

/**
 * Pure-Kotlin VK audio tuple parser, HTML/JSON extractor, and URL deobfuscator.
 */
object VkAudioCodec {
    private val PLAYLIST_PATTERNS = listOf(
        Regex("""/music/(?:playlist|album)/(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
        Regex("""audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
        Regex("""/audios(-?\d+)\?.*?z=audio_playlist(-?\d+)_(\d+)(?:_([a-zA-Z0-9]+))?"""),
    )

    private val RAW_ATTR_REGEXES = listOf(
        Regex("""data-audio="(\[[^"]+])""""),
        Regex("""data-audio='(\[[^']+])'"""),
    )

    private val AUDIO_ID_LINK_REGEX = Regex("""/audio(-?\d+_\d+(?:_[a-zA-Z0-9]+){0,2})""")
    private val UNAVAILABLE_URL_REGEX = Regex("""https?://[^\s"'<>]*audio_api_unavailable\.mp3\?extra=[^\s"'<>]+""")
    private val MP3_URL_REGEX = Regex("""https?://[^\s"'<>]+?\.mp3[^\s"'<>]*""", RegexOption.IGNORE_CASE)
    private val HLS_URL_REGEX = Regex("""https?://[^\s"'<>]+?\.m3u8[^\s"'<>]*""", RegexOption.IGNORE_CASE)
    private val OG_IMAGE_REGEX = Regex("""<meta[^>]+property=["']og:image["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val OG_TITLE_REGEX = Regex("""<meta[^>]+property=["']og:title["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    private const val VK_ALPHABET = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/="

    fun parsePlaylistRef(url: String): VkPlaylistRef? {
        for (p in PLAYLIST_PATTERNS) {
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

    fun parseVkPayloadObject(raw: String, json: Json): JsonObject? {
        val cleaned = raw.removePrefix("<!--").trim()
        val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() as? JsonObject ?: return null
        val payload = root["payload"] as? JsonArray ?: return null
        val inner = payload.getOrNull(1) as? JsonArray ?: return null
        var fallbackObj: JsonObject? = null
        for (elem in inner) {
            val obj = when (elem) {
                is JsonObject -> elem
                is JsonPrimitive -> runCatching {
                    json.parseToJsonElement(elem.content) as? JsonObject
                }.getOrNull()
                else -> null
            } ?: continue
            if (obj.containsKey("list")) return obj
            if (fallbackObj == null) fallbackObj = obj
        }
        return fallbackObj
    }

    /**
     * Scans arbitrary HTML / inline `<script>` JS for a VK audio tuple matching `[audioId, ownerId, ...]`,
     * even when `data-audio="..."` is absent from SSR HTML.
     */
    fun findInlineTrackMeta(
        html: String,
        audioId: String,
        ownerId: String,
        json: Json,
        cleanText: (String) -> String,
    ): VkTrackMeta? {
        val normalized = html.replace("&quot;", "\"").replace("\\\"", "\"").replace("\\/", "/")
        val idPattern = Regex("""\[\s*"?$audioId"?\s*,\s*"?$ownerId"?\s*,""")
        for (m in idPattern.findAll(normalized)) {
            val start = m.range.first
            var depth = 0
            var inStr = false
            var escaped = false
            var end = -1
            val limit = minOf(normalized.length, start + 6_000)
            for (i in start until limit) {
                val ch = normalized[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (ch == '\\' && inStr) {
                    escaped = true
                    continue
                }
                if (ch == '"') {
                    inStr = !inStr
                    continue
                }
                if (!inStr) {
                    if (ch == '[') depth++
                    else if (ch == ']') {
                        depth--
                        if (depth == 0) {
                            end = i
                            break
                        }
                    }
                }
            }
            if (end <= start) continue
            val slice = normalized.substring(start, end + 1)
            val arr = runCatching { json.parseToJsonElement(slice) as? JsonArray }.getOrNull() ?: continue
            val meta = parseAudioTuple(arr, cleanText) ?: continue
            if (meta.audioId == audioId && meta.ownerId == ownerId) return meta
        }
        return null
    }

    fun parseAudioTuple(
        arr: JsonArray,
        cleanText: (String) -> String,
    ): VkTrackMeta? {
        if (arr.size < 6) return null
        val audioId = arr[0].primitiveString() ?: return null
        val ownerId = arr[1].primitiveString() ?: return null
        val title = cleanText(arr[3].primitiveString().orEmpty())
        val artist = cleanText(arr[4].primitiveString().orEmpty())
        val durationSec = arr[5].primitiveString()?.toLongOrNull() ?: 0L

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
        return VkTrackMeta(
            ownerId = ownerId,
            audioId = audioId,
            reloadId = reloadId,
            hashShape = hashShape,
            streamUrl = rawStreamUrl,
            title = title,
            artist = artist,
            durationSec = durationSec,
            coverUrl = coverUrl,
            trackUrl = trackUrl,
        )
    }

    fun parseAudioItemsFromHtml(
        html: String,
        json: Json,
        cleanText: (String) -> String,
    ): List<VkTrackMeta> {
        val out = mutableListOf<VkTrackMeta>()
        for (regex in RAW_ATTR_REGEXES) {
            for (m in regex.findAll(html)) {
                val jsonStr = m.groupValues[1]
                    .replace("&quot;", "\"")
                    .replace("&#34;", "\"")
                    .replace("&#39;", "'")
                    .replace("&amp;", "&")
                    .replace("\\/", "/")
                val arr = runCatching { json.parseToJsonElement(jsonStr) as? JsonArray }.getOrNull() ?: continue
                parseAudioTuple(arr, cleanText)?.let { out += it }
            }
            if (out.isNotEmpty()) return out
        }

        val unescaped = html.replace("&quot;", "\"").replace("\\/", "/")
        val seen = mutableSetOf<String>()
        for (m in AUDIO_ID_LINK_REGEX.findAll(unescaped)) {
            val id = m.groupValues[1]
            if (seen.add(id)) {
                val parts = id.split("_")
                out += VkTrackMeta(
                    ownerId = parts.getOrNull(0).orEmpty(),
                    audioId = parts.getOrNull(1).orEmpty(),
                    reloadId = id,
                    hashShape = "",
                    streamUrl = null,
                    title = "VK Трек $id",
                    artist = "",
                    durationSec = 0L,
                    coverUrl = null,
                    trackUrl = "https://vk.ru/audio$id",
                )
            }
        }
        return out
    }

    fun findAudioTupleRecursive(elem: JsonElement): JsonArray? {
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

    fun extractUnavailableUrl(raw: String): String? =
        UNAVAILABLE_URL_REGEX.find(raw.replace("\\/", "/"))?.value

    fun extractStreamUrl(html: String): String? {
        val unescaped = html.replace("\\/", "/")
        MP3_URL_REGEX.find(unescaped)?.value?.takeIf { it.isNotBlank() }?.let { return it }
        HLS_URL_REGEX.find(unescaped)?.value?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    fun decodeVkAudioUrl(encodedUrl: String, userId: Long): String? = runCatching {
        val extra = encodedUrl.substringAfter("extra=").substringBefore("&")
        val parts = extra.split("#")
        if (parts.size < 2) return null

        fun vkBase64Decode(input: String): String {
            val sb = StringBuilder()
            var bits = 0
            var acc = 0
            for (ch in input) {
                val idx = VK_ALPHABET.indexOf(ch)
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
                    val doubleAlpha = VK_ALPHABET + VK_ALPHABET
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
                    if (len == 0) continue
                    val map = IntArray(len)
                    var s = abs(seed)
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
                    if (len == 0) continue
                    val map = IntArray(len)
                    var s = abs(combined)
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

    fun extractCoverFromTuple(arr: JsonArray): String? {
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

    fun extractPlaylistCover(payloadObj: JsonObject): String? {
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

    fun extractOgImage(html: String): String? =
        OG_IMAGE_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.startsWith("http") }

    fun extractOgTitle(html: String): String? =
        OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()
            ?.replace(" | ВКонтакте", "")
            ?.replace(" — ВКонтакте", "")
            ?.takeIf { it.isNotBlank() }

    fun toMobileVkUrl(url: String): String = url
        .replace("://vk.com", "://m.vk.com")
        .replace("://vk.ru", "://m.vk.ru")
        .replace("://www.vk.com", "://m.vk.com")
        .replace("://www.vk.ru", "://m.vk.ru")

    fun JsonElement.primitiveString(): String? = (this as? JsonPrimitive)?.contentOrNull
}
