package dev.jackflight.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import dev.jackflight.app.BuildConfig
import dev.jackflight.app.IRadioControlService
import rikka.shizuku.Shizuku
import java.util.concurrent.CopyOnWriteArraySet

object ShizukuController {

    const val REQUEST_CODE_SHIZUKU = 4102

    @Volatile
    private var remoteService: IRadioControlService? = null
    private var bound = false
    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, RadioControlUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("radio_control")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            remoteService = if (service != null && service.pingBinder()) {
                IRadioControlService.Stub.asInterface(service)
            } else {
                null
            }
            bound = remoteService != null
            notifyListeners(bound)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteService = null
            bound = false
            notifyListeners(false)
        }
    }

    fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        if (!isShizukuRunning()) false
        else Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestPermission() {
        if (isShizukuRunning() && !hasPermission()) {
            Shizuku.requestPermission(REQUEST_CODE_SHIZUKU)
        }
    }

    fun bindIfReady() {
        if (!isShizukuRunning() || !hasPermission()) return
        if (remoteService?.asBinder()?.pingBinder() == true) return
        try {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        } catch (_: Throwable) {
            bound = false
        }
    }

    fun unbind() {
        if (!bound) return
        try {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (_: Throwable) {
            // Safe ignore if Shizuku already stopped
        } finally {
            remoteService = null
            bound = false
        }
    }

    fun getService(): IRadioControlService? {
        val current = remoteService
        if (current != null && current.asBinder().pingBinder()) return current
        bindIfReady()
        return remoteService
    }

    fun applySelfWhitelist(context: Context): String? {
        val svc = getService() ?: return null
        return try {
            svc.applySelfWhitelist(context.packageName)
        } catch (t: Throwable) {
            "Failed: ${t.message}"
        }
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners(connected: Boolean) {
        listeners.forEach { it(connected) }
    }
}
