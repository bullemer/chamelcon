package tv.matchday.camera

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
 * Foreground service while streaming. Two owners: the camera screen (type camera + microphone)
 * and the Falcon screen, which only forwards the Falcon's stream (type connectedDevice: no
 * camera permission needed, which Android 14+ would otherwise demand; plus microphone when
 * the stream's sound comes from a microphone of this phone).
 *
 * Android (and MIUI in particular) closes the camera and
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
        val falcon = intent?.getBooleanExtra(EXTRA_FALCON, false) ?: false
        val mic = intent?.getBooleanExtra(EXTRA_MIC, false) ?: false
        val notification = notification(text, falcon)
        if (Build.VERSION.SDK_INT >= 29) {
            val camera = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (falcon) {
                // Should Android refuse the type (its conditions differ per version), fall back to
                // the camera type rather than crash; that one works when the permissions are granted.
                // With a microphone of the phone as the stream's sound, the service must be of the
                // microphone type as well, or Android silences it in the background.
                val device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                try {
                    try { startForeground(ID, notification, if (mic) device or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else device) }
                    catch (e: SecurityException) { if (!mic) throw e; startForeground(ID, notification, device) }  // no microphone permission
                }
                catch (e: SecurityException) {
                    android.util.Log.w("MatchdayCamera", "connectedDevice foreground type refused", e)
                    startForeground(ID, notification, camera)
                }
            } else startForeground(ID, notification, camera)
        } else {
            startForeground(ID, notification)
        }
        acquireLocks()
        return START_NOT_STICKY  // without the activity there is no stream to keep
    }

    private fun acquireLocks() {
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "matchday:stream").apply { acquire(WAKE_MAX_MS) }
        }
        if (wifi == null) {
            val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                       else @Suppress("DEPRECATION") WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(mode, "matchday:stream").apply { setReferenceCounted(false); acquire() }
        }
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        wifi?.let { if (it.isHeld) it.release() }
        wake = null; wifi = null
        super.onDestroy()
    }

    private fun notification(text: String, falcon: Boolean): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Streaming", NotificationManager.IMPORTANCE_LOW))
        }
        // Open the screen that is streaming, not always the camera screen.
        val screen = if (falcon) tv.matchday.camera.falcon.FalconActivity::class.java else MainActivity::class.java
        val open = PendingIntent.getActivity(this, if (falcon) 1 else 0, Intent(this, screen)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setContentTitle("Matchday Camera")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val ID = 1
        /** Safety net only: the wake lock ends with the stream; no match day stream lasts 8 hours. */
        private const val WAKE_MAX_MS = 8 * 60 * 60 * 1000L
        private const val CHANNEL = "stream"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_FALCON = "falcon"
        private const val EXTRA_MIC = "mic"
        @Volatile var running = false
            private set
        /** Which screen owns the running service; a screen can only stop its own. */
        @Volatile private var ownerFalcon = false

        /** Start, or update the notification text. Must first be called while the app is in front. */
        fun show(ctx: Context, text: String, falcon: Boolean = false, mic: Boolean = false) {
            running = true; ownerFalcon = falcon
            ContextCompat.startForegroundService(ctx, Intent(ctx, StreamService::class.java)
                .putExtra(EXTRA_TEXT, text).putExtra(EXTRA_FALCON, falcon).putExtra(EXTRA_MIC, mic))
        }

        /** Stops the service if [falcon] matches its owner (a late onDestroy of the other screen must not). */
        fun stop(ctx: Context, falcon: Boolean = false) {
            if (!running || ownerFalcon != falcon) return
            running = false
            ctx.stopService(Intent(ctx, StreamService::class.java))
        }
    }
}
