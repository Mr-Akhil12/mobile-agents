package dev.lfm.mobile.inference

import dev.lfm.nativebridge.NativeInference
import dev.lfm.nativebridge.NativeOmni
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.Executors
import android.os.SystemClock
import dev.lfm.mobile.diagnostics.EventLog
import org.json.JSONObject
import java.io.File

/** Process-wide owner: one model, serialized load/generate/unload; cancel is atomic. */
object InferenceRepository {
    private val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    /** Pending or running head warm-up; stopped before anything that replaces the model, never before a generation. */
    @Volatile private var warming: Job? = null
    private fun stopWarm() { warming?.cancel(); NativeInference.stopWarm() }
    /** Queue a background prefill of the shared system message + tools. Best effort: failures only cost the speed-up. */
    fun warm(scope: CoroutineScope, messages: String, tools: String, thinking: Boolean) {
        warming?.cancel()
        warming = scope.launch {
            val started = SystemClock.elapsedRealtime()
            try {
                withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.warm(messages, tools, thinking) }
                EventLog.i("model.warm", "system prompt and tools pre-read", JSONObject().put("ms", SystemClock.elapsedRealtime() - started))
            }
            catch (e: CancellationException) { EventLog.d("model.warm", "warm-up stopped"); throw e }
            catch (e: Exception) { EventLog.e("model.warm", e, "warm-up failed") }
        }
    }
    suspend fun load(path: String) = timed("model.load", path) { stopWarm(); withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.load(path) } }
    suspend fun generate(messages: String, tools: String, onContent: (String) -> Unit): String =
        withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.generate(messages, tools, onContent) }
    suspend fun generateConfigured(messages: String, tools: String, settings: GenerationSettings, onContent: (String) -> Unit): String =
        withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.generateConfigured(messages, tools, settings.toJson(), onContent) }
    suspend fun supportsThinking(): Boolean = withContext(dispatcher) { NativeInference.supportsThinking() }
    suspend fun unload() = run { stopWarm(); withContext(dispatcher) { NativeInference.unload() } }
    suspend fun loadVoice(model: String, projector: String): Int = timed("voice.omni.load", model) { stopWarm(); withContext(dispatcher) {
        currentCoroutineContext().ensureActive(); NativeInference.unload(); NativeOmni.load(model, projector); NativeOmni.sampleRate()
    } }
    suspend fun transcribe(samples: FloatArray, rate: Int): String = timed("voice.omni.transcribe", "${samples.size / rate.coerceAtLeast(1)} s of audio") {
        withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeOmni.transcribe(samples, rate) } }
    suspend fun unloadVoice() = withContext(dispatcher) { NativeOmni.unload() }
    /** Logs how long [block] took, or why it failed. */
    private suspend fun <T> timed(kind: String, what: String, block: suspend () -> T): T {
        val started = SystemClock.elapsedRealtime()
        val size = File(what).takeIf { it.isFile }?.length()
        try {
            return block().also { EventLog.i(kind, File(what).name, JSONObject().put("ms", SystemClock.elapsedRealtime() - started).put("bytes", size)) }
        } catch (e: CancellationException) { EventLog.w(kind, "cancelled: ${File(what).name}"); throw e }
        catch (e: Exception) { EventLog.e(kind, e, data = JSONObject().put("file", File(what).name).put("ms", SystemClock.elapsedRealtime() - started)); throw e }
    }
    fun cancel() { NativeInference.cancel(); NativeOmni.cancel() }
}
