package dev.jackflight.app.service

import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.shizuku.ShizukuController
import dev.jackflight.app.util.NotificationHelper
import dev.jackflight.app.worker.ServiceWatchdogWorker
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HeadsetMonitorService : Service() {

    private lateinit var prefs: AppPreferences
    private lateinit var audioManager: AudioManager
    private lateinit var keyguardManager: KeyguardManager
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var lastPluggedState: Boolean? = null

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        ShizukuController.bindIfReady()
        updateOngoingNotification()
        JackFlightTileService.requestUpdate(this)
    }

    private val shizukuDeadListener = Shizuku.OnBinderDeadListener {
        updateOngoingNotification()
        JackFlightTileService.requestUpdate(this)
        notifyAndToast("Shizuku stopped", "Open Shizuku to resume automatic radio control.")
    }

    /** Detects 3.5mm TRS/TRRS AND USB-C wired headsets / DAC adapters. */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { it.isWiredHeadphoneSink() }) {
                evaluateHeadsetState(trigger = "AudioDeviceCallback")
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { it.isWiredHeadphoneSink() }) {
                evaluateHeadsetState(trigger = "AudioDeviceCallback")
            }
        }
    }

    /** Legacy broadcast backup for 3.5mm jacks across Xiaomi/HyperOS builds. */
    private val headsetPlugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_HEADSET_PLUG) {
                val plugged = intent.getIntExtra("state", 0) == 1
                val name = intent.getStringExtra("name") ?: "3.5mm Wired Headset"
                handleHeadsetTransition(plugged, name)
            }
        }
    }

    /** Unlock receiver: restores Airplane Mode ONLY after device unlock. */
    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_USER_PRESENT) {
                handleDeviceUnlocked()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = AppPreferences(this)
        audioManager = getSystemService(AudioManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)

        NotificationHelper.createChannels(this)
        startAsForeground()

        Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        Shizuku.addBinderDeadListener(shizukuDeadListener)
        ShizukuController.bindIfReady()

        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)

        val plugFilter = IntentFilter(Intent.ACTION_HEADSET_PLUG)
        ContextCompat.registerReceiver(this, headsetPlugReceiver, plugFilter, ContextCompat.RECEIVER_EXPORTED)

        val unlockFilter = IntentFilter(Intent.ACTION_USER_PRESENT)
        ContextCompat.registerReceiver(this, unlockReceiver, unlockFilter, ContextCompat.RECEIVER_EXPORTED)

        val userManager = getSystemService(android.os.UserManager::class.java)
        if (userManager.isUserUnlocked) {
            ServiceWatchdogWorker.schedule(this)
        }
        evaluateHeadsetState(trigger = "ServiceStart", initialSync = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_BOOT_AUTOSTART -> {
                ShizukuController.bindIfReady()
                notifyAndToast(
                    "JackFlight autostarted",
                    "Wired headset monitor is running after device reboot."
                )
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this)
            }
            ACTION_REFRESH -> {
                ShizukuController.bindIfReady()
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this)
            }
            ACTION_TOGGLE_ENABLED -> {
                prefs.automationEnabled = !prefs.automationEnabled
                val stateText = if (prefs.automationEnabled) "enabled" else "paused"
                prefs.lastActionMessage = "Automation $stateText via Quick Settings"
                notifyAndToast(
                    "JackFlight $stateText",
                    if (prefs.automationEnabled) {
                        "Monitoring wired headphones for Airplane Mode."
                    } else {
                        "Headphone triggers are paused until re-enabled."
                    }
                )
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this)
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Resist swipe-away task kills on HyperOS/MIUI
        val userManager = getSystemService(android.os.UserManager::class.java)
        if (userManager.isUserUnlocked) {
            val restartWork = OneTimeWorkRequestBuilder<ServiceWatchdogWorker>()
                .setInitialDelay(3, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(this).enqueue(restartWork)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        runCatching { unregisterReceiver(headsetPlugReceiver) }
        runCatching { unregisterReceiver(unlockReceiver) }
        runCatching { Shizuku.removeBinderReceivedListener(shizukuBinderListener) }
        runCatching { Shizuku.removeBinderDeadListener(shizukuDeadListener) }
        ioExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val notification = NotificationHelper.buildOngoingNotification(
            context = this,
            text = ongoingStatusText()
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NotificationHelper.ID_ONGOING,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NotificationHelper.ID_ONGOING, notification)
        }
    }

    private fun evaluateHeadsetState(trigger: String, initialSync: Boolean = false) {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val wiredDevice = outputs.firstOrNull { it.isWiredHeadphoneSink() }
        val connected = wiredDevice != null
        val label = wiredDevice?.describeWiredType() ?: "None"
        if (initialSync && !connected) {
            lastPluggedState = false
            updateOngoingNotification()
            return
        }
        handleHeadsetTransition(connected, label)
    }

    private fun handleHeadsetTransition(connected: Boolean, deviceLabel: String) {
        if (lastPluggedState == connected) return
        lastPluggedState = connected
        prefs.lastConnectedType = if (connected) deviceLabel else "None"

        if (!prefs.automationEnabled) {
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this)
            return
        }

        if (connected) {
            onHeadphonesPluggedIn(deviceLabel)
        } else {
            onHeadphonesUnplugged()
        }
    }

    private fun onHeadphonesPluggedIn(deviceLabel: String) {
        prefs.pendingRestoreOnUnlock = false
        ioExecutor.execute {
            val shizuku = ShizukuController.getService()
            if (shizuku == null) {
                prefs.lastActionMessage = "Shizuku not ready when $deviceLabel plugged in"
                notifyAndToast(
                    "Shizuku disconnected",
                    "Detected $deviceLabel, but could not enable Airplane Mode."
                )
                updateOngoingNotification()
                return@execute
            }

            // Snapshot prior Wi-Fi / BT state in case user enables optional restore
            prefs.savedWifiEnabled = shizuku.isWifiOn
            prefs.savedBluetoothEnabled = shizuku.isBluetoothOn

            val airplaneOk = shizuku.setAirplaneMode(true)
            val wifiOffOk = shizuku.setWifiEnabled(false)
            val btOffOk = shizuku.setBluetoothEnabled(false)
            prefs.wasAppliedByApp = airplaneOk

            val summary = buildString {
                append(if (airplaneOk) "Airplane ON" else "Airplane failed")
                append(if (wifiOffOk) " · Wi-Fi OFF" else " · Wi-Fi failed")
                append(if (btOffOk) " · BT OFF" else " · BT failed")
            }
            prefs.lastActionMessage = "$deviceLabel plugged in: $summary"
            notifyAndToast("Flight mode enabled", "$deviceLabel connected — $summary.")
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this@HeadsetMonitorService)
        }
    }

    private fun onHeadphonesUnplugged() {
        val mustWaitForUnlock = prefs.requireFreshUnlock || keyguardManager.isKeyguardLocked
        if (mustWaitForUnlock) {
            prefs.pendingRestoreOnUnlock = true
            prefs.lastActionMessage = "Headphones unplugged — waiting for unlock to exit Airplane Mode"
            notifyAndToast(
                "Waiting for unlock",
                "Headphones unplugged. Airplane Mode stays ON until you unlock again."
            )
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this)
        } else {
            restoreAfterUnlock()
        }
    }

    private fun handleDeviceUnlocked() {
        if (!prefs.automationEnabled || !prefs.pendingRestoreOnUnlock) return
        val stillConnected = audioManager
            .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { it.isWiredHeadphoneSink() }
        if (stillConnected) {
            prefs.pendingRestoreOnUnlock = false
            updateOngoingNotification()
            return
        }
        restoreAfterUnlock()
    }

    private fun restoreAfterUnlock() {
        prefs.pendingRestoreOnUnlock = false
        ioExecutor.execute {
            val shizuku = ShizukuController.getService()
            if (shizuku == null) {
                prefs.pendingRestoreOnUnlock = true
                notifyAndToast(
                    "Shizuku unavailable",
                    "Unlocked, but Shizuku is disconnected. Airplane Mode remains ON."
                )
                return@execute
            }

            val airplaneOffOk = shizuku.setAirplaneMode(false)
            val extras = mutableListOf<String>()
            if (prefs.restoreRadiosOnUnlock) {
                if (prefs.savedWifiEnabled) {
                    shizuku.setWifiEnabled(true)
                    extras.add("Wi-Fi ON")
                }
                if (prefs.savedBluetoothEnabled) {
                    shizuku.setBluetoothEnabled(true)
                    extras.add("BT ON")
                }
            }
            prefs.wasAppliedByApp = false

            val detail = if (extras.isEmpty()) {
                "Airplane Mode turned OFF after unlock."
            } else {
                "Airplane Mode OFF · ${extras.joinToString(" · ")}"
            }
            prefs.lastActionMessage = detail
            notifyAndToast(
                if (airplaneOffOk) "Airplane Mode disabled" else "Restore failed",
                detail
            )
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this@HeadsetMonitorService)
        }
    }

    private fun ongoingStatusText(): String = when {
        !prefs.automationEnabled -> "Paused · Tap Quick Settings tile to resume"
        !ShizukuController.isShizukuRunning() -> "Shizuku stopped · waiting for binder"
        prefs.pendingRestoreOnUnlock -> "Unplugged · waiting for device unlock"
        lastPluggedState == true -> "Wired headset active · Airplane, Wi-Fi & BT enforced"
        else -> "Monitoring 3.5mm and USB-C headsets"
    }

    private fun updateOngoingNotification() {
        val notification = NotificationHelper.buildOngoingNotification(this, ongoingStatusText())
        NotificationHelper.notify(this, NotificationHelper.ID_ONGOING, notification)
    }

    private fun notifyAndToast(title: String, body: String) {
        NotificationHelper.showEventNotification(this, title, body)
        mainHandler.post {
            Toast.makeText(applicationContext, "$title: $body", Toast.LENGTH_LONG).show()
        }
    }

    private fun AudioDeviceInfo.isWiredHeadphoneSink(): Boolean {
        if (!isSink) return false
        return when (type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET -> true
            AudioDeviceInfo.TYPE_USB_DEVICE -> true // USB-C wired DAC / dongle
            else -> false
        }
    }

    private fun AudioDeviceInfo.describeWiredType(): String = when (type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "3.5mm Wired Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "3.5mm Headphones"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C Wired Headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-C Audio DAC"
        else -> "Wired Audio"
    }

    companion object {
        const val ACTION_BOOT_AUTOSTART = "dev.jackflight.app.action.BOOT_AUTOSTART"
        const val ACTION_REFRESH = "dev.jackflight.app.action.REFRESH"
        const val ACTION_TOGGLE_ENABLED = "dev.jackflight.app.action.TOGGLE_ENABLED"

        fun start(context: Context, action: String? = null) {
            val intent = Intent(context, HeadsetMonitorService::class.java).apply {
                this.action = action
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}
