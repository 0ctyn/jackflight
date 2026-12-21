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
import android.os.UserManager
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
        if (ShizukuController.hasPermission()) {
            prefs.disconnectNotified = false
        }
        updateOngoingNotification()
        JackFlightTileService.requestUpdate(this)
    }

    private val shizukuDeadListener = Shizuku.OnBinderDeadListener {
        notifyDisconnectedOnce("Shizuku stopped. Reopen Shizuku to resume automatic radio control.")
        updateOngoingNotification()
        JackFlightTileService.requestUpdate(this)
    }

    /** Detects 3.5mm TRS/TRRS AND USB-C wired headsets / DAC adapters (ignores chargers). */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            if (addedDevices.any { it.isWiredHeadphoneSink() }) {
                evaluateHeadsetState()
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { it.isWiredHeadphoneSink() }) {
                evaluateHeadsetState()
            }
        }
    }

    /** Legacy broadcast backup for 3.5mm jacks across Xiaomi/HyperOS builds. */
    private val headsetPlugReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_HEADSET_PLUG) {
                evaluateHeadsetState()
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

        ShizukuController.init()
        NotificationHelper.createChannels(this)
        startAsForeground()

        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addBinderDeadListener(shizukuDeadListener)
        }

        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)

        val plugFilter = IntentFilter(Intent.ACTION_HEADSET_PLUG)
        ContextCompat.registerReceiver(this, headsetPlugReceiver, plugFilter, ContextCompat.RECEIVER_EXPORTED)

        val unlockFilter = IntentFilter(Intent.ACTION_USER_PRESENT)
        ContextCompat.registerReceiver(this, unlockReceiver, unlockFilter, ContextCompat.RECEIVER_EXPORTED)

        val userManager = getSystemService(UserManager::class.java)
        if (userManager != null && userManager.isUserUnlocked && prefs.automationEnabled) {
            runCatching { ServiceWatchdogWorker.schedule(this) }
        }
        // Record initial state silently so startup never triggers spurious plug/unplug alerts
        evaluateHeadsetState(initialSync = true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_BOOT_AUTOSTART -> {
                // Silent autostart: never spam popups on boot
                prefs.recordEvent("Autostarted silently on boot")
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this)
            }
            ACTION_REFRESH -> {
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this)
            }
            ACTION_TOGGLE_ENABLED -> {
                prefs.automationEnabled = !prefs.automationEnabled
                val label = if (prefs.automationEnabled) "JackFlight armed" else "JackFlight paused"
                prefs.recordEvent(label)
                showShortToast(label)
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this)
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val userManager = getSystemService(UserManager::class.java)
        if (userManager != null && userManager.isUserUnlocked && prefs.automationEnabled) {
            val restartWork = OneTimeWorkRequestBuilder<ServiceWatchdogWorker>()
                .setInitialDelay(3, TimeUnit.SECONDS)
                .build()
            runCatching { WorkManager.getInstance(this).enqueue(restartWork) }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        runCatching { unregisterReceiver(headsetPlugReceiver) }
        runCatching { unregisterReceiver(unlockReceiver) }
        runCatching { Shizuku.removeBinderReceivedListener(shizukuBinderListener) }
        runCatching { Shizuku.removeBinderDeadListener(shizukuDeadListener) }
        ioExecutor.shutdownNow()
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
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NotificationHelper.ID_ONGOING, notification)
        }
    }

    private fun evaluateHeadsetState(initialSync: Boolean = false) {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val wiredDevice = outputs.firstOrNull { it.isWiredHeadphoneSink() }
        val connected = wiredDevice != null
        val label = wiredDevice?.describeWiredType() ?: "Unplugged"

        if (initialSync) {
            lastPluggedState = connected
            prefs.lastConnectedType = label
            updateOngoingNotification()
            return
        }
        handleHeadsetTransition(connected, label)
    }

    private fun handleHeadsetTransition(connected: Boolean, deviceLabel: String) {
        if (lastPluggedState == connected) return
        lastPluggedState = connected
        prefs.lastConnectedType = if (connected) deviceLabel else "Unplugged"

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
            if (!ShizukuController.isShizukuRunning() || !ShizukuController.hasPermission()) {
                prefs.airplaneSetByApp = false
                notifyDisconnectedOnce("Shizuku disconnected — automatic Airplane Mode paused.")
                updateOngoingNotification()
                JackFlightTileService.requestUpdate(this@HeadsetMonitorService)
                return@execute
            }

            // Snapshot prior Wi-Fi / BT state in case optional restore is enabled
            prefs.savedWifiEnabled = ShizukuController.isWifiOn()
            prefs.savedBluetoothEnabled = ShizukuController.isBluetoothOn()

            val airplaneOk = ShizukuController.setAirplaneMode(true)
            val wifiOffOk = ShizukuController.setWifiEnabled(false)
            val btOffOk = ShizukuController.setBluetoothEnabled(false)

            if (!airplaneOk && !ShizukuController.isShizukuRunning()) {
                prefs.airplaneSetByApp = false
                notifyDisconnectedOnce("Shizuku stopped while enabling Airplane Mode.")
                updateOngoingNotification()
                return@execute
            }

            prefs.disconnectNotified = false
            prefs.airplaneSetByApp = airplaneOk

            val summary = buildString {
                append(if (airplaneOk) "Airplane ON" else "Airplane failed")
                append(if (wifiOffOk) " · Wi-Fi OFF" else " · Wi-Fi failed")
                append(if (btOffOk) " · BT OFF" else " · BT failed")
            }
            prefs.recordEvent("$deviceLabel: $summary")
            notifyStateChange("Flight mode enabled", "$deviceLabel — $summary")
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this@HeadsetMonitorService)
        }
    }

    private fun onHeadphonesUnplugged() {
        // CRITICAL: Never touch radios or show any alert if JackFlight didn't turn Airplane Mode on
        if (!prefs.airplaneSetByApp) {
            updateOngoingNotification()
            return
        }

        val mustWaitForUnlock = prefs.requireFreshUnlock || keyguardManager.isKeyguardLocked
        if (mustWaitForUnlock) {
            prefs.pendingRestoreOnUnlock = true
            prefs.recordEvent("Unplugged — waiting for unlock to exit Airplane Mode")
            if (ShizukuController.isShizukuRunning() && ShizukuController.hasPermission()) {
                notifyStateChange(
                    "Waiting for unlock",
                    "Airplane Mode stays on until you unlock again."
                )
            }
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this)
        } else {
            restoreAfterUnlock()
        }
    }

    private fun handleDeviceUnlocked() {
        if (!prefs.automationEnabled || !prefs.pendingRestoreOnUnlock || !prefs.airplaneSetByApp) return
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
        if (!prefs.airplaneSetByApp) {
            prefs.pendingRestoreOnUnlock = false
            return
        }
        ioExecutor.execute {
            if (!ShizukuController.isShizukuRunning() || !ShizukuController.hasPermission()) {
                // Keep pending flag so unlock works after Shizuku returns, but notify AT MOST ONCE
                notifyDisconnectedOnce("Shizuku disconnected — Airplane Mode left on.")
                updateOngoingNotification()
                return@execute
            }

            val airplaneOffOk = ShizukuController.setAirplaneMode(false)
            val extras = mutableListOf<String>()
            if (prefs.restoreRadiosOnUnlock) {
                if (prefs.savedWifiEnabled && ShizukuController.setWifiEnabled(true)) {
                    extras.add("Wi-Fi ON")
                }
                if (prefs.savedBluetoothEnabled && ShizukuController.setBluetoothEnabled(true)) {
                    extras.add("BT ON")
                }
            }

            prefs.disconnectNotified = false
            if (airplaneOffOk) {
                prefs.pendingRestoreOnUnlock = false
                prefs.airplaneSetByApp = false
            }

            val detail = if (extras.isEmpty()) {
                "Airplane Mode turned off after unlock."
            } else {
                "Airplane Mode off · ${extras.joinToString(" · ")}"
            }
            prefs.recordEvent(detail)
            notifyStateChange(
                if (airplaneOffOk) "Airplane Mode disabled" else "Could not exit Airplane Mode",
                detail
            )
            updateOngoingNotification()
            JackFlightTileService.requestUpdate(this@HeadsetMonitorService)
        }
    }

    /**
     * Posts a quiet disconnect notice EXACTLY ONCE, then silences all future
     * disconnect alerts until Shizuku successfully reconnects/executes.
     */
    private fun notifyDisconnectedOnce(message: String) {
        prefs.recordEvent(message)
        if (prefs.disconnectNotified) return
        prefs.disconnectNotified = true
        NotificationHelper.showQuietAlert(this, "Shizuku disconnected", message)
    }

    private fun notifyStateChange(title: String, body: String) {
        NotificationHelper.showQuietAlert(this, title, body)
        showShortToast("$title: $body")
    }

    private fun showShortToast(text: String) {
        mainHandler.post {
            Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun ongoingStatusText(): String = when {
        !prefs.automationEnabled -> "Paused"
        !ShizukuController.isShizukuRunning() -> "Shizuku disconnected"
        !ShizukuController.hasPermission() -> "Shizuku permission needed"
        prefs.pendingRestoreOnUnlock && prefs.airplaneSetByApp -> "Waiting for unlock"
        prefs.airplaneSetByApp -> "Headset active · Airplane Mode on"
        else -> "Monitoring wired headphones"
    }

    private fun updateOngoingNotification() {
        val notification = NotificationHelper.buildOngoingNotification(this, ongoingStatusText())
        NotificationHelper.notify(this, NotificationHelper.ID_ONGOING, notification)
    }

    private fun AudioDeviceInfo.isWiredHeadphoneSink(): Boolean {
        if (!isSink) return false
        return when (type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET -> true
            AudioDeviceInfo.TYPE_USB_DEVICE -> channelCounts.isNotEmpty()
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
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
