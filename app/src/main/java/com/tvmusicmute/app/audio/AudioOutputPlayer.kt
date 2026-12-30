package com.tvmusicmute.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import com.tvmusicmute.app.data.OutputStreamType
import kotlin.math.max

/**
 * Outputs processed (music-removed) PCM16 audio on a non-music AudioAttributes stream
 * so STREAM_MUSIC can be muted without silencing our cleaned audio.
 */
class AudioOutputPlayer(
    private val sampleRate: Int,
    private val streamType: OutputStreamType
) {
    private var track: AudioTrack? = null

    fun start() {
        stop()
        val usage = when (streamType) {
            OutputStreamType.ACCESSIBILITY -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
            OutputStreamType.ALARM -> AudioAttributes.USAGE_ALARM
            OutputStreamType.VOICE -> AudioAttributes.USAGE_VOICE_COMMUNICATION
        }

        val contentType = when (streamType) {
            OutputStreamType.ACCESSIBILITY -> AudioAttributes.CONTENT_TYPE_SPEECH
            OutputStreamType.ALARM -> AudioAttributes.CONTENT_TYPE_SONIFICATION
            OutputStreamType.VOICE -> AudioAttributes.CONTENT_TYPE_SPEECH
        }

        val channelMask = AudioFormat.CHANNEL_OUT_STEREO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding)
        val bufferSize = max(minBuf * 3, sampleRate / 5 * 4)

        try {
            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(contentType)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(encoding)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            audioTrack.play()
            track = audioTrack
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AudioTrack on $streamType: ${e.message}")
        }
    }

    fun writeStereoPcm16(pcm: ShortArray, sampleCount: Int = pcm.size) {
        val t = track ?: return
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) return
        try {
            t.write(pcm, 0, sampleCount, AudioTrack.WRITE_NON_BLOCKING)
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack write failed: ${e.message}")
        }
    }

    fun stop() {
        val t = track ?: return
        track = null
        try {
            t.pause()
            t.flush()
            t.stop()
        } catch (_: Exception) {
        } finally {
            t.release()
        }
    }

    companion object {
        private const val TAG = "AudioOutputPlayer"
    }
}
