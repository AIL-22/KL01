package com.thesystem.ai.ai

import com.thesystem.ai.data.db.MonitorDao
import com.thesystem.ai.data.db.WebsiteMonitorEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Polite change detection: robots.txt, ETag / Last-Modified, SHA-256, one request per check. */
@Singleton
class WebsiteChecker @Inject constructor(private val dao: MonitorDao) {
    enum class Outcome { FIRST, CHANGED, UNCHANGED, BLOCKED, ERROR }
    data class Result(val outcome: Outcome, val detail: String? = null)

    companion object {
        private const val UA = "TheSystemAI/1.0 (personal website monitor)"
        const val MIN_INTERVAL_MINUTES = 60
        private const val MAX_BYTES = 2_000_000L

        /** Returns a normalized public https URL or null if it is not acceptable. */
        fun validate(raw: String): String? {
            val t = raw.trim().let { if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "https://$it" }
            val u = t.toHttpUrlOrNull() ?: return null
            if (u.scheme != "https") return null
            val h = u.host.lowercase()
            val local = h == "localhost" || h.endsWith(".local") || h.endsWith(".internal") || h.startsWith("127.") ||
                h.startsWith("10.") || h.startsWith("192.168.") || h.startsWith("169.254.") || h == "0.0.0.0" || h == "[::1]" ||
                Regex("^172\\.(1[6-9]|2\\d|3[01])\\..*").matches(h) || !h.contains('.')
            return if (local) null else u.toString()
        }
    }

    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true).build()

    suspend fun check(m: WebsiteMonitorEntity): Result = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val url = m.url.toHttpUrlOrNull() ?: return@withContext fail(m, now, "bad url")
        try {
            if (!robotsAllows(url)) {
                dao.update(m.copy(lastCheckedAt = now, lastStatus = "BLOCKED"))
                return@withContext Result(Outcome.BLOCKED)
            }
            val rb = Request.Builder().url(url).header("User-Agent", UA).get()
            m.etag?.let { rb.header("If-None-Match", it) }
            m.lastModified?.let { rb.header("If-Modified-Since", it) }
            http.newCall(rb.build()).execute().use { r ->
                if (r.code == 304) { dao.update(m.copy(lastCheckedAt = now, lastStatus = "UNCHANGED")); return@withContext Result(Outcome.UNCHANGED) }
                if (!r.isSuccessful) return@withContext fail(m, now, "HTTP ${r.code}")
                val src = r.body?.source() ?: return@withContext fail(m, now, "empty")
                src.request(MAX_BYTES)
                val bytes = src.buffer.snapshot().toByteArray().let { if (it.size > MAX_BYTES) it.copyOf(MAX_BYTES.toInt()) else it }
                val isHtml = (r.header("Content-Type") ?: "").contains("html", true)
                val text = String(bytes, Charsets.UTF_8)
                val norm = if (isHtml) text
                    .replace(Regex("(?is)<script.*?</script>|<style.*?</style>|<!--.*?-->"), " ")
                    .replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim() else text
                val hash = MessageDigest.getInstance("SHA-256").digest(norm.toByteArray()).joinToString("") { "%02x".format(it) }
                val first = m.lastHash == null
                val changed = !first && hash != m.lastHash
                dao.update(m.copy(
                    etag = r.header("ETag"), lastModified = r.header("Last-Modified"), lastHash = hash, lastCheckedAt = now,
                    lastChangedAt = if (changed) now else m.lastChangedAt,
                    lastStatus = if (changed) "CHANGED" else if (first) "NEW" else "UNCHANGED"
                ))
                Result(if (first) Outcome.FIRST else if (changed) Outcome.CHANGED else Outcome.UNCHANGED)
            }
        } catch (e: Exception) { fail(m, now, e.javaClass.simpleName) }
    }

    private suspend fun fail(m: WebsiteMonitorEntity, now: Long, why: String): Result {
        dao.update(m.copy(lastCheckedAt = now, lastStatus = "ERROR")); return Result(Outcome.ERROR, why)
    }

    private fun robotsAllows(url: HttpUrl): Boolean {
        val robots = url.newBuilder().encodedPath("/robots.txt").query(null).fragment(null).build()
        val body = try {
            http.newCall(Request.Builder().url(robots).header("User-Agent", UA).build()).execute().use { r ->
                if (!r.isSuccessful) return true
                r.body?.source()?.let { it.request(200_000); it.buffer.snapshot().utf8() } ?: return true
            }
        } catch (e: Exception) { return true }
        var applies = false; var groupHasRules = false
        var bestLen = -1; var allowed = true
        val path = url.encodedPath
        for (raw in body.lines()) {
            val line = raw.substringBefore('#').trim()
            val i = line.indexOf(':'); if (i < 0) continue
            val k = line.substring(0, i).trim().lowercase(); val v = line.substring(i + 1).trim()
            when (k) {
                "user-agent" -> { if (groupHasRules) { applies = false; groupHasRules = false }; if (v == "*" || v.lowercase().contains("thesystemai")) applies = true }
                "disallow", "allow" -> {
                    groupHasRules = true
                    if (!applies || v.isEmpty()) continue
                    val pat = v.removeSuffix("*").removeSuffix("$")
                    if (path.startsWith(pat) && pat.length >= bestLen) {
                        if (pat.length > bestLen || k == "allow") allowed = k == "allow"
                        bestLen = pat.length
                    }
                }
            }
        }
        return allowed
    }
}
