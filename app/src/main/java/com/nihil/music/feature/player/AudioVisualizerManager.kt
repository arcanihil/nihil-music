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
    private var scratchTargets = FloatArray(BAR_COUNT) { 0.06f }
    private var rawMagsBuffer = FloatArray(0)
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
        var viz: Visualizer? = null
        runCatching {
            val sizeRange = Visualizer.getCaptureSizeRange()
            val targetSize = 256.coerceIn(sizeRange[0], sizeRange[1])
            viz = Visualizer(audioSessionId).apply {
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
            runCatching { viz?.release() }
            Log.w(TAG, "Visualizer init failed for session $audioSessionId", err)
            _isLive.value = false
        }
    }

    private fun processFft(fft: ByteArray) {
        val bins = fft.size / 2
        if (bins < 4) return

        val nextTargets = scratchTargets
        var frameMax = 0f

        // Map across ONLY the audible musical spectrum (~60 Hz - 9 kHz) so no bars sit dead in ultrasonic range
        val usableBins = (bins * 0.48f).toInt().coerceIn(8, bins - 1)
        if (rawMagsBuffer.size < usableBins) {
            rawMagsBuffer = FloatArray(usableBins)
        }
        val rawMags = rawMagsBuffer
        for (b in 1 until usableBins) {
            val re = fft[2 * b].toFloat()
            val im = fft[2 * b + 1].toFloat()
            rawMags[b] = hypot(re, im)
        }

        // Compute weighted raw magnitudes with automatic gain control so quiet & loud songs both pop
        for (i in 0 until BAR_COUNT) {
            val frac = i.toFloat() / (BAR_COUNT - 1).coerceAtLeast(1)
            val fPos = 1f + frac * (usableBins - 2).coerceAtLeast(1)
            val b0 = fPos.toInt().coerceIn(1, usableBins - 1)
            val b1 = (b0 + 1).coerceIn(1, usableBins - 1)
            val t = fPos - b0
            // Linear interpolation between adjacent FFT bins prevents blocky flat steps
            val rawMag = rawMags[b0] * (1f - t) + rawMags[b1] * t
            // Stronger tilt boost so mids & highs on the sides stay lively and match bass peaks
            val tiltBoost = 1.0f + frac * 3.0f
            val weighted = rawMag * tiltBoost
            if (weighted > frameMax) frameMax = weighted
            nextTargets[i] = weighted
        }

        // Smooth AGC peak tracker (fast rise on drops, gentle fall)
        runningPeak = if (frameMax > runningPeak) {
            runningPeak + (frameMax - runningPeak) * 0.48f
        } else {
            (runningPeak * 0.985f).coerceAtLeast(16f)
        }
        val denom = runningPeak.coerceAtLeast(14f)

        for (i in 0 until BAR_COUNT) {
            val linear = (nextTargets[i] / denom).coerceIn(0f, 1.35f)
            // Soft noise gate + punchy contrast curve so peaks jump strongly & sides stay vibrant
            val gated = if (linear < 0.04f) 0f else (linear - 0.04f) / 0.96f
            val curved = gated.coerceIn(0f, 1f).pow(0.62f).coerceIn(0.12f, 1f)
            val prev = prevSmoothed[i]
            val smooth = if (curved > prev) {
                prev + (curved - prev) * 0.82f
            } else {
                prev + (curved - prev) * 0.30f
            }
            prevSmoothed[i] = smooth
            nextTargets[i] = smooth
        }

        val prev = latestTargets
        latestTargets = nextTargets
        scratchTargets = prev
    }

    private fun releaseVisualizer() {
        val v = visualizer
        visualizer = null
        _isLive.value = false
        if (v != null) {
            runCatching { v.enabled = false }
            runCatching { v.release() }
        }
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
