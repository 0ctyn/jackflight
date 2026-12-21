package dev.jackflight.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import dev.jackflight.app.BuildConfig
import dev.jackflight.app.IRadioControlService
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

object ShizukuController {

    const val REQUEST_CODE_SHIZUKU = 4102
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    private val KNOWN_SHIZUKU_PACKAGES = listOf(
        "moe.shizuku.privileged.api",
        "moe.shizuku.manager",
        "io.github.vvb2060.shizuku"
    )

    private val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    enum class Status {
        NOT_INSTALLED,
        NOT_RUNNING,
        PRE_V11,
        PERMISSION_NEEDED,
        PERMISSION_DENIED,
        READY
    }

    data class ShellResult(
        val exitCode: Int,
        val output: String,
        val engine: String
    )

    data class RadioSnapshot(
        val airplaneOn: Boolean,
        val wifiOn: Boolean,
        val bluetoothOn: Boolean,
        val serviceInfo: String,
        val engine: String
    )

    @Volatile
    private var initialized = false

    @Volatile
    private var remoteService: IRadioControlService? = null

    @Volatile
    private var bindingInProgress = false

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var serviceInfoText: String? = null
        private set

    @Volatile
    var activeEngine: String = "Direct shell"
        private set

    @Volatile
    private var bindLatch: CountDownLatch = CountDownLatch(0)

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    /**
     * Direct privileged shell via Shizuku.newProcess (private in shizuku-api 13.1.5).
     * Runs directly inside the already-running Shizuku server (uid=2000 or uid=0)
     * and avoids Android 16 / HyperOS 3 UserService LoadedApk crashes.
     */
    private val newProcessMethod: Method? by lazy {
        runCatching {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            ).apply { isAccessible = true }
        }.getOrNull()
    }

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, RadioControlUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("radio_control")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        lastError = null
        notifyListeners()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remoteService = null
        bindingInProgress = false
        serviceInfoText = null
        bindLatch.countDown()
        notifyListeners()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            bindingInProgress = false
            val iface = if (service != null && service.pingBinder()) {
                IRadioControlService.Stub.asInterface(service)
            } else {
                null
            }
            remoteService = iface
            if (iface != null) {
                activeEngine = "UserService"
                serviceInfoText = runCatching { iface.serviceInfo }.getOrNull()
                lastError = null
            } else {
                lastError = "Received dead UserService binder"
            }
            bindLatch.countDown()
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindingInProgress = false
            remoteService = null
            bindLatch.countDown()
            notifyListeners()
        }
    }

    fun init() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            initialized = true
            try {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
            } catch (t: Throwable) {
                lastError = t.message
            }
        }
    }

    fun findShizukuPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in KNOWN_SHIZUKU_PACKAGES) {
            val found = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                true
            }.getOrDefault(false)
            if (found) return pkg
        }
        return runCatching {
            pm.getPermissionInfo("moe.shizuku.manager.permission.API_V23", 0).packageName
        }.getOrNull()
    }

    fun openShizukuApp(context: Context): Boolean {
        val pkg = findShizukuPackage(context) ?: SHIZUKU_PACKAGE
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launch) }
            return true
        }
        return false
    }

    fun openShizukuDownloadPage(context: Context) {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://github.com/RikkaApps/Shizuku/releases")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun getShizukuVersionSafe(): String = try {
        if (isShizukuRunning()) "v${Shizuku.getVersion()}" else "n/a"
    } catch (_: Throwable) {
        "n/a"
    }

    fun getShizukuUidSafe(): String = try {
        if (isShizukuRunning()) {
            val uid = Shizuku.getUid()
            when (uid) {
                0 -> "root (0)"
                2000 -> "shell (2000)"
                else -> "uid=$uid"
            }
        } else {
            "offline"
        }
    } catch (_: Throwable) {
        "unknown"
    }

    fun hasPermission(): Boolean = try {
        if (!isShizukuRunning()) false
        else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isUserServiceConnected(): Boolean = try {
        remoteService?.asBinder()?.pingBinder() == true
    } catch (_: Throwable) {
        false
    }

    /**
     * Checks live Shizuku.pingBinder() FIRST so F-Droid/IzzyOnDroid builds, forks,
     * and HyperOS 3 package-visibility quirks NEVER trigger a false "not installed" lockout.
     */
    fun getStatus(context: Context): Status {
        if (isShizukuRunning()) {
            return try {
                if (Shizuku.isPreV11()) {
                    Status.PRE_V11
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    Status.READY
                } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                    Status.PERMISSION_DENIED
                } else {
                    Status.PERMISSION_NEEDED
                }
            } catch (_: Throwable) {
                Status.PERMISSION_NEEDED
            }
        }
        return if (findShizukuPackage(context) != null) {
            Status.NOT_RUNNING
        } else {
            Status.NOT_INSTALLED
        }
    }

    fun requestPermission(): Boolean {
        if (!isShizukuRunning()) {
            lastError = "Shizuku binder is not running"
            return false
        }
        return try {
            if (Shizuku.isPreV11()) {
                lastError = "Shizuku version is too old (v11+ required)"
                false
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                lastError = null
                true
            } else {
                Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
                lastError = null
                true
            }
        } catch (t: Throwable) {
            lastError = t.message ?: "Failed to request Shizuku permission"
            false
        }
    }

    /**
     * Primary engine: execute directly inside Shizuku's running server process.
     * Avoids UserService spawn timeouts on Android 16 / HyperOS 3.
     */
    private fun runDirectShell(command: String): ShellResult? {
        if (!isShizukuRunning() || !hasPermission()) return null
        val method = newProcessMethod ?: return null
        return try {
            val process = method.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as? Process ?: return null

            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()

            val outThread = Thread {
                runCatching {
                    process.inputStream.use { input ->
                        val buf = ByteArray(1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            stdout.write(buf, 0, n)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            val errThread = Thread {
                runCatching {
                    process.errorStream.use { input ->
                        val buf = ByteArray(1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            stderr.write(buf, 0, n)
                        }
                    }
                }
            }.apply { isDaemon = true; start() }

            // Close stdin so shell commands never stall waiting for input
            runCatching { process.outputStream.close() }

            // ShizukuRemoteProcess inherits Process.waitFor(timeout, unit), which polls
            // exitValue() over Binder and crashes on Android 16 / HyperOS 3 with
            // "process hasn't exited". Calling zero-arg waitFor() blocks directly inside
            // the Shizuku server and returns the exit code without polling exitValue().
            val exitCodeRef = AtomicInteger(Int.MIN_VALUE)
            val waitErrorRef = AtomicReference<Throwable?>(null)
            val waitLatch = CountDownLatch(1)

            val waitThread = Thread {
                try {
                    exitCodeRef.set(process.waitFor())
                } catch (t: Throwable) {
                    waitErrorRef.set(t)
                } finally {
                    waitLatch.countDown()
                }
            }.apply {
                isDaemon = true
                start()
            }

            val finished = waitLatch.await(6, TimeUnit.SECONDS)
            if (!finished) {
                runCatching { process.destroy() }
                waitThread.join(200)
                outThread.join(250)
                errThread.join(250)
                lastError = "Direct shell error: command timed out"
                return ShellResult(-1, "Command timed out", "Direct shell")
            }

            val waitErr = waitErrorRef.get()
            if (waitErr != null) {
                runCatching { process.destroy() }
                throw waitErr
            }

            outThread.join(500)
            errThread.join(500)
            val combined = buildString {
                append(stdout.toString("UTF-8"))
                val err = stderr.toString("UTF-8")
                if (err.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append(err)
                }
            }.trim()

            val exitCode = exitCodeRef.get()
            activeEngine = "Direct shell"
            if (exitCode == 0) {
                lastError = null
            }
            ShellResult(exitCode, combined, "Direct shell")
        } catch (t: Throwable) {
            val cause = t.cause ?: t
            lastError = "Direct shell error: ${cause.message ?: cause.javaClass.simpleName}"
            null
        }
    }

    @Synchronized
    private fun bindUserServiceIfNeeded() {
        if (!isShizukuRunning() || !hasPermission()) return
        if (isUserServiceConnected()) return
        if (bindingInProgress) return

        bindingInProgress = true
        bindLatch = CountDownLatch(1)
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (t: Throwable) {
            bindingInProgress = false
            lastError = "UserService bind failed: ${t.message}"
            bindLatch.countDown()
        }
    }

    fun awaitUserService(timeoutMs: Long = 5000L): IRadioControlService? {
        if (isUserServiceConnected()) return remoteService
        if (!isShizukuRunning() || !hasPermission()) return null
        bindUserServiceIfNeeded()
        try {
            bindLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return if (isUserServiceConnected()) remoteService else null
    }

    fun setAirplaneMode(enabled: Boolean): Boolean {
        val primary = if (enabled) "cmd connectivity airplane-mode enable" else "cmd connectivity airplane-mode disable"
        val direct = runDirectShell(primary)
        if (direct != null) {
            if (direct.exitCode == 0) return true
            val flag = if (enabled) "1" else "0"
            val boolVal = if (enabled) "true" else "false"
            val fallback = runDirectShell(
                "settings put global airplane_mode_on $flag && " +
                    "am broadcast -a android.intent.action.AIRPLANE_MODE --ez state $boolVal"
            )
            return fallback?.exitCode == 0
        }
        val svc = awaitUserService() ?: return false
        return runCatching { svc.setAirplaneMode(enabled) }.getOrDefault(false)
    }

    fun setWifiEnabled(enabled: Boolean): Boolean {
        val state = if (enabled) "enabled" else "disabled"
        val direct = runDirectShell("cmd wifi set-wifi-enabled $state")
        if (direct != null) {
            if (direct.exitCode == 0) return true
            val svcState = if (enabled) "enable" else "disable"
            return runDirectShell("svc wifi $svcState")?.exitCode == 0
        }
        val svc = awaitUserService() ?: return false
        return runCatching { svc.setWifiEnabled(enabled) }.getOrDefault(false)
    }

    fun setBluetoothEnabled(enabled: Boolean): Boolean {
        val action = if (enabled) "enable" else "disable"
        val direct = runDirectShell("cmd bluetooth_manager $action")
        if (direct != null) {
            if (direct.exitCode == 0) return true
            return runDirectShell("svc bluetooth $action")?.exitCode == 0
        }
        val svc = awaitUserService() ?: return false
        return runCatching { svc.setBluetoothEnabled(enabled) }.getOrDefault(false)
    }

    fun isAirplaneModeOn(): Boolean {
        val direct = runDirectShell("settings get global airplane_mode_on")
        if (direct != null) return direct.output.trim() == "1"
        val svc = awaitUserService(2500L) ?: return false
        return runCatching { svc.isAirplaneModeOn }.getOrDefault(false)
    }

    fun isWifiOn(): Boolean {
        val direct = runDirectShell("settings get global wifi_on")
        if (direct != null) {
            val v = direct.output.trim()
            return v == "1" || v == "2"
        }
        val svc = awaitUserService(2500L) ?: return false
        return runCatching { svc.isWifiOn }.getOrDefault(false)
    }

    fun isBluetoothOn(): Boolean {
        val direct = runDirectShell("settings get global bluetooth_on")
        if (direct != null) return direct.output.trim() == "1"
        val svc = awaitUserService(2500L) ?: return false
        return runCatching { svc.isBluetoothOn }.getOrDefault(false)
    }

    /** Call ONLY on a background thread. Verifies live shell access and reads radio states. */
    fun readSnapshot(): RadioSnapshot? {
        if (!isShizukuRunning() || !hasPermission()) {
            lastError = if (!isShizukuRunning()) "Shizuku binder offline" else "Shizuku permission not granted"
            return null
        }

        val idProbe = runDirectShell("id")
        if (idProbe != null && idProbe.exitCode == 0) {
            val info = idProbe.output.lineSequence().firstOrNull()?.take(48)?.ifBlank { getShizukuUidSafe() }
                ?: getShizukuUidSafe()
            serviceInfoText = info
            return RadioSnapshot(
                airplaneOn = isAirplaneModeOn(),
                wifiOn = isWifiOn(),
                bluetoothOn = isBluetoothOn(),
                serviceInfo = info,
                engine = "Direct shell"
            )
        }

        val svc = awaitUserService(5000L) ?: return null
        return try {
            val info = svc.serviceInfo
            serviceInfoText = info
            RadioSnapshot(
                airplaneOn = svc.isAirplaneModeOn,
                wifiOn = svc.isWifiOn,
                bluetoothOn = svc.isBluetoothOn,
                serviceInfo = info,
                engine = "UserService"
            )
        } catch (t: Throwable) {
            lastError = t.message
            null
        }
    }

    fun applySelfWhitelist(context: Context): String {
        val pkg = context.packageName
        if (!PACKAGE_REGEX.matches(pkg)) return "Rejected invalid package name"
        if (!isShizukuRunning() || !hasPermission()) {
            return "Connect Shizuku first, then try again."
        }

        val checks = listOf(
            "Doze whitelist" to "dumpsys deviceidle whitelist +$pkg",
            "Run in background" to "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
            "Start foreground" to "cmd appops set $pkg START_FOREGROUND allow",
            "Xiaomi autostart (10008)" to "cmd appops set $pkg 10008 allow",
            "Clear inactive" to "am set-inactive $pkg false",
            "Active standby bucket" to "am set-standby-bucket $pkg active"
        )

        val directProbe = runDirectShell("true")
        if (directProbe != null && directProbe.exitCode == 0) {
            return checks.joinToString("\n") { (label, cmd) ->
                val res = runDirectShell(cmd)
                val status = if (res?.exitCode == 0) "OK" else "exit=${res?.exitCode ?: -1}"
                "$status · $label"
            }
        }

        val svc = awaitUserService(5000L)
            ?: return "Could not run shell commands via Shizuku. Update Shizuku to v13.6.0+ from GitHub and retry."
        return runCatching { svc.applySelfWhitelist(pkg) }
            .getOrElse { "Failed: ${it.message}" }
    }

    fun buildDiagnosticsSummary(context: Context): String {
        val binder = if (isShizukuRunning()) "alive" else "offline"
        val perm = if (hasPermission()) "granted" else "missing"
        val pkg = findShizukuPackage(context) ?: "not-found"
        val ver = getShizukuVersionSafe()
        val err = lastError?.take(60)
        return buildString {
            append("Binder: $binder · Perm: $perm · $activeEngine · $ver")
            if (binder == "offline") append(" · Pkg: $pkg")
            if (!err.isNullOrBlank()) append("\nLast error: $err")
        }
    }

    fun buildDiagnosticsReport(context: Context): String {
        return buildString {
            appendLine("JackFlight Diagnostics")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Shizuku package: ${findShizukuPackage(context) ?: "not found"}")
            appendLine("Binder alive: ${isShizukuRunning()}")
            appendLine("Permission granted: ${hasPermission()}")
            appendLine("Shizuku API version: ${getShizukuVersionSafe()}")
            appendLine("Shizuku UID: ${getShizukuUidSafe()}")
            appendLine("Active engine: $activeEngine")
            appendLine("Direct newProcess available: ${newProcessMethod != null}")
            appendLine("UserService connected: ${isUserServiceConnected()}")
            appendLine("Last error: ${lastError ?: "none"}")
        }.trim()
    }

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        listeners.forEach { runCatching { it() } }
    }
}
