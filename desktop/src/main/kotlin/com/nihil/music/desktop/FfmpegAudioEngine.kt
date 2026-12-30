package com.nihil.music.desktop

import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Universal desktop audio engine backed by ffmpeg -> PCM -> javax.sound.sampled.SourceDataLine.
 * Supports MP3, M4A, AAC, FLAC, WAV, OGG, Opus, WebM with:
 * - Frame-accurate seeking via `-ss`
 * - Smooth playback speed (`atempo`)
 * - Real-time 5-band Biquad peaking EQ + low-shelf bass boost + optional soft headroom
 * - Zero-permission live 48-bar Cooley-Tukey FFT visualizer
 */
class FfmpegAudioEngine(
    private val onPositionMs: (Long) -> Unit,
    private val onTrackEnded: () -> Unit,
    private val onError: (String) -> Unit,
) {
    private val sampleRate = 44100
    private val channels = 2
    private val bytesPerFrame = 4 // 16-bit * 2 channels
    private val audioFormat = AudioFormat(sampleRate.toFloat(), 16, channels, true, false)

    @Volatile private var volume: Float = 0.85f
    @Volatile private var speed: Float = 1.0f
    @Volatile private var eqSettings: EqSettings = EqSettings()

    @Volatile private var currentPath: String? = null
    @Volatile private var basePositionMs: Long = 0L
    @Volatile private var isPlayingFlag: Boolean = false
    @Volatile private var isPausedFlag: Boolean = false
    @Volatile private var activeProcess: Process? = null
    @Volatile private var activeLine: SourceDataLine? = null
    private val generation = AtomicLong(0L)
    private val stopping = AtomicBoolean(false)

    // 5-band peaking EQ + bass shelf (L & R channels)
    private val filterLock = Any()
    private val filtersL = Array(6) { Biquad() }
    private val filtersR = Array(6) { Biquad() }
    private val eqFreqs = doubleArrayOf(60.0, 230.0, 910.0, 3600.0, 14000.0)

    // Live FFT ring buffer (1024 mono samples)
    private val fftSize = 1024
    private val fftRing = FloatArray(fftSize)
    private var fftWriteIdx = 0
    private val fftLock = Any()
    private val hannWindow = FloatArray(fftSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
    }
    private val bars = FloatArray(BAR_COUNT) { 0.06f }
    private val fftReal = DoubleArray(fftSize)
    private val fftImag = DoubleArray(fftSize)

    init {
        rebuildFilters()
    }

    val ffmpegBinary: String by lazy { locateBinary("ffmpeg.exe", "ffmpeg") }
    val ffprobeBinary: String by lazy { locateBinary("ffprobe.exe", "ffprobe") }

    fun isFfmpegAvailable(): Boolean {
        val f = File(ffmpegBinary)
        if (f.exists()) return true
        return runCatching {
            val p = ProcessBuilder(ffmpegBinary, "-version").redirectErrorStream(true).start()
            p.waitFor() == 0
        }.getOrDefault(false)
    }

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
    }

    fun setEq(eq: EqSettings) {
        eqSettings = eq
        rebuildFilters()
    }

    fun setSpeed(newSpeed: Float, currentPosMs: Long) {
        val clamped = newSpeed.coerceIn(0.5f, 2.0f)
        if (clamped == speed) return
        speed = clamped
        val path = currentPath ?: return
        if (isPlayingFlag || isPausedFlag) {
            startPlaybackInternal(path, currentPosMs, startPaused = isPausedFlag)
        }
    }

    fun play(filePath: String, startPositionMs: Long = 0L, startPaused: Boolean = false) {
        currentPath = filePath
        basePositionMs = startPositionMs.coerceAtLeast(0L)
        startPlaybackInternal(filePath, basePositionMs, startPaused)
    }

    fun pause() {
        isPausedFlag = true
        isPlayingFlag = false
        runCatching { activeLine?.stop() }
        synchronized(fftLock) {
            bars.fill(0.06f)
        }
    }

    fun resume() {
        if (!isPausedFlag && isPlayingFlag) return
        if (activeLine != null && activeProcess != null) {
            isPausedFlag = false
            isPlayingFlag = true
            runCatching { activeLine?.start() }
        } else {
            val path = currentPath ?: return
            startPlaybackInternal(path, basePositionMs, startPaused = false)
        }
    }

    fun seekTo(positionMs: Long) {
        val path = currentPath ?: return
        val safe = positionMs.coerceAtLeast(0L)
        basePositionMs = safe
        startPlaybackInternal(path, safe, startPaused = isPausedFlag && !isPlayingFlag)
    }

    fun stop() {
        generation.incrementAndGet()
        isPlayingFlag = false
        isPausedFlag = false
        killCurrent()
        synchronized(fftLock) {
            fftRing.fill(0f)
            bars.fill(0.06f)
        }
    }

    fun copyBarsInto(out: FloatArray) {
        val n = minOf(out.size, BAR_COUNT)
        synchronized(fftLock) {
            System.arraycopy(bars, 0, out, 0, n)
        }
    }

    private fun startPlaybackInternal(filePath: String, startPosMs: Long, startPaused: Boolean) {
        val gen = generation.incrementAndGet()
        killCurrent()
        basePositionMs = startPosMs
        isPausedFlag = startPaused
        isPlayingFlag = !startPaused

        if (!File(filePath).exists()) {
            isPlayingFlag = false
            onError("Файл не найден: ${File(filePath).name}")
            return
        }

        if (startPaused) {
            // Don't spawn ffmpeg until user actually hits Play
            return
        }

        thread(name = "nihil-audio-$gen", isDaemon = true) {
            var proc: Process? = null
            var line: SourceDataLine? = null
            try {
                val cmd = buildList {
                    add(ffmpegBinary)
                    add("-v"); add("error")
                    if (startPosMs > 0L) {
                        add("-ss"); add(String.format(java.util.Locale.US, "%.3f", startPosMs / 1000.0))
                    }
                    add("-i"); add(filePath)
                    add("-vn")
                    if (speed != 1.0f) {
                        add("-filter:a"); add(buildAtempoFilter(speed))
                    }
                    add("-f"); add("s16le")
                    add("-ac"); add(channels.toString())
                    add("-ar"); add(sampleRate.toString())
                    add("-")
                }
                proc = ProcessBuilder(cmd)
                    .redirectErrorStream(false)
                    .start()
                if (generation.get() != gen) {
                    runCatching { proc.destroyForcibly() }
                    return@thread
                }
                activeProcess = proc

                // Drain stderr asynchronously so ffmpeg never blocks on a full OS pipe buffer
                val errReader = thread(name = "nihil-ffmpeg-err-$gen", isDaemon = true) {
                    runCatching {
                        proc.errorStream.bufferedReader(Charsets.UTF_8).use { reader ->
                            while (reader.readLine() != null) { /* drain */ }
                        }
                    }
                }

                val info = DataLine.Info(SourceDataLine::class.java, audioFormat)
                line = (AudioSystem.getLine(info) as SourceDataLine).apply {
                    open(audioFormat, 16384)
                    start()
                }
                if (generation.get() != gen) {
                    runCatching { line.stop() }
                    runCatching { line.close() }
                    runCatching { proc.destroyForcibly() }
                    return@thread
                }
                activeLine = line

                val input: InputStream = proc.inputStream
                val buf = ByteArray(4096)
                var framesWritten = 0L
                var lastEmit = 0L
                var reachedEof = false

                while (generation.get() == gen) {
                    if (isPausedFlag) {
                        Thread.sleep(25L)
                        continue
                    }
                    val read = input.read(buf)
                    if (read <= 0) {
                        reachedEof = true
                        break
                    }
                    val aligned = read - (read % bytesPerFrame)
                    if (aligned <= 0) continue

                    processPcmBuffer(buf, aligned)
                    line.write(buf, 0, aligned)

                    framesWritten += aligned / bytesPerFrame
                    val playedMs = ((framesWritten * 1000L) / sampleRate * speed).toLong()
                    val posMs = startPosMs + playedMs
                    basePositionMs = posMs

                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 120L) {
                        lastEmit = now
                        onPositionMs(posMs)
                    }
                }

                if (reachedEof && generation.get() == gen) {
                    runCatching { line.drain() }
                    isPlayingFlag = false
                    onTrackEnded()
                }
                runCatching { errReader.join(150L) }
            } catch (ex: Exception) {
                if (generation.get() == gen) {
                    isPlayingFlag = false
                    onError(ex.localizedMessage ?: "Ошибка воспроизведения")
                }
            } finally {
                runCatching { line?.stop() }
                runCatching { line?.close() }
                runCatching { proc?.destroyForcibly() }
                if (activeLine === line) activeLine = null
                if (activeProcess === proc) activeProcess = null
            }
        }
    }

    private fun killCurrent() {
        stopping.set(true)
        runCatching { activeLine?.stop() }
        runCatching { activeLine?.flush() }
        runCatching { activeLine?.close() }
        runCatching { activeProcess?.destroyForcibly() }
        activeLine = null
        activeProcess = null
        stopping.set(false)
    }

    private fun processPcmBuffer(buf: ByteArray, length: Int) {
        val eq = eqSettings
        val vol = volume.toDouble()
        val applyEq = eq.enabled
        val headroom = if (applyEq && eq.autoHeadroom) {
            val maxBoost = maxOf(
                eq.bandLevelsDb.maxOrNull() ?: 0f,
                eq.bassBoost * 6f,
            ).coerceAtLeast(0f)
            10.0.pow(-maxBoost / 20.0)
        } else 1.0
        val gain = vol * headroom

        synchronized(fftLock) {
            var i = 0
            while (i + 3 < length) {
                var left = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort() / 32768.0
                var right = ((buf[i + 3].toInt() shl 8) or (buf[i + 2].toInt() and 0xFF)).toShort() / 32768.0

                if (applyEq) {
                    synchronized(filterLock) {
                        for (f in 0 until 6) {
                            left = filtersL[f].process(left)
                            right = filtersR[f].process(right)
                        }
                    }
                }

                val outL = (left * gain).coerceIn(-1.0, 1.0)
                val outR = (right * gain).coerceIn(-1.0, 1.0)

                // Push mono sample to FFT ring buffer under fftLock
                val mono = ((outL + outR) * 0.5).toFloat()
                fftRing[fftWriteIdx] = mono
                fftWriteIdx = (fftWriteIdx + 1) % fftSize

                val sL = (outL * 32767.0).toInt().coerceIn(-32768, 32767)
                val sR = (outR * 32767.0).toInt().coerceIn(-32768, 32767)
                buf[i] = (sL and 0xFF).toByte()
                buf[i + 1] = ((sL shr 8) and 0xFF).toByte()
                buf[i + 2] = (sR and 0xFF).toByte()
                buf[i + 3] = ((sR shr 8) and 0xFF).toByte()
                i += 4
            }
        }

        computeFftBars()
    }

    private fun computeFftBars() {
        val binHz = sampleRate.toDouble() / fftSize
        val minFreq = 60.0
        val maxFreq = 9000.0
        val logMin = ln(minFreq)
        val logMax = ln(maxFreq)

        synchronized(fftLock) {
            for (i in 0 until fftSize) {
                val idx = (fftWriteIdx + i) % fftSize
                fftReal[i] = (fftRing[idx] * hannWindow[i]).toDouble()
                fftImag[i] = 0.0
            }
            fft(fftReal, fftImag)

            for (b in 0 until BAR_COUNT) {
                val f0 = kotlin.math.exp(logMin + (logMax - logMin) * b / BAR_COUNT)
                val f1 = kotlin.math.exp(logMin + (logMax - logMin) * (b + 1) / BAR_COUNT)
                val k0 = (f0 / binHz).toInt().coerceIn(1, fftSize / 2 - 1)
                val k1 = (f1 / binHz).toInt().coerceIn(k0, fftSize / 2 - 1)
                var maxMag = 0.0
                for (k in k0..k1) {
                    val mag = sqrt(fftReal[k] * fftReal[k] + fftImag[k] * fftImag[k]) / (fftSize * 0.25)
                    if (mag > maxMag) maxMag = mag
                }
                val tilt = 1.0 + (b.toDouble() / BAR_COUNT) * 2.2
                val normalized = (maxMag * tilt).pow(0.62).toFloat().coerceIn(0.06f, 1.0f)
                val cur = bars[b]
                val alpha = if (normalized > cur) 0.55f else 0.22f
                bars[b] = cur + (normalized - cur) * alpha
            }
        }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wlenRe = cos(ang)
            val wlenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len / 2
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = wRe * wlenRe - wIm * wlenIm
                    wIm = wRe * wlenIm + wIm * wlenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun rebuildFilters() {
        val eq = eqSettings
        synchronized(filterLock) {
            for (i in 0 until 5) {
                val gainDb = eq.bandLevelsDb.getOrElse(i) { 0f }.coerceIn(-10f, 10f).toDouble()
                filtersL[i].setPeaking(sampleRate.toDouble(), eqFreqs[i], 1.15, gainDb)
                filtersR[i].setPeaking(sampleRate.toDouble(), eqFreqs[i], 1.15, gainDb)
            }
            val bassDb = (eq.bassBoost.coerceIn(0f, 1f) * 7.5).toDouble()
            filtersL[5].setLowShelf(sampleRate.toDouble(), 110.0, 0.8, bassDb)
            filtersR[5].setLowShelf(sampleRate.toDouble(), 110.0, 0.8, bassDb)
        }
    }

    private fun buildAtempoFilter(spd: Float): String {
        val s = spd.coerceIn(0.5f, 2.0f)
        return String.format(java.util.Locale.US, "atempo=%.3f", s)
    }

    private fun locateBinary(winName: String, unixName: String): String {
        val name = if (System.getProperty("os.name").lowercase().contains("win")) winName else unixName
        val appDir = File(System.getProperty("user.dir"))
        val jarDir = runCatching {
            File(FfmpegAudioEngine::class.java.protectionDomain.codeSource.location.toURI()).parentFile
        }.getOrNull()
        val appData = System.getenv("APPDATA")?.let { File(it, "NihilMusic/bin/$name") }
        val candidates = listOfNotNull(
            jarDir?.let { File(it, "bin/$name") },
            jarDir?.parentFile?.let { File(it, "bin/$name") },
            File(appDir, "bin/$name"),
            File(appDir, "app/bin/$name"),
            File(appDir, "desktop/tools/bin/$name"),
            File(appDir, "../bin/$name"),
            appData,
            File("C:/Users/Arcanihil/Desktop/Nihil_music/desktop/tools/bin/$name"),
        )
        return candidates.firstOrNull { it.exists() && it.isFile }?.absolutePath ?: name
    }

    private class Biquad {
        private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0
        private var a1 = 0.0; private var a2 = 0.0
        private var x1 = 0.0; private var x2 = 0.0
        private var y1 = 0.0; private var y2 = 0.0

        fun setPeaking(fs: Double, f0: Double, q: Double, gainDb: Double) {
            if (kotlin.math.abs(gainDb) < 0.05) {
                b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
                return
            }
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * f0 / fs
            val alpha = sin(w0) / (2.0 * q)
            val cw = cos(w0)
            val a0 = 1.0 + alpha / a
            b0 = (1.0 + alpha * a) / a0
            b1 = (-2.0 * cw) / a0
            b2 = (1.0 - alpha * a) / a0
            a1 = (-2.0 * cw) / a0
            a2 = (1.0 - alpha / a) / a0
        }

        fun setLowShelf(fs: Double, f0: Double, q: Double, gainDb: Double) {
            if (kotlin.math.abs(gainDb) < 0.05) {
                b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
                return
            }
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * f0 / fs
            val alpha = sin(w0) / (2.0 * q)
            val cw = cos(w0)
            val sqrtA = sqrt(a)
            val twoSqrtAAlpha = 2.0 * sqrtA * alpha
            val a0 = (a + 1.0) + (a - 1.0) * cw + twoSqrtAAlpha
            b0 = (a * ((a + 1.0) - (a - 1.0) * cw + twoSqrtAAlpha)) / a0
            b1 = (2.0 * a * ((a - 1.0) - (a + 1.0) * cw)) / a0
            b2 = (a * ((a + 1.0) - (a - 1.0) * cw - twoSqrtAAlpha)) / a0
            a1 = (-2.0 * ((a - 1.0) + (a + 1.0) * cw)) / a0
            a2 = ((a + 1.0) + (a - 1.0) * cw - twoSqrtAAlpha) / a0
        }

        fun process(x: Double): Double {
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x
            y2 = y1; y1 = y
            return y
        }
    }

    companion object {
        const val BAR_COUNT = 48
    }
}
