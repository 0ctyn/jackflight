package dev.jackflight.app.shizuku

import dev.jackflight.app.IRadioControlService
import java.io.BufferedReader
import java.io.InputStreamReader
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
        val out = runShell("settings get global airplane_mode_on").output.trim()
        return out == "1"
    }

    override fun isWifiOn(): Boolean {
        val out = runShell("settings get global wifi_on").output.trim()
        return out == "1" || out == "2"
    }

    override fun isBluetoothOn(): Boolean {
        val out = runShell("settings get global bluetooth_on").output.trim()
        return out == "1"
    }

    override fun applySelfWhitelist(packageName: String): String {
        if (!PACKAGE_REGEX.matches(packageName)) {
            return "Rejected invalid package name"
        }
        val commands = listOf(
            "dumpsys deviceidle whitelist +$packageName",
            "cmd appops set $packageName RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set $packageName START_FOREGROUND allow",
            "cmd appops set $packageName 10008 allow", // Xiaomi MIUI/HyperOS OP_AUTO_START
            "am set-inactive $packageName false",
            "am set-standby-bucket $packageName active"
        )
        val results = commands.map { cmd ->
            val res = runShell(cmd)
            "$cmd -> exit=${res.exitCode}"
        }
        return results.joinToString("\n")
    }

    private data class ShellResult(val exitCode: Int, val output: String)

    private fun runShell(command: String): ShellResult {
        return try {
            val process = ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start()
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val output = reader.readText()
            val finished = process.waitFor(6, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                ShellResult(-1, "Command timed out")
            } else {
                ShellResult(process.exitValue(), output)
            }
        } catch (t: Throwable) {
            ShellResult(-1, t.message ?: "Shell execution error")
        }
    }

    companion object {
        private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    }
}
