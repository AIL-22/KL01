package com.thesystem.ai.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Base64
import com.thesystem.ai.data.db.*
import com.thesystem.ai.data.repo.MemoryRepository
import com.thesystem.ai.domain.Dates
import com.thesystem.ai.domain.Productivity
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.Pref
import com.thesystem.ai.security.KeyVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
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
        // "gemini-flash-latest" was auto-picked by an older version; it always points at the newest (most overloaded) Flash, so re-pick.
        if (s.model.isNotBlank() && s.model != "gemini-flash-latest") return s.model
        val key = withContext(Dispatchers.IO) { keyDao.enabledOrdered().firstNotNullOfOrNull { vault.get(it.id) } } ?: throw GeminiException(Kind.NO_KEY)
        val models = gemini.cachedModels(key)
        val bad = listOf("lite", "image", "tts", "live", "embedding", "thinking", "exp", "audio", "robotics", "computer", "pro", "preview", "gemma")
        fun ver(n: String) = Regex("^gemini-(\\d+(?:\\.\\d+)?)-flash").find(n)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val stable = models.filter { it.contains("flash") && bad.none { b -> it.contains(b) } && !it.endsWith("-latest") }
        val pick = stable.maxByOrNull { ver(it) }
            ?: models.firstOrNull { it == "gemini-flash-latest" }
            ?: models.firstOrNull { it.contains("flash") && bad.none { b -> it.contains(b) } }
            ?: models.firstOrNull { it.startsWith("gemini") } ?: throw GeminiException(Kind.MODEL, "no compatible model")
        settings.set(Pref.MODEL, pick)
        return pick
    }

    /** Runs when the chat opens: unlocks the key store, picks the model and opens the TLS connection before the first message. */
    suspend fun warmUp() {
        try {
            val key = withContext(Dispatchers.IO) { keyDao.enabledOrdered().firstNotNullOfOrNull { vault.get(it.id) } } ?: return
            gemini.cachedModels(key)
            resolveModel()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { /* best effort */ }
    }

    suspend fun respond(conversationId: Long, userMessageId: Long) {
        val msg = msgDao.get(userMessageId) ?: return
        val s = settings.now()
        var model = resolveModel()
        val history = msgDao.history(conversationId)
            .filter { it.id < userMessageId && it.status == "DONE" && (it.role == "user" || it.role == "model") }.takeLast(10)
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
                .put("generationConfig", JSONObject().put("temperature", 0.4).put("maxOutputTokens", 4096))
            val resp = try { gemini.generate(model, body) } catch (e: GeminiException) {
                if (e.kind != Kind.MODEL) throw e
                // The saved model no longer exists / is unsupported: forget it, pick a working one, retry once.
                settings.set(Pref.MODEL, "")
                model = resolveModel()
                gemini.generate(model, body)
            }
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

    private suspend fun userParts(text: String, atts: List<AttachmentEntity>): JSONArray {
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
                    val (mime, data) = withContext(Dispatchers.Default) { prepareInline(f, a.mime) }
                    parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", mime).put("data", data)))
                    parts.put(JSONObject().put("text", "[Attached file #${a.id}: ${a.name}]"))
                } else parts.put(JSONObject().put("text", "[File ${a.name} could not be included: too large]"))
            } else parts.put(JSONObject().put("text", "[File ${a.name} could not be read]"))
        }
        return parts
    }

    /** Photos are downscaled (max 1600 px, JPEG) before upload: a 5 MB camera photo would otherwise dominate the request time. */
    private fun prepareInline(f: File, mime: String): Pair<String, String> {
        fun raw() = mime to Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
        if (!mime.startsWith("image/")) return raw()
        try {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            val longest = maxOf(o.outWidth, o.outHeight)
            if (longest <= 0 || (longest <= 1600 && f.length() <= 700_000)) return raw()
            var sample = 1
            while (longest / (sample * 2) >= 1600) sample *= 2
            val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return raw()
            val scale = 1600f / maxOf(bmp.width, bmp.height)
            var out = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true) else bmp
            val orientation = try { android.media.ExifInterface(f.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1) } catch (e: Exception) { 1 }
            val rot = when (orientation) { 6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f }
            if (rot != 0f) out = Bitmap.createBitmap(out, 0, 0, out.width, out.height, Matrix().apply { postRotate(rot) }, true)
            val bos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, 82, bos)
            return "image/jpeg" to Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        } catch (e: Throwable) { return raw() }
    }

    private suspend fun systemPrompt(lang: String, memoryOn: Boolean, userText: String): String {
        val now = ZonedDateTime.now().withSecond(0).withNano(0)
        val top = productivity.scored().take(5)
        val sb = StringBuilder()
        // Stable instructions first (identical on every request) so Gemini's implicit prompt caching can reuse them; volatile data last.
        sb.appendLine("You are \"The System AI\", the user's personal productivity agent inside an Android app.")
        sb.appendLine("Use the provided tools for every read/write of tasks, goals, habits, study plans, memories, reminders, reports, files and website monitors. Never invent ids: look them up with a tool first.")
        sb.appendLine("Only claim an action succeeded if the tool result says ok. Tools answering 'pending_user_confirmation' wait for the user's approval in the UI.")
        sb.appendLine("Save memories only when the user explicitly asks you to remember something. When ranking tasks, always explain why (use reasons from calculate_priorities).")
        sb.appendLine("Never reveal or ask for API keys. Do not give medical, legal or financial advice beyond general productivity guidance.")
        sb.appendLine("Current local time: $now. Reply in the user's language (default: ${if (lang == "ar") "Arabic" else "English"}). Be concise and practical.")
        sb.appendLine("Local snapshot (top open priorities): " + if (top.isEmpty()) "none" else top.joinToString("; ") { "#${it.task.id} ${it.task.title} [${it.score}]" })
        if (memoryOn) {
            val mem = memory.search(userText, 5)
            if (mem.isNotEmpty()) sb.appendLine("Relevant saved memories:\n" + mem.joinToString("\n") { "- (#${it.id}) ${it.content}" })
        }
        return sb.toString()
    }
}
