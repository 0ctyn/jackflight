package dev.jackflight.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.service.HeadsetMonitorService
import dev.jackflight.app.worker.ServiceWatchdogWorker

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val supported = action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_USER_UNLOCKED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        if (!supported) return

        val prefs = AppPreferences(context)
        if (!prefs.automationEnabled) return

        val isDirectBoot = action == Intent.ACTION_LOCKED_BOOT_COMPLETED
        val triggerNote = if (isDirectBoot) {
            "Autostarted on boot (Direct Boot, before unlock)"
        } else {
            "Autostarted after $action"
        }
        prefs.lastActionMessage = triggerNote

        // Start foreground service immediately even before first unlock
        HeadsetMonitorService.start(context, HeadsetMonitorService.ACTION_BOOT_AUTOSTART)

        // Schedule WorkManager watchdog once credential-encrypted storage is unlocked
        if (!isDirectBoot) {
            ServiceWatchdogWorker.schedule(context)
        }
    }
}
