package com.tvmusicmute.app.monitor

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ProgressBar
import android.widget.TextView
import com.tvmusicmute.app.R
import com.tvmusicmute.app.data.EngineSnapshot

/**
 * Lightweight, non-focusable floating corner HUD so the user can watch live
 * Music / Speech / SFX meters and capture Peak directly on top of YouTube / SmartTube / VLC.
 */
class OverlayHudController(private val context: Context) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var rootView: View? = null
    private var tvBadge: TextView? = null
    private var pbMusic: ProgressBar? = null
    private var tvMusic: TextView? = null
    private var pbSpeech: ProgressBar? = null
    private var tvSpeech: TextView? = null
    private var pbSfx: ProgressBar? = null
    private var tvSfx: TextView? = null
    private var tvMeta: TextView? = null

    fun show() {
        mainHandler.post {
            if (rootView != null) return@post
            if (!Settings.canDrawOverlays(context)) return@post

            try {
                val view = LayoutInflater.from(context).inflate(R.layout.overlay_hud, null)
                val density = context.resources.displayMetrics.density
                val margin = (18 * density).toInt()

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    x = margin
                    y = margin
                }

                tvBadge = view.findViewById(R.id.tvHudBadge)
                pbMusic = view.findViewById(R.id.pbHudMusic)
                tvMusic = view.findViewById(R.id.tvHudMusic)
                pbSpeech = view.findViewById(R.id.pbHudSpeech)
                tvSpeech = view.findViewById(R.id.tvHudSpeech)
                pbSfx = view.findViewById(R.id.pbHudSfx)
                tvSfx = view.findViewById(R.id.tvHudSfx)
                tvMeta = view.findViewById(R.id.tvHudMeta)

                wm.addView(view, params)
                rootView = view
            } catch (e: Exception) {
                Log.w(TAG, "Failed to show overlay HUD: ${e.message}")
            }
        }
    }

    fun update(snap: EngineSnapshot) {
        mainHandler.post {
            if (rootView == null) return@post

            val musicPct = (snap.musicProbability * 100).toInt().coerceIn(0, 100)
            val speechPct = (snap.speechProbability * 100).toInt().coerceIn(0, 100)
            val sfxPct = (snap.sfxProbability * 100).toInt().coerceIn(0, 100)

            pbMusic?.progress = musicPct
            tvMusic?.text = "$musicPct%"
            pbSpeech?.progress = speechPct
            tvSpeech?.text = "$speechPct%"
            pbSfx?.progress = sfxPct
            tvSfx?.text = "$sfxPct%"

            when {
                snap.isPaused -> {
                    tvBadge?.text = "PAUSE"
                    tvBadge?.setTextColor(Color.parseColor("#FBBF24"))
                }
                snap.drmBlockSuspected -> {
                    tvBadge?.text = "ТИШИНА/DRM"
                    tvBadge?.setTextColor(Color.parseColor("#FBBF24"))
                }
                snap.isMusicSuppressed -> {
                    tvBadge?.text = "MUTE"
                    tvBadge?.setTextColor(Color.parseColor("#FB7185"))
                }
                else -> {
                    tvBadge?.text = "LIVE"
                    tvBadge?.setTextColor(Color.parseColor("#2DD4BF"))
                }
            }

            tvMeta?.text = "Пик:${snap.peakLevel} • ${snap.rmsDb.toInt()} дБ • Плееры:${snap.activeMediaPlaybackCount} • Гр:${snap.musicStreamVolume}/${snap.musicStreamMaxVolume}"
        }
    }

    fun hide() {
        mainHandler.post {
            val v = rootView ?: return@post
            rootView = null
            try {
                wm.removeView(v)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        private const val TAG = "OverlayHudController"
    }
}
