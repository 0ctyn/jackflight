package dev.jackflight.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dev.jackflight.app.data.AppPreferences
import dev.jackflight.app.databinding.ActivityMainBinding
import dev.jackflight.app.service.HeadsetMonitorService
import dev.jackflight.app.service.JackFlightTileService
import dev.jackflight.app.shizuku.ShizukuController
import dev.jackflight.app.util.HyperOsHelper
import dev.jackflight.app.util.NotificationHelper
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPreferences
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var isUpdatingUi = false
    private var lastSnapshot: ShizukuController.RadioSnapshot? = null

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshUi() }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == ShizukuController.REQUEST_CODE_SHIZUKU) {
            runOnUiThread {
                if (result == PackageManager.PERMISSION_GRANTED) {
                    ShizukuController.bindIfReady(forceRebind = true)
                    HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
                    Toast.makeText(this, "Shizuku permission granted — connecting...", Toast.LENGTH_SHORT).show()
                    pollServiceSnapshot()
                } else {
                    Toast.makeText(
                        this,
                        "Permission denied. Open Shizuku → Authorized apps to enable JackFlight.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                refreshUi()
            }
        }
    }

    private val controllerListener: () -> Unit = {
        runOnUiThread { refreshUi() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Ensure content never hides under Xiaomi status bar or gesture bar
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        prefs = AppPreferences(this)
        ShizukuController.init()
        ShizukuController.addListener(controllerListener)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuPermissionListener) }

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
        refreshUi()
        if (ShizukuController.hasPermission()) {
            pollServiceSnapshot()
        }
    }

    override fun onResume() {
        super.onResume()
        if (ShizukuController.hasPermission()) {
            ShizukuController.bindIfReady()
            pollServiceSnapshot()
        }
        refreshUi()
    }

    override fun onDestroy() {
        ShizukuController.removeListener(controllerListener)
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener) }
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun bindControls() {
        binding.btnRefreshStatus.setOnClickListener {
            refreshUi()
            if (ShizukuController.hasPermission()) {
                ShizukuController.bindIfReady(forceRebind = true)
                pollServiceSnapshot()
                Toast.makeText(this, "Refreshing Shizuku & radio states...", Toast.LENGTH_SHORT).show()
            } else {
                val status = ShizukuController.getStatus(this)
                Toast.makeText(this, "Shizuku status: ${status.name}", Toast.LENGTH_SHORT).show()
            }
        }

        binding.switchAutomation.setOnCheckedChangeListener { _, checked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            prefs.automationEnabled = checked
            val msg = if (checked) "Automation enabled" else "Automation paused"
            prefs.recordEvent(msg)
            HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
            JackFlightTileService.requestUpdate(this)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            refreshUi()
        }

        binding.switchRequireFreshUnlock.setOnCheckedChangeListener { _, checked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            prefs.requireFreshUnlock = checked
            Toast.makeText(
                this,
                if (checked) "Will wait for unlock again before disabling Airplane Mode"
                else "May disable immediately if unplugged while unlocked",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.switchRestoreRadios.setOnCheckedChangeListener { _, checked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            prefs.restoreRadiosOnUnlock = checked
        }

        binding.btnShizukuAction.setOnClickListener {
            handleShizukuActionClick()
        }

        binding.btnShellWhitelist.setOnClickListener {
            if (!ShizukuController.isShizukuRunning() || !ShizukuController.hasPermission()) {
                Toast.makeText(this, "Connect Shizuku first using the button above.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.btnShellWhitelist.isEnabled = false
            binding.btnShellWhitelist.text = "Applying whitelist..."
            ioExecutor.execute {
                val result = ShizukuController.applySelfWhitelist(this)
                runOnUiThread {
                    binding.btnShellWhitelist.isEnabled = true
                    binding.btnShellWhitelist.text = "Apply HyperOS Shell Whitelist"
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Shell Whitelist Result")
                        .setMessage(result)
                        .setPositiveButton("Done", null)
                        .show()
                }
            }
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

        binding.btnTestAlert.setOnClickListener {
            val title = "JackFlight test alert"
            val body = "Notifications and toast messages are working properly."
            NotificationHelper.showEventNotification(this, title, body)
            Toast.makeText(this, "$title — $body", Toast.LENGTH_LONG).show()
            prefs.recordEvent(body)
            refreshUi()
        }
    }

    private fun handleShizukuActionClick() {
        when (ShizukuController.getStatus(this)) {
            ShizukuController.Status.NOT_INSTALLED -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Shizuku Service Not Detected")
                    .setMessage("No running Shizuku binder was detected. If Shizuku (or a fork) is already installed, open it, make sure it shows 'Shizuku is running', then tap Retry — or grant JackFlight inside Shizuku → Authorized apps.")
                    .setPositiveButton("Open Shizuku") { _, _ ->
                        if (!ShizukuController.openShizukuApp(this)) {
                            Toast.makeText(this, "Could not open automatically — launch Shizuku from your home screen.", Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNeutralButton("Retry Now") { _, _ ->
                        ShizukuController.init()
                        if (ShizukuController.isShizukuRunning()) {
                            ShizukuController.requestPermission()
                        } else {
                            Toast.makeText(this, "Still no running Shizuku binder detected.", Toast.LENGTH_SHORT).show()
                        }
                        refreshUi()
                    }
                    .setNegativeButton("Download") { _, _ ->
                        ShizukuController.openShizukuDownloadPage(this)
                    }
                    .show()
            }

            ShizukuController.Status.NOT_RUNNING -> {
                val opened = ShizukuController.openShizukuApp(this)
                Toast.makeText(
                    this,
                    if (opened) "Start Shizuku via Wireless Debugging, then return to JackFlight."
                    else "Could not launch Shizuku app.",
                    Toast.LENGTH_LONG
                ).show()
            }

            ShizukuController.Status.PRE_V11 -> {
                Toast.makeText(
                    this,
                    "Please update Shizuku to version 11 or newer.",
                    Toast.LENGTH_LONG
                ).show()
                ShizukuController.openShizukuDownloadPage(this)
            }

            ShizukuController.Status.PERMISSION_DENIED -> {
                Toast.makeText(
                    this,
                    "Opening Shizuku — allow JackFlight under Authorized applications.",
                    Toast.LENGTH_LONG
                ).show()
                ShizukuController.openShizukuApp(this)
            }

            ShizukuController.Status.PERMISSION_NEEDED -> {
                val started = ShizukuController.requestPermission()
                if (!started) {
                    val err = ShizukuController.lastError ?: "Could not open Shizuku permission prompt."
                    Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                }
            }

            ShizukuController.Status.CONNECTING,
            ShizukuController.Status.CONNECTED -> {
                binding.btnShizukuAction.isEnabled = false
                binding.btnShizukuAction.text = "Testing Shizuku..."
                ioExecutor.execute {
                    val snapshot = ShizukuController.readSnapshot()
                    runOnUiThread {
                        binding.btnShizukuAction.isEnabled = true
                        if (snapshot != null) {
                            lastSnapshot = snapshot
                            Toast.makeText(
                                this,
                                "Connected to Shizuku as ${snapshot.serviceInfo}",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val err = ShizukuController.lastError ?: "UserService did not bind yet. Reopen Shizuku and retry."
                            Toast.makeText(this, err, Toast.LENGTH_LONG).show()
                        }
                        refreshUi()
                    }
                }
            }
        }
    }

    private fun pollServiceSnapshot() {
        ioExecutor.execute {
            val snap = ShizukuController.readSnapshot()
            if (snap != null) {
                runOnUiThread {
                    lastSnapshot = snap
                    refreshUi()
                }
            }
        }
    }

    private fun refreshUi() {
        isUpdatingUi = true
        try {
            val status = ShizukuController.getStatus(this)
            when (status) {
                ShizukuController.Status.NOT_INSTALLED -> {
                    binding.txtShizukuTitle.text = "Shizuku not running"
                    binding.txtShizukuDetail.text = "No running Shizuku binder detected yet. Open Shizuku and ensure it says Running, then tap below to retry."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Open or Retry Shizuku"
                }
                ShizukuController.Status.NOT_RUNNING -> {
                    binding.txtShizukuTitle.text = "Shizuku is stopped"
                    binding.txtShizukuDetail.text = "Tap below to open Shizuku and start it via Wireless Debugging."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Open Shizuku to Start"
                }
                ShizukuController.Status.PRE_V11 -> {
                    binding.txtShizukuTitle.text = "Update Shizuku"
                    binding.txtShizukuDetail.text = "Installed Shizuku version is too old (v11+ required)."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Update Shizuku"
                }
                ShizukuController.Status.PERMISSION_DENIED -> {
                    binding.txtShizukuTitle.text = "Permission blocked"
                    binding.txtShizukuDetail.text = "Allow JackFlight inside Shizuku → Authorized applications."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_error)
                    binding.btnShizukuAction.text = "Open Shizuku Settings"
                }
                ShizukuController.Status.PERMISSION_NEEDED -> {
                    binding.txtShizukuTitle.text = "Shizuku running"
                    binding.txtShizukuDetail.text = "Tap below to grant JackFlight privileged access."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Grant Shizuku Permission"
                }
                ShizukuController.Status.CONNECTING -> {
                    binding.txtShizukuTitle.text = "Connecting UserService…"
                    binding.txtShizukuDetail.text = ShizukuController.lastError
                        ?: "Permission granted. Binding privileged shell service."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Connect & Verify"
                }
                ShizukuController.Status.CONNECTED -> {
                    val info = ShizukuController.serviceInfoText ?: lastSnapshot?.serviceInfo ?: "shell"
                    binding.txtShizukuTitle.text = "Shizuku connected"
                    binding.txtShizukuDetail.text = "Running privileged UserService as $info"
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_ok)
                    binding.btnShizukuAction.text = "Test Shizuku Connection"
                }
            }

            // Live radio tiles
            val snap = lastSnapshot
            binding.txtAirplaneValue.text = if (snap == null) "—" else if (snap.airplaneOn) "ON" else "OFF"
            binding.txtWifiValue.text = if (snap == null) "—" else if (snap.wifiOn) "ON" else "OFF"
            binding.txtBtValue.text = if (snap == null) "—" else if (snap.bluetoothOn) "ON" else "OFF"

            // Headset & pending unlock banner
            binding.txtHeadsetValue.text = prefs.lastConnectedType
            binding.bannerPendingUnlock.visibility =
                if (prefs.pendingRestoreOnUnlock) View.VISIBLE else View.GONE

            // Battery exemption status
            val exempt = HyperOsHelper.isIgnoringBatteryOptimizations(this)
            binding.txtBatteryStatus.text = if (exempt) "Battery exemption: Unrestricted" else "Battery exemption: Restricted (tap below)"
            binding.txtBatteryStatus.setTextColor(
                ContextCompat.getColor(this, if (exempt) R.color.status_ok else R.color.status_warn)
            )

            // Switches
            binding.switchAutomation.isChecked = prefs.automationEnabled
            binding.switchRequireFreshUnlock.isChecked = prefs.requireFreshUnlock
            binding.switchRestoreRadios.isChecked = prefs.restoreRadiosOnUnlock

            // Last event
            binding.txtLastEvent.text = prefs.lastActionMessage
            binding.txtLastEventTime.text = if (prefs.lastActionTime > 0L) {
                SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(prefs.lastActionTime))
            } else {
                "Just now"
            }
        } finally {
            isUpdatingUi = false
        }
    }
}
