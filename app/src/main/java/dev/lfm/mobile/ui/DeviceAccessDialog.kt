package dev.lfm.mobile.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.lfm.mobile.tools.ScreenAccessService

private class Access(val permission: String, val title: String, val why: String)

/** Runtime permissions the agent tools can use. Nothing is requested until the user taps Allow here. */
@Composable
fun DeviceAccessDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val items = buildList {
        add(Access(Manifest.permission.READ_CONTACTS, "Contacts",
            "Lets call and message tools find a number by name. Without it, give the agent a phone number."))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Access(Manifest.permission.BLUETOOTH_CONNECT, "Nearby devices",
            "Lets the Bluetooth tools read on/off state and paired devices, and ask Android to turn Bluetooth on."))
    }
    var refresh by remember { mutableIntStateOf(0) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Device access") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Tools never call or send anything on their own: calls and messages open the dialer or messaging app " +
                "with everything filled in, and you press the final button.", style = MaterialTheme.typography.bodySmall)
            items.forEach { item ->
                val granted = remember(refresh) { context.checkSelfPermission(item.permission) == PackageManager.PERMISSION_GRANTED }
                Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                        Text(item.why, style = MaterialTheme.typography.bodySmall)
                        Text(if (granted) "Allowed" else "Not allowed")
                        if (!granted) TextButton(onClick = { request.launch(item.permission) }) { Text("Allow") }
                    }
                }
            }
            val screen = remember(refresh) { ScreenAccessService.connected }
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Screen control", style = MaterialTheme.typography.titleSmall)
                    Text("Lets the agent read the current screen and tap, type, scroll or go back when you ask. It also lets " +
                        "multi-step requests open apps while Local Agents is in the background. Password fields are never read or typed.",
                        style = MaterialTheme.typography.bodySmall)
                    Text(if (screen) "On" else "Off")
                    TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); refresh++ }) {
                        Text(if (screen) "Accessibility settings" else "Turn on in accessibility settings")
                    }
                    if (!screen) Text("Find \"Local Agents screen control\" under installed apps. On Android 13+ (including Xiaomi HyperOS) " +
                        "sideloaded apps may first need App info → ⋮ → Allow restricted settings.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("If Android stops asking, change it in app settings.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }) { Text("Open app settings") }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
