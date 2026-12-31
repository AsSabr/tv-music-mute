package com.tvmusicmute.app.audio

import android.media.audiofx.DynamicsProcessing
import android.util.Log
import kotlin.math.abs

/**
 * Path A: Real-time global multiband EQ + optional MBC (DynamicsProcessing on audio session 0).
 *
 * Confirmed working on Android TV 14 with zero latency and zero STREAM_MUSIC muting!
 * - Cuts sub-bass / kick / bassline / upper-synths / cymbals aggressively when music plays.
 * - Boosts human speech intelligibility bands (950..3200 Hz) so dialogue cuts through music.
 * - Tries 10-band Pre-EQ + 4-band MBC + Limiter first, falling back to 10-band Pre-EQ + Limiter
 *   if a device HAL rejects MBC.
 */
class GlobalEqSuppressor {
    private var dp: DynamicsProcessing? = null
    private var available: Boolean = false
    private var hasMbc: Boolean = false
    private var statusMessage: String = "EQ: выкл"
    private var lastAppliedKey: Int = -1

    // 10-band cutoff frequencies (Hz) tuned for music suppression & speech clarity
    private val cutoffs = floatArrayOf(
        65f, 125f, 240f, 480f, 950f, 1900f, 3200f, 5000f, 8500f, 18000f
    )

    // 4 MBC band cutoffs: sub/bass, low-mid, speech-core, highs/cymbals
    private val mbcCutoffs = floatArrayOf(220f, 700f, 3400f, 18000f)

    fun isActive(): Boolean = available && dp != null

    fun getStatus(): String = statusMessage

    fun start(): Boolean {
        if (dp != null) return available
        // First try full 10-band Pre-EQ + 4-band MBC + Limiter
        if (tryAttach(useMbc = true)) return true
        // Fallback: 10-band Pre-EQ + Limiter
        return tryAttach(useMbc = false)
    }

    private fun tryAttach(useMbc: Boolean): Boolean {
        return try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true,  // preEqInUse
                cutoffs.size,
                useMbc,
                if (useMbc) mbcCutoffs.size else 0,
                false, // postEqInUse
                0,
                true   // limiterInUse
            ).build()

            val effect = DynamicsProcessing(0, 0, config)
            effect.enabled = true
            // Configure gentle safety limiter so voice boosts never clip TV speakers
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                2.0f,   // attackTime ms
                60.0f,  // releaseTime ms
                4.0f,   // ratio
                -2.0f,  // threshold dB
                0.0f    // postGain dB
            )
            effect.setLimiterAllChannelsTo(limiter)

            dp = effect
            available = true
            hasMbc = useMbc
            lastAppliedKey = -1
            statusMessage = if (useMbc) "EQ: 10-пол+MBC" else "EQ: 10-пол"
            Log.i(TAG, "DynamicsProcessing attached to session 0 (mbc=$useMbc)")
            true
        } catch (e: Throwable) {
            dp = null
            available = false
            hasMbc = false
            val reason = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: "")
            statusMessage = "EQ: недоступен ($reason)"
            Log.w(TAG, "Session-0 DynamicsProcessing (mbc=$useMbc) unavailable: $reason")
            false
        }
    }

    /**
     * Smoothly updates EQ & optional MBC gains based on [musicIntensity] (0f..1f),
     * [strength] (0.3f..1.0f), and whether [boostSpeech] is active (speech over music).
     */
    fun apply(musicIntensity: Float, strength: Float, boostSpeech: Boolean = false) {
        val effect = dp ?: return
        if (!available) return

        val intensity = musicIntensity.coerceIn(0f, 1f)
        val str = strength.coerceIn(0.3f, 1.0f)
        val effective = (intensity * str).coerceIn(0f, 1f)

        val key = (effective * 25f).toInt() * 2 + if (boostSpeech) 1 else 0
        if (key == lastAppliedKey) return
        lastAppliedKey = key

        val speechBoost = if (boostSpeech) 1.0f else 0.35f

        // Deeper music cuts when carving around speech or suppressing pure music
        val gains = floatArrayOf(
            -24f * effective,                       // 0..65 Hz     (sub-bass / kick)
            -22f * effective,                       // 65..125 Hz   (bass punch)
            -16f * effective,                       // 125..240 Hz  (bassline / warm chords)
            -6f * effective,                        // 240..480 Hz  (music lower-mid)
            +2.5f * effective * speechBoost,        // 480..950 Hz  (vowel fundamentals)
            +6.5f * effective * speechBoost,        // 950..1900 Hz (core speech clarity)
            +7.5f * effective * speechBoost,        // 1900..3200Hz (speech intelligibility)
            -8f * effective,                        // 3200..5000Hz (guitar/synth edge)
            -19f * effective,                       // 5000..8500Hz (bright music / hiss)
            -24f * effective                        // 8500+ Hz     (cymbals / hi-hat shimmer)
        )

        try {
            val preEq = DynamicsProcessing.Eq(true, true, cutoffs.size)
            for (i in cutoffs.indices) {
                preEq.setBand(i, DynamicsProcessing.EqBand(true, cutoffs[i], gains[i]))
            }
            effect.setPreEqAllChannelsTo(preEq)

            if (hasMbc) {
                val mbc = DynamicsProcessing.Mbc(true, true, mbcCutoffs.size)
                // MbcBand(enabled, cutoffHz, attackMs, releaseMs, ratio, thresholdDb, kneeDb, noiseGateDb, expanderRatio, preGainDb, postGainDb)
                // Band 0 (bass <220Hz): strong attenuation + heavy compression of sustained music
                mbc.setBand(0, DynamicsProcessing.MbcBand(
                    true, mbcCutoffs[0], 3f, 120f, 8f, -34f, 0f, -80f, 1f, -10f * effective, -6f * effective
                ))
                // Band 1 (low-mid 220..700Hz): moderate ducking of chords
                mbc.setBand(1, DynamicsProcessing.MbcBand(
                    true, mbcCutoffs[1], 5f, 110f, 4f, -30f, 0f, -80f, 1f, -6f * effective, -2f * effective
                ))
                // Band 2 (speech core 700..3400Hz): preserve dynamics & slight makeup lift
                mbc.setBand(2, DynamicsProcessing.MbcBand(
                    true, mbcCutoffs[2], 8f, 90f, 1.5f, -18f, 0f, -80f, 1f, -1f * effective, +3.0f * effective * speechBoost
                ))
                // Band 3 (highs >3400Hz): push back cymbals / bright background music
                mbc.setBand(3, DynamicsProcessing.MbcBand(
                    true, mbcCutoffs[3], 3f, 100f, 7f, -32f, 0f, -80f, 1f, -8f * effective, -5f * effective
                ))
                effect.setMbcAllChannelsTo(mbc)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to update DynamicsProcessing: ${e.message}")
            if (hasMbc) {
                // Retry without MBC if HAL rejected dynamic MBC updates
                stop()
                tryAttach(useMbc = false)
            } else {
                statusMessage = "EQ: ошибка обновления"
                stop()
            }
        }
    }

    fun resetFlat() {
        apply(0f, 1f, boostSpeech = false)
    }

    fun stop() {
        val effect = dp
        dp = null
        available = false
        hasMbc = false
        lastAppliedKey = -1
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
        if (statusMessage.startsWith("EQ: 10-")) {
            statusMessage = "EQ: выкл"
        }
    }

    companion object {
        private const val TAG = "GlobalEqSuppressor"
    }
}
