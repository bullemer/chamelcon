package de.xbg.chameleonstream

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Foreground service while streaming. Android (and MIUI in particular) closes the camera and
 * cuts the network of an app in the background; a foreground service of type camera +
 * microphone keeps both, also with the screen off. A partial wake lock keeps the CPU and a
 * Wi-Fi lock keeps Wi-Fi awake. The stream itself stays in MainActivity (the activity is
 * only stopped, not destroyed, while the app is in the background).
 */
class StreamService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Streaming"
        val notification = notification(text)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(ID, notification)
        }
        acquireLocks()
        return START_NOT_STICKY  // without the activity there is no stream to keep
    }

    private fun acquireLocks() {
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chameleon-stream:stream").apply { acquire() }
        }
        if (wifi == null) {
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                       else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(mode, "chameleon-stream:stream").apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        wake = null; wifi = null
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Streaming", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Chameleon Stream")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "stream"
        private const val EXTRA_TEXT = "text"
        @Volatile var running = false
            private set

        /** Start, or update the notification text. Must first be called while the app is in front. */
        fun show(ctx: Context, text: String) {
            running = true
            ContextCompat.startForegroundService(ctx, Intent(ctx, StreamService::class.java).putExtra(EXTRA_TEXT, text))
        }

        fun stop(ctx: Context) {
            running = false
            ctx.stopService(Intent(ctx, StreamService::class.java))
        }
    }
}
