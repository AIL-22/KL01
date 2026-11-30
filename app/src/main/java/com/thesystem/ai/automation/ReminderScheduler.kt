package com.thesystem.ai.automation

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.thesystem.ai.data.db.ReminderDao
import com.thesystem.ai.data.db.ReminderEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Uses inexact, Doze-friendly alarms (setAndAllowWhileIdle): no special permission is required,
 * but Android may deliver them a little late. Exact timing is NOT guaranteed.
 */
@Singleton
class ReminderScheduler @Inject constructor(@ApplicationContext private val ctx: Context, private val dao: ReminderDao) {
    private fun pending(id: Long): PendingIntent = PendingIntent.getBroadcast(
        ctx, id.toInt(), Intent(ctx, ReminderReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    fun schedule(r: ReminderEntity) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val at = maxOf(r.triggerAt, System.currentTimeMillis() + 3_000)
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(r.id))
    }

    fun cancel(id: Long) { ctx.getSystemService(AlarmManager::class.java).cancel(pending(id)) }

    suspend fun rescheduleAll() { dao.active().forEach { schedule(it) } }
}
