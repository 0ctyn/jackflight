package dev.jackflight.app.shizuku

import android.os.Process
import dev.jackflight.app.IRadioControlService
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Bound by Shizuku inside uid=2000 (ADB shell) or uid=0 (root).
 * Executes Android connectivity commands without requiring device root.
 */
class RadioControlUserService : IRadioControlService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun getServiceInfo(): String {
        val uid = Process.myUid()
        val role = when (uid) {
            0 -> "root"
            2000 -> "shell"
            else -> "uid"
        }
        return "$role (uid=$uid)"
    }

    override fun setAirplaneMode(enabled: Boolean): Boolean {
        val primary = if (enabled) {
            "cmd connectivity airplane-mode enable"
        } else {
            "cmd connectivity airplane-mode disable"
        }
        val first = runShell(primary)
        if (first.exitCode == 0) return true

        // Fallback for older MIUI / Android builds
        val flag = if (enabled) "1" else "0"
        val boolVal = if (enabled) "true" else "false"
        val fallback = runShell(
            "settings put global airplane_mode_on $flag && " +
                "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $boolVal"
        )
        return fallback.exitCode == 0
    }

    override fun setWifiEnabled(enabled: Boolean): Boolean {
        val state = if (enabled) "enabled" else "disabled"
        val first = runShell("cmd wifi set-wifi-enabled $state")
        if (first.exitCode == 0) return true
        val svcState = if (enabled) "enable" else "disable"
        return runShell("svc wifi $svcState").exitCode == 0
    }

    override fun setBluetoothEnabled(enabled: Boolean): Boolean {
        val action = if (enabled) "enable" else "disable"
        val first = runShell("cmd bluetooth_manager $action")
        if (first.exitCode == 0) return true
        return runShell("svc bluetooth $action").exitCode == 0
    }

    override fun isAirplaneModeOn(): Boolean {
        return runShell("settings get global airplane_mode_on").output.trim() == "1"
    }

    override fun isWifiOn(): Boolean {
        val out = runShell("settings get global wifi_on").output.trim()
        return out == "1" || out == "2"
    }

    override fun isBluetoothOn(): Boolean {
        return runShell("settings get global bluetooth_on").output.trim() == "1"
    }

    override fun applySelfWhitelist(packageName: String): String {
        if (!PACKAGE_REGEX.matches(packageName)) {
            return "Rejected invalid package name"
        }
        val checks = listOf(
            "Doze whitelist" to "dumpsys deviceidle whitelist +$packageName",
            "Run in background" to "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow",
            "Start foreground" to "cmd appops set $packageName START_FOREGROUND allow",
            "Xiaomi autostart (10008)" to "cmd appops set $packageName 10008 allow",
            "Clear inactive" to "am set-inactive $packageName false",
            "Active standby bucket" to "am set-standby-bucket $packageName active"
        )
        return checks.joinToString("\n") { (label, cmd) ->
            val res = runShell(cmd)
            val status = if (res.exitCode == 0) "OK" else "exit=${res.exitCode}"
            "$status · $label"
        }
    }

    private data class ShellResult(val exitCode: Int, val output: String)

    /**
     * Reads stdout/stderr on a helper thread so waitFor(timeout) can NEVER deadlock
     * when a command hangs.
     */
    private fun runShell(command: String): ShellResult {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()

            val buffer = ByteArrayOutputStream()
            val readerThread = Thread {
                try {
                    process.inputStream.use { input ->
                        val chunk = ByteArray(1024)
                        while (true) {
                            val read = input.read(chunk)
                            if (read <= 0) break
                            buffer.write(chunk, 0, read)
                        }
                    }
                } catch (_: Throwable) {
                    // Process destroyed on timeout
                }
            }.apply {
                isDaemon = true
                start()
            }

            val finished = process.waitFor(6, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(300)
                ShellResult(-1, "Command timed out")
            } else {
                readerThread.join(500)
                ShellResult(process.exitValue(), buffer.toString("UTF-8"))
            }
        } catch (t: Throwable) {
            ShellResult(-1, t.message ?: "Shell execution error")
        }
    }

    companion object {
        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    }
}
