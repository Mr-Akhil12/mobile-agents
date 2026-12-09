package dev.lfm.mobile.tools

import dev.lfm.mobile.inference.ModelStore
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AgentSpecTest {
    private val spec = AgentSpec.parse(File("src/main/assets/agent/agent_spec.json").readText())
    /** Policy with every spec tool enabled, to check the schemas of planned tools too. */
    private val all = ToolPolicy(spec, spec.tools.map { it.name }.toSet())

    @Test fun specDescribesPlannedToolsWithRisk() {
        assertEquals(18, spec.tools.size)
        assertEquals(ToolRisk.SENSITIVE, spec["call_contact"]!!.risk)
        assertEquals(ToolRisk.SENSITIVE, spec["send_message"]!!.risk)
        assertEquals(ToolRisk.READ_ONLY, spec["read_screen"]!!.risk)
        assertTrue(spec.systemPrompt.startsWith("You are Local Agents"))
        assertEquals(3, spec.maxToolCalls)
    }
    @Test fun modelOnlySeesImplementedTools() {
        val defs = JSONArray(spec.definitions(ToolRegistry.IMPLEMENTED))
        val names = (0 until defs.length()).map { defs.getJSONObject(it).getJSONObject("function").getString("name") }
        assertEquals(spec.tools.map { it.name }.filter { it in ToolRegistry.IMPLEMENTED }, names)
        assertEquals(18, names.size)
        assertFalse(defs.toString().contains("risk"))
    }
    @Test fun screenToolsOfferedOnlyWhileScreenControlIsOn() {
        val screen = setOf("read_screen", "tap_element", "type_text", "scroll", "go_back")
        val off = spec.offered(ToolRegistry.IMPLEMENTED, screenControl = false)
        assertEquals(ToolRegistry.IMPLEMENTED - screen, off)
        assertEquals(ToolRegistry.IMPLEMENTED, spec.offered(ToolRegistry.IMPLEMENTED, screenControl = true))
        assertFalse(spec.definitions(off).contains("read_screen"))
        assertFalse(spec.definitions(ToolRegistry.IMPLEMENTED).contains("requires"))
        assertEquals(spec.systemPrompt, spec.systemPrompt(screenControl = true))
        assertTrue(spec.systemPrompt(screenControl = false).endsWith("turn on Screen control in Device access."))
    }
    @Test fun plannedToolsAreNotExecutableYet() {
        val policy = ToolPolicy(spec, ToolRegistry.IMPLEMENTED)
        val partial = ToolPolicy(spec, setOf("get_local_time"))
        assertThrows(IllegalArgumentException::class.java) { partial.validate("read_screen", "{}") }
        policy.validate("tap_element", """{"element_id":1}""")
    }
    @Test fun validArgumentsForEveryArgumentShape() {
        assertEquals(mapOf("seconds" to 2700L, "label" to "Cake"), all.validate("set_timer", """{"seconds": 2700, "label": "Cake"}"""))
        all.validate("set_alarm", """{"time":"06:30","label":"Gym","days":["mon","wed"]}""")
        all.validate("media_control", """{"action":"pause"}""")
        all.validate("send_message", """{"app":"whatsapp","contact":"Thabo","text":"Running \"late\"\n15 min é"}""")
        all.validate("tap_element", """{"element_id":4}""")
    }
    @Test fun schemaViolationsRejected() {
        listOf(
            "set_timer" to """{"seconds":0}""",                 // below minimum
            "set_timer" to """{"seconds":2.5}""",               // not an integer
            "set_timer" to """{"seconds":"60"}""",              // string for integer
            "set_timer" to """{}""",                            // missing required
            "set_volume" to """{"percent":150}""",              // above maximum
            "set_alarm" to """{"time":"25:00"}""",              // pattern
            "set_alarm" to """{"time":"07:00","days":["someday"]}""", // enum in array
            "media_control" to """{"action":"rewind"}""",       // enum
            "send_message" to """{"app":"email","contact":"A","text":"x"}""",
            "send_message" to """{"app":"sms","contact":"  ","text":"x"}""", // blank
            "open_app" to """{"app":"Maps","extra":1}""",       // unknown key
            "open_app" to """{"app":"Maps","app":"Chrome"}""",  // duplicate key
            "type_text" to """{"text":"${"x".repeat(501)}"}""", // too long
            "tap_element" to """{"element_id":true}""",
        ).forEach { (tool, args) ->
            assertThrows("$tool $args", IllegalArgumentException::class.java) { all.validate(tool, args) }
        }
    }
    @Test fun strictJsonRejectsLenientSyntax() {
        listOf("{'app':'Maps'}", "{app:\"Maps\"}", "{\"app\":\"Maps\",}", "{\"a\":01}", "{\"a\":[[1]]}", "{\"a\":null}",
            "{\"a\":\"x\u0001\"}", "{\"a\":1} x").forEach {
            assertThrows(it, IllegalArgumentException::class.java) { StrictJson.parseArguments(it) }
        }
        assertEquals(mapOf("a" to -1.5e3, "b" to false), StrictJson.parseArguments(" {\"a\":-1.5e3 , \"b\" : false}\n"))
    }
    @Test fun customModelHeaderCheck() {
        val gguf = "GGUF".toByteArray()
        assertNull(ModelStore.customProblem(gguf, 1_000_000_000L))
        assertNotNull(ModelStore.customProblem("PK\u0003\u0004".toByteArray(), 1_000_000_000L))
        assertNotNull(ModelStore.customProblem(gguf, 1_000L))
        assertNotNull(ModelStore.customProblem(gguf, 5L * 1024 * 1024 * 1024))
        assertNotNull(ModelStore.customProblem(ByteArray(0), 1_000_000_000L))
    }
}
