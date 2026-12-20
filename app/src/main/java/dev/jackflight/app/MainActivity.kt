package dev.jackflight.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.databinding.ActivityMainBinding
import dev.jackflight.app.service.HeadsetMonitorService
import dev.jackflight.app.service.JackFlightTileService
import dev.jackflight.app.shizuku.ShizukuController
import dev.jackflight.app.util.HyperOsHelper
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshUi() }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == ShizukuController.REQUEST_CODE_SHIZUKU &&
            result == PackageManager.PERMISSION_GRANTED
        ) {
            ShizukuController.bindIfReady()
            HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
            Toast.makeText(this, "Shizuku permission granted", Toast.LENGTH_SHORT).show()
        }
        refreshUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPreferences(this)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (prefs.automationEnabled) {
            HeadsetMonitorService.start(this)
        }

        bindControls()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }

    private fun bindControls() {
        binding.switchAutomation.setOnCheckedChangeListener { _, checked ->
            prefs.automationEnabled = checked
            HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
            JackFlightTileService.requestUpdate(this)
            refreshUi()
        }

        binding.switchRequireFreshUnlock.setOnCheckedChangeListener { _, checked ->
            prefs.requireFreshUnlock = checked
        }

        binding.switchRestoreRadios.setOnCheckedChangeListener { _, checked ->
            prefs.restoreRadiosOnUnlock = checked
        }

        binding.btnGrantShizuku.setOnClickListener {
            ShizukuController.requestPermission()
        }

        binding.btnBatteryExemption.setOnClickListener {
            HyperOsHelper.requestIgnoreBatteryOptimizations(this)
        }

        binding.btnHyperOsAutostart.setOnClickListener {
            HyperOsHelper.openAutoStartSettings(this)
        }

        binding.btnHyperOsBattery.setOnClickListener {
            HyperOsHelper.openBatterySaverSettings(this)
        }

        binding.btnShellWhitelist.setOnClickListener {
            val result = ShizukuController.applySelfWhitelist(this)
            val msg = result ?: "Grant Shizuku first to run shell whitelist"
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshUi() {
        val shizukuRunning = ShizukuController.isShizukuRunning()
        val hasPerm = ShizukuController.hasPermission()
        binding.txtShizukuStatus.text = when {
            !shizukuRunning -> "Shizuku service not running"
            !hasPerm -> "Shizuku running · permission needed"
            else -> "Shizuku ready · privileged UserService bound"
        }
        binding.txtLastEvent.text = prefs.lastActionMessage
        binding.switchAutomation.isChecked = prefs.automationEnabled
        binding.switchRequireFreshUnlock.isChecked = prefs.requireFreshUnlock
        binding.switchRestoreRadios.isChecked = prefs.restoreRadiosOnUnlock
    }
}
