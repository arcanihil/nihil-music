package com.nihil.music.feature.player

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.audiofx.Visualizer
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.hypot
import kotlin.math.pow

/**
 * High-sensitivity, zero-allocation FFT spectrum analyzer attached to ExoPlayer's audioSessionId.
 * Writes directly into a lock-free FloatArray so the Compose Canvas can interpolate smoothly at 60/120Hz
 * with zero full-screen recompositions.
 */
@Singleton
class AudioVisualizerManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private var visualizer: Visualizer? = null
    private var audioSessionId: Int = 0
    private var captureRequested: Boolean = false

    @Volatile
    private var latestTargets = FloatArray(BAR_COUNT) { 0.06f }
    private var prevSmoothed = FloatArray(BAR_COUNT) { 0.06f }
    private var runningPeak = 24f

    private val _isLive = MutableStateFlow(false)
    val isLive: StateFlow<Boolean> = _isLive.asStateFlow()

    /**
     * Copies the latest FFT bar targets (0.05..1.0) into [out] without allocating or triggering recomposition.
     */
    fun copyBarsInto(out: FloatArray) {
        val src = latestTargets
        val count = minOf(out.size, src.size)
        System.arraycopy(src, 0, out, 0, count)
    }

    fun attachToSession(sessionId: Int) {
        if (sessionId <= 0 || sessionId == audioSessionId) return
        audioSessionId = sessionId
        recreateIfNeeded()
    }

    fun setCaptureActive(active: Boolean) {
        if (captureRequested == active) return
        captureRequested = active
        if (active) {
            recreateIfNeeded()
        } else {
            releaseVisualizer()
        }
    }

    fun onPermissionGranted() {
        if (captureRequested && audioSessionId > 0) {
            recreateIfNeeded()
        }
    }

    private fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun recreateIfNeeded() {
        releaseVisualizer()
        if (!captureRequested || audioSessionId <= 0 || !hasRecordAudioPermission()) {
            _isLive.value = false
            return
        }
        runCatching {
            val sizeRange = Visualizer.getCaptureSizeRange()
            val targetSize = 256.coerceIn(sizeRange[0], sizeRange[1])
            val viz = Visualizer(audioSessionId).apply {
                captureSize = targetSize
                scalingMode = Visualizer.SCALING_MODE_NORMALIZED
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) = Unit

                        override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                            if (fft == null || fft.size < 4) return
                            processFft(fft)
                        }
                    },
                    Visualizer.getMaxCaptureRate().coerceIn(15_000, 35_000),
                    false,
                    true,
                )
                enabled = true
            }
            visualizer = viz
            _isLive.value = true
        }.onFailure { err ->
            Log.w(TAG, "Visualizer init failed for session $audioSessionId", err)
            _isLive.value = false
        }
    }

    private fun processFft(fft: ByteArray) {
        val bins = fft.size / 2
        if (bins < 4) return

        val nextTargets = FloatArray(BAR_COUNT)
        var frameMax = 0f

        // Compute weighted raw magnitudes with automatic gain control so quiet & loud songs both pop
        for (i in 0 until BAR_COUNT) {
            val frac = i.toFloat() / BAR_COUNT
            val startBin = (1 + (frac * frac) * (bins - 3)).toInt().coerceIn(1, bins - 2)
            val endFrac = (i + 1).toFloat() / BAR_COUNT
            val endBin = (1 + (endFrac * endFrac) * (bins - 2)).toInt().coerceIn(startBin + 1, bins - 1)

            var magSum = 0f
            var cnt = 0
            for (b in startBin until endBin) {
                val re = fft[2 * b].toFloat()
                val im = fft[2 * b + 1].toFloat()
                magSum += hypot(re, im)
                cnt++
            }
            val rawMag = if (cnt > 0) magSum / cnt else 0f
            // Tilt boost so mids & highs react dramatically alongside bass
            val tiltBoost = 1.0f + frac * 3.1f
            val weighted = rawMag * tiltBoost
            if (weighted > frameMax) frameMax = weighted
            nextTargets[i] = weighted
        }

        // Smooth AGC peak tracker (fast rise on drops, gentle fall)
        runningPeak = if (frameMax > runningPeak) {
            runningPeak + (frameMax - runningPeak) * 0.45f
        } else {
            (runningPeak * 0.985f).coerceAtLeast(18f)
        }
        val denom = runningPeak.coerceAtLeast(16f)

        for (i in 0 until BAR_COUNT) {
            val linear = (nextTargets[i] / denom).coerceIn(0f, 1.25f)
            // Soft noise gate + punchy contrast curve so peaks jump strongly & troughs drop cleanly
            val gated = if (linear < 0.08f) 0f else (linear - 0.08f) / 0.92f
            val curved = gated.coerceIn(0f, 1f).pow(0.72f).coerceIn(0.05f, 1f)
            val prev = prevSmoothed[i]
            val smooth = if (curved > prev) {
                prev + (curved - prev) * 0.80f
            } else {
                prev + (curved - prev) * 0.28f
            }
            prevSmoothed[i] = smooth
            nextTargets[i] = smooth
        }

        latestTargets = nextTargets
    }

    private fun releaseVisualizer() {
        runCatching {
            visualizer?.enabled = false
            visualizer?.release()
        }
        visualizer = null
        _isLive.value = false
    }

    fun release() {
        captureRequested = false
        releaseVisualizer()
        audioSessionId = 0
    }

    companion object {
        const val BAR_COUNT = 48
        private const val TAG = "AudioVisualizerManager"
    }
}
