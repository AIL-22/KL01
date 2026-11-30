package com.thesystem.ai.ai

import com.thesystem.ai.data.db.ApiKeyDao
import com.thesystem.ai.security.KeyVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class Kind { NO_KEY, INVALID_KEY, RATE_LIMIT, QUOTA, NETWORK, MODEL, API, BLOCKED }

class GeminiException(
    val kind: Kind, val detail: String = "", val code: Int = 0, val retryAfterMs: Long = 0
) : Exception("$kind: $detail")

private suspend fun Call.await(): Response = suspendCancellableCoroutine { c ->
    c.invokeOnCancellation { cancel() }   // lets the "stop generation" button abort the HTTP request
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (c.isActive) c.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { if (c.isActive) c.resume(response) else response.close() }
    })
}

@Singleton
class GeminiClient @Inject constructor(private val keyDao: ApiKeyDao, private val vault: KeyVault) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val base = "https://generativelanguage.googleapis.com/v1beta"
    private val jsonType = "application/json".toMediaType()

    @Volatile private var modelCache: Pair<Long, List<String>>? = null            // model list, cached for 6 hours
    private val thinkVariant = ConcurrentHashMap<String, Int>()                   // per model: 0 = budget 0, 1 = level minimal, 2 = none
    @Volatile private var preferred: Pair<String, Long>? = null                   // a fallback model that worked recently

    /** Models usable with generateContent for the given key (names without the "models/" prefix). */
    suspend fun listModels(secret: String): List<String> {
        val out = mutableListOf<String>()
        var token: String? = null
        do {
            val url = "$base/models?pageSize=100" + (token?.let { "&pageToken=$it" } ?: "")
            val json = exec(Request.Builder().url(url).header("x-goog-api-key", secret).get().build())
            val arr = json.optJSONArray("models")
            if (arr != null) for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                val methods = m.optJSONArray("supportedGenerationMethods")
                var ok = false
                if (methods != null) for (j in 0 until methods.length()) if (methods.getString(j) == "generateContent") ok = true
                if (ok) out += m.optString("name").removePrefix("models/")
            }
            token = json.optString("nextPageToken").ifBlank { null }
        } while (token != null)
        return out
    }

    suspend fun cachedModels(secret: String): List<String> {
        val c = modelCache
        if (c != null && System.currentTimeMillis() - c.first < 6 * 3600_000L) return c.second
        val l = listModels(secret)
        modelCache = System.currentTimeMillis() to l
        return l
    }

    private fun isTransient(e: GeminiException) = e.code == 408 || e.code == 500 || e.code == 503 || e.code == 504
    private fun isLimit(e: GeminiException) = e.kind == Kind.RATE_LIMIT || e.kind == Kind.QUOTA
    private fun fallbackable(e: GeminiException) = isTransient(e) || isLimit(e)

    /** Thinking makes Flash models several times slower; turn it off. Variants are tried until the model accepts one. */
    private fun setThinking(body: JSONObject, variant: Int) {
        val gc = body.optJSONObject("generationConfig") ?: JSONObject().also { body.put("generationConfig", it) }
        gc.remove("thinkingConfig")
        when (variant) {
            0 -> gc.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            1 -> gc.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
        }
    }

    private suspend fun callOnce(model: String, secret: String, body: JSONObject): JSONObject {
        var v = thinkVariant[model] ?: 0
        while (true) {
            setThinking(body, v)
            val req = Request.Builder().url("$base/models/$model:generateContent")
                .header("x-goog-api-key", secret)   // header, not URL: keys never appear in URLs or logs
                .post(body.toString().toRequestBody(jsonType)).build()
            try {
                val r = exec(req)
                thinkVariant[model] = v
                return r
            } catch (e: GeminiException) {
                if (e.code == 400 && v < 2 && e.detail.contains("think", true)) { v++; continue }
                throw e
            }
        }
    }

    /** Retries temporary failures (timeout, 500/503/504) with backoff and short per-minute rate limits (429) once. */
    private suspend fun callWithRetry(model: String, secret: String, body: JSONObject, maxAttempts: Int): JSONObject {
        var attempt = 0
        while (true) {
            try { return callOnce(model, secret, body) }
            catch (e: GeminiException) {
                attempt++
                val wait: Long = when {
                    isTransient(e) && attempt < maxAttempts -> 1500L * attempt
                    e.kind == Kind.RATE_LIMIT && e.retryAfterMs > 0 && e.retryAfterMs <= 8000 && attempt < 2 -> e.retryAfterMs + 300
                    else -> throw e
                }
                delay(wait)
            }
        }
    }

    /** Other free-tier Gemini models (flash / flash-lite only, no pro or preview) with their own capacity and quota. */
    private suspend fun fallbackModels(secret: String, current: String): List<String> {
        val bad = listOf("image", "tts", "live", "embedding", "exp", "audio", "robotics", "computer", "gemma", "aqa", "learnlm", "pro", "preview")
        val all = try { cachedModels(secret) } catch (e: GeminiException) { return emptyList() }
        val cands = all.filter { it != current && it.startsWith("gemini") && bad.none { b -> it.contains(b) } }
        val lite = cands.filter { it.contains("lite") }
        val flash = cands.filter { it.contains("flash") && !it.contains("lite") }
        return (if (current.contains("lite")) flash + lite else lite + flash).take(2)
    }

    private fun summarize(e: GeminiException): GeminiException =
        if (isTransient(e)) GeminiException(
            Kind.API,
            if (e.code == 408) "انتهت مهلة الرد من Gemini، حاول مرة أخرى." else "خدمة Gemini مزدحمة حاليًا، حاول بعد قليل.",
            e.code
        ) else e

    /** Sends the request with the best available key; falls over to the next enabled key only when a key itself fails. */
    suspend fun generate(model: String, body: JSONObject): JSONObject {
        val keys = keyDao.enabledOrdered()
        if (keys.isEmpty()) throw GeminiException(Kind.NO_KEY)
        var last: GeminiException? = null
        for (k in keys) {
            val secret = withContext(Dispatchers.IO) { vault.get(k.id) } ?: continue   // Keystore decryption must not run on the UI thread
            try {
                val pref = preferred
                val first = if (pref != null && System.currentTimeMillis() < pref.second) pref.first else model
                val r = try {
                    callWithRetry(first, secret, body, if (first == model) 3 else 2).also { if (first == model) preferred = null }
                } catch (e: GeminiException) {
                    if (!fallbackable(e)) throw e
                    // The chosen model is overloaded or out of quota: quotas and capacity are per model, so try the others.
                    var found: JSONObject? = null
                    var err: GeminiException = e
                    for (m in (listOf(model) + fallbackModels(secret, model)).filter { it != first }.distinct()) {
                        try {
                            found = callWithRetry(m, secret, body, 2)
                            preferred = if (m == model) null else (m to (System.currentTimeMillis() + 3 * 60_000L))
                            break
                        } catch (e2: GeminiException) {
                            if (!fallbackable(e2)) throw e2
                            err = e2
                        }
                    }
                    found ?: throw summarize(err)
                }
                keyDao.setStatus(k.id, "OK", System.currentTimeMillis(), null)
                return r
            } catch (e: GeminiException) {
                last = e
                if (isTransient(e)) throw e   // server overload says nothing about the key itself
                keyDao.setStatus(k.id, statusOf(e.kind), System.currentTimeMillis(), e.kind.name)
                if (e.kind == Kind.INVALID_KEY || e.kind == Kind.RATE_LIMIT || e.kind == Kind.QUOTA) continue
                throw e
            }
        }
        throw last ?: GeminiException(Kind.NO_KEY)
    }

    fun statusOf(k: Kind): String = when (k) {
        Kind.INVALID_KEY -> "INVALID"; Kind.RATE_LIMIT -> "RATE_LIMITED"; Kind.QUOTA -> "QUOTA"
        Kind.NETWORK -> "NETWORK"; else -> "ERROR"
    }

    private suspend fun exec(req: Request): JSONObject = withContext(Dispatchers.IO) {
        val resp = try { http.newCall(req).await() }
        catch (e: SocketTimeoutException) { throw GeminiException(Kind.API, "timeout", 408) }
        catch (e: IOException) { throw GeminiException(Kind.NETWORK, e.javaClass.simpleName) }
        resp.use { r ->
            val text = try { r.body?.string().orEmpty() }
            catch (e: SocketTimeoutException) { throw GeminiException(Kind.API, "timeout", 408) }
            catch (e: IOException) { throw GeminiException(Kind.NETWORK, e.javaClass.simpleName) }
            if (r.isSuccessful) {
                try { JSONObject(text) } catch (e: JSONException) { throw GeminiException(Kind.API, "invalid response") }
            } else throw mapError(r.code, text)
        }
    }

    private fun mapError(code: Int, body: String): GeminiException {
        val err = try { JSONObject(body).optJSONObject("error") } catch (e: Exception) { null }
        val msg = (err?.optString("message") ?: "").take(300)
        var retryMs = 0L
        if (code == 429) Regex("\"retryDelay\"\\s*:\\s*\"([0-9.]+)s\"").find(body)?.groupValues?.get(1)?.toDoubleOrNull()?.let { retryMs = (it * 1000).toLong() }
        val kind = when {
            code == 400 && msg.contains("API key", true) -> Kind.INVALID_KEY
            code == 400 && (msg.contains("not found", true) || msg.contains("not supported", true)) -> Kind.MODEL
            code == 401 || code == 403 -> Kind.INVALID_KEY
            code == 404 -> Kind.MODEL
            code == 429 -> if (body.contains("PerDay") || msg.contains("limit: 0")) Kind.QUOTA else Kind.RATE_LIMIT
            else -> Kind.API
        }
        return GeminiException(kind, msg, code, retryMs)
    }
}
