package dev.lfm.mobile.tools

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class ToolRisk { READ_ONLY, REVERSIBLE, SENSITIVE }

class ToolSpec(val name: String, val description: String, val risk: ToolRisk, val parameters: JSONObject) {
    /** OpenAI-style function definition sent to the model (no risk field). */
    fun definition(): JSONObject = JSONObject().put("type", "function").put("function", JSONObject()
        .put("name", name).put("description", description).put("parameters", parameters))
}

/**
 * Single source of truth for the agent contract: system prompt, tool schemas and risk levels.
 * The same assets/agent/agent_spec.json is read by the teacher data generator, so a fine-tuned
 * model is trained on exactly the prompt and tool list it sees here.
 */
class AgentSpec(val version: Int, val systemPrompt: String, val maxToolCalls: Int, val tools: List<ToolSpec>) {
    private val byName = tools.associateBy { it.name }
    operator fun get(name: String): ToolSpec? = byName[name]

    /** Definitions for the tools this build can actually execute, in spec order. */
    fun definitions(enabled: Set<String>): String =
        JSONArray().apply { tools.filter { it.name in enabled }.forEach { put(it.definition()) } }.toString()

    companion object {
        const val ASSET = "agent/agent_spec.json"
        fun load(context: Context): AgentSpec = parse(context.assets.open(ASSET).bufferedReader().use { it.readText() })
        fun parse(text: String): AgentSpec {
            val root = JSONObject(text)
            val tools = root.getJSONArray("tools")
            val list = (0 until tools.length()).map { i ->
                val t = tools.getJSONObject(i)
                val parameters = t.getJSONObject("parameters")
                require(parameters.getString("type") == "object") { "Tool ${t.getString("name")} parameters must be an object" }
                ToolSpec(t.getString("name"), t.getString("description"), ToolRisk.valueOf(t.getString("risk")), parameters)
            }
            require(list.map { it.name }.toSet().size == list.size) { "Duplicate tool names in agent spec" }
            val max = root.optInt("max_tool_calls", 3)
            require(max in 1..5) { "max_tool_calls out of range" }
            return AgentSpec(root.getInt("version"), root.getString("system_prompt"), max, list)
        }
    }
}
