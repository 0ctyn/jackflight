package dev.jackflight.app

import android.app.Application
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.util.NotificationHelper
import dev.jackflight.app.worker.ServiceWatchdogWorker

class JackFlightApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        val userManager = getSystemService(android.os.UserManager::class.java)
        val prefs = AppPreferences(this)
        // WorkManager uses credential-encrypted storage, so only schedule once unlocked
        if (userManager.isUserUnlocked && prefs.automationEnabled) {
            ServiceWatchdogWorker.schedule(this)
        }
    }
}
