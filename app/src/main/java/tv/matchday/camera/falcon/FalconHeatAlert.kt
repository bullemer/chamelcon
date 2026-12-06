package tv.matchday.camera.falcon

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * A notification that pops up when the Falcon raises a heat / cold warning, so it is seen while
 * the phone is in a pocket or another app is in front. Removed again when the warning clears.
 */
object FalconHeatAlert {
    private const val CHANNEL = "falcon-heat"
    private const val ID = 7

    /** Shows [heat] (most serious first), or removes the notification when it is empty. */
    fun show(ctx: Context, heat: Set<FalconStatus.Heat>) {
        val nm = NotificationManagerCompat.from(ctx)
        if (heat.isEmpty()) { nm.cancel(ID); return }
        if (!nm.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val sys = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (sys.getNotificationChannel(CHANNEL) == null) {
            sys.createNotificationChannel(NotificationChannel(CHANNEL, "Falcon heat warnings", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(ctx, 7, Intent(ctx, FalconActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = heat.sortedBy { it.ordinal }.joinToString("\n") { it.text }
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(if (heat.any { it != FalconStatus.Heat.BATTERY_COLD }) "Falcon too hot" else "Falcon battery too cold")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(ID, n)
    }
}
