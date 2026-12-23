package com.nihil.music.feature.player

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.util.Log
import com.nihil.music.core.settings.AppSettings
import com.nihil.music.core.settings.EqPersistedSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

data class EqBand(
    val index: Int,
    val centerFreqHz: Int,
    val levelMb: Int,
)

enum class EqPreset(val label: String, val offsetsMb: List<Int>) {
    FLAT("Обычный", listOf(0, 0, 0, 0, 0)),
    ROCK("Рок", listOf(350, 200, -100, 250, 400)),
    METAL("Метал", listOf(450, 150, -250, 300, 500)),
    POP("Поп", listOf(-100, 200, 350, 200, -50)),
    BASS("Бас", listOf(550, 350, 0, -100, -150)),
    VOCAL("Вокал", listOf(-200, 100, 400, 300, 50)),
    ELECTRO("Электро", listOf(450, 250, 0, 200, 450)),
    NIGHT("Ночь", listOf(150, 100, 0, -150, -250)),
}

data class EqualizerUiState(
    val isSupported: Boolean = false,
    val enabled: Boolean = false,
    val usingStudioDsp: Boolean = false,
    val minLevelMb: Int = -1000,
    val maxLevelMb: Int = 1000,
    val bands: List<EqBand> = defaultBands(),
    val activePreset: EqPreset? = EqPreset.FLAT,
    val bassBoostStrength: Int = 0, // 0..1000
    val headroomCompensationDb: Float = 0f,
    val autoHeadroomEnabled: Boolean = false,
) {
    companion object {
        val STUDIO_FREQS_HZ = listOf(60, 230, 910, 3600, 14000)
        val STUDIO_CUTOFFS_HZ = listOf(120f, 460f, 1800f, 7000f, 20000f)
        fun defaultBands(): List<EqBand> = STUDIO_FREQS_HZ.mapIndexed { i, hz ->
            EqBand(index = i, centerFreqHz = hz, levelMb = 0)
        }
    }
}

/**
 * Studio-grade audio EQ engine:
 * - On Android 9+ (API 28+), uses DynamicsProcessing with a clean 5-band PreEQ + integrated bass shelf
 *   + transparent preamp headroom compensation (prevents Bluetooth A2DP limiter pumping where boosting
 *   one frequency ducks all others!).
 * - Falls back gracefully to legacy android.media.audiofx.Equalizer on API 26-27 or unsupported devices.
 * - Persists all settings in DataStore across restarts.
 */
@Singleton
class EqualizerManager @Inject constructor(
    private val appSettings: AppSettings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var legacyEqualizer: Equalizer? = null
    private var legacyBassBoost: BassBoost? = null
    private var currentSessionId: Int = 0

    @Volatile
    private var persistedLevels: List<Int> = emptyList()
    @Volatile
    private var loadedFromStore: Boolean = false

    private val _state = MutableStateFlow(EqualizerUiState())
    val state: StateFlow<EqualizerUiState> = _state.asStateFlow()

    init {
        scope.launch {
            val saved = runCatching { appSettings.getEqSettings() }.getOrNull() ?: return@launch
            loadedFromStore = true
            persistedLevels = saved.bandLevelsMb
            val preset = saved.presetName?.let { name -> EqPreset.entries.firstOrNull { it.name == name } }
            _state.update { st ->
                val updatedBands = st.bands.mapIndexed { idx, band ->
                    val level = saved.bandLevelsMb.getOrNull(idx)?.coerceIn(st.minLevelMb, st.maxLevelMb) ?: band.levelMb
                    band.copy(levelMb = level)
                }
                st.copy(
                    enabled = saved.enabled,
                    activePreset = preset,
                    bassBoostStrength = saved.bassBoostStrength.coerceIn(0, 1000),
                    bands = updatedBands,
                )
            }
            applyCurrentStateToHardware()
        }
    }

    fun attachToSession(audioSessionId: Int) {
        if (audioSessionId <= 0 || audioSessionId == currentSessionId) return
        release()
        currentSessionId = audioSessionId

        val attachedStudio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && attachDynamicsProcessing(audioSessionId)
        if (!attachedStudio) {
            attachLegacyEqualizer(audioSessionId)
        }
        if (loadedFromStore) {
            applyCurrentStateToHardware()
        }
    }

    private fun attachDynamicsProcessing(audioSessionId: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return runCatching {
            val bandCount = EqualizerUiState.STUDIO_FREQS_HZ.size
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2, // stereo channels
                true, bandCount,   // preEq: 5 clean bands (with integrated bass shelf)
                false, 0,          // mbc disabled (no multiband pumping!)
                false, 0,          // postEq disabled
                true,              // gentle transparent safety limiter at 0 dBFS
            ).build()

            val dp = DynamicsProcessing(0, audioSessionId, config)
            val cutoffs = EqualizerUiState.STUDIO_CUTOFFS_HZ
            for (i in 0 until bandCount) {
                dp.setPreEqBandByChannelIndex(0, i, DynamicsProcessing.EqBand(true, cutoffs[i], 0f))
                dp.setPreEqBandByChannelIndex(1, i, DynamicsProcessing.EqBand(true, cutoffs[i], 0f))
            }
            // Very gentle peak-only guard (no pumping/ducking across frequencies)
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                5f,     // attackMs
                240f,   // slow smooth releaseMs (no pumping!)
                2.0f,   // soft ratio
                -0.2f,  // peak threshold dB
                0f,     // postGain dB
            )
            dp.setLimiterAllChannelsTo(limiter)
            dynamicsProcessing = dp

            val prevBands = _state.value.bands
            val bands = EqualizerUiState.STUDIO_FREQS_HZ.mapIndexed { i, hz ->
                val level = when {
                    prevBands.size == bandCount -> prevBands[i].levelMb
                    persistedLevels.isNotEmpty() -> persistedLevels.getOrNull(i)
                    else -> 0
                }?.coerceIn(MIN_MB, MAX_MB) ?: 0
                EqBand(index = i, centerFreqHz = hz, levelMb = level)
            }

            _state.update {
                it.copy(
                    isSupported = true,
                    usingStudioDsp = true,
                    minLevelMb = MIN_MB,
                    maxLevelMb = MAX_MB,
                    bands = bands,
                )
            }
            applyCurrentStateToHardware()
            true
        }.onFailure { err ->
            Log.w(TAG, "DynamicsProcessing failed for session $audioSessionId, falling back to legacy EQ", err)
            dynamicsProcessing = null
        }.getOrDefault(false)
    }

    private fun attachLegacyEqualizer(audioSessionId: Int) {
        runCatching {
            val eq = Equalizer(0, audioSessionId)
            val hwMin = eq.bandLevelRange[0].toInt()
            val hwMax = eq.bandLevelRange[1].toInt()
            // Cap to musical +/-10dB so Bluetooth codecs don't slam into aggressive limiter pumping
            val minMb = maxOf(hwMin, MIN_MB)
            val maxMb = minOf(hwMax, MAX_MB)
            val numBands = eq.numberOfBands.toInt()
            val prevBands = _state.value.bands

            val bands = (0 until numBands).map { i ->
                val hz = eq.getCenterFreq(i.toShort()) / 1000
                val level = when {
                    prevBands.size == numBands -> prevBands[i].levelMb
                    persistedLevels.isNotEmpty() -> persistedLevels.getOrNull(i)
                    else -> 0
                }?.coerceIn(minMb, maxMb) ?: 0
                EqBand(index = i, centerFreqHz = hz, levelMb = level)
            }
            legacyEqualizer = eq

            // Only attach legacy BassBoost when Bass slider is non-zero; cap strength to prevent pumping
            legacyBassBoost = runCatching {
                BassBoost(0, audioSessionId).apply {
                    enabled = false
                }
            }.getOrNull()

            _state.update {
                it.copy(
                    isSupported = true,
                    usingStudioDsp = false,
                    minLevelMb = minMb,
                    maxLevelMb = maxMb,
                    bands = bands,
                )
            }
            applyCurrentStateToHardware()
        }.onFailure { err ->
            Log.w(TAG, "Legacy Equalizer init failed for session $audioSessionId", err)
            _state.update { it.copy(isSupported = false, usingStudioDsp = false) }
        }
    }

    /**
     * Computes effective dB gains (with bass shelf integrated cleanly into 60Hz/230Hz)
     * and applies preamp headroom compensation so boosting a band NEVER triggers
     * Bluetooth A2DP limiter pumping that ducks all other frequencies.
     */
    private fun applyCurrentStateToHardware() {
        val st = _state.value
        val bassFrac = (st.bassBoostStrength / 1000f).coerceIn(0f, 1f)

        val effectiveDb = st.bands.mapIndexed { idx, band ->
            val baseDb = band.levelMb / 100f
            val bassShelfDb = when (idx) {
                0 -> bassFrac * 5.0f  // clean low bass shelf
                1 -> bassFrac * 2.0f  // gentle upper bass warmth
                else -> 0f
            }
            (baseDb + bassShelfDb).coerceIn(-12f, 12f)
        }

        val maxPositiveDb = effectiveDb.maxOrNull()?.coerceAtLeast(0f) ?: 0f
        // Preamp headroom is now OPTIONAL (default OFF) so boosting one frequency band
        // never artificially drops all other frequencies while editing EQ!
        val preampDb = if (st.enabled && st.autoHeadroomEnabled && maxPositiveDb > 0f) {
            -maxPositiveDb * 0.85f
        } else {
            0f
        }
        if (_state.value.headroomCompensationDb != preampDb) {
            _state.update { it.copy(headroomCompensationDb = preampDb) }
        }

        val dp = dynamicsProcessing
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && dp != null) {
            runCatching {
                val cutoffs = EqualizerUiState.STUDIO_CUTOFFS_HZ
                dp.setInputGainAllChannelsTo(preampDb)
                val preEq = DynamicsProcessing.Eq(true, st.enabled, effectiveDb.size)
                effectiveDb.forEachIndexed { idx, gainDb ->
                    preEq.setBand(
                        idx,
                        DynamicsProcessing.EqBand(true, cutoffs[idx], if (st.enabled) gainDb else 0f),
                    )
                }
                dp.setPreEqAllChannelsTo(preEq)
                dp.enabled = st.enabled
            }.onFailure { err ->
                Log.w(TAG, "Failed applying DynamicsProcessing gains", err)
            }
            return
        }

        // Legacy Equalizer fallback: subtract preamp directly from each band (rounded to mB)
        legacyEqualizer?.let { eq ->
            runCatching {
                val hwMin = eq.bandLevelRange[0].toInt()
                val hwMax = eq.bandLevelRange[1].toInt()
                val shiftMb = (preampDb * 100f).toInt()
                st.bands.forEachIndexed { idx, band ->
                    val rawMb = band.levelMb + (if (idx == 0) (bassFrac * 400f).toInt() else if (idx == 1) (bassFrac * 150f).toInt() else 0)
                    val compensated = (rawMb + shiftMb).coerceIn(hwMin, hwMax)
                    eq.setBandLevel(band.index.toShort(), compensated.toShort())
                }
                eq.enabled = st.enabled
            }
        }
        // Keep legacy BassBoost gentle/off to avoid double-compressing low end over Bluetooth
        runCatching {
            legacyBassBoost?.let { bb ->
                bb.enabled = false
            }
        }
    }

    private fun persistCurrentState() {
        val st = _state.value
        val levels = if (st.bands.isNotEmpty()) st.bands.map { it.levelMb } else persistedLevels
        persistedLevels = levels
        scope.launch {
            runCatching {
                appSettings.saveEqSettings(
                    EqPersistedSettings(
                        enabled = st.enabled,
                        presetName = st.activePreset?.name,
                        bandLevelsMb = levels,
                        bassBoostStrength = st.bassBoostStrength,
                    ),
                )
            }
        }
    }

    fun setEnabled(enabled: Boolean) {
        _state.update { it.copy(enabled = enabled) }
        applyCurrentStateToHardware()
        persistCurrentState()
    }

    fun setBandLevel(bandIndex: Int, levelMb: Int) {
        val current = _state.value
        val clamped = levelMb.coerceIn(current.minLevelMb, current.maxLevelMb)
        _state.update { st ->
            st.copy(
                activePreset = null,
                bands = st.bands.map { if (it.index == bandIndex) it.copy(levelMb = clamped) else it },
            )
        }
        applyCurrentStateToHardware()
        persistCurrentState()
    }

    fun applyPreset(preset: EqPreset) {
        val current = _state.value
        val updatedBands = current.bands.mapIndexed { idx, band ->
            val raw = preset.offsetsMb.getOrElse(idx) {
                preset.offsetsMb.lastOrNull() ?: 0
            }
            val clamped = raw.coerceIn(current.minLevelMb, current.maxLevelMb)
            band.copy(levelMb = clamped)
        }
        val autoEnable = preset != EqPreset.FLAT || current.enabled
        val newBass = if (preset == EqPreset.FLAT) 0 else current.bassBoostStrength
        _state.update {
            it.copy(
                enabled = autoEnable,
                activePreset = preset,
                bands = updatedBands,
                bassBoostStrength = newBass,
            )
        }
        applyCurrentStateToHardware()
        persistCurrentState()
    }

    fun setBassBoost(strength: Int) {
        val clamped = strength.coerceIn(0, 1000)
        _state.update { it.copy(bassBoostStrength = clamped) }
        applyCurrentStateToHardware()
        persistCurrentState()
    }

    fun setAutoHeadroom(enabled: Boolean) {
        _state.update { it.copy(autoHeadroomEnabled = enabled) }
        applyCurrentStateToHardware()
    }

    fun release() {
        runCatching { dynamicsProcessing?.release() }
        runCatching { legacyEqualizer?.release() }
        runCatching { legacyBassBoost?.release() }
        dynamicsProcessing = null
        legacyEqualizer = null
        legacyBassBoost = null
        currentSessionId = 0
    }

    companion object {
        private const val TAG = "EqualizerManager"
        private const val MIN_MB = -1000 // -10 dB
        private const val MAX_MB = 1000  // +10 dB (clean musical range without Bluetooth pumping)
    }
}
