package dev.lfm.mobile.tools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

class ToolRegistry(private val context: Context, val spec: AgentSpec = AgentSpec.load(context)) {
    companion object {
        /** Tools with an Android implementation in this build. The spec may describe more (planned) tools. */
        val IMPLEMENTED = setOf("get_local_time", "get_battery_status", "get_network_status", "get_bluetooth_status",
            "open_app", "set_alarm", "set_timer", "media_control", "set_volume", "request_bluetooth_enable", "open_settings",
            "call_contact", "send_message", "read_screen", "tap_element", "type_text", "scroll", "go_back")
    }
    val policy = ToolPolicy(spec, IMPLEMENTED)
    private val withScreen = spec.definitions(spec.offered(IMPLEMENTED, screenControl = true))
    private val withoutScreen = spec.definitions(spec.offered(IMPLEMENTED, screenControl = false))
    /** Screen tools are offered only while the accessibility service is bound; read once per turn with [systemPrompt]. */
    val definitions: String get() = if (ScreenAccessService.connected) withScreen else withoutScreen
    val systemPrompt: String get() = spec.systemPrompt(ScreenAccessService.connected)
    val maxToolCalls: Int get() = spec.maxToolCalls
    private val device = DeviceTools(context)

    fun execute(name: String, arguments: String, requestId: String): JSONObject {
        val observed = ZonedDateTime.now()
        val result = JSONObject().put("request_id", requestId).put("observedAt", observed.toString())
            .put("requiresUserAction", false)
        return try {
            val args = policy.validate(name, arguments)
            fun str(key: String) = args[key] as String
            fun optStr(key: String) = args[key] as String?
            fun int(key: String) = (args[key] as Long).toInt()
            @Suppress("UNCHECKED_CAST") fun list(key: String) = (args[key] as List<String>?).orEmpty()
            val outcome = when (name) {
                "get_local_time" -> ToolOutcome(JSONObject().put("datetime", observed.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                    .put("weekday", observed.dayOfWeek.name).put("timezone", observed.zone.id))
                "get_battery_status" -> {
                    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        ?: error("Android returned no battery reading")
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    check(level >= 0 && scale > 0) { "Battery percentage unavailable" }
                    ToolOutcome(JSONObject().put("percent", level * 100 / scale)
                        .put("plugged", intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0))
                }
                "get_network_status" -> device.networkStatus()
                "get_bluetooth_status" -> device.bluetoothStatus()
                "request_bluetooth_enable" -> device.requestBluetoothEnable()
                "open_app" -> device.openApp(str("app"))
                "set_alarm" -> device.setAlarm(str("time"), optStr("label"), list("days"))
                "set_timer" -> device.setTimer(int("seconds"), optStr("label"))
                "media_control" -> device.mediaControl(str("action"))
                "set_volume" -> device.setVolume(int("percent"))
                "open_settings" -> device.openSettings(str("page"))
                "call_contact" -> device.callContact(str("contact"))
                "send_message" -> device.sendMessage(str("app"), str("contact"), str("text"))
                "read_screen" -> ScreenAccessService.Tools.readScreen(context.packageName)
                "tap_element" -> ScreenAccessService.Tools.tap(int("element_id"))
                "type_text" -> ScreenAccessService.Tools.type(str("text"))
                "scroll" -> ScreenAccessService.Tools.scroll(str("direction") == "down")
                "go_back" -> ScreenAccessService.Tools.back()
                else -> error("Tool not permitted")
            }
            result.put("success", true).put("data", outcome.data).put("requiresUserAction", outcome.requiresUserAction)
                .put("sourceOrEvidence", "Android device API: $name")
        } catch (e: ToolFailure) {
            result.put("success", false).put("errorCode", e.code).put("error", e.message).put("requiresUserAction", e.requiresUserAction)
        } catch (e: Exception) {
            result.put("success", false).put("errorCode", "TOOL_REJECTED_OR_UNAVAILABLE").put("error", e.message)
        }
    }
}
