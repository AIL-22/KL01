package com.thesystem.ai.domain

import com.thesystem.ai.data.db.GoalEntity
import com.thesystem.ai.data.db.HabitEntity
import com.thesystem.ai.data.db.TaskEntity
import java.time.LocalDate

data class ScoredTask(val task: TaskEntity, val score: Int, val reasons: List<String>)

/**
 * Transparent priority score (0..100):
 * 35% importance + 30% urgency + 20% deadline proximity + 15% goal alignment,
 * plus explicit rules (overdue floor, blocked by dependency, blocks others).
 */
object PriorityCalculator {
    fun score(
        t: TaskEntity, now: Long, goals: Map<Long, GoalEntity>, byId: Map<Long, TaskEntity>,
        blockingCount: Int, ar: Boolean
    ): ScoredTask {
        fun tr(a: String, e: String) = if (ar) a else e
        val reasons = mutableListOf<String>()
        val importance = t.priority.coerceIn(1, 5) * 20.0
        if (t.priority >= 4) reasons += tr("أهمية عالية", "High importance")
        val hours = t.dueAt?.let { (it - now) / 3_600_000.0 }
        val days = hours?.div(24.0)
        var urgency = when {
            hours == null -> 20.0
            hours <= 0 -> 100.0
            hours <= 24 -> 90.0
            hours <= 72 -> 70.0
            hours <= 168 -> 45.0
            else -> 20.0
        }
        if (hours != null && hours > 0 && t.estimatedMinutes > 0 && t.estimatedMinutes / 60.0 >= hours * 0.5) {
            urgency = (urgency + 10).coerceAtMost(100.0)
            reasons += tr("الوقت المتبقي قريب من المدة المقدّرة", "Little time left compared with the estimate")
        }
        val deadline = when {
            days == null -> 0.0
            days <= 0 -> 100.0
            days <= 1 -> 95.0
            days <= 3 -> 75.0
            days <= 7 -> 50.0
            days <= 14 -> 30.0
            else -> 10.0
        }
        if (days != null && days > 0 && days <= 3) reasons += tr("الموعد النهائي خلال ٣ أيام", "Deadline within 3 days")
        val goal = t.goalId?.let { goals[it] }
        val align = if (goal != null && goal.status != "DONE") 70.0 + (100 - goal.progress) * 0.3 else 0.0
        if (goal != null && goal.status != "DONE") reasons += tr("مرتبطة بهدف: ${goal.title}", "Linked to goal: ${goal.title}")

        var total = importance * 0.35 + urgency * 0.30 + deadline * 0.20 + align * 0.15
        if (hours != null && hours <= 0) { total = maxOf(total, 90.0); reasons += tr("متأخرة", "Overdue") }
        val dep = t.dependsOnTaskId?.let { byId[it] }
        if (dep != null && dep.status == "TODO") { total *= 0.85; reasons += tr("تنتظر مهمة: ${dep.title}", "Waiting on: ${dep.title}") }
        if (blockingCount > 0) { total += 8; reasons += tr("مهام أخرى تعتمد عليها", "Other tasks depend on it") }
        return ScoredTask(t, total.coerceIn(0.0, 100.0).toInt(), reasons)
    }
}

data class HabitStats(val streak: Int, val longest: Int, val ratePercent: Int, val total: Int, val doneThisPeriod: Boolean)

object HabitMath {
    fun idx(freq: String, d: LocalDate): Long =
        if (freq == "WEEKLY") (d.toEpochDay() + 3).floorDiv(7L) else d.toEpochDay()

    fun stats(h: HabitEntity, dates: Set<LocalDate>, today: LocalDate = Dates.today()): HabitStats {
        val periods = dates.map { idx(h.frequency, it) }.toSortedSet()
        val cur = idx(h.frequency, today)
        var streak = 0
        var p = if (cur in periods) cur else cur - 1
        while (p in periods) { streak++; p-- }
        var longest = 0; var run = 0; var prev: Long? = null
        for (x in periods) {
            val pv = prev
            run = if (pv != null && x == pv + 1) run + 1 else 1
            if (run > longest) longest = run
            prev = x
        }
        val window = if (h.frequency == "WEEKLY") 4 else 30
        val done = (0 until window).count { (cur - it) in periods }
        return HabitStats(streak, longest, done * 100 / window, dates.size, cur in periods)
    }
}
