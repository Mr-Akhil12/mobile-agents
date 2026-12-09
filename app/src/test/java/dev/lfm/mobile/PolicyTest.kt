package dev.lfm.mobile

import dev.lfm.mobile.agent.AnswerPolicy
import dev.lfm.mobile.tools.AgentSpec
import dev.lfm.mobile.tools.ToolPolicy
import dev.lfm.mobile.tools.ToolRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class PolicyTest {
    private val policy = ToolPolicy(AgentSpec.parse(File("src/main/assets/agent/agent_spec.json").readText()), ToolRegistry.IMPLEMENTED)
    @Test fun readOnlyToolsAcceptEmptyArguments() {
        policy.validate("get_local_time", "{}")
        policy.validate("get_battery_status", "{}")
    }
    @Test fun unknownToolCannotExecute() {
        assertThrows(IllegalArgumentException::class.java) { policy.validate("run_shell_command", "{}") }
    }
    @Test fun extraArgumentsCannotExecute() {
        assertThrows(IllegalArgumentException::class.java) { policy.validate("get_local_time", "{\"timezone\":\"invented\"}") }
    }
    @Test fun malformedArgumentsCannotExecute() {
        assertThrows(Exception::class.java) { policy.validate("get_local_time", "[]") }
    }
    @Test fun jsonWhitespaceInEmptyArgumentsAccepted() {
        policy.validate("get_local_time", " \t{ \r\n }\n")
    }
    @Test fun trailingArgumentDataCannotExecute() {
        listOf("{} trailing", "{}{}", "{}[]").forEach {
            assertThrows(IllegalArgumentException::class.java) { policy.validate("get_local_time", it) }
        }
    }
    @Test fun nonJsonEmptyObjectSyntaxCannotExecute() {
        listOf("{/*comment*/}", "{;}", "\uFEFF{}", "null", "").forEach {
            assertThrows(IllegalArgumentException::class.java) { policy.validate("get_local_time", it) }
        }
    }
    @Test fun planningAndProtocolTextWithheld() {
        listOf("<think>secret</think>", "[Start thinking]test", "<tool_call>call", "We need to answer this").forEach {
            assertFalse(AnswerPolicy.safeForDisplay(it))
        }
    }
    @Test fun ordinaryAnswerRetained() { AnswerPolicy.validate("The device reports 16:00 SAST.") }
    @Test fun partialPlanningPrefixWithheldUntilItDiverges() {
        assertFalse(AnswerPolicy.safeForStreaming("We need"))
        assertFalse(AnswerPolicy.safeForStreaming("I"))
        assertTrue(AnswerPolicy.safeForStreaming("I can help."))
        AnswerPolicy.validate("I") // A complete short answer is not a partial stream.
    }
    @Test fun emptyAnswerRejected() {
        assertThrows(IllegalArgumentException::class.java) { AnswerPolicy.validate(" ") }
    }
}
