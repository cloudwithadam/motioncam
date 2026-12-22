package dev.motioncam

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** A message read back from the ntfy topic. Times in millis. */
data class NtfyMsg(
    val id: String,
    val time: Long,
    val title: String,
    val message: String,
    val tags: List<String>,
    val attName: String? = null,
    val attUrl: String? = null,
    val attSize: Long = 0,
    val attExpires: Long = 0,
)

data class NtfyStatus(val lastOk: Long = 0, val lastError: String? = null, val lastErrorAt: Long = 0)

/** What the server says this visitor may still use today (from /v1/account). */
data class NtfyQuota(
    val messagesLimit: Long,
    val messagesRemaining: Long,
    val attachFileLimit: Long,
    val attachTotalLimit: Long,
    val attachRemaining: Long,
    val resetAt: Long,      // millis
    val fetchedAt: Long,
)

/** The server answered with an error status. 4xx errors other than 429 never succeed on retry. */
class NtfyHttpError(val http: Int, val reason: String) : IOException("HTTP $http: $reason")

/** Minimal ntfy client. Sends run on one background thread, in order, with retries. */
object Ntfy {
    private const val TAG = "Ntfy"
    private val exec = Executors.newSingleThreadExecutor()
    private val backoffMs = longArrayOf(5_000, 20_000, 60_000)
    private const val RATE_LIMIT_PAUSE_MS = 15 * 60_000L
    private const val QUOTA_MAX_AGE_MS = 60_000L

    private val _status = MutableStateFlow(NtfyStatus())
    val status: StateFlow<NtfyStatus> = _status

    private val _quota = MutableStateFlow<NtfyQuota?>(null)
    val quota: StateFlow<NtfyQuota?> = _quota

    /** After a 429, don't send anything until this time (wall clock). */
    @Volatile private var pausedUntil = 0L

    fun send(ctx: Context, title: String, message: String, priority: Int = 3, tags: String = "") {
        val app = ctx.applicationContext
        exec.execute {
            if (isPaused()) return@execute
            val p = Prefs(app)
            val body = withFooter(app, message).toByteArray()
            withRetry("send '$title'") {
                request(topicUrl(p), "POST", headers(title, priority, tags), body.size.toLong()) { it.write(body) }
            }
        }
    }

    /**
     * Uploads [file] as an attachment. Skipped (with a reason on the Status screen) when it is over the
     * attachment limit setting, or when the server says today's quota is used up.
     */
    fun sendFile(
        ctx: Context, file: File, title: String, message: String,
        tags: String = "", priority: Int = 4, deleteAfter: Boolean = false,
    ) {
        val app = ctx.applicationContext
        exec.execute {
            try {
                if (!file.exists() || isPaused()) return@execute
                val p = Prefs(app)
                val size = file.length()
                if (size > p.attachLimitBytes) {
                    fail("Skipped ${file.name}: ${mbText(size)} is over the ${p.attachLimitMb} MB limit")
                    return@execute
                }
                val q = runCatching { quotaFresh(app) }.getOrNull()
                if (q != null) {
                    if (q.messagesRemaining <= 0) { fail("ntfy daily message limit reached"); return@execute }
                    if (q.attachRemaining in 0 until size) {
                        fail("ntfy attachment space full (frees up as old ones expire)"); return@execute
                    }
                }
                val h = headers(title, priority, tags) + ("Filename" to file.name)
                // Message as a query parameter: headers can't carry UTF-8 (emoji, °) reliably.
                val url = topicUrl(p) + "?message=" + URLEncoder.encode(withFooter(app, message), "UTF-8")
                withRetry("upload ${file.name}") {
                    request(url, "PUT", h, size) { out -> file.inputStream().use { it.copyTo(out, 64 * 1024) } }
                }
                _quota.value = _quota.value?.copy(fetchedAt = 0) // re-read before the next upload
            } finally {
                if (deleteAfter) file.delete()
            }
        }
    }

    /** Reads this visitor's limits and what is left today. Blocking. */
    fun fetchQuota(ctx: Context): NtfyQuota {
        val p = Prefs(ctx)
        val c = URL("${p.server}/v1/account").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            if (c.responseCode !in 200..299) throw NtfyHttpError(c.responseCode, errorReason(c))
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val lim = o.optJSONObject("limits") ?: JSONObject()
            val st = o.optJSONObject("stats") ?: JSONObject()
            val q = NtfyQuota(
                messagesLimit = lim.optLong("messages", -1),
                messagesRemaining = st.optLong("messages_remaining", -1),
                attachFileLimit = lim.optLong("attachment_file_size", -1),
                attachTotalLimit = lim.optLong("attachment_total_size", -1),
                attachRemaining = st.optLong("attachment_total_size_remaining", -1),
                resetAt = st.optLong("reset_at", 0) * 1000,
                fetchedAt = System.currentTimeMillis(),
            )
            _quota.value = q
            return q
        } finally {
            c.disconnect()
        }
    }

    private fun quotaFresh(ctx: Context): NtfyQuota {
        val q = _quota.value
        return if (q != null && System.currentTimeMillis() - q.fetchedAt < QUOTA_MAX_AGE_MS) q else fetchQuota(ctx)
    }

    /**
     * Reads the topic's cached messages back from the server (ntfy.sh keeps about 12 h).
     * Blocking: call off the main thread. Newest first.
     */
    fun fetchHistory(ctx: Context, since: String = "12h"): List<NtfyMsg> {
        val p = Prefs(ctx)
        val url = "${p.server}/${URLEncoder.encode(p.topic, "UTF-8")}/json?poll=1&since=$since"
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            if (c.responseCode !in 200..299) throw NtfyHttpError(c.responseCode, errorReason(c))
            val out = ArrayList<NtfyMsg>()
            c.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    if (o.optString("event") != "message") continue
                    val tags = o.optJSONArray("tags")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
                    val att = o.optJSONObject("attachment")
                    out += NtfyMsg(
                        id = o.optString("id"),
                        time = o.optLong("time") * 1000,
                        title = o.optString("title"),
                        message = o.optString("message"),
                        tags = tags,
                        attName = att?.optString("name"),
                        attUrl = att?.optString("url"),
                        attSize = att?.optLong("size") ?: 0,
                        attExpires = (att?.optLong("expires") ?: 0) * 1000,
                    )
                }
            }
            return out.sortedByDescending { it.time }
        } finally {
            c.disconnect()
        }
    }

    /** Adds the phone status line (battery, power, Wi-Fi, storage...) to a message. */
    private fun withFooter(ctx: Context, message: String): String {
        val f = DeviceStats.footer(ctx)
        return if (f.isEmpty()) message else "$message\n\n$f"
    }

    private fun topicUrl(p: Prefs) = "${p.server}/${p.topic}"

    private fun isPaused(): Boolean {
        val left = pausedUntil - System.currentTimeMillis()
        if (left <= 0) return false
        Log.w(TAG, "Skipping send: rate limited for another ${left / 1000}s")
        return true
    }

    private fun fail(reason: String) {
        Log.w(TAG, reason)
        _status.value = _status.value.copy(lastError = reason, lastErrorAt = System.currentTimeMillis())
    }

    private fun headers(title: String, priority: Int, tags: String) = buildList {
        add("Title" to title)
        add("Priority" to priority.toString())
        if (tags.isNotEmpty()) add("Tags" to tags)
    }

    private fun withRetry(what: String, block: () -> Unit) {
        for (attempt in 0..backoffMs.size) {
            try {
                block()
                _status.value = _status.value.copy(lastOk = System.currentTimeMillis())
                return
            } catch (e: NtfyHttpError) {
                if (e.http == 429) {
                    pausedUntil = System.currentTimeMillis() + RATE_LIMIT_PAUSE_MS
                    fail("ntfy limit reached: ${e.reason}. Pausing sends for 15 min")
                    return
                }
                if (e.http in 400..499) { fail("ntfy refused $what: ${e.reason}"); return }
                fail("ntfy error: ${e.reason}")
            } catch (e: Exception) {
                fail("Can't reach ntfy: ${e.message ?: e}")
            }
            Log.w(TAG, "$what failed (attempt ${attempt + 1})")
            if (attempt < backoffMs.size) Thread.sleep(backoffMs[attempt])
        }
        Log.e(TAG, "$what gave up")
    }

    private fun request(
        url: String, method: String, headers: List<Pair<String, String>>,
        length: Long, writeBody: (OutputStream) -> Unit,
    ) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 120_000
            c.doOutput = true
            c.setFixedLengthStreamingMode(length)
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            try {
                c.outputStream.use(writeBody)
            } catch (e: IOException) {
                // The server may reject (e.g. 413) and close the connection while we are still sending.
                val code = runCatching { c.responseCode }.getOrNull()
                if (code != null && code !in 200..299) throw NtfyHttpError(code, errorReason(c))
                throw e
            }
            val code = c.responseCode
            if (code !in 200..299) throw NtfyHttpError(code, errorReason(c))
        } finally {
            c.disconnect()
        }
    }

    /** ntfy errors are JSON like {"code":41301,"http":413,"error":"..."}. */
    private fun errorReason(c: HttpURLConnection): String {
        val body = runCatching { c.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
        val msg = runCatching { JSONObject(body).optString("error") }.getOrNull()
        return (msg?.takeIf { it.isNotBlank() } ?: body.take(200)).ifBlank { "HTTP ${runCatching { c.responseCode }.getOrDefault(0)}" }
    }

    private fun mbText(bytes: Long) = "%.1f MB".format(bytes / 1048576.0)
}
