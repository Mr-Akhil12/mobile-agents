package dev.lfm.mobile.tools

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.view.KeyEvent
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android implementations of the non-screen tools. Every action goes through a public Android API or a
 * standard intent. Calls and messages are only *prepared* (ACTION_DIAL / ACTION_SENDTO / ACTION_SEND):
 * the user presses the final button in the system app, so nothing sensitive happens silently.
 */
class DeviceTools(private val context: Context) {
    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    /**
     * Android silently drops activity starts from background apps (API 29+), which would turn into a false
     * success. Launch only while Local Agents is visible, or while its accessibility service is bound (Android
     * exempts apps with a system-bound accessibility service); otherwise tell the model the user must reopen it.
     */
    private fun canStartActivities(): Boolean {
        if (ScreenAccessService.connected) return true
        val info = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        return info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }
    private fun launch(intent: Intent, what: String) {
        if (!canStartActivities()) throw ToolFailure("APP_IN_BACKGROUND", "Android blocks this while Local Agents is in the background; reopen it and ask again", true)
        try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: ActivityNotFoundException) { throw ToolFailure("APP_NOT_INSTALLED", "No app on this phone can $what") }
    }

    fun networkStatus(): ToolOutcome {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val airplane = Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val mobile = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        return ToolOutcome(JSONObject().put("airplane_mode", airplane).put("wifi", wifi).put("mobile_data", mobile)
            .put("internet", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            .put("note", "wifi/mobile_data mean the active connection, not whether the radio is switched on"))
    }

    private fun bluetoothAdapter(): BluetoothAdapter =
        context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw ToolFailure("UNAVAILABLE", "This phone has no Bluetooth")

    private fun requireBluetoothPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !granted(Manifest.permission.BLUETOOTH_CONNECT))
            throw ToolFailure("PERMISSION_DENIED", "Allow the Nearby devices permission for Local Agents in Device access", true)
    }

    @SuppressLint("MissingPermission") // checked by requireBluetoothPermission()
    fun bluetoothStatus(): ToolOutcome {
        val adapter = bluetoothAdapter()
        requireBluetoothPermission()
        val enabled = adapter.isEnabled
        val paired = JSONArray().apply { adapter.bondedDevices.orEmpty().forEach { put(it.name ?: it.address) } }
        val audio = enabled && listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)
            .any { adapter.getProfileConnectionState(it) == BluetoothAdapter.STATE_CONNECTED }
        return ToolOutcome(JSONObject().put("enabled", enabled).put("audio_device_connected", audio).put("paired_devices", paired))
    }

    @SuppressLint("MissingPermission") // checked by requireBluetoothPermission()
    fun requestBluetoothEnable(): ToolOutcome {
        val adapter = bluetoothAdapter()
        requireBluetoothPermission()
        if (adapter.isEnabled) return ToolOutcome(JSONObject().put("status", "already_enabled"))
        launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), "turn Bluetooth on")
        return ToolOutcome(JSONObject().put("status", "system_dialog_shown"), requiresUserAction = true)
    }

    fun openApp(name: String): ToolOutcome {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val pkg = ToolLogic.matchApp(name, apps) ?: throw ToolFailure("APP_NOT_INSTALLED", "No single installed app matches '$name'")
        val intent = pm.getLaunchIntentForPackage(pkg) ?: throw ToolFailure("APP_NOT_INSTALLED", "'$name' cannot be launched")
        launch(intent, "open $name")
        return ToolOutcome(JSONObject().put("launched", apps.first { it.second == pkg }.first).put("package", pkg))
    }

    fun setAlarm(time: String, label: String?, days: List<String>): ToolOutcome {
        val (h, m) = time.split(":").map { it.toInt() }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, h).putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        label?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        if (days.isNotEmpty()) intent.putExtra(AlarmClock.EXTRA_DAYS, ToolLogic.alarmDays(days))
        launch(intent, "set alarms")
        return ToolOutcome(JSONObject().put("status", "sent_to_clock_app").put("time", time)
            .put("note", "The clock app received the alarm request; it does not report back"))
    }

    fun setTimer(seconds: Int, label: String?): ToolOutcome {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        label?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        launch(intent, "set timers")
        return ToolOutcome(JSONObject().put("status", "sent_to_clock_app").put("seconds", seconds))
    }

    fun mediaControl(action: String): ToolOutcome {
        val audio = context.getSystemService(AudioManager::class.java) ?: throw ToolFailure("UNAVAILABLE", "Audio service unavailable")
        val key = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> throw ToolFailure("INVALID_ARGUMENTS", "Unknown media action $action")
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return ToolOutcome(JSONObject().put("status", "media_key_sent").put("action", action).put("music_was_active", audio.isMusicActive))
    }

    fun setVolume(percent: Int): ToolOutcome {
        val audio = context.getSystemService(AudioManager::class.java) ?: throw ToolFailure("UNAVAILABLE", "Audio service unavailable")
        if (audio.isVolumeFixed) throw ToolFailure("UNAVAILABLE", "This phone uses a fixed volume")
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, ToolLogic.volumeIndex(percent, max), AudioManager.FLAG_SHOW_UI) }
        catch (e: SecurityException) { throw ToolFailure("PERMISSION_DENIED", "Android blocked the volume change (Do Not Disturb?)", true) }
        val now = ToolLogic.volumePercent(audio.getStreamVolume(AudioManager.STREAM_MUSIC), max)
        return ToolOutcome(JSONObject().put("media_volume_percent", now))
    }

    fun openSettings(page: String): ToolOutcome {
        val action = when (page) {
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "apps" -> Settings.ACTION_APPLICATION_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "notifications" -> Settings.ACTION_SETTINGS
            else -> throw ToolFailure("INVALID_ARGUMENTS", "Unknown settings page $page")
        }
        try { launch(Intent(action), "open $page settings") }
        catch (e: ToolFailure) { launch(Intent(Settings.ACTION_SETTINGS), "open settings"); return ToolOutcome(JSONObject().put("opened", "main_settings")) }
        return ToolOutcome(JSONObject().put("opened", if (page == "notifications") "main_settings" else page))
    }

    /** Resolves a spoken contact to one phone number. Needs READ_CONTACTS unless a number was given. */
    private fun resolveNumber(contact: String): Pair<String, String> {
        ToolLogic.phoneNumber(contact)?.let { return contact.trim() to it }
        if (!granted(Manifest.permission.READ_CONTACTS))
            throw ToolFailure("PERMISSION_DENIED", "Allow the Contacts permission for Local Agents in Device access, or give a phone number", true)
        val matches = LinkedHashMap<String, String>()
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?", arrayOf("%${contact.trim()}%"), null)?.use { c ->
            while (c.moveToNext() && matches.size < 10) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                matches.putIfAbsent(name, number)
            }
        }
        val exact = matches.entries.firstOrNull { it.key.equals(contact.trim(), ignoreCase = true) }
        return when {
            exact != null -> exact.key to exact.value
            matches.size == 1 -> matches.entries.first().let { it.key to it.value }
            matches.isEmpty() -> throw ToolFailure("CONTACT_NOT_FOUND", "No contact matches '$contact'")
            else -> throw ToolFailure("AMBIGUOUS_CONTACT", "Several contacts match: ${matches.keys.take(5).joinToString()}. Ask which one.", true)
        }
    }

    fun callContact(contact: String): ToolOutcome {
        val (name, number) = resolveNumber(contact)
        launch(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)), "dial")
        return ToolOutcome(JSONObject().put("status", "awaiting_user_confirmation").put("contact", name)
            .put("note", "Dialer opened with the number; the user must press call"), requiresUserAction = true)
    }

    fun sendMessage(app: String, contact: String, text: String): ToolOutcome {
        val packages = mapOf("whatsapp" to "com.whatsapp", "telegram" to "org.telegram.messenger", "signal" to "org.thoughtcrime.securesms")
        val data = JSONObject().put("status", "awaiting_user_confirmation").put("app", app).put("text", text)
        when (app) {
            "sms" -> {
                val (name, number) = resolveNumber(contact)
                launch(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).putExtra("sms_body", text), "send SMS")
                data.put("contact", name).put("note", "Messages app opened with the text; the user must press send")
            }
            else -> {
                val pkg = packages[app] ?: throw ToolFailure("INVALID_ARGUMENTS", "Unsupported messaging app $app")
                val number = if (app == "whatsapp") runCatching { resolveNumber(contact) }.getOrNull() else null
                val direct = number?.second?.let(ToolLogic::internationalDigits)
                val intent = if (direct != null) Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$direct?text=" + Uri.encode(text)))
                    else Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                launch(intent.setPackage(pkg), "send $app messages")
                data.put("contact", number?.first ?: contact).put("note", if (direct != null)
                    "Chat opened with the text; the user must press send" else "App opened with the text; the user must pick the chat and press send")
            }
        }
        return ToolOutcome(data, requiresUserAction = true)
    }
}
