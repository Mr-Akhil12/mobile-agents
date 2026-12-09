package dev.lfm.mobile.diagnostics

import android.content.Context
import android.os.Build
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Structured diagnostic events for debugging the agent: what was asked, which tools ran with which results, timings,
 * model loads, voice and crashes.
 *
 * Every event goes to logcat (tag LocalAgents) and to a rolling JSONL file in private app storage.
 * Only when the user turns on "Upload logs" in Diagnostics are events also queued in an outbox for [LogUploader].
 * Writes happen on one background thread, so callers never block on disk.
 */
object EventLog {
    const val TAG = "LocalAgents"
    enum class Level { DEBUG, INFO, WARN, ERROR }

    private const val ROLL_BYTES = 2L * 1024 * 1024
    private const val ROLLED_FILES = 3
    private const val OUTBOX_MAX_BYTES = 16L * 1024 * 1024
    private const val MAX_STRING = 8000

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "event-log").apply { isDaemon = true } }
    /** One id per process start, so a reader can tell app restarts apart. */
    val session: String = UUID.randomUUID().toString()
    @Volatile private var dir: File? = null
    @Volatile private var device = "${Build.MANUFACTURER} ${Build.MODEL}"
    @Volatile private var version = "?"
    @Volatile var queueForUpload = false

    fun init(context: Context) {
        if (dir != null) return
        dir = File(context.filesDir, "logs").apply { mkdirs() }
        version = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else 0})"
        }.getOrDefault("?")
    }

    internal val current get() = File(checkNotNull(dir), "events.jsonl")
    internal val outbox get() = File(checkNotNull(dir), "outbox.jsonl")
    internal fun rolled(i: Int) = File(checkNotNull(dir), "events.$i.jsonl")
    /** Size of the kept log (current plus rolled files), not counting the upload queue. */
    fun localBytes(): Long = if (dir == null) 0 else ((1..ROLLED_FILES).map(::rolled) + current).sumOf { it.length() }

    fun d(kind: String, msg: String = "", data: JSONObject? = null, turn: String? = null) = log(Level.DEBUG, kind, msg, data, turn)
    fun i(kind: String, msg: String = "", data: JSONObject? = null, turn: String? = null) = log(Level.INFO, kind, msg, data, turn)
    fun w(kind: String, msg: String = "", data: JSONObject? = null, turn: String? = null) = log(Level.WARN, kind, msg, data, turn)
    fun e(kind: String, error: Throwable?, msg: String = error?.message ?: "", data: JSONObject? = null, turn: String? = null) =
        log(Level.ERROR, kind, msg, (data ?: JSONObject()).apply { if (error != null) put("error", describe(error)) }, turn)

    fun log(level: Level, kind: String, msg: String = "", data: JSONObject? = null, turn: String? = null) {
        val event = JSONObject().put("id", UUID.randomUUID().toString()).put("ts", System.currentTimeMillis())
            .put("device", device).put("app_version", version).put("session", session)
            .put("kind", kind).put("level", level.name.lowercase()).put("msg", msg.take(MAX_STRING))
        if (turn != null) event.put("turn", turn)
        if (data != null) event.put("data", bounded(data))
        Log.println(when (level) { Level.DEBUG -> Log.DEBUG; Level.INFO -> Log.INFO; Level.WARN -> Log.WARN; Level.ERROR -> Log.ERROR },
            TAG, "$kind ${msg.take(300)}")
        if (dir == null) return
        val line = event.toString() + "\n"
        writer.execute { append(line) }
    }

    /** Waits until everything logged so far is on disk; used before a crash kills the process. */
    fun flush(timeoutMs: Long = 1500) {
        runCatching { writer.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS) }
    }

    /** Runs [block] on the writer thread, so it never interleaves with an append. */
    internal fun <T> onWriter(block: () -> T): T = writer.submit<T> { block() }.get()

    /** Copies what is already on disk into the outbox, so turning upload on also sends recent history. */
    fun queueHistory() = writer.execute {
        val files = (ROLLED_FILES downTo 1).map(::rolled) + current
        files.filter { it.isFile }.forEach { f -> outbox.appendBytes(f.readBytes()) }
        trimOutbox()
    }

    /** Everything kept locally, oldest first, for Share logs. */
    fun export(target: File): File = onWriter {
        target.parentFile?.mkdirs()
        target.outputStream().use { out -> ((ROLLED_FILES downTo 1).map(::rolled) + current).filter { it.isFile }.forEach { f -> f.inputStream().use { it.copyTo(out) } } }
        target
    }

    fun clear() = onWriter { ((1..ROLLED_FILES).map(::rolled) + current + outbox).forEach { it.delete() } }

    private fun append(line: String) {
        try {
            val file = current
            file.appendText(line)
            if (file.length() > ROLL_BYTES) {
                rolled(ROLLED_FILES).delete()
                for (i in ROLLED_FILES - 1 downTo 1) rolled(i).takeIf { it.exists() }?.renameTo(rolled(i + 1))
                file.renameTo(rolled(1))
            }
            if (queueForUpload) { outbox.appendText(line); trimOutbox() }
        } catch (e: Exception) { Log.w(TAG, "event log write failed: ${e.message}") }
    }

    /** If the laptop stays unreachable, keep the newest events rather than filling the phone. */
    private fun trimOutbox() {
        val box = outbox
        if (box.length() <= OUTBOX_MAX_BYTES) return
        val keep = box.readText().takeLast((OUTBOX_MAX_BYTES / 2).toInt())
        box.writeText(keep.substringAfter('\n'))
    }

    fun describe(t: Throwable): JSONObject = JSONObject().put("type", t.javaClass.name).put("message", t.message ?: "")
        .put("stack", t.stackTraceToString().take(6000))

    private fun bounded(value: Any?): Any? = when (value) {
        is String -> if (value.length > MAX_STRING) value.take(MAX_STRING) + "…[${value.length - MAX_STRING} more chars]" else value
        is JSONObject -> JSONObject().also { out -> value.keys().forEach { k -> out.put(k, bounded(value.opt(k))) } }
        is JSONArray -> JSONArray().also { out -> for (i in 0 until value.length()) out.put(bounded(value.opt(i))) }
        else -> value
    }

    /** Records an uncaught exception before Android's default handler ends the process. */
    fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            e("app.crash", error, data = JSONObject().put("thread", thread.name))
            flush()
            previous?.uncaughtException(thread, error)
        }
    }
}
