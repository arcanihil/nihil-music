package com.nihil.music.desktop

import kotlinx.serialization.Serializable
import java.io.File
import java.util.Locale
import kotlin.math.abs

@Serializable
data class TrackEntity(
    val id: Long = 0L,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val uri: String,
    val filePath: String? = null,
    val coverUri: String? = null,
    val sourceUrl: String? = null,
    val sourceType: String = SOURCE_LOCAL,
    val addedAt: Long = System.currentTimeMillis(),
    val isFavorite: Boolean = false,
) {
    companion object {
        const val SOURCE_LOCAL = "local"
        const val SOURCE_YOUTUBE = "youtube"
        const val SOURCE_VK = "vk"
        const val SOURCE_DIRECT = "direct"
        const val SOURCE_OTHER = "other"
    }
}

@Serializable
data class PlaylistEntity(
    val id: Long = 0L,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class PlaylistTrackRef(
    val playlistId: Long,
    val trackId: Long,
    val position: Int = 0,
)

@Serializable
data class PlaybackSessionEntity(
    val id: Long = 0L,
    val trackId: Long,
    val startedAt: Long,
    val endedAt: Long,
    val listenedMs: Long,
    val trackDurationMs: Long,
    val isCompleted: Boolean,
    val countedAsPlay: Boolean,
    val skippedEarly: Boolean,
)

/**
 * 100% compatible with Android's NihilBackupData JSON schema for seamless
 * phone <-> PC stats export, import, and smart merging.
 */
@Serializable
data class NihilBackupData(
    val exportedAt: Long,
    val tracks: List<TrackEntity> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    val sessions: List<PlaybackSessionEntity> = emptyList(),
)

@Serializable
data class DesktopLibraryData(
    val nextTrackId: Long = 1L,
    val nextPlaylistId: Long = 1L,
    val nextSessionId: Long = 1L,
    val tracks: List<TrackEntity> = emptyList(),
    val playlists: List<PlaylistEntity> = emptyList(),
    val playlistTracks: List<PlaylistTrackRef> = emptyList(),
    val sessions: List<PlaybackSessionEntity> = emptyList(),
)

@Serializable
enum class RepeatMode {
    ALL,
    ONE,
    OFF,
}

@Serializable
enum class EqPreset(val label: String, val bandsDb: List<Float>, val bassBoost: Float) {
    FLAT("Ровно", listOf(0f, 0f, 0f, 0f, 0f), 0f),
    BASS("Бас", listOf(6f, 3.5f, 0f, 0.5f, 1.5f), 0.55f),
    ROCK("Рок", listOf(4.5f, 2f, -1.5f, 2.5f, 4f), 0.25f),
    METAL("Метал", listOf(5f, 1.5f, -2.5f, 3f, 5f), 0.35f),
    VOCAL("Вокал", listOf(-1.5f, 1f, 4f, 3f, 1f), 0f),
    ELECTRONIC("Электро", listOf(5f, 2f, -0.5f, 2f, 4.5f), 0.45f),
    NIGHT("Ночь", listOf(2.5f, 1f, 0f, -1f, -2.5f), 0.15f),
    CUSTOM("Свой", listOf(0f, 0f, 0f, 0f, 0f), 0f),
}

@Serializable
data class EqSettings(
    val enabled: Boolean = false,
    val preset: EqPreset = EqPreset.FLAT,
    val bandLevelsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f), // 60, 230, 910, 3600, 14000 Hz
    val bassBoost: Float = 0f,                                   // 0f..1f
    val autoHeadroom: Boolean = false,
)

@Serializable
data class DesktopSettings(
    val musicFolders: List<String> = emptyList(),
    val volume: Float = 0.85f,
    val playbackSpeed: Float = 1.0f,
    val repeatMode: RepeatMode = RepeatMode.ALL,
    val shuffleEnabled: Boolean = false,
    val showStarsBackground: Boolean = true,
    val minimizeToTrayOnClose: Boolean = true,
    val eq: EqSettings = EqSettings(),
    val lastTrackId: Long = -1L,
    val lastPositionMs: Long = 0L,
    val lastQueueIds: List<Long> = emptyList(),
    val vkCookies: String = "",
)

object SongKey {
    val ruLocale: Locale = Locale.forLanguageTag("ru-RU")
    val audioExtensions = setOf("mp3", "m4a", "aac", "flac", "wav", "ogg", "opus", "webm")

    fun normalize(raw: String): String = raw
        .replace(Regex("""[\u200B-\u200F\uFEFF\u00AD]"""), "")
        .replace('\u00A0', ' ')
        .lowercase(ruLocale)
        .replace('ё', 'е')
        .replace('—', '-')
        .replace('–', '-')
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
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '-', '.', ',', '!', '?')

    fun splitArtistAndTitle(rawArtist: String, rawTitle: String): Pair<String, String> {
        if (rawArtist.isNotBlank()) return rawArtist.trim() to rawTitle.trim()
        for (sep in listOf(" — ", " – ", " - ")) {
            val idx = rawTitle.indexOf(sep)
            if (idx in 1 until rawTitle.length - sep.length) {
                val a = rawTitle.substring(0, idx).trim()
                val t = rawTitle.substring(idx + sep.length).trim()
                if (a.isNotEmpty() && t.isNotEmpty()) return a to t
            }
        }
        return "" to rawTitle.trim()
    }

    fun dedupeKey(artist: String, title: String): String? {
        val (a, t) = splitArtistAndTitle(artist, title)
        val normTitle = normalize(t)
        if (normTitle.isBlank() || normTitle == "без названия" || normTitle == "vk трек") return null
        return "${normalize(a)}||$normTitle"
    }

    fun dedupeKey(track: TrackEntity): String? = dedupeKey(track.artist, track.title)

    fun compatibleDuration(aMs: Long, bMs: Long): Boolean =
        aMs <= 0L || bMs <= 0L || abs(aMs - bMs) <= 4_000L

    fun normalizePath(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path).lowercase(Locale.ROOT)
}

fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
    } else {
        String.format(Locale.US, "%d:%02d", mins, secs)
    }
}

fun formatListeningDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    return when {
        hours > 0L && mins > 0L -> "$hours ч $mins мин"
        hours > 0L -> "$hours ч"
        mins > 0L -> "$mins мин"
        totalSec > 0L -> "$totalSec сек"
        else -> "0 мин"
    }
}

fun pluralTracks(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    return when {
        mod100 in 11..14 -> "треков"
        mod10 == 1 -> "трек"
        mod10 in 2..4 -> "трека"
        else -> "треков"
    }
}
