package com.thesystem.ai.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.thesystem.ai.R
import com.thesystem.ai.data.db.ReminderDao
import com.thesystem.ai.security.AppSettings
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

// Hilt entry point: avoids @AndroidEntryPoint + super.onReceive(), which fails to compile in Kotlin
// ("Abstract member cannot be accessed directly").
@EntryPoint
@InstallIn(SingletonComponent::class)
interface ReceiverEntryPoint {
    fun dao(): ReminderDao
    fun notifier(): Notifier
    fun scheduler(): ReminderScheduler
    fun settings(): AppSettings
}

private fun entryPoint(context: Context): ReceiverEntryPoint =
    EntryPointAccessors.fromApplication(context.applicationContext, ReceiverEntryPoint::class.java)

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra("id", -1)
        if (id < 0) return
        val ep = entryPoint(context)
        val dao = ep.dao()
        val notifier = ep.notifier()
        val scheduler = ep.scheduler()
        val settings = ep.settings()
        val pr = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val r = dao.get(id) ?: return@launch
                if (!r.active) return@launch
                // Explicit reminders are chosen by the user, so they ignore quiet hours / the proactive cap.
                val c = settings.localizedContext()
                notifier.post(("rem$id").hashCode(), Notifier.CH_REMINDERS, c.getString(R.string.notif_reminder_title), r.title)
                if (r.repeatDaily) {
                    var next = r.triggerAt
                    val now = System.currentTimeMillis()
                    while (next <= now) next += 24L * 3600_000
                    val n = r.copy(triggerAt = next)
                    dao.update(n); scheduler.schedule(n)
                } else dao.update(r.copy(active = false))
            } finally { pr.finish() }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val scheduler = entryPoint(context).scheduler()
        val pr = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { scheduler.rescheduleAll() } finally { pr.finish() }
        }
    }
}
