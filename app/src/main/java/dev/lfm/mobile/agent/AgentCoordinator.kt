package dev.lfm.mobile.agent

import dev.lfm.mobile.data.ChatMessage
import dev.lfm.mobile.data.MessageDao
import dev.lfm.mobile.inference.InferenceRepository
import dev.lfm.mobile.inference.GenerationSettings
import dev.lfm.mobile.inference.InferenceMetrics
import dev.lfm.mobile.data.DEFAULT_CONVERSATION
import android.os.SystemClock
import dev.lfm.mobile.tools.ToolRegistry
import dev.lfm.mobile.diagnostics.EventLog
import dev.lfm.mobile.diagnostics.LogUploader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class AgentCoordinator(private val dao: MessageDao, private val tools: ToolRegistry) {
    /** The leading system message of every turn; [warm] builds the identical one so its prefill is reused. */
    private fun systemMessage(prompt: String, memory: List<String>): JSONObject = JSONObject().put("role", "system").put("content",
        prompt + if (memory.isEmpty()) "" else "\nUser-saved notes (may be outdated; never evidence of live device state):\n" +
            memory.take(20).joinToString("\n").take(6000))

    /** Prefill the system message + tools in the background after a model load, so the next new chat starts fast. */
    fun warm(scope: CoroutineScope, settings: GenerationSettings, memory: List<String>) =
        InferenceRepository.warm(scope, JSONArray().put(systemMessage(tools.systemPrompt, memory)).toString(),
            tools.definitions, settings.thinking)

    suspend fun answer(question: String, status: (String) -> Unit, stream: (String) -> Unit,
        settings: GenerationSettings = GenerationSettings(), conversationId: String = DEFAULT_CONVERSATION,
        memory: List<String> = emptyList(), metrics: (InferenceMetrics) -> Unit = {}) {
        val turn = UUID.randomUUID().toString()
        try { runTurn(turn, question, status, stream, settings, conversationId, memory, metrics) }
        catch (e: CancellationException) { EventLog.w("turn.cancelled", "stopped by the user or the app", turn = turn); throw e }
        catch (e: Exception) { EventLog.e("turn.error", e, turn = turn); throw e }
        finally { LogUploader.flushSoon() }
    }

    private suspend fun runTurn(turn: String, question: String, status: (String) -> Unit, stream: (String) -> Unit,
        settings: GenerationSettings, conversationId: String, memory: List<String>, metrics: (InferenceMetrics) -> Unit) {
        val started = SystemClock.elapsedRealtime()
        var measured = InferenceMetrics()
        val old = dao.inConversation(conversationId)
        // Keep whole completed turns, including every assistant/tool pair.
        val completed = old.filter { it.role == "assistant" }.map { it.turnId }.distinct().takeLast(4).toSet()
        // One snapshot per turn so the prompt and the offered tools agree even if Screen control is toggled mid-turn.
        val systemPrompt = tools.systemPrompt
        val definitions = tools.definitions
        val messages = JSONArray().put(systemMessage(systemPrompt, memory))
        old.filter { it.turnId in completed && it.contextJson != null }.forEach { messages.put(JSONObject(it.contextJson!!)) }
        val user = JSONObject().put("role", "user").put("content", question)
        EventLog.i("turn.start", question, JSONObject().put("conversation", conversationId).put("settings", JSONObject(settings.toJson()))
            .put("tools_offered", JSONArray(definitions).length()).put("history_messages", messages.length() - 1)
            .put("memory_notes", memory.size), turn = turn)
        messages.put(user)
        dao.insert(ChatMessage(turnId = turn, role = "user", content = question, contextJson = user.toString(), conversationId = conversationId))
        var used = 0
        var finalRetry = false
        // Shown under the answer as "Thought process"; never sent back to the model in later turns.
        val thoughts = mutableListOf<String>()
        // Three tool iterations, one final response, and at most one final-answer repair.
        repeat(5) {
            currentCoroutineContext().ensureActive()
            status(if (finalRetry) "Retrying the final answer" else if (used > 0) "Reading the tool results" else "Working on your request")
            val response = JSONObject(InferenceRepository.generateConfigured(messages.toString(), definitions, settings) { text ->
                if (AnswerPolicy.safeForStreaming(text)) stream(text)
            })
            currentCoroutineContext().ensureActive()
            response.optString("reasoning_content").takeIf { it.isNotBlank() }?.let { thoughts += it.trim() }
            EventLog.i("llm.response", if (finalRetry) "repair attempt" else "generation ${it + 1}", JSONObject()
                .put("metrics", response.optJSONObject("local_metrics")).put("content", response.optString("content"))
                .put("reasoning", response.optString("reasoning_content")).put("tool_calls", response.optJSONArray("tool_calls")), turn = turn)
            response.optJSONObject("local_metrics")?.let {
                measured = measured.add(it).copy(elapsedMs = SystemClock.elapsedRealtime() - started)
                metrics(measured)
            }
            response.remove("local_metrics")
            val calls = response.optJSONArray("tool_calls")
            if (calls != null && calls.length() > 0) {
                if (used + calls.length() > tools.maxToolCalls) EventLog.w("turn.budget", "model asked for ${calls.length()} more tool call(s) after $used",
                    JSONObject().put("requested", calls), turn = turn)
                check(used + calls.length() <= tools.maxToolCalls) { "Tool budget exceeded (maximum ${tools.maxToolCalls} calls per turn)" }
                // Assign IDs before both persistence and feedback, even if model omitted them.
                for (i in 0 until calls.length()) {
                    val call = calls.getJSONObject(i)
                    if (call.optString("id").isBlank()) call.put("id", UUID.randomUUID().toString())
                }
                messages.put(response)
                val storedRequest = JSONObject(response.toString()).apply { remove("reasoning_content") }
                dao.insert(ChatMessage(turnId = turn, role = "tool_request", content = "Model requested ${calls.length()} tool(s)", contextJson = storedRequest.toString(), conversationId = conversationId))
                for (i in 0 until calls.length()) {
                    currentCoroutineContext().ensureActive()
                    val call = calls.getJSONObject(i)
                    val fn = call.getJSONObject("function")
                    val name = fn.getString("name")
                    status("Using tool: $name")
                    // Off the main thread: contact lookups and screen actions block briefly.
                    EventLog.i("tool.call", name, JSONObject().put("arguments", fn.optString("arguments", "{}")), turn = turn)
                    val toolStarted = SystemClock.elapsedRealtime()
                    val result = withContext(Dispatchers.IO) { tools.execute(name, fn.optString("arguments", "{}"), call.getString("id")) }
                    EventLog.log(if (result.optBoolean("success")) EventLog.Level.INFO else EventLog.Level.WARN, "tool.result",
                        "$name ${if (result.optBoolean("success")) "ok" else result.optString("errorCode", "failed")}",
                        JSONObject().put("result", result).put("ms", SystemClock.elapsedRealtime() - toolStarted), turn = turn)
                    val feedback = JSONObject().put("role", "tool").put("name", name)
                        .put("tool_call_id", call.getString("id")).put("content", result.toString())
                    messages.put(feedback)
                    dao.insert(ChatMessage(turnId = turn, role = "tool", content = "$name\n${result.toString(2)}", contextJson = feedback.toString(), conversationId = conversationId))
                    used++
                }
                stream("")
            } else {
                val answer = response.optString("content")
                if ((answer.isBlank() || !AnswerPolicy.safeForDisplay(answer)) && !finalRetry) {
                    finalRetry = true
                    EventLog.w("turn.repair", "answer was blank or planning text; asking again", JSONObject().put("rejected", answer), turn = turn)
                    stream("")
                    // Never replay/store the rejected planning text. The repair is a
                    // transient user-role instruction, not a fabricated model answer.
                    messages.put(JSONObject().put("role", "user").put("content",
                        "Give only your final answer, directly. Do not include analysis, planning, " +
                        "self-instructions or protocol markers. Answer the original question: $question"))
                    return@repeat
                }
                try { AnswerPolicy.validate(answer) }
                catch (e: Exception) { EventLog.w("turn.rejected", e.message ?: "answer rejected", JSONObject().put("answer", answer), turn = turn); throw e }
                // Reasoning is only retained transiently during the active tool cycle.
                response.remove("reasoning_content")
                dao.insert(ChatMessage(turnId = turn, role = "assistant", content = answer, contextJson = response.toString(), conversationId = conversationId, metricsJson = JSONObject(measured.copy(elapsedMs = SystemClock.elapsedRealtime() - started).toJson()).put("settings", JSONObject(settings.toJson()))
                    .apply { if (thoughts.isNotEmpty()) put("reasoning", thoughts.joinToString("\n\n").take(20_000)) }.toString()))
                stream("")
                EventLog.i("turn.end", answer, JSONObject().put("ms", SystemClock.elapsedRealtime() - started).put("tool_calls", used)
                    .put("metrics", JSONObject(measured.toJson())), turn = turn)
                status("Finished")
                return
            }
        }
        error("Tool loop exhausted without a final answer")
    }
}
