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
    const val CHANNEL_ONGOING = "jackflight_ongoing"
    const val CHANNEL_EVENTS = "jackflight_events"
    const val ID_ONGOING = 1001
    private const val ID_EVENT = 2001

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            "Background Headset Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps JackFlight running reliably on Xiaomi HyperOS"
            setShowBadge(false)
        }

        val events = NotificationChannel(
            CHANNEL_EVENTS,
            "Airplane Mode State Changes",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when wired headphones trigger Airplane Mode or unlock restores it"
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
            .setContentTitle("JackFlight Active")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_qs_tile, "Toggle", toggleIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun showEventNotification(context: Context, title: String, message: String) {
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
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(openIntent)
            .build()

        notify(context, ID_EVENT, notification)
    }

    fun notify(context: Context, id: Int, notification: Notification) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(id, notification) }
    }
}
