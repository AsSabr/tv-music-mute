package com.tvmusicmute.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import com.tvmusicmute.app.data.OutputStreamType
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Outputs processed (music-removed) PCM16 audio on a non-music AudioAttributes stream
 * so STREAM_MUSIC can be muted without silencing our cleaned audio.
 */
class AudioOutputPlayer(
    private val sampleRate: Int,
    private val streamType: OutputStreamType
) {
    private var track: AudioTrack? = null
    @Volatile
    var writtenSamples: Long = 0L
        private set

    fun isPlaying(): Boolean = track?.playState == AudioTrack.PLAYSTATE_PLAYING

    fun start() {
        stop()
        writtenSamples = 0L
        val (usage, contentType) = usageAndContent(streamType)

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

            audioTrack.setVolume(1.0f)
            audioTrack.play()
            track = audioTrack
            Log.i(TAG, "Started AudioTrack on $streamType at $sampleRate Hz (buf=$bufferSize)")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AudioTrack on $streamType: ${e.message}")
        }
    }

    fun writeStereoPcm16(pcm: ShortArray, sampleCount: Int = pcm.size) {
        val t = track ?: return
        if (t.playState != AudioTrack.PLAYSTATE_PLAYING) return
        try {
            val written = t.write(pcm, 0, sampleCount, AudioTrack.WRITE_NON_BLOCKING)
            if (written > 0) {
                writtenSamples += written
            }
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

        fun usageAndContent(streamType: OutputStreamType): Pair<Int, Int> = when (streamType) {
            OutputStreamType.ACCESSIBILITY ->
                AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY to AudioAttributes.CONTENT_TYPE_SPEECH
            OutputStreamType.ALARM ->
                AudioAttributes.USAGE_ALARM to AudioAttributes.CONTENT_TYPE_SONIFICATION
            OutputStreamType.VOICE ->
                AudioAttributes.USAGE_VOICE_COMMUNICATION to AudioAttributes.CONTENT_TYPE_SPEECH
        }

        fun streamConstant(streamType: OutputStreamType): Int = when (streamType) {
            OutputStreamType.ACCESSIBILITY -> AudioManager.STREAM_ACCESSIBILITY
            OutputStreamType.ALARM -> AudioManager.STREAM_ALARM
            OutputStreamType.VOICE -> AudioManager.STREAM_VOICE_CALL
        }

        fun streamLabel(streamType: OutputStreamType): String = when (streamType) {
            OutputStreamType.ACCESSIBILITY -> "Accessibility"
            OutputStreamType.ALARM -> "Alarm"
            OutputStreamType.VOICE -> "Voice"
        }

        fun getStreamVolumePair(context: Context, streamType: OutputStreamType): Pair<Int, Int> {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val st = streamConstant(streamType)
            return try {
                am.getStreamVolume(st) to max(1, am.getStreamMaxVolume(st))
            } catch (_: Exception) {
                0 to 1
            }
        }

        /**
         * Plays a short two-tone test chime on [streamType] so the user can immediately verify
         * whether Android TV routes that output channel to the built-in speakers.
         */
        fun playTestChime(context: Context, streamType: OutputStreamType, onDone: (String) -> Unit) {
            Thread {
                val (vol, maxVol) = getStreamVolumePair(context, streamType)
                val label = streamLabel(streamType)
                val sampleRate = 48000
                val durationMs = 600
                val totalFrames = sampleRate * durationMs / 1000
                val pcm = ShortArray(totalFrames * 2)
                for (i in 0 until totalFrames) {
                    val freq = if (i < totalFrames / 2) 523.25 else 659.25
                    val env = when {
                        i < 800 -> i / 800.0
                        i > totalFrames - 1200 -> (totalFrames - i) / 1200.0
                        else -> 1.0
                    }
                    val v = (sin(2.0 * PI * freq * i / sampleRate) * 0.45 * env * 32767.0)
                        .toInt()
                        .toShort()
                    pcm[i * 2] = v
                    pcm[i * 2 + 1] = v
                }

                val (usage, contentType) = usageAndContent(streamType)
                var track: AudioTrack? = null
                try {
                    track = AudioTrack.Builder()
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(usage)
                                .setContentType(contentType)
                                .build()
                        )
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setSampleRate(sampleRate)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build()
                        )
                        .setBufferSizeInBytes(pcm.size * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build()

                    track.write(pcm, 0, pcm.size)
                    track.setVolume(1.0f)
                    track.play()
                    Thread.sleep(durationMs + 150L)
                    onDone("$label: сигнал отправлен (громкость $vol/$maxVol)")
                } catch (e: Exception) {
                    onDone("$label: ошибка (${e.message})")
                } finally {
                    try {
                        track?.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        track?.release()
                    } catch (_: Exception) {
                    }
                }
            }.start()
        }
    }
}
