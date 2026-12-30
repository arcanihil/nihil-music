package com.nihil.music.shared

import kotlin.math.abs

/**
 * Shared track normalization, artist/title parsing, deduplication keys,
 * and cookie validation helpers.
 */
object SongKey {
    private val ZERO_WIDTH_REGEX = Regex("""[\u200B-\u200F\uFEFF\u00AD]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val BRACKETS_PAREN_REGEX = Regex("""\([^)]*\)""")
    private val BRACKETS_SQUARE_REGEX = Regex("""\[[^]]*]""")

    private val GENERIC_FOLDER_ALBUMS = setOf(
        "download",
        "downloads",
        "music",
        "nihilmusic",
        "nihil music",
        "telegram",
        "telegram audio",
        "vk",
        "vkmusic",
        "vk music",
        "audio",
        "sound",
        "recordings",
        "unknown",
        "<unknown>",
        "загрузки",
        "музыка",
        "аудио",
    )

    private val AUTH_COOKIE_MARKERS = listOf("remixsid=", "remixnsid=", "remixdsid=")

    fun isGenericFolderAlbum(album: String): Boolean {
        val norm = album.trim().lowercase()
        return norm.isBlank() || norm in GENERIC_FOLDER_ALBUMS
    }

    fun splitArtistAndTitle(rawArtist: String, rawTitle: String): Pair<String, String> {
        if (rawArtist.isNotBlank()) return rawArtist.trim() to rawTitle.trim()
        val separators = listOf(" — ", " – ", " - ")
        for (sep in separators) {
            val idx = rawTitle.indexOf(sep)
            if (idx in 1 until rawTitle.length - sep.length) {
                val a = rawTitle.substring(0, idx).trim()
                val t = rawTitle.substring(idx + sep.length).trim()
                if (a.isNotEmpty() && t.isNotEmpty()) return a to t
            }
        }
        return "" to rawTitle.trim()
    }

    fun normalizeKey(raw: String): String {
        return raw
            .replace(ZERO_WIDTH_REGEX, "")
            .lowercase()
            .replace('ё', 'е')
            .replace(BRACKETS_PAREN_REGEX, " ")
            .replace(BRACKETS_SQUARE_REGEX, " ")
            .replace('—', '-')
            .replace('–', '-')
            // Fold Latin/Cyrillic homoglyphs strictly for duplicate matching
            .replace('a', 'а')
            .replace('b', 'в')
            .replace('c', 'с')
            .replace('e', 'е')
            .replace('h', 'н')
            .replace('k', 'к')
            .replace('m', 'м')
            .replace('o', 'о')
            .replace('p', 'р')
            .replace('t', 'т')
            .replace('x', 'х')
            .replace('y', 'у')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim(' ', '-', '.', ',', '!', '?')
    }

    fun dedupeKey(artist: String, title: String): String? {
        val (a, t) = splitArtistAndTitle(artist, title)
        val normTitle = normalizeKey(t)
        if (normTitle.isBlank() || normTitle == "без названия" || normTitle == "vk трек") return null
        return "${normalizeKey(a)}||$normTitle"
    }

    fun isCompatibleDuration(aMs: Long, bMs: Long): Boolean =
        aMs == 0L || bMs == 0L || abs(aMs - bMs) <= 4_000L

    fun sanitizeCookieHeader(raw: String): String =
        raw.replace(Regex("[\\r\\n]+"), " ").trim()

    fun hasVkAuthCookie(cookieHeader: String): Boolean =
        AUTH_COOKIE_MARKERS.any { marker ->
            cookieHeader.contains(marker) &&
                !cookieHeader.contains("${marker}deleted") &&
                !cookieHeader.contains("$marker;")
        }
}
