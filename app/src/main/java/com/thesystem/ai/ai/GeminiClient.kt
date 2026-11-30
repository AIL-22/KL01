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
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class Kind { NO_KEY, INVALID_KEY, RATE_LIMIT, QUOTA, NETWORK, MODEL, API, BLOCKED }

class GeminiException(val kind: Kind, val detail: String = "", val code: Int = 0) : Exception("$kind: $detail")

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
        .connectTimeout(30, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val base = "https://generativelanguage.googleapis.com/v1beta"
    private val jsonType = "application/json".toMediaType()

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

    private fun isTransient(e: GeminiException) = e.code == 500 || e.code == 503 || e.code == 504

    private suspend fun callOnce(model: String, secret: String, body: JSONObject): JSONObject {
        val req = Request.Builder().url("$base/models/$model:generateContent")
            .header("x-goog-api-key", secret)   // header, not URL: keys never appear in URLs or logs
            .post(body.toString().toRequestBody(jsonType)).build()
        return exec(req)
    }

    /** Retries temporary server-side failures (503 "high demand", 500, 504) with a short backoff. */
    private suspend fun callWithRetry(model: String, secret: String, body: JSONObject): JSONObject {
        var attempt = 0
        while (true) {
            try { return callOnce(model, secret, body) }
            catch (e: GeminiException) {
                if (!isTransient(e) || ++attempt >= 3) throw e
                delay(1500L * attempt)
            }
        }
    }

    /** Other free-tier Gemini models (flash / flash-lite only, no pro or preview) to try when the chosen one is overloaded. */
    private suspend fun fallbackModels(secret: String, current: String): List<String> {
        val bad = listOf("image", "tts", "live", "embedding", "exp", "audio", "robotics", "computer", "gemma", "aqa", "learnlm", "pro", "preview")
        val all = try { listModels(secret) } catch (e: GeminiException) { return emptyList() }
        val cands = all.filter { it != current && it.startsWith("gemini") && bad.none { b -> it.contains(b) } }
        return (cands.filter { it.contains("flash") && !it.contains("lite") } + cands.filter { it.contains("lite") }).take(2)
    }

    /** Sends the request with the best available key; falls over to the next enabled key only when a key itself fails. */
    suspend fun generate(model: String, body: JSONObject): JSONObject {
        val keys = keyDao.enabledOrdered()
        if (keys.isEmpty()) throw GeminiException(Kind.NO_KEY)
        var last: GeminiException? = null
        for (k in keys) {
            val secret = vault.get(k.id) ?: continue
            try {
                val r = try {
                    callWithRetry(model, secret, body)
                } catch (e: GeminiException) {
                    if (!isTransient(e)) throw e
                    // The chosen model is overloaded: try other available models before giving up.
                    var found: JSONObject? = null
                    var err: GeminiException = e
                    for (m in fallbackModels(secret, model)) {
                        try { found = callWithRetry(m, secret, body); break }
                        catch (e2: GeminiException) { if (!isTransient(e2)) throw e2; err = e2 }
                    }
                    found ?: throw GeminiException(Kind.API, "الخدمة مزدحمة حاليًا، حاول بعد قليل.", err.code)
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
        val resp = try { http.newCall(req).await() } catch (e: IOException) { throw GeminiException(Kind.NETWORK, e.javaClass.simpleName) }
        resp.use { r ->
            val text = r.body?.string().orEmpty()
            if (r.isSuccessful) {
                try { JSONObject(text) } catch (e: JSONException) { throw GeminiException(Kind.API, "invalid response") }
            } else throw mapError(r.code, text)
        }
    }

    private fun mapError(code: Int, body: String): GeminiException {
        val err = try { JSONObject(body).optJSONObject("error") } catch (e: Exception) { null }
        val msg = (err?.optString("message") ?: "").take(300)
        val kind = when {
            code == 400 && msg.contains("API key", true) -> Kind.INVALID_KEY
            code == 400 && (msg.contains("not found", true) || msg.contains("not supported", true)) -> Kind.MODEL
            code == 401 || code == 403 -> Kind.INVALID_KEY
            code == 404 -> Kind.MODEL
            code == 429 -> if (msg.contains("quota", true)) Kind.QUOTA else Kind.RATE_LIMIT
            else -> Kind.API
        }
        return GeminiException(kind, msg, code)
    }
}
