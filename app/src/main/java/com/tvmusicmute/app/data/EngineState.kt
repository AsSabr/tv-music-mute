package com.tvmusicmute.app.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LanStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class EngineSnapshot(
    val isRunning: Boolean = false,
    val isPaused: Boolean = false,
    val requestedMode: ProcessingMode = ProcessingMode.SMART_DUCK,
    val activeMode: ProcessingMode = ProcessingMode.SMART_DUCK,
    val musicProbability: Float = 0f,
    val speechProbability: Float = 0f,
    val sfxProbability: Float = 0f,
    val rmsDb: Float = -60f,
    val isMusicSuppressed: Boolean = false,
    val currentStatusText: String = "",
    val activeMediaPlaybackCount: Int = 0,
    val drmBlockSuspected: Boolean = false,
    val lanStatus: LanStatus = LanStatus.DISCONNECTED,
    val lanLatencyMs: Int = 0,
    val lanBackendName: String = "",
    val lastError: String? = null,
    val sampleRate: Int = 48000,
    val captureFrames: Long = 0L
)

object EngineState {
    private val _snapshot = MutableStateFlow(EngineSnapshot())
    val snapshot: StateFlow<EngineSnapshot> = _snapshot.asStateFlow()

    fun update(transform: (EngineSnapshot) -> EngineSnapshot) {
        _snapshot.value = transform(_snapshot.value)
    }

    fun resetStopped() {
        _snapshot.value = EngineSnapshot()
    }
}
