package dev.motioncam

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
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

/** Minimal ntfy client. Sends run on one background thread, in order, with retries. */
object Ntfy {
    private const val TAG = "Ntfy"
    private val exec = Executors.newSingleThreadExecutor()
    private val backoffMs = longArrayOf(5_000, 20_000, 60_000)

    private val _status = MutableStateFlow(NtfyStatus())
    val status: StateFlow<NtfyStatus> = _status

    fun send(ctx: Context, title: String, message: String, priority: Int = 3, tags: String = "") {
        val p = Prefs(ctx)
        val url = "${p.server}/${p.topic}"
        val body = message.toByteArray()
        exec.execute {
            withRetry("send '$title'") {
                request(url, "POST", headers(title, priority, tags), body.size.toLong()) { it.write(body) }
            }
        }
    }

    fun sendFile(ctx: Context, file: File, title: String, message: String, tags: String = "") {
        val p = Prefs(ctx)
        val url = "${p.server}/${p.topic}"
        exec.execute {
            if (!file.exists()) return@execute
            val h = headers(title, 4, tags) + ("Filename" to file.name) + ("Message" to message)
            withRetry("upload ${file.name}") {
                request(url, "PUT", h, file.length()) { out -> file.inputStream().use { it.copyTo(out, 64 * 1024) } }
            }
        }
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
            if (c.responseCode !in 200..299) throw RuntimeException("HTTP ${c.responseCode}")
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
            } catch (e: Exception) {
                Log.w(TAG, "$what failed (attempt ${attempt + 1}): $e")
                _status.value = _status.value.copy(lastError = e.message ?: e.toString(), lastErrorAt = System.currentTimeMillis())
                if (attempt < backoffMs.size) Thread.sleep(backoffMs[attempt])
            }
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
            c.outputStream.use(writeBody)
            val code = c.responseCode
            if (code !in 200..299) {
                val err = c.errorStream?.bufferedReader()?.use { it.readText() }?.take(300)
                throw RuntimeException("HTTP $code $err")
            }
        } finally {
            c.disconnect()
        }
    }
}
