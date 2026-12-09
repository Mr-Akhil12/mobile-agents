package dev.lfm.mobile.ui

import android.os.SystemClock
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lfm.mobile.inference.ModelActivity
import dev.lfm.mobile.inference.ModelActivity.Phase
import java.util.Locale

private fun count(n: Int) = String.format(Locale.US, "%,d", n)

/** Headline for what the model is doing; falls back to the agent's own status (for example "Using tool: open_app"). */
fun activityHeadline(activity: ModelActivity, agentStatus: String): String = when (activity.phase) {
    Phase.LOADING -> "Loading the model into memory"
    Phase.WARMING -> "Getting ready · reading the model's instructions"
    Phase.READING -> if (agentStatus.contains("tool results")) "Reading the tool results" else "Reading your message"
    Phase.THINKING -> "Thinking"
    Phase.RESPONDING -> "Responding"
    Phase.CALLING_TOOL -> "Choosing a tool"
    Phase.IDLE -> agentStatus
}

/** Token counts and speed for the current phase, or null when there is nothing to count. */
fun activityDetail(activity: ModelActivity, now: Long = SystemClock.elapsedRealtime()): String? = when (activity.phase) {
    Phase.WARMING -> "${count(activity.done)} / ${count(activity.total)} tokens · one-time after loading, so later replies start faster"
    Phase.READING -> if (activity.total > 0) "${count(activity.done)} / ${count(activity.total)} tokens" else null
    Phase.THINKING, Phase.RESPONDING, Phase.CALLING_TOOL -> {
        val seconds = (now - activity.generationStartedAt) / 1000.0
        val speed = if (activity.generationStartedAt > 0 && seconds > 0.5 && activity.done > 1)
            String.format(Locale.US, " · %.1f tok/s", (activity.done - 1) / seconds) else ""
        "${count(activity.done)} tokens$speed"
    }
    else -> null
}

/** Live status while the agent works: phase, token progress, elapsed time and the model's thinking as it streams. */
@Composable
fun ActivityPanel(activity: ModelActivity, agentStatus: String, elapsedMs: Long, working: Boolean) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(activity.phase) { while (activity.phase != Phase.IDLE) { now = SystemClock.elapsedRealtime(); kotlinx.coroutines.delay(250) } }
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).animateContentSize()) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(activityHeadline(activity, agentStatus), style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (working) Text("Working for " + String.format(Locale.US, "%.1f s", elapsedMs / 1000.0),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            activityDetail(activity, now)?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if ((activity.phase == Phase.READING || activity.phase == Phase.WARMING) && activity.total > 0)
                LinearProgressIndicator(progress = { activity.done.toFloat() / activity.total }, modifier = Modifier.fillMaxWidth())
            if (activity.reasoning.isNotBlank()) ThinkingText(activity.reasoning, live = activity.phase == Phase.THINKING)
        }
    }
}

/** The model's reasoning: the newest lines while it streams, all of it when opened. */
@Composable
private fun ThinkingText(text: String, live: Boolean) {
    var open by remember { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
            Text((if (live) "Thinking trace" else "Thought process") + if (open) " · hide" else " · show all", style = MaterialTheme.typography.labelSmall)
        }
        Text(if (open) text else text.trim().lines().takeLast(4).joinToString("\n"),
            fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = if (open) Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()) else Modifier)
    }
}

/** "Thought process" under a finished answer, when thinking was on. */
@Composable
fun ThoughtProcess(text: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }, contentPadding = PaddingValues(0.dp)) {
            Text(if (open) "Hide thought process" else "Thought process", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            SelectionContainer {
                Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(10.dp))
            }
        }
    }
}

/** Shown while screen control is off, because without it the agent cannot see or tap anything on screen. */
@Composable
fun ScreenControlNudge(onTurnOn: () -> Unit, onDismiss: () -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Screen control is off", style = MaterialTheme.typography.labelLarge)
                Text("The agent can't see or tap other apps until you turn it on.", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = onTurnOn) { Text("Turn on") }
            TextButton(onClick = onDismiss) { Text("Later") }
        }
    }
}
