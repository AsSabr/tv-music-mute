package com.tvmusicmute.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Low-latency real-time STFT overlap-add vocal isolator / music suppressor (Mode 2).
 *
 * Principle:
 * - Splits stereo signal into Mid (L+R)/2 and Side (L-R)/2.
 * - Dialogue in TV/YouTube/movies is almost always centered (Mid), whereas background music
 *   has strong wide stereo components (Side) plus sub-bass/cymbal tails.
 * - Applies per-bin Mid/Side Wiener mask, speech-band weighting, and music-probability gating.
 * - Runs completely on-device with preallocated float buffers and ~21ms window latency.
 */
class VocalIsolatorDsp(sampleRate: Int) {
    private val fftSize = 1024
    private val hopSize = fftSize / 2
    private val fft = ComplexFft(fftSize)
    private val binHz = sampleRate.toFloat() / fftSize

    private val window = FloatArray(fftSize) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / (fftSize - 1))).toFloat()
    }

    // Ring buffers for overlap-add processing
    private val inMid = FloatArray(fftSize)
    private val inSide = FloatArray(fftSize)
    private val outAccum = FloatArray(fftSize)
    private var hopFill = 0

    // Working FFT arrays (no allocations in hot loop)
    private val midRe = FloatArray(fftSize)
    private val midIm = FloatArray(fftSize)
    private val sideRe = FloatArray(fftSize)
    private val sideIm = FloatArray(fftSize)

    // Smoothed per-bin mask to prevent watery musical noise
    private val prevGain = FloatArray(fftSize / 2 + 1) { 1f }

    // Speech band emphasis multipliers per bin
    private val bandWeight = FloatArray(fftSize / 2 + 1) { b ->
        val f = b * binHz
        when {
            f < 85f -> 0.05f
            f < 140f -> 0.05f + 0.95f * ((f - 85f) / 55f)
            f <= 3800f -> 1.0f
            f <= 6200f -> 1.0f - 0.55f * ((f - 3800f) / 2400f)
            else -> 0.25f
        }
    }

    fun reset() {
        inMid.fill(0f)
        inSide.fill(0f)
        outAccum.fill(0f)
        hopFill = 0
        prevGain.fill(1f)
    }

    /**
     * Processes stereo interleaved PCM16 input and returns isolated stereo PCM16 output
     * of the same frame count.
     */
    fun processStereoPcm16(
        input: ShortArray,
        frames: Int,
        strength: Float,
        musicProbability: Float,
        speechProbability: Float
    ): ShortArray {
        val output = ShortArray(frames * 2)
        val clampedStrength = strength.coerceIn(0.25f, 1.0f)

        // Deepen suppression when music is detected without strong speech
        val musicFactor = when {
            musicProbability > 0.65f && speechProbability < 0.35f -> 1.0f
            musicProbability > 0.45f -> 0.80f
            else -> 0.45f
        }
        val effectiveStrength = (clampedStrength * musicFactor).coerceIn(0.2f, 1.0f)

        var outIdx = 0
        for (f in 0 until frames) {
            val idx = f * 2
            val l = input[idx] * (1f / 32768f)
            val r = input[idx + 1] * (1f / 32768f)
            val mid = 0.5f * (l + r)
            val side = 0.5f * (l - r)

            val pos = hopSize + hopFill
            inMid[pos] = mid
            inSide[pos] = side

            val sampleOut = outAccum[hopFill]
            // Clean +6dB makeup gain with gentle soft limiter so isolated speech stays clearly audible
            val limited = tanh((sampleOut * 2.1f).toDouble()).toFloat()
            val pcmSample = (limited.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            output[outIdx++] = pcmSample
            output[outIdx++] = pcmSample

            hopFill++
            if (hopFill == hopSize) {
                processHop(effectiveStrength, musicProbability, speechProbability)
                // Shift input buffers left by hopSize
                System.arraycopy(inMid, hopSize, inMid, 0, hopSize)
                System.arraycopy(inSide, hopSize, inSide, 0, hopSize)
                hopFill = 0
            }
        }
        return output
    }

    private fun processHop(
        strength: Float,
        musicProbability: Float,
        speechProbability: Float
    ) {
        for (i in 0 until fftSize) {
            val w = window[i]
            midRe[i] = inMid[i] * w
            midIm[i] = 0f
            sideRe[i] = inSide[i] * w
            sideIm[i] = 0f
        }

        fft.fft(midRe, midIm, inverse = false)
        fft.fft(sideRe, sideIm, inverse = false)

        val half = fftSize / 2
        // Suppression floor: if pure music without speech, allow near-silence
        val pureMusicSuppression = if (musicProbability > 0.60f && speechProbability < 0.30f) {
            0.08f + (1f - strength) * 0.25f
        } else {
            1.0f
        }

        val sidePenalty = 1.6f + strength * 4.4f
        val minGain = 0.04f

        for (b in 0..half) {
            val mMag = sqrt(midRe[b] * midRe[b] + midIm[b] * midIm[b])
            val sMag = sqrt(sideRe[b] * sideRe[b] + sideIm[b] * sideIm[b])

            // Center-channel Wiener ratio: strong wide stereo content -> suppressed
            val ratio = (sMag * sidePenalty) / (mMag + 1e-6f)
            val centerGain = (1f / (1f + ratio * ratio)).coerceIn(minGain, 1f)

            // Blend band weighting with isolation strength
            val bw = 1f - strength * (1f - bandWeight[b])
            val rawGain = (centerGain * bw * pureMusicSuppression).coerceIn(minGain, 1f)

            // Smooth gain transitions across frames
            val smoothed = prevGain[b] * 0.55f + rawGain * 0.45f
            prevGain[b] = smoothed

            midRe[b] *= smoothed
            midIm[b] *= smoothed

            // Mirror conjugate symmetry for real IFFT
            if (b in 1 until half) {
                val mirror = fftSize - b
                midRe[mirror] *= smoothed
                midIm[mirror] *= smoothed
            }
        }

        fft.fft(midRe, midIm, inverse = true)

        // Shift overlap-add tail and add new windowed hop (COLA normalized for Hann 50%)
        System.arraycopy(outAccum, hopSize, outAccum, 0, hopSize)
        outAccum.fill(0f, hopSize, fftSize)

        for (i in 0 until fftSize) {
            outAccum[i] += midRe[i] * window[i] * 0.92f
        }
    }
}
