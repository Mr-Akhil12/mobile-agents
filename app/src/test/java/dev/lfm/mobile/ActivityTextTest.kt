package dev.lfm.mobile

import dev.lfm.mobile.inference.ModelActivity
import dev.lfm.mobile.inference.ModelActivity.Phase
import dev.lfm.mobile.ui.activityDetail
import dev.lfm.mobile.ui.activityHeadline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActivityTextTest {
    @Test fun readingShowsTokenProgress() {
        val reading = ModelActivity(Phase.READING, done = 640, total = 1129)
        assertEquals("Reading your message", activityHeadline(reading, "Working on your request"))
        assertEquals("Reading the tool results", activityHeadline(reading, "Reading the tool results"))
        assertEquals("640 / 1,129 tokens", activityDetail(reading, now = 0))
    }

    @Test fun warmUpExplainsTheOneTimeWait() {
        val warming = ModelActivity(Phase.WARMING, done = 256, total = 1075)
        assertEquals("Getting ready · reading the model's instructions", activityHeadline(warming, ""))
        assertEquals("256 / 1,075 tokens · one-time after loading, so later replies start faster", activityDetail(warming, now = 0))
    }

    @Test fun generationShowsTokensAndSpeed() {
        val responding = ModelActivity(Phase.RESPONDING, done = 21, total = 512, generationStartedAt = 1_000)
        assertEquals("Responding", activityHeadline(responding, ""))
        assertEquals("21 tokens · 10.0 tok/s", activityDetail(responding, now = 3_000))
    }

    @Test fun idleFallsBackToTheAgentStatus() {
        assertEquals("Using tool: open_app", activityHeadline(ModelActivity(), "Using tool: open_app"))
        assertNull(activityDetail(ModelActivity(), now = 0))
    }
}
