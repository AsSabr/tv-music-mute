package com.tvmusicmute.app.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class ClassificationResult(
    val musicProbability: Float,
    val speechProbability: Float,
    val sfxProbability: Float,
    val rmsDb: Float,
    val stereoWidth: Float,
    val peakAbs: Int,
    val isSilent: Boolean
)

/**
 * Lightweight real-time music / speech / SFX analyzer optimized for Android TV CPUs.
 * Uses spectral energy bands, harmonic peak concentration, spectral flatness, flux,
 * stereo side/mid width, and syllabic envelope modulation.
 */
class MusicSpeechClassifier(sampleRate: Int) {
    private val fftSize = 512
    private val fft = ComplexFft(fftSize)
    private val window = FloatArray(fftSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat()
    }

    private val real = FloatArray(fftSize)
    private val imag = FloatArray(fftSize)
    private val mag = FloatArray(fftSize / 2)
    private val prevMag = FloatArray(fftSize / 2)
    private var hasPrevMag = false

    // Decimate 48k/44.1k -> ~16k/14.7k for crisp 31Hz/bin resolution across 0..8kHz
    private val decimation = if (sampleRate >= 40000) 3 else 1
    private val effectiveRate = sampleRate.toFloat() / decimation
    private val binHz = effectiveRate / fftSize

    private val envHistory = FloatArray(28)
    private var envIdx = 0
    private var envCount = 0

    private var smoothedMusic = 0f
    private var smoothedSpeech = 0f
    private var smoothedSfx = 0f
    private var smoothedDb = -60f

    fun reset() {
        prevMag.fill(0f)
        hasPrevMag = false
        envHistory.fill(0f)
        envIdx = 0
        envCount = 0
        smoothedMusic = 0f
        smoothedSpeech = 0f
        smoothedSfx = 0f
        smoothedDb = -60f
    }

    fun analyzeStereoPcm16(pcm: ShortArray, frames: Int): ClassificationResult {
        if (frames <= 0) {
            return ClassificationResult(0f, 0f, 0f, -60f, 0f, 0, true)
        }

        // Compute RMS and stereo width over whole chunk
        var midSqSum = 0.0
        var sideSqSum = 0.0
        var peakAbs = 0
        var i = 0
        val totalSamples = min(pcm.size, frames * 2)
        while (i + 1 < totalSamples) {
            val l = pcm[i].toInt()
            val r = pcm[i + 1].toInt()
            val absL = abs(l)
            val absR = abs(r)
            if (absL > peakAbs) peakAbs = absL
            if (absR > peakAbs) peakAbs = absR
            val mid = (l + r) * 0.5
            val side = (l - r) * 0.5
            midSqSum += mid * mid
            sideSqSum += side * side
            i += 2
        }

        val midRms = sqrt(midSqSum / frames) / 32768.0
        val sideRms = sqrt(sideSqSum / frames) / 32768.0
        val totalRms = sqrt(0.5 * (midRms * midRms + sideRms * sideRms))
        val rmsDb = (20.0 * log10(totalRms + 1e-7)).toFloat().coerceIn(-70f, 0f)
        smoothedDb = 0.72f * smoothedDb + 0.28f * rmsDb

        val stereoWidth = ((sideRms / (midRms + 1e-5))).toFloat().coerceIn(0f, 2f)

        // Silence gate (calibrated low enough for quiet YouTube/TV dialogue)
        if (totalRms < 0.0010 || peakAbs < 32) {
            smoothedMusic *= 0.80f
            smoothedSpeech *= 0.75f
            smoothedSfx *= 0.75f
            return ClassificationResult(
                musicProbability = smoothedMusic,
                speechProbability = smoothedSpeech,
                sfxProbability = smoothedSfx,
                rmsDb = smoothedDb,
                stereoWidth = stereoWidth,
                peakAbs = peakAbs,
                isSilent = true
            )
        }

        // Fill decimated FFT buffer from end (or center) of chunk
        real.fill(0f)
        imag.fill(0f)
        val usableDecimated = frames / decimation
        val count = min(fftSize, usableDecimated)
        val startFrame = max(0, (frames - count * decimation) / 2)
        for (k in 0 until count) {
            val base = (startFrame + k * decimation) * 2
            if (base + 1 < totalSamples) {
                val m = (pcm[base] + pcm[base + 1]) * (0.5f / 32768f)
                real[k] = m * window[k]
            }
        }

        fft.fft(real, imag, inverse = false)

        val half = fftSize / 2
        var totalEnergy = 1e-9
        var bassEnergy = 0.0       // 40..180 Hz
        var vocalEnergy = 0.0      // 300..3400 Hz
        var midHighEnergy = 0.0    // 3400..6500 Hz
        var tonalPeakEnergy = 0.0
        var logMagSum = 0.0
        var magSum = 0.0
        var flatCount = 0
        var fluxSum = 0.0

        for (b in 1 until half) {
            val m = sqrt(real[b] * real[b] + imag[b] * imag[b])
            mag[b] = m
            val e = (m * m).toDouble()
            val freq = b * binHz
            totalEnergy += e

            if (freq in 40f..180f) bassEnergy += e
            if (freq in 300f..3400f) vocalEnergy += e
            if (freq in 3400f..6500f) midHighEnergy += e

            if (freq in 80f..7000f) {
                logMagSum += ln(m.toDouble() + 1e-7)
                magSum += m.toDouble() + 1e-7
                flatCount++
            }

            if (hasPrevMag) {
                val diff = m - prevMag[b]
                if (diff > 0f) fluxSum += diff.toDouble()
            }
            prevMag[b] = m
        }
        hasPrevMag = true

        // Local tonal peak prominence (volume-invariant relative to chunk average magnitude)
        val avgMagThreshold = (if (flatCount > 0) (magSum / flatCount).toFloat() else 0f) * 0.65f
        for (b in 3 until half - 3) {
            val freq = b * binHz
            if (freq in 120f..5500f) {
                val m = mag[b]
                val avgNeighbors = (mag[b - 2] + mag[b - 1] + mag[b + 1] + mag[b + 2]) * 0.25f
                if (m > avgNeighbors * 1.65f && m > avgMagThreshold) {
                    tonalPeakEnergy += (m * m).toDouble()
                }
            }
        }

        val bassRatio = (bassEnergy / totalEnergy).toFloat().coerceIn(0f, 1f)
        val vocalRatio = (vocalEnergy / totalEnergy).toFloat().coerceIn(0f, 1f)
        val highRatio = (midHighEnergy / totalEnergy).toFloat().coerceIn(0f, 1f)
        val tonalRatio = (tonalPeakEnergy / totalEnergy).toFloat().coerceIn(0f, 1f)
        val flatness = if (flatCount > 0) {
            (exp(logMagSum / flatCount) / (magSum / flatCount)).toFloat().coerceIn(0f, 1f)
        } else {
            0.5f
        }
        val normFlux = (fluxSum / (magSum + 1e-4)).toFloat().coerceIn(0f, 2f)

        // Rolling vocal envelope modulation (speech syllables fluctuate strongly)
        val vocalRms = sqrt(vocalEnergy).toFloat()
        envHistory[envIdx] = vocalRms
        envIdx = (envIdx + 1) % envHistory.size
        if (envCount < envHistory.size) envCount++

        var envMean = 0f
        for (k in 0 until envCount) envMean += envHistory[k]
        envMean /= max(1, envCount)
        var envVar = 0f
        for (k in 0 until envCount) {
            val d = envHistory[k] - envMean
            envVar += d * d
        }
        envVar /= max(1, envCount)
        val envModulation = (sqrt(envVar) / (envMean + 1e-4f)).coerceIn(0f, 2f)

        // Heuristic scoring calibrated for typical TV/YouTube/movie mixes (mono + stereo safe)
        val wideMusicScore = ((stereoWidth - 0.10f) / 0.42f).coerceIn(0f, 1f)
        val bassMusicScore = ((bassRatio - 0.10f) / 0.30f).coerceIn(0f, 1f)
        val tonalMusicScore = ((tonalRatio - 0.08f) / 0.36f).coerceIn(0f, 1f)
        val lowFlatnessScore = ((0.46f - flatness) / 0.34f).coerceIn(0f, 1f)
        val sustainedScore = ((0.72f - envModulation) / 0.52f).coerceIn(0f, 1f)
        val shimmerScore = ((highRatio - 0.06f) / 0.22f).coerceIn(0f, 1f)

        val rawMusic = if (stereoWidth < 0.12f) {
            // Mono / narrow-stereo fallback: don't punish lack of Side energy
            (0.32f * tonalMusicScore +
                0.26f * bassMusicScore +
                0.20f * lowFlatnessScore +
                0.14f * sustainedScore +
                0.08f * shimmerScore).coerceIn(0f, 1f)
        } else {
            (0.28f * wideMusicScore +
                0.24f * tonalMusicScore +
                0.18f * bassMusicScore +
                0.14f * lowFlatnessScore +
                0.10f * sustainedScore +
                0.06f * shimmerScore).coerceIn(0f, 1f)
        }

        val centeredScore = ((0.55f - stereoWidth) / 0.45f).coerceIn(0f, 1f)
        val vocalBandScore = ((vocalRatio - 0.18f) / 0.45f).coerceIn(0f, 1f)
        val syllableScore = ((envModulation - 0.16f) / 0.55f).coerceIn(0f, 1f)
        val vocalDominance = ((vocalRatio - bassRatio * 0.7f) / 0.42f).coerceIn(0f, 1f)

        val rawSpeech = (
            0.34f * vocalBandScore +
                0.24f * centeredScore +
                0.24f * syllableScore +
                0.18f * vocalDominance
            ).coerceIn(0f, 1f)

        val rawSfx = (
            0.50f * ((flatness - 0.32f) / 0.50f).coerceIn(0f, 1f) +
                0.35f * ((normFlux - 0.35f) / 0.90f).coerceIn(0f, 1f) +
                0.15f * highRatio
            ).coerceIn(0f, 1f)

        // Asymmetric smoothing: faster attack when music starts, gentler release
        val musicAlpha = if (rawMusic > smoothedMusic) 0.32f else 0.16f
        val speechAlpha = if (rawSpeech > smoothedSpeech) 0.38f else 0.20f
        smoothedMusic += musicAlpha * (rawMusic - smoothedMusic)
        smoothedSpeech += speechAlpha * (rawSpeech - smoothedSpeech)
        smoothedSfx += 0.25f * (rawSfx - smoothedSfx)

        return ClassificationResult(
            musicProbability = smoothedMusic.coerceIn(0f, 1f),
            speechProbability = smoothedSpeech.coerceIn(0f, 1f),
            sfxProbability = smoothedSfx.coerceIn(0f, 1f),
            rmsDb = smoothedDb,
            stereoWidth = stereoWidth,
            peakAbs = peakAbs,
            isSilent = false
        )
    }
}
