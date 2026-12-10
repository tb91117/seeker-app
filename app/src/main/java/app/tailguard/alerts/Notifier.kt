package app.tailguard.alerts

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.tailguard.MainActivity
import app.tailguard.R
import app.tailguard.domain.Jupiter
import app.tailguard.domain.WatchAlert

/** Watchlist alerts as notifications: tap opens the risk card; "Sell on Jupiter" opens Jupiter's swap page. */
object Notifier {
    const val CHANNEL_ID = "watch_alerts"
    private const val GROUP = "app.tailguard.WATCH"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Watchlist alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Price, liquidity and risk changes for the tokens you watch."
            },
        )
    }

    /** Notifications are allowed (the Android 13+ permission is granted and the user hasn't turned them off). */
    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    @SuppressLint("MissingPermission") // checked in canPost()
    fun post(context: Context, alert: WatchAlert) {
        if (!canPost(context)) return
        ensureChannel(context)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, requestCode(alert.mint, 0), MainActivity.openTokenIntent(context, alert.mint), flags)
        val sell = PendingIntent.getActivity(
            context,
            requestCode(alert.mint, 1),
            Intent(Intent.ACTION_VIEW, Uri.parse(Jupiter.sellUrl(alert.mint))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            flags,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tailguard)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setGroup(GROUP)
            .addAction(0, "Risk card", open)
            .addAction(0, "Sell on Jupiter", sell)
            .build()
        NotificationManagerCompat.from(context).notify(notificationId(alert), notification)
    }

    private fun requestCode(mint: String, n: Int) = mint.hashCode() * 31 + n

    /** One notification per token and kind: a newer price alert replaces the older one. */
    private fun notificationId(alert: WatchAlert) = (alert.mint + alert.kind.name).hashCode()
}
