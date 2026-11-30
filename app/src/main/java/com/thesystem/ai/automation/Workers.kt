package com.thesystem.ai.automation

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.thesystem.ai.R
import com.thesystem.ai.ai.AgentEngine
import com.thesystem.ai.ai.Kind
import com.thesystem.ai.ai.GeminiException
import com.thesystem.ai.ai.WebsiteChecker
import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.HabitRepository
import com.thesystem.ai.domain.Dates
import com.thesystem.ai.domain.Productivity
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.Pref
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.delay
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.TimeUnit

object Schedulers {
    fun ensureScheduled(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork(
            "proactive", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ProactiveWorker>(3, TimeUnit.HOURS).build()
        )
        wm.enqueueUniquePeriodicWork(
            "website_monitor", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<WebsiteWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        )
    }

    /** Offline AI messages are queued locally and sent when connectivity returns. */
    fun enqueuePendingChat(ctx: Context) {
        val req = OneTimeWorkRequestBuilder<PendingChatWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("pending_chat", ExistingWorkPolicy.KEEP, req)
    }
}

/** Fully local (no internet, no Gemini): reviews, deadlines, habits, study and goal reminders. */
@HiltWorker
class ProactiveWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val settings: AppSettings, private val notifier: Notifier, private val productivity: Productivity,
    private val taskDao: TaskDao, private val goalDao: GoalDao, private val habitRepo: HabitRepository, private val studyDao: StudyDao
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val s = settings.now()
        if (!s.proactive || !s.notifications) return Result.success()
        val c = settings.localizedContext()
        val now = System.currentTimeMillis()
        val today = Dates.today()
        val hour = LocalTime.now().hour
        val tasks = taskDao.open()

        val overdue = tasks.filter { it.dueAt != null && it.dueAt < now }
        if (overdue.isNotEmpty()) {
            val top = productivity.scored().firstOrNull { t -> overdue.any { it.id == t.task.id } }?.task ?: overdue.first()
            notifier.proactive("overdue", c.getString(R.string.notif_overdue_title), c.getString(R.string.notif_overdue_text, overdue.size, top.title))
        }
        val soon = tasks.filter { it.dueAt != null && it.dueAt in now..(now + 24 * 3600_000L) }
        if (soon.isNotEmpty()) {
            notifier.proactive("deadline", c.getString(R.string.notif_deadline_title), c.getString(R.string.notif_deadline_text, soon.minByOrNull { it.dueAt!! }!!.title))
        }
        if (hour >= s.dailyHour && s.lastDaily != today.toString()) {
            val dueToday = tasks.count { it.dueAt != null && it.dueAt in now..Dates.endOfDay(today) }
            val total = tasks.size
            if (notifier.proactive("daily", c.getString(R.string.notif_daily_title), c.getString(R.string.notif_daily_text, dueToday, total), capped = false)) {
                productivity.report(false)
                settings.set(Pref.LAST_DAILY, today.toString())
            }
        }
        val weekKey = productivity.isoWeekKey(today)
        if (today.dayOfWeek == DayOfWeek.SUNDAY && hour >= 18 && s.lastWeekly != weekKey) {
            if (notifier.proactive("weekly", c.getString(R.string.notif_weekly_title), c.getString(R.string.notif_weekly_text), capped = false)) {
                productivity.report(true)
                settings.set(Pref.LAST_WEEKLY, weekKey)
            }
        }
        if (hour >= 18) {
            val pendingHabits = habitRepo.all().count { !productivity.habitStats(it).doneThisPeriod }
            if (pendingHabits > 0) notifier.proactive("habits", c.getString(R.string.notif_habit_title), c.getString(R.string.notif_habit_text, pendingHabits))
        }
        val sessionsToday = studyDao.sessions().count { !it.done && it.scheduledAt in Dates.startOfDay(today)..Dates.endOfDay(today) }
        if (sessionsToday > 0 && hour >= s.dailyHour) notifier.proactive("study", c.getString(R.string.notif_study_title), c.getString(R.string.notif_study_text, sessionsToday))
        // Falling behind: progress lower than elapsed share of the goal's time window
        val behind = goalDao.all().firstOrNull { g ->
            g.status == "ACTIVE" && g.targetDate != null && g.targetDate > g.createdAt && now > g.createdAt &&
                (now - g.createdAt) * 100 / (g.targetDate - g.createdAt) - g.progress > 25
        }
        if (behind != null) notifier.proactive("behind", c.getString(R.string.notif_behind_title), c.getString(R.string.notif_behind_text, behind.title))
        return Result.success()
    }
}

@HiltWorker
class WebsiteWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val dao: MonitorDao, private val checker: WebsiteChecker, private val notifier: Notifier, private val settings: AppSettings
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = settings.localizedContext()
        val now = System.currentTimeMillis()
        for (m in dao.all().filter { it.active }) {
            val due = (m.lastCheckedAt ?: 0L) + m.intervalMinutes * 60_000L <= now
            if (!due) continue
            val r = checker.check(m)
            if (r.outcome == WebsiteChecker.Outcome.CHANGED) {
                notifier.proactive("web${m.id}_${now / 3600_000}", c.getString(R.string.notif_web_title), c.getString(R.string.notif_web_text, m.url), capped = false)
            }
            delay(1500) // never hammer servers
        }
        return Result.success()
    }
}

@HiltWorker
class PendingChatWorker @AssistedInject constructor(
    @Assisted ctx: Context, @Assisted params: WorkerParameters,
    private val msgDao: MessageDao, private val engine: AgentEngine, private val notifier: Notifier, private val settings: AppSettings
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val c = settings.localizedContext()
        var answered = 0
        for (m in msgDao.pending()) {
            try { engine.respond(m.conversationId, m.id); answered++ }
            catch (e: GeminiException) {
                if (e.kind == Kind.NETWORK) return Result.retry()
                msgDao.setStatus(m.id, "ERROR", e.kind.name)
            } catch (e: Exception) { msgDao.setStatus(m.id, "ERROR", "UNKNOWN") }
        }
        if (answered > 0) notifier.post(7001, Notifier.CH_AI, c.getString(R.string.notif_ai_reply_title), c.getString(R.string.notif_ai_reply_text))
        return Result.success()
    }
}
