package com.tvmusicmute.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tvmusicmute.app.R
import com.tvmusicmute.app.audio.AudioOutputPlayer
import com.tvmusicmute.app.data.EngineSnapshot
import com.tvmusicmute.app.data.EngineState
import com.tvmusicmute.app.data.LanStatus
import com.tvmusicmute.app.data.ProcessingMode
import com.tvmusicmute.app.data.SettingsStore
import com.tvmusicmute.app.databinding.ActivityMainBinding
import com.tvmusicmute.app.monitor.CaptureService
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var settingsStore: SettingsStore

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = CaptureService.startIntent(this, result.resultCode, result.data!!)
            ContextCompat.startForegroundService(this, intent)
        } else {
            Toast.makeText(this, getString(R.string.error_projection_denied), Toast.LENGTH_LONG).show()
        }
    }

    private val permissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val recordGranted = grants[Manifest.permission.RECORD_AUDIO]
            ?: (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        if (recordGranted) {
            launchMediaProjectionPrompt()
        } else {
            Toast.makeText(
                this,
                "Для захвата аудио требуется разрешение RECORD_AUDIO",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settingsStore = SettingsStore.getInstance(this)

        binding.btnToggleService.setOnClickListener {
            if (EngineState.snapshot.value.isRunning) {
                startService(CaptureService.stopIntent(this))
            } else {
                requestPermissionsAndStart()
            }
        }

        binding.btnPause.setOnClickListener {
            startService(CaptureService.togglePauseIntent(this))
        }

        binding.btnOverlay.setOnClickListener {
            handleOverlayToggle()
        }

        binding.btnTestOutput.setOnClickListener {
            val stream = settingsStore.current.outputStream
            AudioOutputPlayer.playTestChime(this, stream) { msg ->
                runOnUiThread {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.btnApps.setOnClickListener {
            startActivity(Intent(this, AppsActivity::class.java))
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.cardModeDuck.setOnClickListener {
            settingsStore.update { it.copy(mode = ProcessingMode.SMART_DUCK) }
        }
        binding.cardModeLocal.setOnClickListener {
            settingsStore.update { it.copy(mode = ProcessingMode.LOCAL_ISOLATE) }
        }
        binding.cardModeLan.setOnClickListener {
            settingsStore.update { it.copy(mode = ProcessingMode.LAN_COMPANION) }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    settingsStore.settingsFlow.collect { s ->
                        updateModeSelection(s.mode)
                    }
                }
                launch {
                    EngineState.snapshot.collect { snap ->
                        renderSnapshot(snap)
                    }
                }
            }
        }

        binding.btnToggleService.requestFocus()
    }

    private fun requestPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isEmpty()) {
            launchMediaProjectionPrompt()
        } else {
            permissionsLauncher.launch(needed.toTypedArray())
        }
    }

    private fun launchMediaProjectionPrompt() {
        val mpManager = getSystemService(MediaProjectionManager::class.java)
        if (mpManager == null) {
            Toast.makeText(this, getString(R.string.error_projection_failed), Toast.LENGTH_LONG).show()
            return
        }
        projectionLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    override fun onResume() {
        super.onResume()
        updateOverlayButtonLabel()
    }

    private fun handleOverlayToggle() {
        if (!Settings.canDrawOverlays(this)) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                Toast.makeText(
                    this,
                    "Разрешите «Поверх других приложений» для мини-шкал поверх YouTube/SmartTube",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Toast.makeText(
                    this,
                    "Этот ТВ не дал открыть окно разрешения наложения: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        val next = !settingsStore.current.overlayHudEnabled
        settingsStore.update { it.copy(overlayHudEnabled = next) }
        updateOverlayButtonLabel()
        Toast.makeText(
            this,
            if (next) "Мини-шкалы HUD поверх ТВ включены" else "Мини-шкалы HUD выключены",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun updateOverlayButtonLabel() {
        val granted = Settings.canDrawOverlays(this)
        val enabled = settingsStore.current.overlayHudEnabled
        binding.btnOverlay.text = when {
            !granted -> "HUD (доступ)"
            enabled -> "HUD: ВКЛ"
            else -> "HUD: ВЫКЛ"
        }
    }

    private fun updateModeSelection(mode: ProcessingMode) {
        binding.cardModeDuck.isSelected = mode == ProcessingMode.SMART_DUCK
        binding.cardModeLocal.isSelected = mode == ProcessingMode.LOCAL_ISOLATE
        binding.cardModeLan.isSelected = mode == ProcessingMode.LAN_COMPANION
    }

    private fun renderSnapshot(snap: EngineSnapshot) {
        if (snap.isRunning) {
            binding.btnToggleService.text = getString(R.string.action_stop)
            binding.btnToggleService.setBackgroundResource(R.drawable.bg_danger_btn)
            binding.btnToggleService.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            binding.btnPause.visibility = View.VISIBLE
            binding.btnPause.text = if (snap.isPaused) {
                getString(R.string.action_resume)
            } else {
                getString(R.string.action_pause)
            }

            if (snap.isPaused) {
                binding.tvStatusBadge.text = "PAUSE"
                binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_warning))
            } else if (snap.isManualOverride) {
                binding.tvStatusBadge.text = "РУЧН"
                binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_warning))
            } else if (snap.isMusicSuppressed) {
                binding.tvStatusBadge.text = "MUTE"
                binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.meter_music))
            } else {
                binding.tvStatusBadge.text = "LIVE"
                binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_primary))
            }
        } else {
            binding.btnToggleService.text = getString(R.string.action_start)
            binding.btnToggleService.setBackgroundResource(R.drawable.bg_primary_btn)
            binding.btnToggleService.setTextColor(ContextCompat.getColor(this, R.color.text_on_accent))
            binding.btnPause.visibility = View.GONE
            binding.tvStatusBadge.text = "OFF"
            binding.tvStatusBadge.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
        }

        binding.tvStatusText.text = snap.currentStatusText.ifBlank {
            getString(R.string.status_idle)
        }

        val fixedFlag = if (snap.isFixedVolume) " • FIXVOL" else ""
        val outInfo = if (snap.outputStreamLabel.isNotBlank()) {
            " • Вывод ${snap.outputStreamLabel}: ${snap.outputStreamVolume}/${snap.outputStreamMaxVolume}"
        } else {
            ""
        }
        val eqInfo = if (snap.eqStatus.isNotBlank()) " • ${snap.eqStatus}" else ""
        val stereoStr = String.format("%.2f", snap.stereoWidth)
        binding.tvDiagText.text = if (snap.isRunning) {
            "${snap.sampleRate} Гц • Кадры: ${snap.captureFrames} • Пик: ${snap.peakLevel} • Стерео: $stereoStr • Гр.МУЗ: ${snap.musicStreamVolume}/${snap.musicStreamMaxVolume}$fixedFlag$outInfo$eqInfo"
        } else {
            "Нажмите «Включить мониторинг» или «Тест вывода» для проверки динамиков"
        }

        val warningMsg = when {
            !snap.lastError.isNullOrBlank() -> snap.lastError
            snap.drmBlockSuspected -> getString(R.string.status_drm_warning)
            else -> null
        }
        if (warningMsg != null) {
            binding.tvWarningText.visibility = View.VISIBLE
            binding.tvWarningText.text = warningMsg
        } else {
            binding.tvWarningText.visibility = View.GONE
        }

        if (snap.requestedMode == ProcessingMode.LAN_COMPANION && snap.isRunning) {
            binding.tvLanInfo.visibility = View.VISIBLE
            val statusStr = when (snap.lanStatus) {
                LanStatus.CONNECTED -> "ПК подключён • ${snap.lanBackendName.ifBlank { "AI" }} • ${snap.lanLatencyMs} мс"
                LanStatus.CONNECTING -> "Подключение к ПК-серверу…"
                LanStatus.ERROR -> "Нет связи с ПК — работает резервный режим"
                LanStatus.DISCONNECTED -> "ПК отключён"
            }
            binding.tvLanInfo.text = statusStr
        } else {
            binding.tvLanInfo.visibility = View.GONE
        }

        val musicPct = (snap.musicProbability * 100).toInt().coerceIn(0, 100)
        val speechPct = (snap.speechProbability * 100).toInt().coerceIn(0, 100)
        val sfxPct = (snap.sfxProbability * 100).toInt().coerceIn(0, 100)

        binding.pbMusic.progress = musicPct
        binding.tvMusicPct.text = "$musicPct%"
        binding.pbSpeech.progress = speechPct
        binding.tvSpeechPct.text = "$speechPct%"
        binding.pbSfx.progress = sfxPct
        binding.tvSfxPct.text = "$sfxPct%"
        binding.tvLevelDb.text = getString(R.string.meter_level, snap.rmsDb)
    }
}
