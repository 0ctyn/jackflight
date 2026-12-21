package dev.jackflight.app

import android.app.Application
import android.os.UserManager
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.shizuku.ShizukuController
import dev.jackflight.app.util.NotificationHelper
import dev.jackflight.app.worker.ServiceWatchdogWorker

class JackFlightApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        ShizukuController.init()

        val userManager = getSystemService(UserManager::class.java)
        val prefs = AppPreferences(this)
        // WorkManager uses credential-encrypted storage, so only schedule once unlocked
        if (userManager != null && userManager.isUserUnlocked && prefs.automationEnabled) {
            runCatching { ServiceWatchdogWorker.schedule(this) }
        }
    }
}
