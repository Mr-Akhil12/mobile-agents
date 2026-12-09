package dev.lfm.mobile.ui

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun exportName() = "local-agents-logs-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"

/** Copies every local log file into [uri]. Returns what to tell the user. */
private suspend fun writeLogs(context: Context, uri: Uri, where: String): String = withContext(Dispatchers.IO) {
    try {
        val file = EventLog.export(LogExportProvider.target(context.cacheDir))
        checkNotNull(context.contentResolver.openOutputStream(uri)) { "cannot open the file" }.use { out -> file.inputStream().use { it.copyTo(out) } }
        "Saved ${file.length() / 1024} KB to $where"
    } catch (e: Exception) { "Couldn't save logs: ${e.message}" }
}

/** One tap: writes the logs into the phone's Downloads folder (Android 10+, no storage permission needed). */
private suspend fun saveToDownloads(context: Context): String {
    if (Build.VERSION.SDK_INT < 29) return "Saving to Downloads needs Android 10"
    val name = exportName()
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = withContext(Dispatchers.IO) { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }
        ?: return "Couldn't create a file in Downloads"
    val result = writeLogs(context, uri, "Downloads/$name")
    withContext(Dispatchers.IO) {
        if (result.startsWith("Saved")) resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        else resolver.delete(uri, null, null)
    }
    return result
}

/** Upload logs to the user's own laptop collector, or share them as a file. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by LogUploader.status.collectAsStateWithLifecycle()
    var url by remember { mutableStateOf(status.url) }
    var token by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var localKb by remember { mutableLongStateOf(0) }
    LaunchedEffect(exportMessage) { localKb = withContext(Dispatchers.IO) { EventLog.localBytes() } / 1024 }
    // Android 9 has no MediaStore Downloads collection, so ask where to save instead.
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch { exportMessage = writeLogs(context, uri, "the chosen file") }
    }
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
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Logs on this phone", style = MaterialTheme.typography.titleSmall)
                    Text("${localKb} KB · saved as a text file (one JSON event per line)", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalButton(onClick = {
                            if (Build.VERSION.SDK_INT >= 29) scope.launch { exportMessage = saveToDownloads(context) }
                            else createDocument.launch(exportName())
                        }) { Text("Save to Downloads") }
                        OutlinedButton(onClick = {
                            scope.launch {
                                exportMessage = try {
                                    withContext(Dispatchers.IO) { EventLog.export(LogExportProvider.target(context.cacheDir)) }
                                    val uri = LogExportProvider.uri(context.packageName)
                                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                                        .putExtra(Intent.EXTRA_SUBJECT, "Local Agents logs")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("logs", uri) }
                                    context.startActivity(Intent.createChooser(send, "Share logs").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                    null
                                } catch (e: Exception) { "Couldn't share logs: ${e.message}" }
                            }
                        }) { Text("Share") }
                        TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { EventLog.clear() }; exportMessage = "Local logs deleted"; localKb = 0 } }) { Text("Delete") }
                    }
                    exportMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
