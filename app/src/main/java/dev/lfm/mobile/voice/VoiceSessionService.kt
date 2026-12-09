package dev.lfm.mobile.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import dev.lfm.mobile.MainActivity
import dev.lfm.mobile.R
import dev.lfm.mobile.diagnostics.EventLog

/**
 * Keeps hands-free mode alive while the agent opens other apps. Android only lets an app use the microphone from the
 * background while it runs a microphone foreground service. It starts when the user turns hands-free on (with the app
 * in front, as Android 14 requires) and stops when hands-free ends.
 */
class VoiceSessionService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_END -> { EventLog.i("voice.mode", "ended from notification"); onEnd?.invoke(); return START_NOT_STICKY }
            ACTION_SKIP -> { onSkip?.invoke(); return START_NOT_STICKY }
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Hands-free voice", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        fun action(name: String, code: Int) = PendingIntent.getService(this, code, Intent(this, VoiceSessionService::class.java).setAction(name),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic).setContentTitle("Local Agents is listening")
            .setContentText("Hands-free mode · say \"stop\" to end").setOngoing(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Skip reply", action(ACTION_SKIP, 1)).build())
            .addAction(Notification.Action.Builder(null, "End", action(ACTION_END, 2)).build())
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(ID, notification)
        } catch (e: Exception) {
            // For example when Android refuses a microphone service because the app was not in front.
            EventLog.e("voice.service", e, "foreground service refused")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "hands-free"
        private const val ID = 7
        private const val ACTION_END = "dev.lfm.mobile.voice.END"
        private const val ACTION_SKIP = "dev.lfm.mobile.voice.SKIP"
        @Volatile var onEnd: (() -> Unit)? = null
        @Volatile var onSkip: (() -> Unit)? = null
        fun start(context: Context) {
            val intent = Intent(context, VoiceSessionService::class.java)
            context.startForegroundService(intent)
        }
        fun stop(context: Context) { context.stopService(Intent(context, VoiceSessionService::class.java)) }
    }
}
