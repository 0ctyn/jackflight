package dev.jackflight.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import dev.jackflight.app.BuildConfig
import dev.jackflight.app.IRadioControlService
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuController {

    const val REQUEST_CODE_SHIZUKU = 4102
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

    enum class Status {
        NOT_INSTALLED,
        NOT_RUNNING,
        PRE_V11,
        PERMISSION_NEEDED,
        PERMISSION_DENIED,
        CONNECTING,
        CONNECTED
    }

    data class RadioSnapshot(
        val airplaneOn: Boolean,
        val wifiOn: Boolean,
        val bluetoothOn: Boolean,
        val serviceInfo: String
    )

    @Volatile
    private var initialized = false

    @Volatile
    private var binderAlive = false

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
    private var bindLatch: CountDownLatch = CountDownLatch(0)

    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, RadioControlUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("radio_control")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        binderAlive = true
        lastError = null
        if (hasPermission()) {
            bindIfReady()
        }
        notifyListeners()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        binderAlive = false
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
            lastError = if (iface == null) "Received dead UserService binder" else null
            serviceInfoText = try {
                iface?.serviceInfo
            } catch (_: Throwable) {
                null
            }
            bindLatch.countDown()
            notifyListeners()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            bindingInProgress = false
            remoteService = null
            serviceInfoText = null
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

    private val KNOWN_SHIZUKU_PACKAGES = listOf(
        "moe.shizuku.privileged.api",
        "moe.shizuku.manager",
        "io.github.vvb2060.shizuku"
    )

    fun findShizukuPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in KNOWN_SHIZUKU_PACKAGES) {
            val found = runCatching {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(pkg, 0)
                }
                true
            }.getOrDefault(false)
            if (found) return pkg
        }
        // Fallback: look for any package declaring Shizuku's API_V23 permission
        return runCatching {
            val info = pm.getPermissionInfo("moe.shizuku.manager.permission.API_V23", 0)
            info.packageName
        }.getOrNull()
    }

    fun isShizukuInstalled(context: Context): Boolean {
        return isShizukuRunning() || findShizukuPackage(context) != null
    }

    fun openShizukuApp(context: Context): Boolean {
        val pkg = findShizukuPackage(context) ?: SHIZUKU_PACKAGE
        val launch = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launch)
            return true
        }
        return false
    }

    fun openShizukuDownloadPage(context: Context) {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://shizuku.rikka.app/download/")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    fun isShizukuRunning(): Boolean = try {
        val alive = Shizuku.pingBinder()
        binderAlive = alive
        alive
    } catch (_: Throwable) {
        binderAlive = false
        false
    }

    fun hasPermission(): Boolean = try {
        if (!isShizukuRunning()) false
        else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun isConnected(): Boolean = try {
        remoteService?.asBinder()?.pingBinder() == true
    } catch (_: Throwable) {
        false
    }

    /**
     * Always checks Shizuku.pingBinder() FIRST so Shizuku forks, Sui, or HyperOS
     * package-visibility quirks NEVER trigger a false "not installed" lockout.
     */
    fun getStatus(context: Context): Status {
        if (isShizukuRunning()) {
            return try {
                if (Shizuku.isPreV11()) {
                    Status.PRE_V11
                } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    if (isConnected()) Status.CONNECTED else Status.CONNECTING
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
            lastError = "Shizuku service is not running"
            return false
        }
        return try {
            if (Shizuku.isPreV11()) {
                lastError = "Shizuku version is too old (v11+ required)"
                false
            } else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindIfReady(forceRebind = true)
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

    @Synchronized
    fun bindIfReady(forceRebind: Boolean = false) {
        if (!isShizukuRunning() || !hasPermission()) return
        if (!forceRebind && isConnected()) return
        if (bindingInProgress && !forceRebind) return

        bindingInProgress = true
        bindLatch = CountDownLatch(1)
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
            lastError = null
        } catch (t: Throwable) {
            bindingInProgress = false
            lastError = t.message ?: "bindUserService failed"
            bindLatch.countDown()
        }
        notifyListeners()
    }

    /**
     * Call ONLY on a background thread. Triggers bindUserService() if needed
     * and waits up to [timeoutMs] for onServiceConnected() to deliver the binder.
     */
    fun awaitService(timeoutMs: Long = 5000L): IRadioControlService? {
        if (isConnected()) return remoteService
        if (!isShizukuRunning() || !hasPermission()) return null

        bindIfReady()
        try {
            bindLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return if (isConnected()) remoteService else null
    }

    fun readSnapshot(): RadioSnapshot? {
        val svc = awaitService(4000L) ?: return null
        return try {
            RadioSnapshot(
                airplaneOn = svc.isAirplaneModeOn,
                wifiOn = svc.isWifiOn,
                bluetoothOn = svc.isBluetoothOn,
                serviceInfo = svc.serviceInfo
            ).also { serviceInfoText = it.serviceInfo }
        } catch (t: Throwable) {
            lastError = t.message
            null
        }
    }

    fun applySelfWhitelist(context: Context): String {
        val svc = awaitService(5000L)
            ?: return "Could not connect to Shizuku UserService. Open Shizuku and ensure it is running and authorized."
        return try {
            svc.applySelfWhitelist(context.packageName)
        } catch (t: Throwable) {
            "Failed: ${t.message}"
        }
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
