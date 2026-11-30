package com.thesystem.ai.ai

import com.thesystem.ai.data.db.*
import com.thesystem.ai.domain.Dates
import org.json.JSONArray
import org.json.JSONObject

class ToolException(message: String) : Exception(message)

fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) opt(k)?.toString()?.trim()?.takeIf { it.isNotEmpty() } else null
fun JSONObject.lng(k: String): Long? = if (has(k) && !isNull(k)) (opt(k) as? Number)?.toLong() ?: opt(k)?.toString()?.toDoubleOrNull()?.toLong() else null
fun JSONObject.int(k: String): Int? = lng(k)?.toInt()
fun JSONObject.bool(k: String): Boolean? = if (has(k) && !isNull(k)) (opt(k) as? Boolean) ?: opt(k)?.toString()?.toBooleanStrictOrNull() else null
fun JSONObject.need(k: String): String = str(k) ?: throw ToolException("missing argument: $k")
inline fun <T> List<T>.toJsonArray(f: (T) -> JSONObject): JSONArray = JSONArray().also { a -> forEach { a.put(f(it)) } }

fun TaskEntity.json(): JSONObject = JSONObject().put("id", id).put("title", title).put("description", description)
    .put("due", Dates.iso(dueAt) ?: JSONObject.NULL).put("priority", priority).put("status", status).put("category", category)
    .put("estimated_minutes", estimatedMinutes).put("goal_id", goalId ?: JSONObject.NULL)
fun GoalEntity.json(): JSONObject = JSONObject().put("id", id).put("title", title).put("description", description)
    .put("target_date", Dates.iso(targetDate) ?: JSONObject.NULL).put("progress", progress).put("status", status)
fun MemoryEntity.json(): JSONObject = JSONObject().put("id", id).put("content", content).put("tag", tag)
fun ReminderEntity.json(): JSONObject = JSONObject().put("id", id).put("title", title).put("time", Dates.iso(triggerAt)).put("repeat_daily", repeatDaily)
fun WebsiteMonitorEntity.json(): JSONObject = JSONObject().put("id", id).put("url", url).put("interval_minutes", intervalMinutes)
    .put("last_status", lastStatus).put("last_changed", Dates.iso(lastChangedAt) ?: JSONObject.NULL)
