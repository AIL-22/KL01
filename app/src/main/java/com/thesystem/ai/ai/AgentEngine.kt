package com.thesystem.ai.ai

import android.util.Base64
import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.MemoryRepository
import com.thesystem.ai.domain.Dates
import com.thesystem.ai.domain.Productivity
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.Pref
import com.thesystem.ai.security.KeyVault
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Agent loop: message -> relevant local context -> Gemini -> tool calls -> validated local execution
 * -> tool results back to Gemini -> final answer -> saved locally.
 */
@Singleton
class AgentEngine @Inject constructor(
    private val gemini: GeminiClient, private val tools: AgentTools, private val memory: MemoryRepository,
    private val msgDao: MessageDao, private val attDao: AttachmentDao, private val actionDao: ActionDao,
    private val keyDao: ApiKeyDao, private val vault: KeyVault,
    private val productivity: Productivity, private val settings: AppSettings
) {
    companion object { const val MAX_STEPS = 6 }

    suspend fun resolveModel(): String {
        val s = settings.now()
        if (s.model.isNotBlank()) return s.model
        val key = keyDao.enabledOrdered().firstNotNullOfOrNull { vault.get(it.id) } ?: throw GeminiException(Kind.NO_KEY)
        val models = gemini.listModels(key)
        val bad = listOf("lite", "image", "tts", "live", "embedding", "thinking", "exp", "audio", "robotics", "computer")
        val pick = models.firstOrNull { it == "gemini-flash-latest" }
            ?: models.firstOrNull { it.contains("flash") && bad.none { b -> it.contains(b) } }
            ?: models.firstOrNull { it.startsWith("gemini") } ?: throw GeminiException(Kind.MODEL, "no compatible model")
        settings.set(Pref.MODEL, pick)
        return pick
    }

    suspend fun respond(conversationId: Long, userMessageId: Long) {
        val msg = msgDao.get(userMessageId) ?: return
        val s = settings.now()
        val model = resolveModel()
        val history = msgDao.history(conversationId)
            .filter { it.id < userMessageId && it.status == "DONE" && (it.role == "user" || it.role == "model") }.takeLast(14)
        val atts = attDao.byMessage(userMessageId)

        val contents = JSONArray()
        history.forEach {
            val t = it.text + (it.attachmentNames?.let { n -> "\n[attachments: $n]" } ?: "")
            contents.put(JSONObject().put("role", it.role).put("parts", JSONArray().put(JSONObject().put("text", t))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", userParts(msg.text, atts)))
        val system = systemPrompt(s.language, s.memoryEnabled, msg.text)

        var steps = 0
        var answer: String? = null
        while (answer == null) {
            if (++steps > MAX_STEPS) { answer = "…"; break }
            val body = JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
                .put("contents", contents)
                .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools.declarations())))
                .put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "AUTO")))
                .put("generationConfig", JSONObject().put("temperature", 0.4))
            val resp = gemini.generate(model, body)
            val cand = resp.optJSONArray("candidates")?.optJSONObject(0)
            val content = cand?.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            if (parts == null || parts.length() == 0) {
                val why = resp.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty().ifBlank { cand?.optString("finishReason").orEmpty() }
                throw GeminiException(Kind.BLOCKED, why)
            }
            val calls = (0 until parts.length()).mapNotNull { parts.getJSONObject(it).optJSONObject("functionCall") }
            if (calls.isEmpty()) {
                answer = (0 until parts.length()).map { parts.getJSONObject(it) }
                    .filter { !it.optBoolean("thought", false) && it.has("text") }.joinToString("") { it.optString("text") }.ifBlank { "…" }
            } else {
                contents.put(content!!) // keep the model turn exactly as returned (needed for function calling)
                val responses = JSONArray()
                for (c in calls) {
                    val name = c.optString("name")
                    val result = runTool(conversationId, name, c.optJSONObject("args") ?: JSONObject())
                    responses.put(JSONObject().put("functionResponse", JSONObject().put("name", name).put("response", result)))
                }
                contents.put(JSONObject().put("role", "user").put("parts", responses))
            }
        }
        msgDao.insert(MessageEntity(conversationId = conversationId, role = "model", text = answer ?: "…"))
        msgDao.setStatus(userMessageId, "DONE", null)
    }

    private suspend fun runTool(cid: Long, name: String, args: JSONObject): JSONObject = try {
        if (tools.needsConfirmation(name)) {
            tools.validate(name, args)
            val summary = tools.describe(name, args)
            actionDao.insert(AgentActionEntity(conversationId = cid, toolName = name, argsJson = args.toString(), summary = summary, status = "PENDING"))
            JSONObject().put("ok", true).put("status", "pending_user_confirmation")
                .put("note", "The user must approve this in the app first. Do not say it was done; say it is waiting for approval.")
        } else tools.execute(name, args)
    } catch (e: ToolException) {
        JSONObject().put("ok", false).put("error", e.message ?: "invalid")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        JSONObject().put("ok", false).put("error", "tool failed")
    }

    private fun userParts(text: String, atts: List<AttachmentEntity>): JSONArray {
        val parts = JSONArray()
        parts.put(JSONObject().put("text", text.ifBlank { "Please analyze the attached file(s)." }))
        var budget = 15L * 1024 * 1024
        for (a in atts) {
            val txt = a.extractedText
            if (!txt.isNullOrBlank()) {
                val body = if (txt.length > 60_000) txt.take(60_000) + "\n[...truncated]" else txt
                parts.put(JSONObject().put("text", "[Attached file #${a.id}: ${a.name}]\n$body"))
            } else if (a.mime.startsWith("image/") || a.mime == "application/pdf") {
                val f = File(a.path)
                if (f.exists() && a.sizeBytes <= budget) {
                    budget -= a.sizeBytes
                    parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", a.mime).put("data", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))))
                    parts.put(JSONObject().put("text", "[Attached file #${a.id}: ${a.name}]"))
                } else parts.put(JSONObject().put("text", "[File ${a.name} could not be included: too large]"))
            } else parts.put(JSONObject().put("text", "[File ${a.name} could not be read]"))
        }
        return parts
    }

    private suspend fun systemPrompt(lang: String, memoryOn: Boolean, userText: String): String {
        val now = ZonedDateTime.now()
        val top = productivity.scored().take(5)
        val sb = StringBuilder()
        sb.appendLine("You are \"The System AI\", the user's personal productivity agent inside an Android app.")
        sb.appendLine("Current local time: $now. Reply in the user's language (default: ${if (lang == "ar") "Arabic" else "English"}). Be concise and practical.")
        sb.appendLine("Use the provided tools for every read/write of tasks, goals, habits, study plans, memories, reminders, reports, files and website monitors. Never invent ids: look them up with a tool first.")
        sb.appendLine("Only claim an action succeeded if the tool result says ok. Tools answering 'pending_user_confirmation' wait for the user's approval in the UI.")
        sb.appendLine("Save memories only when the user explicitly asks you to remember something. When ranking tasks, always explain why (use reasons from calculate_priorities).")
        sb.appendLine("Never reveal or ask for API keys. Do not give medical, legal or financial advice beyond general productivity guidance.")
        sb.appendLine("Local snapshot (top open priorities): " + if (top.isEmpty()) "none" else top.joinToString("; ") { "#${it.task.id} ${it.task.title} [${it.score}]" })
        if (memoryOn) {
            val mem = memory.search(userText, 5)
            if (mem.isNotEmpty()) sb.appendLine("Relevant saved memories:\n" + mem.joinToString("\n") { "- (#${it.id}) ${it.content}" })
        }
        return sb.toString()
    }
}
