package com.tvmusicmute.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ProcessingMode(val id: Int) {
    SMART_DUCK(0),       // Mode 1: Lightweight music detection + smart mute/duck
    LOCAL_ISOLATE(1),    // Mode 2: On-device real-time vocal isolation / music removal
    LAN_COMPANION(2);    // Mode 3: Offload real-time AI separation to PC server over Wi-Fi

    companion object {
        fun fromId(id: Int): ProcessingMode = entries.firstOrNull { it.id == id } ?: SMART_DUCK
    }
}

enum class OutputStreamType(val id: Int) {
    ACCESSIBILITY(0),
    ALARM(1),
    VOICE(2);

    companion object {
        fun fromId(id: Int): OutputStreamType = entries.firstOrNull { it.id == id } ?: ACCESSIBILITY
    }
}

enum class SpeechOverlapBehavior(val id: Int) {
    KEEP_SPEECH_LOUD(0),    // When speech + music overlap, restore volume so speech is audible
    SOFT_DUCK_SPEECH(1),    // Keep music softly ducked during speech+music overlap
    MUTE_IF_MUSIC(2),       // Always mute/duck whenever music is detected
    EQ_ONLY_KEEP_VOLUME(3); // Keep STREAM_MUSIC volume up and carve out music via DynamicsProcessing EQ!

    companion object {
        fun fromId(id: Int): SpeechOverlapBehavior =
            entries.firstOrNull { it.id == id } ?: EQ_ONLY_KEEP_VOLUME
    }
}

data class AppSettings(
    val mode: ProcessingMode = ProcessingMode.SMART_DUCK,
    val musicThreshold: Float = 0.45f,          // 0.15 .. 0.85
    val speechThreshold: Float = 0.42f,         // 0.15 .. 0.85
    val duckVolumePercent: Int = 0,             // 0 = full mute, 10..60 = duck to %
    val speechOverlapDuckPercent: Int = 20,     // 0..60% used when speech overlaps music
    val attackMs: Int = 250,                    // delay before muting/ducking
    val releaseMs: Int = 1100,                  // delay before restoring volume
    val isolationStrength: Float = 0.78f,       // 0.30 .. 1.00 (Mode 2)
    val mode2OriginalPercent: Int = 0,          // 0..40% background STREAM_MUSIC kept in Mode 2/3
    val dynamicsEqEnabled: Boolean = true,      // Path A: global session-0 multiband EQ
    val pureEqOnlyMode: Boolean = false,        // Never lower STREAM_MUSIC volume in Mode 1 (EQ only test)
    val outputStream: OutputStreamType = OutputStreamType.ALARM,
    val speechOverlap: SpeechOverlapBehavior = SpeechOverlapBehavior.EQ_ONLY_KEEP_VOLUME,
    val lanServerUrl: String = "ws://192.168.1.100:8765/ws",
    val lanAutoFallback: Boolean = true,
    val lanFallbackMode: ProcessingMode = ProcessingMode.SMART_DUCK,
    val monitorAllApps: Boolean = true,
    val excludedPackages: Set<String> = emptySet(),
    val selectedPackages: Set<String> = emptySet(),
    val bootReminderEnabled: Boolean = true,
    val overlayHudEnabled: Boolean = true,
    val overlayCorner: Int = 2                  // 0=TR, 1=TL, 2=BL, 3=BR
)

class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settingsFlow = MutableStateFlow(readFromPrefs())
    val settingsFlow: StateFlow<AppSettings> = _settingsFlow.asStateFlow()

    val current: AppSettings
        get() = _settingsFlow.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settingsFlow.value)
        writeToPrefs(next)
        _settingsFlow.value = next
    }

    fun resetDefaults() {
        val defaults = AppSettings()
        writeToPrefs(defaults)
        _settingsFlow.value = defaults
    }

    private fun readFromPrefs(): AppSettings {
        return AppSettings(
            mode = ProcessingMode.fromId(prefs.getInt(KEY_MODE, 0)),
            musicThreshold = prefs.getFloat(KEY_MUSIC_THRESHOLD, 0.45f).coerceIn(0.15f, 0.85f),
            speechThreshold = prefs.getFloat(KEY_SPEECH_THRESHOLD, 0.42f).coerceIn(0.15f, 0.85f),
            duckVolumePercent = prefs.getInt(KEY_DUCK_VOLUME, 0).coerceIn(0, 60),
            speechOverlapDuckPercent = prefs.getInt(KEY_SPEECH_OVERLAP_DUCK, 20).coerceIn(0, 60),
            attackMs = prefs.getInt(KEY_ATTACK_MS, 250).coerceIn(100, 1500),
            releaseMs = prefs.getInt(KEY_RELEASE_MS, 1100).coerceIn(300, 3500),
            isolationStrength = prefs.getFloat(KEY_ISOLATION_STRENGTH, 0.78f).coerceIn(0.30f, 1.00f),
            mode2OriginalPercent = prefs.getInt(KEY_MODE2_ORIG_PCT, 0).coerceIn(0, 40),
            dynamicsEqEnabled = prefs.getBoolean(KEY_DYNAMICS_EQ, true),
            pureEqOnlyMode = prefs.getBoolean(KEY_PURE_EQ_ONLY, false),
            outputStream = OutputStreamType.fromId(prefs.getInt(KEY_OUTPUT_STREAM, 1)),
            speechOverlap = SpeechOverlapBehavior.fromId(prefs.getInt(KEY_SPEECH_OVERLAP, 3)),
            lanServerUrl = prefs.getString(KEY_LAN_URL, "ws://192.168.1.100:8765/ws")
                ?: "ws://192.168.1.100:8765/ws",
            lanAutoFallback = prefs.getBoolean(KEY_LAN_FALLBACK, true),
            lanFallbackMode = ProcessingMode.fromId(prefs.getInt(KEY_LAN_FALLBACK_MODE, 0)),
            monitorAllApps = prefs.getBoolean(KEY_MONITOR_ALL, true),
            excludedPackages = prefs.getStringSet(KEY_EXCLUDED_PKGS, emptySet())?.toSet()
                ?: emptySet(),
            selectedPackages = prefs.getStringSet(KEY_SELECTED_PKGS, emptySet())?.toSet()
                ?: emptySet(),
            bootReminderEnabled = prefs.getBoolean(KEY_BOOT_REMINDER, true),
            overlayHudEnabled = prefs.getBoolean(KEY_OVERLAY_HUD, true),
            overlayCorner = prefs.getInt(KEY_OVERLAY_CORNER, 2).coerceIn(0, 3)
        )
    }

    private fun writeToPrefs(s: AppSettings) {
        prefs.edit()
            .putInt(KEY_MODE, s.mode.id)
            .putFloat(KEY_MUSIC_THRESHOLD, s.musicThreshold)
            .putFloat(KEY_SPEECH_THRESHOLD, s.speechThreshold)
            .putInt(KEY_DUCK_VOLUME, s.duckVolumePercent)
            .putInt(KEY_SPEECH_OVERLAP_DUCK, s.speechOverlapDuckPercent)
            .putInt(KEY_ATTACK_MS, s.attackMs)
            .putInt(KEY_RELEASE_MS, s.releaseMs)
            .putFloat(KEY_ISOLATION_STRENGTH, s.isolationStrength)
            .putInt(KEY_MODE2_ORIG_PCT, s.mode2OriginalPercent)
            .putBoolean(KEY_DYNAMICS_EQ, s.dynamicsEqEnabled)
            .putBoolean(KEY_PURE_EQ_ONLY, s.pureEqOnlyMode)
            .putInt(KEY_OUTPUT_STREAM, s.outputStream.id)
            .putInt(KEY_SPEECH_OVERLAP, s.speechOverlap.id)
            .putString(KEY_LAN_URL, s.lanServerUrl.trim())
            .putBoolean(KEY_LAN_FALLBACK, s.lanAutoFallback)
            .putInt(KEY_LAN_FALLBACK_MODE, s.lanFallbackMode.id)
            .putBoolean(KEY_MONITOR_ALL, s.monitorAllApps)
            .putStringSet(KEY_EXCLUDED_PKGS, s.excludedPackages.toSet())
            .putStringSet(KEY_SELECTED_PKGS, s.selectedPackages.toSet())
            .putBoolean(KEY_BOOT_REMINDER, s.bootReminderEnabled)
            .putBoolean(KEY_OVERLAY_HUD, s.overlayHudEnabled)
            .putInt(KEY_OVERLAY_CORNER, s.overlayCorner)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "tv_music_mute_prefs"
        private const val KEY_MODE = "mode"
        private const val KEY_MUSIC_THRESHOLD = "music_threshold"
        private const val KEY_SPEECH_THRESHOLD = "speech_threshold"
        private const val KEY_DUCK_VOLUME = "duck_volume_percent"
        private const val KEY_SPEECH_OVERLAP_DUCK = "speech_overlap_duck_percent"
        private const val KEY_ATTACK_MS = "attack_ms"
        private const val KEY_RELEASE_MS = "release_ms"
        private const val KEY_ISOLATION_STRENGTH = "isolation_strength"
        private const val KEY_MODE2_ORIG_PCT = "mode2_original_percent"
        private const val KEY_DYNAMICS_EQ = "dynamics_eq_enabled"
        private const val KEY_PURE_EQ_ONLY = "pure_eq_only_mode"
        private const val KEY_OUTPUT_STREAM = "output_stream"
        private const val KEY_SPEECH_OVERLAP = "speech_overlap"
        private const val KEY_LAN_URL = "lan_server_url"
        private const val KEY_LAN_FALLBACK = "lan_auto_fallback"
        private const val KEY_LAN_FALLBACK_MODE = "lan_fallback_mode"
        private const val KEY_MONITOR_ALL = "monitor_all_apps"
        private const val KEY_EXCLUDED_PKGS = "excluded_packages"
        private const val KEY_SELECTED_PKGS = "selected_packages"
        private const val KEY_BOOT_REMINDER = "boot_reminder"
        private const val KEY_OVERLAY_HUD = "overlay_hud"
        private const val KEY_OVERLAY_CORNER = "overlay_corner"

        @Volatile
        private var instance: SettingsStore? = null

        fun getInstance(context: Context): SettingsStore {
            return instance ?: synchronized(this) {
                instance ?: SettingsStore(context).also { instance = it }
            }
        }
    }
}
