package com.nihil.music.core.settings

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.nihil.music.shared.SongKey
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private val Context.nihilDataStore: DataStore<Preferences> by preferencesDataStore(name = "nihil_settings")

enum class AudioOutputFormat(val extension: String, val label: String) {
    M4A("m4a", "M4A (быстро, лучшее качество)"),
    MP3("mp3", "MP3 (универсальный)"),
    OPUS("opus", "Opus (минимальный размер)"),
}

enum class AppTheme(val label: String, val subtitle: String) {
    NIHIL("Nihil", "Аквамарин • лучи"),
    PRIMARY("Primary", "Фиолетовый • волны"),
}

enum class AudioQuality(val ytDlpQuality: String, val label: String) {
    BEST("0", "Максимальное"),
    HIGH("192K", "Высокое (192 kbps)"),
    MEDIUM("128K", "Среднее (128 kbps)"),
}

data class EqPersistedSettings(
    val enabled: Boolean = false,
    val presetName: String? = "FLAT",
    val bandLevelsMb: List<Int> = emptyList(),
    val bassBoostStrength: Int = 0,
)

data class LastPlaybackSnapshot(
    val trackId: Long = -1L,
    val positionMs: Long = 0L,
    val queueIds: List<Long> = emptyList(),
)

data class UserPreferences(
    val audioFormat: AudioOutputFormat = AudioOutputFormat.M4A,
    val audioQuality: AudioQuality = AudioQuality.BEST,
    val embedCoverAndTags: Boolean = true,
    val ytDlpVersion: String = "Не проверено",
    val vkConnected: Boolean = false,
    val vkUserName: String = "",
    val playbackSpeed: Float = 1.0f,
    val showStarsBackground: Boolean = true,
    val appTheme: AppTheme = AppTheme.NIHIL,
)

@Singleton
class AppSettings @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val AUDIO_FORMAT = stringPreferencesKey("audio_format")
        val AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        val EMBED_TAGS = booleanPreferencesKey("embed_tags")
        val YTDLP_VERSION = stringPreferencesKey("ytdlp_version")
        val VK_CONNECTED = booleanPreferencesKey("vk_connected")
        val VK_USER_NAME = stringPreferencesKey("vk_user_name")
        val VK_COOKIES_ENC = stringPreferencesKey("vk_cookies_enc")
        val LAST_TRACK_ID = longPreferencesKey("last_track_id")
        val LAST_POSITION_MS = longPreferencesKey("last_position_ms")
        val LAST_QUEUE_IDS = stringPreferencesKey("last_queue_ids")
        val PLAYBACK_SPEED = floatPreferencesKey("playback_speed")
        val SHOW_STARS = booleanPreferencesKey("show_stars")
        val APP_THEME = stringPreferencesKey("app_theme")
        val EQ_ENABLED = booleanPreferencesKey("eq_enabled")
        val EQ_PRESET = stringPreferencesKey("eq_preset")
        val EQ_BANDS = stringPreferencesKey("eq_bands")
        val EQ_BASS_BOOST = intPreferencesKey("eq_bass_boost")
    }

    private val aead: Aead? by lazy {
        runCatching {
            AeadConfig.register()
            val keysetHandle = AndroidKeysetManager.Builder()
                .withSharedPref(context, "nihil_tink_keyset", "nihil_tink_prefs")
                .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                .withMasterKeyUri("android-keystore://nihil_music_master_key")
                .build()
                .keysetHandle
            keysetHandle.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
        }.getOrNull()
    }

    val preferences: Flow<UserPreferences> = context.nihilDataStore.data.map { prefs ->
        val fmt = prefs[Keys.AUDIO_FORMAT]?.let { raw ->
            AudioOutputFormat.entries.firstOrNull { it.name == raw }
        } ?: AudioOutputFormat.M4A
        val qual = prefs[Keys.AUDIO_QUALITY]?.let { raw ->
            AudioQuality.entries.firstOrNull { it.name == raw }
        } ?: AudioQuality.BEST
        val theme = prefs[Keys.APP_THEME]?.let { raw ->
            AppTheme.entries.firstOrNull { it.name == raw }
        } ?: AppTheme.NIHIL
        UserPreferences(
            audioFormat = fmt,
            audioQuality = qual,
            embedCoverAndTags = prefs[Keys.EMBED_TAGS] ?: true,
            ytDlpVersion = prefs[Keys.YTDLP_VERSION] ?: "Встроенный",
            vkConnected = prefs[Keys.VK_CONNECTED] ?: false,
            vkUserName = prefs[Keys.VK_USER_NAME] ?: "",
            playbackSpeed = prefs[Keys.PLAYBACK_SPEED] ?: 1.0f,
            showStarsBackground = prefs[Keys.SHOW_STARS] ?: true,
            appTheme = theme,
        )
    }

    suspend fun getLastPlayback(): LastPlaybackSnapshot {
        val prefs = context.nihilDataStore.data.first()
        val queueIds = prefs[Keys.LAST_QUEUE_IDS]
            ?.split(",")
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?: emptyList()
        return LastPlaybackSnapshot(
            trackId = prefs[Keys.LAST_TRACK_ID] ?: -1L,
            positionMs = prefs[Keys.LAST_POSITION_MS] ?: 0L,
            queueIds = queueIds,
        )
    }

    suspend fun setAudioFormat(format: AudioOutputFormat) {
        context.nihilDataStore.edit { it[Keys.AUDIO_FORMAT] = format.name }
    }

    suspend fun setAudioQuality(quality: AudioQuality) {
        context.nihilDataStore.edit { it[Keys.AUDIO_QUALITY] = quality.name }
    }

    suspend fun setEmbedCoverAndTags(enabled: Boolean) {
        context.nihilDataStore.edit { it[Keys.EMBED_TAGS] = enabled }
    }

    suspend fun setYtDlpVersion(version: String) {
        context.nihilDataStore.edit { it[Keys.YTDLP_VERSION] = version }
    }

    suspend fun setShowStars(enabled: Boolean) {
        context.nihilDataStore.edit { it[Keys.SHOW_STARS] = enabled }
    }

    suspend fun setAppTheme(theme: AppTheme) {
        context.nihilDataStore.edit { it[Keys.APP_THEME] = theme.name }
    }

    suspend fun setPlaybackSpeed(speed: Float) {
        context.nihilDataStore.edit { it[Keys.PLAYBACK_SPEED] = speed.coerceIn(0.5f, 2.0f) }
    }

    suspend fun saveLastPlayback(
        trackId: Long,
        positionMs: Long,
        queueIds: List<Long>? = null,
    ) {
        context.nihilDataStore.edit {
            it[Keys.LAST_TRACK_ID] = trackId
            it[Keys.LAST_POSITION_MS] = positionMs.coerceAtLeast(0L)
            if (queueIds != null) {
                it[Keys.LAST_QUEUE_IDS] = queueIds.take(250).joinToString(",")
            }
        }
    }

    suspend fun getEqSettings(): EqPersistedSettings {
        val prefs = context.nihilDataStore.data.first()
        val bandsRaw = prefs[Keys.EQ_BANDS].orEmpty()
        val bands = if (bandsRaw.isBlank()) {
            emptyList()
        } else {
            bandsRaw.split(",").mapNotNull { it.trim().toIntOrNull() }
        }
        return EqPersistedSettings(
            enabled = prefs[Keys.EQ_ENABLED] ?: false,
            presetName = prefs[Keys.EQ_PRESET]?.takeIf { it.isNotBlank() },
            bandLevelsMb = bands,
            bassBoostStrength = prefs[Keys.EQ_BASS_BOOST] ?: 0,
        )
    }

    suspend fun saveEqSettings(settings: EqPersistedSettings) {
        context.nihilDataStore.edit {
            it[Keys.EQ_ENABLED] = settings.enabled
            it[Keys.EQ_PRESET] = settings.presetName.orEmpty()
            it[Keys.EQ_BANDS] = settings.bandLevelsMb.joinToString(",")
            it[Keys.EQ_BASS_BOOST] = settings.bassBoostStrength.coerceIn(0, 1000)
        }
    }

    suspend fun saveVkCookies(cookieHeader: String, userLabel: String = "") {
        val sanitized = SongKey.sanitizeCookieHeader(cookieHeader)
        val hasAuth = SongKey.hasVkAuthCookie(sanitized)
        val effectiveLabel = userLabel.ifBlank {
            if (hasAuth) "Активная сессия ✓" else "Внимание: нет remixsid — войдите снова"
        }
        val cipher = withContext(Dispatchers.IO) {
            aead?.let {
                runCatching {
                    "enc:v1:" + Base64.encodeToString(
                        it.encrypt(sanitized.toByteArray(Charsets.UTF_8), VK_AD),
                        Base64.NO_WRAP,
                    )
                }.getOrNull()
            } ?: ("plain:v1:" + Base64.encodeToString(sanitized.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        }

        context.nihilDataStore.edit {
            it[Keys.VK_COOKIES_ENC] = cipher
            it[Keys.VK_CONNECTED] = hasAuth || sanitized.isNotBlank()
            it[Keys.VK_USER_NAME] = if (sanitized.isNotBlank()) effectiveLabel else ""
        }
    }

    suspend fun getVkCookies(): String? {
        val encoded = context.nihilDataStore.data.first()[Keys.VK_COOKIES_ENC] ?: return null
        if (encoded.isBlank()) return null
        return withContext(Dispatchers.IO) {
            when {
                encoded.startsWith("enc:v1:") -> {
                    val bytes = runCatching { Base64.decode(encoded.removePrefix("enc:v1:"), Base64.NO_WRAP) }.getOrNull()
                        ?: return@withContext null
                    runCatching {
                        val decrypted = aead?.decrypt(bytes, VK_AD) ?: return@withContext null
                        String(decrypted, Charsets.UTF_8)
                    }.getOrNull()
                }
                encoded.startsWith("plain:v1:") -> {
                    val bytes = runCatching { Base64.decode(encoded.removePrefix("plain:v1:"), Base64.NO_WRAP) }.getOrNull()
                        ?: return@withContext null
                    String(bytes, Charsets.UTF_8)
                }
                else -> {
                    // Legacy format written prior to prefix tagging
                    val bytes = runCatching { Base64.decode(encoded, Base64.NO_WRAP) }.getOrNull()
                        ?: return@withContext null
                    runCatching {
                        val decrypted = aead?.decrypt(bytes, VK_AD) ?: bytes
                        String(decrypted, Charsets.UTF_8)
                    }.getOrNull()
                }
            }
        }
    }

    suspend fun clearVkSession() {
        context.nihilDataStore.edit {
            it.remove(Keys.VK_COOKIES_ENC)
            it[Keys.VK_CONNECTED] = false
            it[Keys.VK_USER_NAME] = ""
        }
    }

    /**
     * Generates a unique temporary Netscape-format cookies file for yt-dlp when VK session is active.
     * Caller is responsible for deleting the returned file in a finally block.
     */
    suspend fun writeVkCookiesNetscapeFile(): File? = withContext(Dispatchers.IO) {
        val cookieHeader = getVkCookies()?.takeIf { it.isNotBlank() } ?: return@withContext null
        val file = File.createTempFile("vk_cookies_", ".txt", context.cacheDir)
        val sb = StringBuilder("# Netscape HTTP Cookie File\n")
        cookieHeader.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { pair ->
            val idx = pair.indexOf('=')
            val name = pair.substring(0, idx).trim()
            val value = pair.substring(idx + 1).trim()
            if (name.isNotEmpty()) {
                listOf(".vk.com", ".vk.ru", "m.vk.com", "m.vk.ru", "id.vk.com", "id.vk.ru").forEach { domain ->
                    sb.append("$domain\tTRUE\t/\tTRUE\t2147483647\t$name\t$value\n")
                }
            }
        }
        file.writeText(sb.toString())
        file
    }

    companion object {
        private val VK_AD = "nihil_vk_session_v1".toByteArray(Charsets.UTF_8)
    }
}
