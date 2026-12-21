package dev.motioncam

import android.content.Context
import android.util.Log
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Minimal ntfy client. Everything runs on one background thread, in order, with retries. */
object Ntfy {
    private const val TAG = "Ntfy"
    private val exec = Executors.newSingleThreadExecutor()
    private val backoffMs = longArrayOf(5_000, 20_000, 60_000)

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

    private fun headers(title: String, priority: Int, tags: String) = buildList {
        add("Title" to title)
        add("Priority" to priority.toString())
        if (tags.isNotEmpty()) add("Tags" to tags)
    }

    private fun withRetry(what: String, block: () -> Unit) {
        for (attempt in 0..backoffMs.size) {
            try {
                block(); return
            } catch (e: Exception) {
                Log.w(TAG, "$what failed (attempt ${attempt + 1}): $e")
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
