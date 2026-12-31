package com.tvmusicmute.app.audio

import android.content.Context
import android.media.AudioManager
import android.util.Log
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Safely controls Android STREAM_MUSIC volume for smooth ducking/muting.
 * Remembers the user's original volume and restores it whenever suppression stops
 * or the service is terminated.
 */
class AudioVolumeController(context: Context) {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val maxVolume: Int = max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    private var savedOriginalVolume: Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
    private var lastAppliedVolume: Int = savedOriginalVolume
    private var isDuckedOrMuted: Boolean = false
    private var usedMuteFlag: Boolean = false

    fun isCurrentlySuppressed(): Boolean = isDuckedOrMuted

    fun getMusicVolume(): Int = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    fun getMaxMusicVolume(): Int = maxVolume

    fun isVolumeFixed(): Boolean = audioManager.isVolumeFixed

    fun syncUserVolumeIfIdle() {
        if (!isDuckedOrMuted) {
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (current > 0) {
                savedOriginalVolume = current
                lastAppliedVolume = current
            }
        } else {
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            // User manually pressed Volume Up/Down while muted — adopt new base if louder
            if (current > lastAppliedVolume && current > savedOriginalVolume) {
                savedOriginalVolume = current
            }
        }
    }

    /**
     * Suppresses STREAM_MUSIC to [targetPercent] (0 = full mute, 10..50 = ducked %).
     * When [preferStreamZero] is true (Modes 2 & 3), prefers setStreamVolume(0) over ADJUST_MUTE
     * because ADJUST_MUTE can trigger global mute across Accessibility/Alarm streams on some Android TVs.
     */
    fun applySuppression(targetPercent: Int, preferStreamZero: Boolean = false) {
        if (!isDuckedOrMuted) {
            val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (cur > 0) {
                savedOriginalVolume = cur
            }
            isDuckedOrMuted = true
        }

        val targetVol = if (targetPercent <= 0) {
            0
        } else {
            ((savedOriginalVolume * (targetPercent / 100f)).roundToInt()).coerceAtLeast(1)
        }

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
        if (savedOriginalVolume > 0) {
            setStreamVolumeSafe(savedOriginalVolume, allowMuteFlag = false)
        }
        isDuckedOrMuted = false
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
                lastAppliedVolume = 0
                return
            }
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
            lastAppliedVolume = clamped
        } catch (se: SecurityException) {
            Log.w(TAG, "Cannot set volume to $clamped (DND policy): ${se.message}")
            if (clamped == 0) {
                try {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0)
                    lastAppliedVolume = 1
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
    }
}
