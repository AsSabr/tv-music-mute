package com.tvmusicmute.app.audio

import android.content.Context
import android.media.AudioManager
import android.util.Log
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Safely controls Android STREAM_MUSIC volume for smooth ducking/muting.
 *
 * Key TV-friendly behaviors:
 * - Remembers the user's original volume and restores it cleanly when suppression ends or stops.
 * - Transition-only writes: does NOT spam setStreamVolume() every 21 ms, so the TV remote works.
 * - Manual override detection: if the user presses Volume + / - on the remote while muted/ducked,
 *   respects their change immediately for 8 seconds instead of fighting the remote.
 */
class AudioVolumeController(context: Context) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val maxVolume: Int = max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    private var savedOriginalVolume: Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    private var lastAppliedVolume: Int = savedOriginalVolume
    private var lastTargetPercent: Int = -1
    private var isDuckedOrMuted: Boolean = false
    private var usedMuteFlag: Boolean = false
    private var manualOverrideUntilMs: Long = 0L

    fun isCurrentlySuppressed(): Boolean = isDuckedOrMuted

    fun isInManualOverride(): Boolean = System.currentTimeMillis() < manualOverrideUntilMs

    fun getMusicVolume(): Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    fun getMaxMusicVolume(): Int = maxVolume

    fun isVolumeFixed(): Boolean = audioManager.isVolumeFixed

    /**
     * Checks if the user adjusted TV volume manually with the remote.
     * Call once per audio chunk before applySuppression().
     */
    fun syncUserVolumeIfIdle() {
        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (!isDuckedOrMuted) {
            if (current > 0) {
                savedOriginalVolume = current
                lastAppliedVolume = current
            }
            return
        }

        // While suppressed, if actual volume differs from what WE last wrote,
        // the user pressed Volume + / - on the remote!
        if (current != lastAppliedVolume) {
            Log.i(TAG, "User changed volume manually: $lastAppliedVolume -> $current (pausing auto-mute 4s)")
            if (current > 0) {
                savedOriginalVolume = current
            }
            lastAppliedVolume = current
            lastTargetPercent = -1
            isDuckedOrMuted = false
            usedMuteFlag = false
            manualOverrideUntilMs = System.currentTimeMillis() + MANUAL_OVERRIDE_MS
        }
    }

    /**
     * Suppresses STREAM_MUSIC to [targetPercent] (0 = full mute, 10..60 = ducked %).
     * Skips redundant writes and respects active manual remote override.
     */
    fun applySuppression(targetPercent: Int, preferStreamZero: Boolean = false) {
        if (isInManualOverride()) {
            return
        }

        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (!isDuckedOrMuted) {
            if (current > 0) {
                savedOriginalVolume = current
            }
            isDuckedOrMuted = true
            lastTargetPercent = -1
        }

        val targetVol = if (targetPercent <= 0) {
            0
        } else {
            ((savedOriginalVolume * (targetPercent / 100f)).roundToInt()).coerceAtLeast(1)
        }

        // Only write on actual change (never spam every 21 ms!)
        if (targetPercent == lastTargetPercent && current == lastAppliedVolume) {
            return
        }
        lastTargetPercent = targetPercent

        if (targetVol == 0) {
            setStreamVolumeSafe(0, allowMuteFlag = !preferStreamZero)
        } else {
            if (usedMuteFlag) {
                unmuteFlagSafe()
            }
            setStreamVolumeSafe(targetVol, allowMuteFlag = false)
        }
    }

    /**
     * Restores STREAM_MUSIC back to the user's saved volume.
     */
    fun restore() {
        if (!isDuckedOrMuted && !usedMuteFlag) return
        if (usedMuteFlag) {
            unmuteFlagSafe()
        }
        if (savedOriginalVolume > 0 && !isInManualOverride()) {
            setStreamVolumeSafe(savedOriginalVolume, allowMuteFlag = false)
        }
        isDuckedOrMuted = false
        lastTargetPercent = -1
    }

    private fun setStreamVolumeSafe(volume: Int, allowMuteFlag: Boolean) {
        val clamped = volume.coerceIn(0, maxVolume)
        try {
            if (clamped == 0 && allowMuteFlag) {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_MUTE,
                    0
                )
                usedMuteFlag = true
                lastAppliedVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                return
            }
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            lastAppliedVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        } catch (se: SecurityException) {
            Log.w(TAG, "Cannot set volume to $clamped (DND policy): ${se.message}")
            if (clamped == 0) {
                try {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0)
                    lastAppliedVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                } catch (_: Exception) {
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Volume control error: ${e.message}")
        }
    }

    private fun unmuteFlagSafe() {
        try {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_UNMUTE,
                0
            )
        } catch (_: Exception) {
        } finally {
            usedMuteFlag = false
        }
    }

    companion object {
        private const val TAG = "AudioVolumeController"
        private const val MANUAL_OVERRIDE_MS = 4000L
    }
}
