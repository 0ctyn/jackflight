package dev.jackflight.app.worker

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.service.HeadsetMonitorService
import java.util.concurrent.TimeUnit

class ServiceWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val prefs = AppPreferences(applicationContext)
        if (prefs.automationEnabled) {
            HeadsetMonitorService.start(applicationContext, HeadsetMonitorService.ACTION_REFRESH)
        }
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "jackflight_service_watchdog"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ServiceWatchdogWorker>(
                15, TimeUnit.MINUTES
            ).build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
