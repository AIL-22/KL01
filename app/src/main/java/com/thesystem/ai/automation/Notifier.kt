package com.thesystem.ai.automation

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.thesystem.ai.MainActivity
import com.thesystem.ai.R
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.Pref
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.LocalDate
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Notifier @Inject constructor(@ApplicationContext private val ctx: Context, private val settings: AppSettings) {
    companion object {
        const val CH_PROACTIVE = "proactive"
        const val CH_REMINDERS = "reminders"
        const val CH_AI = "ai"
        const val MAX_PROACTIVE_PER_DAY = 6

        fun createChannels(c: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_PROACTIVE, c.getString(R.string.ch_proactive), NotificationManager.IMPORTANCE_DEFAULT))
            nm.createNotificationChannel(NotificationChannel(CH_REMINDERS, c.getString(R.string.ch_reminders), NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(CH_AI, c.getString(R.string.ch_ai), NotificationManager.IMPORTANCE_DEFAULT))
        }

        fun inQuiet(hour: Int, start: Int, end: Int): Boolean =
            if (start == end) false else if (start < end) hour in start until end else hour >= start || hour < end
    }

    fun canPost(): Boolean =
        Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun post(id: Int, channel: String, title: String, text: String) {
        if (!canPost()) return
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title).setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    /**
     * Proactive suggestions: respects the master switch, quiet hours, a per-day cap
     * and sends each distinct key at most once per day.
     */
    suspend fun proactive(key: String, title: String, text: String, capped: Boolean = true): Boolean {
        val s = settings.now()
        if (!s.notifications || !canPost()) return false
        if (inQuiet(LocalTime.now().hour, s.quietStart, s.quietEnd)) return false
        val today = LocalDate.now().toString()
        val parts = s.sent.split("|")
        val sentKeys = if (parts.getOrNull(0) == today) parts.getOrElse(1) { "" }.split(",").filter { it.isNotBlank() } else emptyList()
        if (key in sentKeys) return false
        if (capped && sentKeys.size >= MAX_PROACTIVE_PER_DAY) return false
        settings.set(Pref.SENT, "$today|" + (sentKeys + key).joinToString(","))
        post(key.hashCode(), CH_PROACTIVE, title, text)
        return true
    }
}
