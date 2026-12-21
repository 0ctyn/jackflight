package dev.jackflight.app.util

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.jackflight.app.MainActivity
import dev.jackflight.app.R
import dev.jackflight.app.service.HeadsetMonitorService

object NotificationHelper {
    private const val LEGACY_CHANNEL_ONGOING = "jackflight_ongoing"
    private const val LEGACY_CHANNEL_EVENTS = "jackflight_events"

    const val CHANNEL_ONGOING = "jackflight_ongoing_v2"
    const val CHANNEL_EVENTS = "jackflight_events_v2"
    const val ID_ONGOING = 1001
    private const val ID_EVENT = 2001

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        // Delete old noisy channels so Android applies the new quiet importance levels immediately
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_ONGOING) }
        runCatching { manager.deleteNotificationChannel(LEGACY_CHANNEL_EVENTS) }

        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            "Headset Monitor (Silent)",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Minimized background monitor so HyperOS keeps JackFlight alive"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }

        val events = NotificationChannel(
            CHANNEL_EVENTS,
            "State Changes (Quiet)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Quiet alerts when Airplane Mode changes or Shizuku disconnects once"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }

        manager.createNotificationChannel(ongoing)
        manager.createNotificationChannel(events)
    }

    fun buildOngoingNotification(context: Context, text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleIntent = PendingIntent.getForegroundService(
            context,
            1,
            Intent(context, HeadsetMonitorService::class.java).apply {
                action = HeadsetMonitorService.ACTION_TOGGLE_ENABLED
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_qs_tile)
            .setContentTitle("JackFlight")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_qs_tile, "Toggle", toggleIntent)
            .build()
    }

    fun showQuietAlert(context: Context, title: String, message: String) {
        val openIntent = PendingIntent.getActivity(
            context,
            2,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_qs_tile)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openIntent)
            .build()

        notify(context, ID_EVENT, notification)
    }

    fun notify(context: Context, id: Int, notification: Notification) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(id, notification) }
    }
}
