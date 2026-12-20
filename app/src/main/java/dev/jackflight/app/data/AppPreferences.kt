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
        val deviceContext = context.applicationContext.createDeviceProtectedStorageContext()
        deviceContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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

    /** Persisted flag indicating headphones were unplugged and we are waiting for unlock. */
    var pendingRestoreOnUnlock: Boolean
        get() = prefs.getBoolean(KEY_PENDING_RESTORE, false)
        set(value) { prefs.edit().putBoolean(KEY_PENDING_RESTORE, value).commit() }

    var savedWifiEnabled: Boolean
        get() = prefs.getBoolean(KEY_SAVED_WIFI, false)
        set(value) { prefs.edit().putBoolean(KEY_SAVED_WIFI, value).commit() }

    var savedBluetoothEnabled: Boolean
        get() = prefs.getBoolean(KEY_SAVED_BT, false)
        set(value) { prefs.edit().putBoolean(KEY_SAVED_BT, value).commit() }

    var lastConnectedType: String
        get() = prefs.getString(KEY_LAST_TYPE, "None") ?: "None"
        set(value) { prefs.edit().putString(KEY_LAST_TYPE, value).commit() }

    var lastActionMessage: String
        get() = prefs.getString(KEY_LAST_MSG, "Waiting for wired headphones") ?: ""
        set(value) { prefs.edit().putString(KEY_LAST_MSG, value).commit() }

    var wasAppliedByApp: Boolean
        get() = prefs.getBoolean(KEY_APPLIED_BY_APP, false)
        set(value) { prefs.edit().putBoolean(KEY_APPLIED_BY_APP, value).commit() }

    companion object {
        private const val PREFS_NAME = "jackflight_prefs"
        private const val KEY_ENABLED = "automation_enabled"
        private const val KEY_REQUIRE_FRESH_UNLOCK = "require_fresh_unlock"
        private const val KEY_RESTORE_RADIOS = "restore_radios_on_unlock"
        private const val KEY_PENDING_RESTORE = "pending_restore_on_unlock"
        private const val KEY_SAVED_WIFI = "saved_wifi_enabled"
        private const val KEY_SAVED_BT = "saved_bluetooth_enabled"
        private const val KEY_LAST_TYPE = "last_headset_type"
        private const val KEY_LAST_MSG = "last_action_message"
        private const val KEY_APPLIED_BY_APP = "applied_by_app"
    }
}
