package dev.lfm.mobile

import android.app.ActivityManager
import android.app.Application
import android.os.Build
import dev.lfm.mobile.diagnostics.EventLog
import dev.lfm.mobile.diagnostics.LogUploader
import org.json.JSONObject

class LocalAgentsApp : Application() {
    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)
        EventLog.installCrashHandler()
        LogUploader.init(this)
        val memory = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        EventLog.i("app.start", "process started", JSONObject()
            .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT).put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("abi", Build.SUPPORTED_ABIS.firstOrNull()).put("cores", Runtime.getRuntime().availableProcessors())
            .put("ram_mb", memory.totalMem / (1024 * 1024)).put("available_ram_mb", memory.availMem / (1024 * 1024)))
    }
}
