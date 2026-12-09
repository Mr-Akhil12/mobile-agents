package dev.lfm.mobile.tools

import org.json.JSONArray
import org.json.JSONObject

/**
 * Allowlist plus schema check for every model-requested tool call. Only tools that are both in the
 * agent spec and implemented by this build can execute; arguments must match the spec schema exactly
 * (types, enums, bounds, patterns, required keys, no extra keys).
 */
class ToolPolicy(private val spec: AgentSpec, val allowed: Set<String>) {
    init { allowed.forEach { requireNotNull(spec[it]) { "Implemented tool $it missing from agent spec" } } }

    fun risk(name: String): ToolRisk = spec[name]!!.risk

    fun validate(name: String, arguments: String): Map<String, Any> {
        require(name in allowed) { "Tool not permitted: $name" }
        val args = StrictJson.parseArguments(arguments)
        val schema = spec[name]!!.parameters
        val properties = schema.optJSONObject("properties") ?: JSONObject()
        args.keys.forEach { require(properties.has(it)) { "Unexpected argument '$it' for $name" } }
        schema.optJSONArray("required")?.let { req ->
            for (i in 0 until req.length()) require(args.containsKey(req.getString(i))) { "Missing argument '${req.getString(i)}' for $name" }
        }
        args.forEach { (key, value) -> check(name, key, value, properties.getJSONObject(key)) }
        return args
    }

    private fun check(tool: String, key: String, value: Any, schema: JSONObject) {
        val where = "$tool.$key"
        when (schema.getString("type")) {
            "string" -> {
                require(value is String) { "$where must be a string" }
                require(value.isNotBlank()) { "$where must not be empty" }
                if (schema.has("maxLength")) require(value.length <= schema.getInt("maxLength")) { "$where is too long" }
                if (schema.has("pattern")) require(Regex(schema.getString("pattern")).matches(value)) { "$where has the wrong format" }
                schema.optJSONArray("enum")?.let { require(value in it.strings()) { "$where must be one of ${it.strings()}" } }
            }
            "integer" -> {
                require(value is Long) { "$where must be an integer" }
                if (schema.has("minimum")) require(value >= schema.getLong("minimum")) { "$where is below ${schema.getLong("minimum")}" }
                if (schema.has("maximum")) require(value <= schema.getLong("maximum")) { "$where is above ${schema.getLong("maximum")}" }
            }
            "boolean" -> require(value is Boolean) { "$where must be true or false" }
            "array" -> {
                require(value is List<*>) { "$where must be an array" }
                require(value.size <= 16) { "$where has too many items" }
                val items = schema.getJSONObject("items")
                value.forEach { check(tool, key, it!!, items) }
            }
            else -> throw IllegalArgumentException("Unsupported schema type for $where")
        }
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
}
