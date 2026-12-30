package com.tvmusicmute.app.data

import android.graphics.drawable.Drawable

enum class CaptureCompatibility {
    LIKELY_ALLOWED,     // Open-source / local players / browsers usually allow AudioPlaybackCapture
    MAY_BLOCK_DRM,      // Streaming apps often block DRM playback capture
    UNKNOWN
}

data class MediaAppInfo(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isTvApp: Boolean,
    val compatibility: CaptureCompatibility,
    val icon: Drawable?,
    val isEnabledForMonitoring: Boolean
)
