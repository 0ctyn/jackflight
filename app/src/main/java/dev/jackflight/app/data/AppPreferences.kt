package dev.jackflight.app.data

import android.content.Context
import android.content.SharedPreferences

class AppPreferences(context: Context) {
    /**
     * Stored in Device Protected Storage so BootReceiver & HeadsetMonitorService
     * can safely read preferences during LOCKED_BOOT_COMPLETED (Direct Boot)
     * before the user enters their lock screen PIN for the first time.
     */
    private val prefs: SharedPreferences = run {
        val appCtx = context.applicationContext
        val deviceCtx = appCtx.createDeviceProtectedStorageContext()
        deviceCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    var automationEnabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) { prefs.edit().putBoolean(KEY_ENABLED, value).commit() }

    /**
     * When true, unplugging headphones ALWAYS waits for the next ACTION_USER_PRESENT
     * unlock event before turning Airplane Mode back off.
     */
    var requireFreshUnlock: Boolean
        get() = prefs.getBoolean(KEY_REQUIRE_FRESH_UNLOCK, true)
        set(value) { prefs.edit().putBoolean(KEY_REQUIRE_FRESH_UNLOCK, value).commit() }

    /** Optionally restore prior Wi-Fi / Bluetooth state after Airplane Mode turns off. */
    var restoreRadiosOnUnlock: Boolean
        get() = prefs.getBoolean(KEY_RESTORE_RADIOS, false)
        set(value) { prefs.edit().putBoolean(KEY_RESTORE_RADIOS, value).commit() }

    /**
     * True ONLY when JackFlight itself turned Airplane Mode ON for the current headset session.
     * Prevents unplug/unlock events from doing anything or spamming errors when automation didn't run.
     */
    var airplaneSetByApp: Boolean
        get() = prefs.getBoolean(KEY_AIRPLANE_BY_APP, false)
        set(value) { prefs.edit().putBoolean(KEY_AIRPLANE_BY_APP, value).commit() }

    /** Persisted flag indicating headphones were unplugged and we are waiting for unlock. */
    var pendingRestoreOnUnlock: Boolean
        get() = prefs.getBoolean(KEY_PENDING_RESTORE, false)
        set(value) { prefs.edit().putBoolean(KEY_PENDING_RESTORE, value).commit() }

    /**
     * Ensures JackFlight notifies about a Shizuku disconnect ONCE and then stays
     * completely silent until Shizuku successfully executes/reconnects again.
     */
    var disconnectNotified: Boolean
        get() = prefs.getBoolean(KEY_DISCONNECT_NOTIFIED, false)
        set(value) { prefs.edit().putBoolean(KEY_DISCONNECT_NOTIFIED, value).commit() }

    var savedWifiEnabled: Boolean
        get() = prefs.getBoolean(KEY_SAVED_WIFI, false)
        set(value) { prefs.edit().putBoolean(KEY_SAVED_WIFI, value).commit() }

    var savedBluetoothEnabled: Boolean
        get() = prefs.getBoolean(KEY_SAVED_BT, false)
        set(value) { prefs.edit().putBoolean(KEY_SAVED_BT, value).commit() }

    var lastConnectedType: String
        get() = prefs.getString(KEY_LAST_TYPE, "Unplugged") ?: "Unplugged"
        set(value) { prefs.edit().putString(KEY_LAST_TYPE, value).commit() }

    var lastActionMessage: String
        get() = prefs.getString(KEY_LAST_MSG, "Waiting for wired headphones") ?: "Waiting for wired headphones"
        set(value) { prefs.edit().putString(KEY_LAST_MSG, value).commit() }

    var lastActionTime: Long
        get() = prefs.getLong(KEY_LAST_TIME, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_TIME, value).commit() }

    fun recordEvent(message: String) {
        prefs.edit()
            .putString(KEY_LAST_MSG, message)
            .putLong(KEY_LAST_TIME, System.currentTimeMillis())
            .commit()
    }

    companion object {
        private const val PREFS_NAME = "jackflight_prefs"
        private const val KEY_ENABLED = "automation_enabled"
        private const val KEY_REQUIRE_FRESH_UNLOCK = "require_fresh_unlock"
        private const val KEY_RESTORE_RADIOS = "restore_radios_on_unlock"
        private const val KEY_AIRPLANE_BY_APP = "airplane_set_by_app"
        private const val KEY_PENDING_RESTORE = "pending_restore_on_unlock"
        private const val KEY_DISCONNECT_NOTIFIED = "disconnect_notified"
        private const val KEY_SAVED_WIFI = "saved_wifi_enabled"
        private const val KEY_SAVED_BT = "saved_bluetooth_enabled"
        private const val KEY_LAST_TYPE = "last_headset_type"
        private const val KEY_LAST_MSG = "last_action_message"
        private const val KEY_LAST_TIME = "last_action_time"
    }
}
