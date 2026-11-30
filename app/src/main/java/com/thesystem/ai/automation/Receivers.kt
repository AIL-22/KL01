package com.thesystem.ai.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.thesystem.ai.R
import com.thesystem.ai.data.db.ReminderDao
import com.thesystem.ai.security.AppSettings
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {
    @Inject lateinit var dao: ReminderDao
    @Inject lateinit var notifier: Notifier
    @Inject lateinit var scheduler: ReminderScheduler
    @Inject lateinit var settings: AppSettings

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val id = intent.getLongExtra("id", -1)
        if (id < 0) return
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

@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var scheduler: ReminderScheduler

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pr = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { scheduler.rescheduleAll() } finally { pr.finish() }
        }
    }
}
