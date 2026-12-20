# JackFlight (Shizuku Wired Headset Airplane Mode)

Android app (Kotlin, minSdk 26, targetSdk 35) that uses **Shizuku** to detect any wired headphone connection (3.5mm jack or USB-C wired headset/DAC), turn **ON Airplane Mode**, explicitly force **Wi-Fi OFF** and **Bluetooth OFF**, and turn Airplane Mode **back OFF only after the device is unlocked again**.

## Key Features
- **Any Wired Headphones**: Dual detection using `AudioManager.registerAudioDeviceCallback` (3.5mm + USB-C headsets/DACs) and `Intent.ACTION_HEADSET_PLUG`.
- **Unlock-Gated Restoration**: Persists `pendingRestoreOnUnlock` synchronously to SharedPreferences. Unplugging while locked keeps Airplane Mode ON until `ACTION_USER_PRESENT` fires.
- **Force Wi-Fi & Bluetooth Off**: Explicitly runs `cmd wifi set-wifi-enabled disabled` and `cmd bluetooth_manager disable` (with fallbacks) so Android's airplane radio memory never leaves them on.
- **Notification + Toast Feedback**: Sends a heads-up/status notification and shows a Toast on every state change.
- **Quick Settings Tile**: One-tap `TileService` toggle reflecting Active / Waiting Unlock / Paused / Shizuku Missing.
- **Guaranteed Autostart (Direct Boot)**: `BootReceiver` and `HeadsetMonitorService` are `directBootAware="true"` and listen for `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, `USER_UNLOCKED`, `QUICKBOOT_POWERON`, and `MY_PACKAGE_REPLACED`, reading preferences from Device Protected Storage so monitoring resumes even before your first unlock after reboot.
- **Xiaomi HyperOS / MIUI Resistance**: Persistent `specialUse` foreground service (`START_STICKY`), 15-minute WorkManager watchdog, HyperOS Autostart & Battery Saver deep links, and one-tap Shizuku Doze/AppOps whitelist (`OP_AUTO_START` 10008 included).

## Build & Install
1. Open this folder in **Android Studio Ladybug (2024.2+)** or newer.
2. Sync Gradle (JDK 17 required).
3. Build via **Build > Build APK(s)** or run:
   ```bash
   ./gradlew assembleDebug
   ```
4. Install `app/build/outputs/apk/debug/app-debug.apk` on your device.
5. Open **Shizuku**, start it via Wireless Debugging (or ADB), then open **JackFlight** and tap **Grant Shizuku**.

## Recommended Xiaomi HyperOS Settings
1. **Autostart**: Settings → Apps → Permissions → Background autostart → **JackFlight (ON)**
2. **Battery Saver**: App info → Battery → **No restrictions**
3. **Recents Lock**: Open Recents, long-press JackFlight, tap the **Padlock** icon
4. **In-App Shizuku Whitelist**: Tap **Apply HyperOS Shell Whitelist** inside JackFlight
