package dev.jackflight.app.service

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.shizuku.ShizukuController

class JackFlightTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val prefs = AppPreferences(this)
        val nextEnabled = !prefs.automationEnabled
        prefs.automationEnabled = nextEnabled

        val label = if (nextEnabled) "JackFlight armed" else "JackFlight paused"
        prefs.recordEvent("$label (Quick Settings)")
        Toast.makeText(applicationContext, label, Toast.LENGTH_SHORT).show()

        HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val prefs = AppPreferences(this)
        val shizukuReady = ShizukuController.isShizukuRunning() && ShizukuController.hasPermission()

        tile.state = when {
            !shizukuReady -> Tile.STATE_UNAVAILABLE
            prefs.automationEnabled -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.label = "JackFlight"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                !shizukuReady -> "Shizuku off"
                !prefs.automationEnabled -> "Paused"
                prefs.pendingRestoreOnUnlock && prefs.airplaneSetByApp -> "Unlock pending"
                else -> "Armed"
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context,
                    ComponentName(context, JackFlightTileService::class.java)
                )
            }
        }
    }
}
