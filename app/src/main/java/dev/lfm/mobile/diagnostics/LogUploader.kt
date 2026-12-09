package dev.lfm.mobile.diagnostics

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPOutputStream

/**
 * Sends queued diagnostic events to the user's own log collector (tools/log-collector on their laptop, usually reached
 * through Tailscale). It is off by default, HTTPS only, and only sends to the URL the user typed.
 * Events that fail to send stay on disk and go on the next attempt; the collector ignores ids it already has.
 */
object LogUploader {
    data class Status(val enabled: Boolean = false, val url: String = "", val hasToken: Boolean = false,
        val lastSentAt: Long = 0, val lastSentCount: Int = 0, val pendingBytes: Long = 0, val lastError: String? = null)

    private const val BATCH_BYTES = 512 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val mutable = MutableStateFlow(Status())
    val status = mutable.asStateFlow()
    private lateinit var prefs: android.content.SharedPreferences
    private var loop: Job? = null

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("diagnostics", 0)
        val enabled = prefs.getBoolean("upload", false)
        EventLog.queueForUpload = enabled
        mutable.update { it.copy(enabled = enabled, url = prefs.getString("url", "") ?: "", hasToken = !prefs.getString("token", "").isNullOrEmpty()) }
        loop = scope.launch { run() }
    }

    /** Saves the endpoint. Returns an error message, or null if it was accepted. */
    fun configure(url: String, token: String?): String? {
        val clean = url.trim().trimEnd('/')
        if (clean.isNotEmpty() && !clean.startsWith("https://")) return "Use the https:// address from tailscale serve"
        val edit = prefs.edit().putString("url", clean)
        if (token != null) edit.putString("token", token.trim())
        edit.apply()
        mutable.update { it.copy(url = clean, hasToken = !prefs.getString("token", "").isNullOrEmpty(), lastError = null) }
        return null
    }

    fun setEnabled(on: Boolean) {
        val was = prefs.getBoolean("upload", false)
        prefs.edit().putBoolean("upload", on).apply()
        EventLog.queueForUpload = on
        if (on && !was) EventLog.queueHistory()
        mutable.update { it.copy(enabled = on) }
        EventLog.i("diagnostics.upload", if (on) "upload on" else "upload off")
        if (on) flushSoon()
    }

    /** Ask for an upload now (after a turn, or when the app goes to the background). */
    fun flushSoon() { kick.trySend(Unit) }

    /** GET /v1/ping with the saved token. */
    suspend fun test(): String = withContext(Dispatchers.IO) {
        try {
            val c = open("/v1/ping", "GET")
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            c.disconnect()
            when (code) {
                200 -> "Connected · the laptop has ${JSONObject(body).optInt("events")} events"
                401 -> "The laptop rejected the token"
                else -> "Laptop answered HTTP $code"
            }
        } catch (e: Exception) { "Cannot reach the laptop: ${e.message ?: e.javaClass.simpleName}" }
    }

    private suspend fun run() {
        var backoff = 15_000L
        while (currentCoroutineContext().isActive) {
            withTimeoutOrNull(if (mutable.value.lastError == null) 30_000L else backoff) { kick.receive() }
            if (!prefs.getBoolean("upload", false)) continue
            val result = runCatching { sendPending() }
            val error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
            backoff = if (error == null) 15_000L else (backoff * 2).coerceAtMost(300_000L)
            mutable.update { it.copy(lastError = error, pendingBytes = pending()) }
        }
    }

    private fun pending(): Long = EventLog.onWriter { EventLog.outbox.length() + sending.length() }
    private val sending get() = File(EventLog.outbox.parentFile, "outbox.sending.jsonl")

    /** Moves the outbox aside (on the writer thread, so no event is lost mid-append), then posts it in batches. */
    private fun sendPending() {
        if (!sending.exists()) EventLog.onWriter { if (EventLog.outbox.length() > 0) EventLog.outbox.renameTo(sending) }
        if (!sending.exists()) return
        val lines = sending.readLines().filter { it.isNotBlank() }
        var start = 0
        while (start < lines.size) {
            var end = start; var bytes = 0
            while (end < lines.size && (bytes < BATCH_BYTES || end == start)) { bytes += lines[end].length + 1; end++ }
            post(lines.subList(start, end))
            start = end
            mutable.update { it.copy(lastSentAt = System.currentTimeMillis(), lastSentCount = end) }
        }
        sending.delete()
    }

    private fun post(lines: List<String>) {
        val raw = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { gz -> lines.forEach { gz.write((it + "\n").toByteArray()) } } }.toByteArray()
        val c = open("/v1/events", "POST")
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-ndjson")
        c.setRequestProperty("Content-Encoding", "gzip")
        c.setFixedLengthStreamingMode(raw.size)
        c.outputStream.use { it.write(raw) }
        val code = c.responseCode
        c.disconnect()
        check(code == 200) { if (code == 401) "Laptop rejected the token" else "Laptop answered HTTP $code" }
    }

    private fun open(path: String, method: String): HttpURLConnection {
        val base = prefs.getString("url", "").orEmpty()
        check(base.startsWith("https://")) { "Set the laptop's https:// address first" }
        val token = prefs.getString("token", "").orEmpty()
        check(token.isNotEmpty()) { "Paste the upload token first" }
        return (URL(base + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method; connectTimeout = 10_000; readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $token")
        }
    }
}
