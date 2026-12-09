package dev.lfm.mobile.ui

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lfm.mobile.diagnostics.EventLog
import dev.lfm.mobile.diagnostics.LogExportProvider
import dev.lfm.mobile.diagnostics.LogUploader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Upload logs to the user's own laptop collector, or share them as a file. */
@Composable
fun DiagnosticsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by LogUploader.status.collectAsStateWithLifecycle()
    var url by remember { mutableStateOf(status.url) }
    var token by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Diagnostics") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("The app keeps a log of each request, the tools it used and their results, timings, model loads, voice " +
                "events and crashes. It stays on this phone unless you turn on upload.", style = MaterialTheme.typography.bodySmall)
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Upload logs to my laptop", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Switch(checked = status.enabled, enabled = status.url.isNotEmpty() && status.hasToken, onCheckedChange = LogUploader::setEnabled)
                    }
                    Text("Sends your messages, tool results and timings, over HTTPS, only to the address below: the log " +
                        "collector on your own laptop, reached through Tailscale.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(url, { url = it }, label = { Text("Laptop address") }, placeholder = { Text("https://laptop.tailnet.ts.net") },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(token, { token = it }, label = { Text(if (status.hasToken) "Upload token (saved)" else "Upload token") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    Row {
                        TextButton(onClick = {
                            message = LogUploader.configure(url, token.ifBlank { null }) ?: "Saved"
                            token = ""
                        }) { Text("Save") }
                        TextButton(enabled = status.url.isNotEmpty() && status.hasToken, onClick = {
                            message = "Testing…"; scope.launch { message = LogUploader.test() }
                        }) { Text("Test connection") }
                        if (status.enabled) TextButton(onClick = { LogUploader.flushSoon(); message = "Uploading" }) { Text("Send now") }
                    }
                    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (status.enabled) {
                        val last = if (status.lastSentAt > 0) DateFormat.getTimeInstance().format(Date(status.lastSentAt)) else "not yet"
                        Text("Last upload: $last · waiting: ${status.pendingBytes / 1024} KB", style = MaterialTheme.typography.bodySmall)
                        status.lastError?.let { Text("Last error: $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            Row {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { EventLog.export(LogExportProvider.target(context.cacheDir)) }
                        val uri = LogExportProvider.uri(context.packageName)
                        val send = Intent(Intent.ACTION_SEND).setType("application/x-ndjson").putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("logs", uri) }
                        context.startActivity(Intent.createChooser(send, "Share logs"))
                    }
                }) { Text("Share logs") }
                TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { EventLog.clear() }; message = "Local logs deleted" } }) { Text("Delete local logs") }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
