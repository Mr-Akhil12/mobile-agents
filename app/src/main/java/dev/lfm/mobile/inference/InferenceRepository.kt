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
            try { withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.warm(messages, tools, thinking) } }
            catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }
    suspend fun load(path: String) = run { stopWarm(); withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.load(path) } }
    suspend fun generate(messages: String, tools: String, onContent: (String) -> Unit): String =
        withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.generate(messages, tools, onContent) }
    suspend fun generateConfigured(messages: String, tools: String, settings: GenerationSettings, onContent: (String) -> Unit): String =
        withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeInference.generateConfigured(messages, tools, settings.toJson(), onContent) }
    suspend fun supportsThinking(): Boolean = withContext(dispatcher) { NativeInference.supportsThinking() }
    suspend fun unload() = run { stopWarm(); withContext(dispatcher) { NativeInference.unload() } }
    suspend fun loadVoice(model: String, projector: String): Int = run { stopWarm(); withContext(dispatcher) {
        currentCoroutineContext().ensureActive(); NativeInference.unload(); NativeOmni.load(model, projector); NativeOmni.sampleRate()
    } }
    suspend fun transcribe(samples: FloatArray, rate: Int): String = withContext(dispatcher) { currentCoroutineContext().ensureActive(); NativeOmni.transcribe(samples, rate) }
    suspend fun unloadVoice() = withContext(dispatcher) { NativeOmni.unload() }
    fun cancel() { NativeInference.cancel(); NativeOmni.cancel() }
}
