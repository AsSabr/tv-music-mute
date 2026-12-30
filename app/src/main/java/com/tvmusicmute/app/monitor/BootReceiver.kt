package com.tvmusicmute.app.monitor

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.tvmusicmute.app.R
import com.tvmusicmute.app.TvMusicMuteApp
import com.tvmusicmute.app.data.SettingsStore
import com.tvmusicmute.app.ui.MainActivity

/**
 * Android 10+ requires explicit user consent for MediaProjection after each reboot,
 * so we show a lightweight notification reminding the user to launch TV MusicMute.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val settings = SettingsStore.getInstance(context).current
        if (!settings.bootReminderEnabled) return

        val openIntent = Intent(context, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(context, TvMusicMuteApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_music_off)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.boot_reminder_text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(4109, notif)
    }
}
