package dev.lfm.mobile

import dev.lfm.mobile.voice.StopPhrases
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopPhrasesTest {
    @Test fun wholeStopUtterancesEndHandsFree() {
        listOf("stop", "Stop.", "STOP LISTENING", "That's all!", "never mind", "  goodbye  ").forEach { assertTrue(it, StopPhrases.matches(it)) }
    }

    @Test fun requestsThatMentionStoppingStillGoToTheAgent() {
        listOf("stop the music", "set a timer and stop", "cancel my alarm", "what's the time", "").forEach { assertFalse(it, StopPhrases.matches(it)) }
    }
}
