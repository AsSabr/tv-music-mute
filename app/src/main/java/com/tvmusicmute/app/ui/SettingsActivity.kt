package com.tvmusicmute.app.ui

import android.os.Bundle
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.tvmusicmute.app.R
import com.tvmusicmute.app.audio.AudioOutputPlayer
import com.tvmusicmute.app.audio.LanCompanionClient
import com.tvmusicmute.app.data.AppSettings
import com.tvmusicmute.app.data.OutputStreamType
import com.tvmusicmute.app.data.SettingsStore
import com.tvmusicmute.app.data.SpeechOverlapBehavior
import com.tvmusicmute.app.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var settingsStore: SettingsStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        settingsStore = SettingsStore.getInstance(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnReset.setOnClickListener {
            settingsStore.resetDefaults()
            populateUi(settingsStore.current)
            Toast.makeText(this, getString(R.string.settings_reset_done), Toast.LENGTH_SHORT).show()
        }
        binding.btnTestOutputSettings.setOnClickListener {
            val stream = when {
                binding.rbStreamAlarm.isChecked -> OutputStreamType.ALARM
                binding.rbStreamVoice.isChecked -> OutputStreamType.VOICE
                else -> OutputStreamType.ACCESSIBILITY
            }
            AudioOutputPlayer.playTestChime(this, stream) { msg ->
                runOnUiThread {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.btnSave.setOnClickListener {
            saveFromUi()
            Toast.makeText(this, getString(R.string.settings_saved), Toast.LENGTH_SHORT).show()
            finish()
        }
        binding.btnTestLan.setOnClickListener {
            val url = binding.etLanUrl.text.toString()
            binding.tvLanTestResult.text = "Проверка…"
            binding.tvLanTestResult.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            LanCompanionClient.testConnection(url) { ok, message ->
                runOnUiThread {
                    binding.tvLanTestResult.text = message
                    binding.tvLanTestResult.setTextColor(
                        ContextCompat.getColor(
                            this,
                            if (ok) R.color.meter_speech else R.color.accent_danger
                        )
                    )
                }
            }
        }

        val updater = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                refreshLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }

        binding.sbMusicThreshold.setOnSeekBarChangeListener(updater)
        binding.sbSpeechThreshold.setOnSeekBarChangeListener(updater)
        binding.sbDuckVolume.setOnSeekBarChangeListener(updater)
        binding.sbSpeechOverlapDuck.setOnSeekBarChangeListener(updater)
        binding.sbMode2OrigVolume.setOnSeekBarChangeListener(updater)
        binding.sbIsolationStrength.setOnSeekBarChangeListener(updater)
        binding.sbAttackMs.setOnSeekBarChangeListener(updater)
        binding.sbReleaseMs.setOnSeekBarChangeListener(updater)

        populateUi(settingsStore.current)
    }

    private fun populateUi(s: AppSettings) {
        binding.sbMusicThreshold.progress = ((s.musicThreshold * 100f).toInt() - 15).coerceIn(0, 70)
        binding.sbSpeechThreshold.progress = ((s.speechThreshold * 100f).toInt() - 15).coerceIn(0, 70)
        binding.sbDuckVolume.progress = s.duckVolumePercent.coerceIn(0, 60)
        binding.sbSpeechOverlapDuck.progress = s.speechOverlapDuckPercent.coerceIn(0, 60)
        binding.sbMode2OrigVolume.progress = s.mode2OriginalPercent.coerceIn(0, 40)
        binding.cbDynamicsEq.isChecked = s.dynamicsEqEnabled
        binding.cbPureEqOnly.isChecked = s.pureEqOnlyMode
        binding.sbIsolationStrength.progress = ((s.isolationStrength * 100f).toInt() - 30).coerceIn(0, 70)
        binding.sbAttackMs.progress = (s.attackMs - 100).coerceIn(0, 1400)
        binding.sbReleaseMs.progress = (s.releaseMs - 300).coerceIn(0, 3200)

        when (s.speechOverlap) {
            SpeechOverlapBehavior.EQ_ONLY_KEEP_VOLUME -> binding.rbOverlapEqOnly.isChecked = true
            SpeechOverlapBehavior.KEEP_SPEECH_LOUD -> binding.rbOverlapKeep.isChecked = true
            SpeechOverlapBehavior.SOFT_DUCK_SPEECH -> binding.rbOverlapSoft.isChecked = true
            SpeechOverlapBehavior.MUTE_IF_MUSIC -> binding.rbOverlapMute.isChecked = true
        }

        when (s.outputStream) {
            OutputStreamType.ACCESSIBILITY -> binding.rbStreamAccessibility.isChecked = true
            OutputStreamType.ALARM -> binding.rbStreamAlarm.isChecked = true
            OutputStreamType.VOICE -> binding.rbStreamVoice.isChecked = true
        }

        when (s.overlayCorner) {
            0 -> binding.rbHudTR.isChecked = true
            1 -> binding.rbHudTL.isChecked = true
            3 -> binding.rbHudBR.isChecked = true
            else -> binding.rbHudBL.isChecked = true
        }

        binding.etLanUrl.setText(s.lanServerUrl)
        binding.cbLanFallback.isChecked = s.lanAutoFallback
        binding.cbBootReminder.isChecked = s.bootReminderEnabled

        refreshLabels()
    }

    private fun refreshLabels() {
        val musicPct = binding.sbMusicThreshold.progress + 15
        val speechPct = binding.sbSpeechThreshold.progress + 15
        val duckPct = binding.sbDuckVolume.progress
        val speechOverlapDuckPct = binding.sbSpeechOverlapDuck.progress
        val mode2OrigPct = binding.sbMode2OrigVolume.progress
        val isoPct = binding.sbIsolationStrength.progress + 30
        val attackMs = binding.sbAttackMs.progress + 100
        val releaseMs = binding.sbReleaseMs.progress + 300

        binding.tvMusicThreshold.text = getString(R.string.pref_music_threshold, musicPct)
        binding.tvSpeechThreshold.text = getString(R.string.pref_speech_threshold, speechPct)
        binding.tvDuckVolume.text = getString(R.string.pref_duck_volume, duckPct)
        binding.tvSpeechOverlapDuck.text = "Громкость при речи поверх музыки: $speechOverlapDuckPct%"
        binding.tvMode2OrigVolume.text = "Режим 2/3 — громкость оригинала (0% = выкл): $mode2OrigPct%"
        binding.tvIsolationStrength.text = getString(R.string.pref_isolation_strength, isoPct)
        binding.tvAttackMs.text = getString(R.string.pref_attack_ms, attackMs)
        binding.tvReleaseMs.text = getString(R.string.pref_release_ms, releaseMs)
    }

    private fun saveFromUi() {
        val musicThr = (binding.sbMusicThreshold.progress + 15) / 100f
        val speechThr = (binding.sbSpeechThreshold.progress + 15) / 100f
        val duckPct = binding.sbDuckVolume.progress
        val speechOverlapDuckPct = binding.sbSpeechOverlapDuck.progress
        val mode2OrigPct = binding.sbMode2OrigVolume.progress
        val isoStrength = (binding.sbIsolationStrength.progress + 30) / 100f
        val attackMs = binding.sbAttackMs.progress + 100
        val releaseMs = binding.sbReleaseMs.progress + 300

        val overlap = when {
            binding.rbOverlapEqOnly.isChecked -> SpeechOverlapBehavior.EQ_ONLY_KEEP_VOLUME
            binding.rbOverlapKeep.isChecked -> SpeechOverlapBehavior.KEEP_SPEECH_LOUD
            binding.rbOverlapMute.isChecked -> SpeechOverlapBehavior.MUTE_IF_MUSIC
            else -> SpeechOverlapBehavior.SOFT_DUCK_SPEECH
        }

        val stream = when {
            binding.rbStreamAlarm.isChecked -> OutputStreamType.ALARM
            binding.rbStreamVoice.isChecked -> OutputStreamType.VOICE
            else -> OutputStreamType.ACCESSIBILITY
        }

        val hudCorner = when {
            binding.rbHudTR.isChecked -> 0
            binding.rbHudTL.isChecked -> 1
            binding.rbHudBR.isChecked -> 3
            else -> 2
        }

        val lanUrl = binding.etLanUrl.text.toString().trim().ifEmpty {
            "ws://192.168.1.100:8765/ws"
        }

        settingsStore.update {
            it.copy(
                musicThreshold = musicThr,
                speechThreshold = speechThr,
                duckVolumePercent = duckPct,
                speechOverlapDuckPercent = speechOverlapDuckPct,
                mode2OriginalPercent = mode2OrigPct,
                dynamicsEqEnabled = binding.cbDynamicsEq.isChecked,
                pureEqOnlyMode = binding.cbPureEqOnly.isChecked,
                isolationStrength = isoStrength,
                attackMs = attackMs,
                releaseMs = releaseMs,
                speechOverlap = overlap,
                outputStream = stream,
                lanServerUrl = lanUrl,
                lanAutoFallback = binding.cbLanFallback.isChecked,
                bootReminderEnabled = binding.cbBootReminder.isChecked,
                overlayCorner = hudCorner
            )
        }
    }
}
