package com.tvmusicmute.app.monitor

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import com.tvmusicmute.app.R
import com.tvmusicmute.app.TvMusicMuteApp
import com.tvmusicmute.app.audio.AudioOutputPlayer
import com.tvmusicmute.app.audio.AudioVolumeController
import com.tvmusicmute.app.audio.LanCompanionClient
import com.tvmusicmute.app.audio.MusicSpeechClassifier
import com.tvmusicmute.app.audio.VocalIsolatorDsp
import com.tvmusicmute.app.data.EngineState
import com.tvmusicmute.app.data.LanStatus
import com.tvmusicmute.app.data.ProcessingMode
import com.tvmusicmute.app.data.SettingsStore
import com.tvmusicmute.app.data.SpeechOverlapBehavior
import com.tvmusicmute.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/**
 * Foreground Service performing real-time AudioPlaybackCapture monitoring and
 * applying Mode 1 (Smart Auto-Duck/Mute), Mode 2 (On-device Vocal Isolation),
 * or Mode 3 (LAN PC Companion AI separation with automatic fallback).
 */
class CaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var captureJob: Job? = null

    private lateinit var settingsStore: SettingsStore
    private lateinit var audioManager: AudioManager
    private lateinit var volumeController: AudioVolumeController

    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var outputPlayer: AudioOutputPlayer? = null
    private var lanClient: LanCompanionClient? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private var isPaused = false
    @Volatile
    private var activeMediaCount = 0

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            updateActiveMediaCount(configs)
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped by system")
            stopCaptureAndSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore.getInstance(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        volumeController = AudioVolumeController(this)

        audioManager.registerAudioPlaybackCallback(playbackCallback, Handler(Looper.getMainLooper()))
        updateActiveMediaCount(audioManager.activePlaybackConfigurations)

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TvMusicMute::Capture").apply {
            setReferenceCounted(false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                isPaused = !isPaused
                if (isPaused) {
                    volumeController.restore()
                }
                EngineState.update {
                    it.copy(
                        isPaused = isPaused,
                        isMusicSuppressed = false,
                        currentStatusText = if (isPaused) getString(R.string.status_paused) else getString(R.string.status_monitoring)
                    )
                }
                updateNotification()
                return START_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    EngineState.update {
                        it.copy(lastError = getString(R.string.error_projection_denied))
                    }
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundCompat()
                wakeLock?.acquire(12 * 60 * 60 * 1000L)
                beginCaptureSession(resultCode, resultData)
            }
        }
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification(getString(R.string.status_starting))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun beginCaptureSession(resultCode: Int, resultData: Intent) {
        stopCaptureInternal()
        isPaused = false

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            mpManager.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed: ${e.message}")
            EngineState.update {
                it.copy(isRunning = false, lastError = e.message ?: getString(R.string.error_projection_failed))
            }
            stopSelf()
            return
        }

        if (projection == null) {
            EngineState.update {
                it.copy(isRunning = false, lastError = getString(R.string.error_projection_failed))
            }
            stopSelf()
            return
        }

        projection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))
        mediaProjection = projection

        val settings = settingsStore.current
        val configBuilder = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .excludeUid(Process.myUid())

        if (settings.monitorAllApps) {
            val excludedUids = MediaAppDetector.resolveUidsForPackages(this, settings.excludedPackages)
            for (uid in excludedUids) {
                if (uid != Process.myUid()) configBuilder.excludeUid(uid)
            }
        } else if (settings.selectedPackages.isNotEmpty()) {
            val selectedUids = MediaAppDetector.resolveUidsForPackages(this, settings.selectedPackages)
            for (uid in selectedUids) {
                if (uid != Process.myUid()) configBuilder.addMatchingUid(uid)
            }
        }

        val captureConfig = configBuilder.build()
        val chosenRate = initAudioRecord(captureConfig)
        if (chosenRate == null) {
            EngineState.update {
                it.copy(isRunning = false, lastError = getString(R.string.error_audio_record_failed))
            }
            stopCaptureAndSelf()
            return
        }

        // Start secondary output track for Mode 2 / Mode 3
        val output = AudioOutputPlayer(chosenRate, settings.outputStream)
        var currentOutputType = settings.outputStream
        var outputStarted = false

        if (settings.mode != ProcessingMode.SMART_DUCK) {
            output.start()
            outputStarted = true
        }
        outputPlayer = output

        // Start LAN client if Mode 3 is selected
        val client = LanCompanionClient(
            onStatusChanged = { status, backend, latencyMs, error ->
                EngineState.update {
                    it.copy(
                        lanStatus = status,
                        lanBackendName = backend,
                        lanLatencyMs = latencyMs,
                        lastError = if (status == LanStatus.ERROR) error else it.lastError
                    )
                }
            },
            onProcessedAudio = { pcmStereo, frames ->
                if (!isPaused && settingsStore.current.mode == ProcessingMode.LAN_COMPANION) {
                    outputPlayer?.writeStereoPcm16(pcmStereo, frames * 2)
                }
            }
        )
        lanClient = client
        if (settings.mode == ProcessingMode.LAN_COMPANION) {
            client.connect(settings.lanServerUrl, chosenRate, settings.isolationStrength)
        }

        EngineState.update {
            it.copy(
                isRunning = true,
                isPaused = false,
                requestedMode = settings.mode,
                activeMode = settings.mode,
                sampleRate = chosenRate,
                currentStatusText = getString(R.string.status_monitoring),
                lastError = null,
                drmBlockSuspected = false
            )
        }
        updateNotification()

        val record = audioRecord ?: return
        val classifier = MusicSpeechClassifier(chosenRate)
        val isolator = VocalIsolatorDsp(chosenRate)

        captureJob = scope.launch {
            // ~21ms frames at 48kHz (1024 stereo frames = 2048 shorts)
            val chunkFrames = 1024
            val buffer = ShortArray(chunkFrames * 2)
            val chunkMs = (chunkFrames * 1000L) / chosenRate

            var musicAboveMs = 0L
            var musicBelowMs = 0L
            var isSuppressingMusic = false
            var silenceWhilePlayingMs = 0L
            var totalFrames = 0L
            var lastUiPushMs = 0L
            var lastLanReconnectMs = 0L
            var prevMode = settings.mode

            try {
                record.startRecording()
            } catch (e: Exception) {
                EngineState.update {
                    it.copy(isRunning = false, lastError = e.message ?: getString(R.string.error_audio_record_failed))
                }
                stopCaptureAndSelf()
                return@launch
            }

            while (isActive) {
                val readShorts = record.read(buffer, 0, buffer.size)
                if (readShorts <= 0) continue

                val readFrames = readShorts / 2
                totalFrames += readFrames
                val s = settingsStore.current

                // Handle live output stream switch
                if (s.outputStream != currentOutputType) {
                    currentOutputType = s.outputStream
                    outputPlayer?.stop()
                    val newPlayer = AudioOutputPlayer(chosenRate, currentOutputType)
                    if (outputStarted) newPlayer.start()
                    outputPlayer = newPlayer
                }

                // Handle live mode switch from UI without restarting MediaProjection
                if (s.mode != prevMode) {
                    prevMode = s.mode
                    volumeController.restore()
                    isSuppressingMusic = false
                    musicAboveMs = 0L
                    musicBelowMs = 0L
                    isolator.reset()
                    if (s.mode == ProcessingMode.LAN_COMPANION) {
                        client.connect(s.lanServerUrl, chosenRate, s.isolationStrength)
                    } else {
                        client.disconnect()
                    }
                    if (s.mode == ProcessingMode.SMART_DUCK && outputStarted) {
                        outputPlayer?.stop()
                        outputStarted = false
                    } else if (s.mode != ProcessingMode.SMART_DUCK && !outputStarted) {
                        outputPlayer?.start()
                        outputStarted = true
                    }
                }

                if (isPaused) {
                    continue
                }

                // Periodically check if active app might be blocking capture (DRM silence)
                var peak = 0
                var idx = 0
                while (idx < readShorts) {
                    val v = abs(buffer[idx].toInt())
                    if (v > peak) peak = v
                    idx += 4
                }
                if (activeMediaCount > 0 && peak < 15) {
                    silenceWhilePlayingMs += chunkMs
                } else if (peak >= 30) {
                    silenceWhilePlayingMs = 0L
                }
                val drmSuspected = silenceWhilePlayingMs >= 3500L

                val result = classifier.analyzeStereoPcm16(buffer, readFrames)
                volumeController.syncUserVolumeIfIdle()

                // Determine effective mode (auto fallback if LAN companion is offline)
                val lanReady = s.mode == ProcessingMode.LAN_COMPANION && client.isConnected()
                val effectiveMode = when {
                    s.mode == ProcessingMode.LAN_COMPANION && !lanReady && s.lanAutoFallback -> {
                        val now = System.currentTimeMillis()
                        if (now - lastLanReconnectMs > 6000L) {
                            lastLanReconnectMs = now
                            client.connect(s.lanServerUrl, chosenRate, s.isolationStrength)
                        }
                        s.lanFallbackMode
                    }
                    else -> s.mode
                }

                val statusText: String
                when (effectiveMode) {
                    ProcessingMode.SMART_DUCK -> {
                        if (outputStarted) {
                            outputPlayer?.stop()
                            outputStarted = false
                        }

                        val musicDetected = result.musicProbability >= s.musicThreshold && !result.isSilent
                        val speechDetected = result.speechProbability >= s.speechThreshold && !result.isSilent

                        val wantSuppress = when {
                            !musicDetected -> false
                            speechDetected && s.speechOverlap == SpeechOverlapBehavior.KEEP_SPEECH_LOUD -> false
                            else -> true
                        }

                        if (wantSuppress) {
                            musicAboveMs += chunkMs
                            musicBelowMs = 0L
                            if (musicAboveMs >= s.attackMs) {
                                isSuppressingMusic = true
                            }
                        } else {
                            musicBelowMs += chunkMs
                            musicAboveMs = 0L
                            if (musicBelowMs >= s.releaseMs) {
                                isSuppressingMusic = false
                            }
                        }

                        if (isSuppressingMusic) {
                            val targetPct = if (speechDetected && s.speechOverlap == SpeechOverlapBehavior.SOFT_DUCK_SPEECH) {
                                max(15, s.duckVolumePercent)
                            } else {
                                s.duckVolumePercent
                            }
                            volumeController.applySuppression(targetPct)
                            statusText = if (targetPct == 0) {
                                getString(R.string.status_music_muted)
                            } else {
                                getString(R.string.status_music_ducked, targetPct)
                            }
                        } else {
                            volumeController.restore()
                            statusText = if (drmSuspected) {
                                getString(R.string.status_drm_warning)
                            } else {
                                getString(R.string.status_monitoring)
                            }
                        }
                    }

                    ProcessingMode.LOCAL_ISOLATE -> {
                        if (!outputStarted) {
                            outputPlayer?.start()
                            outputStarted = true
                        }
                        // Silence original STREAM_MUSIC so only isolated voice plays on secondary stream
                        volumeController.applySuppression(0)
                        isSuppressingMusic = true

                        val processed = isolator.processStereoPcm16(
                            input = buffer,
                            frames = readFrames,
                            strength = s.isolationStrength,
                            musicProbability = result.musicProbability,
                            speechProbability = result.speechProbability
                        )
                        outputPlayer?.writeStereoPcm16(processed, processed.size)
                        statusText = if (drmSuspected) {
                            getString(R.string.status_drm_warning)
                        } else {
                            getString(R.string.status_isolating_local)
                        }
                    }

                    ProcessingMode.LAN_COMPANION -> {
                        if (!outputStarted) {
                            outputPlayer?.start()
                            outputStarted = true
                        }
                        if (lanReady) {
                            volumeController.applySuppression(0)
                            isSuppressingMusic = true
                            client.sendStereoPcm16(buffer, readFrames, chosenRate)
                            statusText = getString(R.string.status_isolating_lan)
                        } else {
                            volumeController.restore()
                            isSuppressingMusic = false
                            statusText = getString(R.string.status_lan_connecting)
                        }
                    }
                }

                // Throttle UI StateFlow updates to ~10 Hz to keep TV CPU cool
                val now = System.currentTimeMillis()
                if (now - lastUiPushMs >= 100L) {
                    lastUiPushMs = now
                    EngineState.update {
                        it.copy(
                            isRunning = true,
                            isPaused = false,
                            requestedMode = s.mode,
                            activeMode = effectiveMode,
                            musicProbability = result.musicProbability,
                            speechProbability = result.speechProbability,
                            sfxProbability = result.sfxProbability,
                            rmsDb = result.rmsDb,
                            isMusicSuppressed = isSuppressingMusic,
                            currentStatusText = statusText,
                            activeMediaPlaybackCount = activeMediaCount,
                            drmBlockSuspected = drmSuspected,
                            captureFrames = totalFrames
                        )
                    }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun initAudioRecord(config: AudioPlaybackCaptureConfiguration): Int? {
        val candidateRates = intArrayOf(48000, 44100, 16000)
        for (rate in candidateRates) {
            try {
                val format = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                    .build()

                val minBuf = AudioRecord.getMinBufferSize(
                    rate,
                    AudioFormat.CHANNEL_IN_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT
                )
                if (minBuf <= 0) continue
                val bufSize = max(minBuf * 2, 1024 * 4 * 2)

                val rec = AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(format)
                    .setBufferSizeInBytes(bufSize)
                    .build()

                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    audioRecord = rec
                    Log.i(TAG, "AudioRecord initialized at $rate Hz stereo")
                    return rate
                } else {
                    rec.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "AudioRecord init failed at $rate Hz: ${e.message}")
            }
        }
        return null
    }

    private fun updateActiveMediaCount(configs: List<AudioPlaybackConfiguration>) {
        activeMediaCount = configs.count { cfg ->
            val usage = cfg.audioAttributes.usage
            usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
        }
    }

    private fun updateNotification() {
        val text = if (isPaused) {
            getString(R.string.status_paused)
        } else {
            getString(R.string.status_monitoring)
        }
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm?.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, CaptureService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val pausePi = PendingIntent.getService(
            this,
            1,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseLabel = if (isPaused) getString(R.string.action_resume) else getString(R.string.action_pause)

        return NotificationCompat.Builder(this, TvMusicMuteApp.CHANNEL_CAPTURE)
            .setSmallIcon(R.drawable.ic_music_off)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(0, pauseLabel, pausePi)
            .addAction(0, getString(R.string.action_stop), stopPi)
            .build()
    }

    private fun stopCaptureInternal() {
        captureJob?.cancel()
        captureJob = null

        volumeController.restore()

        lanClient?.disconnect()
        lanClient = null

        outputPlayer?.stop()
        outputPlayer = null

        audioRecord?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        audioRecord = null

        mediaProjection?.let {
            try {
                it.unregisterCallback(projectionCallback)
                it.stop()
            } catch (_: Exception) {
            }
        }
        mediaProjection = null
    }

    private fun stopCaptureAndSelf() {
        stopCaptureInternal()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        EngineState.resetStopped()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        try {
            audioManager.unregisterAudioPlaybackCallback(playbackCallback)
        } catch (_: Exception) {
        }
        stopCaptureInternal()
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        scope.cancel()
        EngineState.resetStopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "CaptureService"
        private const val NOTIFICATION_ID = 4102

        const val ACTION_START = "com.tvmusicmute.app.START"
        const val ACTION_STOP = "com.tvmusicmute.app.STOP"
        const val ACTION_TOGGLE_PAUSE = "com.tvmusicmute.app.TOGGLE_PAUSE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        fun startIntent(context: Context, resultCode: Int, data: Intent): Intent {
            return Intent(context, CaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
        }

        fun stopIntent(context: Context): Intent {
            return Intent(context, CaptureService::class.java).apply {
                action = ACTION_STOP
            }
        }

        fun togglePauseIntent(context: Context): Intent {
            return Intent(context, CaptureService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
        }
    }
}
