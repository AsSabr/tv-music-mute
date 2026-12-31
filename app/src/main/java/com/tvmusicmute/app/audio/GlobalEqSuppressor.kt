package com.tvmusicmute.app.audio

import android.media.audiofx.DynamicsProcessing
import android.util.Log

/**
 * Path A: Experimental real-time global multiband EQ (DynamicsProcessing on audio session 0).
 *
 * When supported by the TV's audio HAL, modifies the mixed output in-place with ZERO delay
 * and WITHOUT muting STREAM_MUSIC:
 *   - Cuts sub-bass / kick / bassline / hi-hat music bands proportional to musicIntensity.
 *   - Gently boosts speech clarity bands (300..3400 Hz) so dialogue stands out over background music.
 *
 * Fails gracefully if the TV blocks session-0 effects; never affects Mode 1 volume control.
 */
class GlobalEqSuppressor {
    private var dp: DynamicsProcessing? = null
    private var available: Boolean = false
    private var statusMessage: String = "EQ: выкл"
    private var lastAppliedIntensity: Float = -1f

    // 6-band cutoff frequencies (Hz)
    private val cutoffs = floatArrayOf(120f, 260f, 950f, 3200f, 6200f, 20000f)

    fun isActive(): Boolean = available && dp != null

    fun getStatus(): String = statusMessage

    fun start(): Boolean {
        if (dp != null) return available
        return try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true,  // preEqInUse
                cutoffs.size,
                false, // mbcInUse
                0,
                false, // postEqInUse
                0,
                true   // limiterInUse (protect speakers when boosting speech band)
            ).build()

            val effect = DynamicsProcessing(0, 0, config)
            effect.enabled = true
            dp = effect
            available = true
            lastAppliedIntensity = -1f
            statusMessage = "EQ: активен (session 0)"
            Log.i(TAG, "DynamicsProcessing attached to session 0")
            true
        } catch (e: Throwable) {
            dp = null
            available = false
            val reason = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
            statusMessage = "EQ: недоступен ($reason)"
            Log.w(TAG, "Session-0 DynamicsProcessing unavailable: $reason")
            false
        }
    }

    /**
     * Smoothly updates EQ gains based on [musicIntensity] (0f = flat, 1f = full music suppression)
     * and [strength] (0.3f..1.0f).
     */
    fun apply(musicIntensity: Float, strength: Float) {
        val effect = dp ?: return
        if (!available) return

        val intensity = musicIntensity.coerceIn(0f, 1f)
        val str = strength.coerceIn(0.3f, 1.0f)
        val effective = (intensity * str).coerceIn(0f, 1f)

        // Skip redundant binder calls when gain change is tiny
        if (kotlin.math.abs(effective - lastAppliedIntensity) < 0.04f) {
            return
        }
        lastAppliedIntensity = effective

        // Gains (dB): cut bass/low-mid/high music, boost speech clarity slightly
        val gains = floatArrayOf(
            -16f * effective,  // 0..120 Hz   (kick / sub-bass)
            -11f * effective,  // 120..260 Hz (bassline / muddy chords)
            -4f * effective,   // 260..950 Hz (lower music body, keep male voice body)
            +3.5f * effective, // 950..3200 Hz (speech clarity / presence)
            -6f * effective,   // 3200..6200 Hz (guitar edge / upper melody)
            -13f * effective   // 6200+ Hz    (cymbals / hi-hat shimmer)
        )

        try {
            val preEq = DynamicsProcessing.Eq(true, true, cutoffs.size)
            for (i in cutoffs.indices) {
                preEq.setBand(i, DynamicsProcessing.EqBand(true, cutoffs[i], gains[i]))
            }
            effect.setPreEqAllChannelsTo(preEq)
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to update DynamicsProcessing bands: ${e.message}")
            statusMessage = "EQ: ошибка обновления"
            stop()
        }
    }

    fun resetFlat() {
        apply(0f, 1f)
    }

    fun stop() {
        val effect = dp
        dp = null
        available = false
        lastAppliedIntensity = -1f
        if (effect != null) {
            try {
                effect.enabled = false
            } catch (_: Throwable) {
            }
            try {
                effect.release()
            } catch (_: Throwable) {
            }
        }
        if (statusMessage.startsWith("EQ: активен")) {
            statusMessage = "EQ: выкл"
        }
    }

    companion object {
        private const val TAG = "GlobalEqSuppressor"
    }
}
