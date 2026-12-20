package dev.jackflight.app;

interface IRadioControlService {
    /** Required by Shizuku UserService teardown protocol (fixed transaction code). */
    void destroy() = 16777114;

    boolean setAirplaneMode(boolean enabled) = 1;
    boolean setWifiEnabled(boolean enabled) = 2;
    boolean setBluetoothEnabled(boolean enabled) = 3;

    boolean isAirplaneModeOn() = 4;
    boolean isWifiOn() = 5;
    boolean isBluetoothOn() = 6;

    /** Adds package to Doze whitelist & unlocks background appops via shell. */
    String applySelfWhitelist(String packageName) = 7;

    /** Returns live privileged identity (e.g. "shell (uid=2000)" or "root (uid=0)"). */
    String getServiceInfo() = 8;
}
