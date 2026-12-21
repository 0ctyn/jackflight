package dev.jackflight.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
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
                    prefs.disconnectNotified = false
                    HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
                    Toast.makeText(this, "Shizuku authorized — testing shell...", Toast.LENGTH_SHORT).show()
                    pollServiceSnapshot(showToast = true)
                } else {
                    Toast.makeText(
                        this,
                        "Denied. Open Shizuku → Authorized apps to enable JackFlight.",
                        Toast.LENGTH_SHORT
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
            pollServiceSnapshot(showToast = false)
        }
    }

    override fun onResume() {
        super.onResume()
        if (ShizukuController.hasPermission()) {
            pollServiceSnapshot(showToast = false)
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
            if (ShizukuController.hasPermission()) {
                pollServiceSnapshot(showToast = true)
            } else {
                refreshUi()
                Toast.makeText(this, "Status: ${ShizukuController.getStatus(this).name}", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnCopyDiagnostics.setOnClickListener {
            val report = ShizukuController.buildDiagnosticsReport(this)
            val clipboard = getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("JackFlight Diagnostics", report))
            Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
        }

        binding.switchAutomation.setOnCheckedChangeListener { _, checked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            prefs.automationEnabled = checked
            val msg = if (checked) "Automation armed" else "Automation paused"
            prefs.recordEvent(msg)
            HeadsetMonitorService.start(this, HeadsetMonitorService.ACTION_REFRESH)
            JackFlightTileService.requestUpdate(this)
            refreshUi()
        }

        binding.switchRequireFreshUnlock.setOnCheckedChangeListener { _, checked ->
            if (isUpdatingUi) return@setOnCheckedChangeListener
            prefs.requireFreshUnlock = checked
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
                Toast.makeText(this, "Connect Shizuku first.", Toast.LENGTH_SHORT).show()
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
            val title = "JackFlight test"
            val body = "Quiet notifications and short toasts are working."
            NotificationHelper.showQuietAlert(this, title, body)
            Toast.makeText(this, body, Toast.LENGTH_SHORT).show()
            prefs.recordEvent(body)
            refreshUi()
        }
    }

    private fun handleShizukuActionClick() {
        when (ShizukuController.getStatus(this)) {
            ShizukuController.Status.NOT_INSTALLED -> {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Shizuku Binder Not Detected")
                    .setMessage("No running Shizuku binder was detected. On HyperOS 3 / Android 16, open Shizuku, confirm it says Running (use Shizuku v13.6.0+ from GitHub if F-Droid/IzzyOnDroid hangs), then tap Retry.")
                    .setPositiveButton("Open Shizuku") { _, _ ->
                        if (!ShizukuController.openShizukuApp(this)) {
                            Toast.makeText(this, "Launch Shizuku from your home screen.", Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNeutralButton("Retry") { _, _ ->
                        ShizukuController.init()
                        if (ShizukuController.isShizukuRunning()) {
                            ShizukuController.requestPermission()
                        } else {
                            Toast.makeText(this, "Still no Shizuku binder detected.", Toast.LENGTH_SHORT).show()
                        }
                        refreshUi()
                    }
                    .setNegativeButton("GitHub Releases") { _, _ ->
                        ShizukuController.openShizukuDownloadPage(this)
                    }
                    .show()
            }

            ShizukuController.Status.NOT_RUNNING -> {
                val opened = ShizukuController.openShizukuApp(this)
                Toast.makeText(
                    this,
                    if (opened) "Start Shizuku, then return to JackFlight."
                    else "Could not launch Shizuku app.",
                    Toast.LENGTH_SHORT
                ).show()
            }

            ShizukuController.Status.PRE_V11 -> {
                Toast.makeText(this, "Update Shizuku to v13.6.0+ for Android 16.", Toast.LENGTH_SHORT).show()
                ShizukuController.openShizukuDownloadPage(this)
            }

            ShizukuController.Status.PERMISSION_DENIED -> {
                Toast.makeText(this, "Allow JackFlight in Shizuku → Authorized apps.", Toast.LENGTH_SHORT).show()
                ShizukuController.openShizukuApp(this)
            }

            ShizukuController.Status.PERMISSION_NEEDED -> {
                val started = ShizukuController.requestPermission()
                if (!started) {
                    val err = ShizukuController.lastError ?: "Could not open Shizuku permission prompt."
                    Toast.makeText(this, err, Toast.LENGTH_SHORT).show()
                }
            }

            ShizukuController.Status.READY -> {
                pollServiceSnapshot(showToast = true)
            }
        }
    }

    private fun pollServiceSnapshot(showToast: Boolean) {
        if (showToast) {
            binding.btnShizukuAction.isEnabled = false
            binding.btnShizukuAction.text = "Testing shell..."
        }
        ioExecutor.execute {
            val snap = ShizukuController.readSnapshot()
            runOnUiThread {
                binding.btnShizukuAction.isEnabled = true
                if (snap != null) {
                    lastSnapshot = snap
                    prefs.disconnectNotified = false
                    if (showToast) {
                        Toast.makeText(this, "Connected via ${snap.engine}: ${snap.serviceInfo}", Toast.LENGTH_SHORT).show()
                    }
                } else if (showToast) {
                    val err = ShizukuController.lastError ?: "Could not execute shell via Shizuku. Copy Diagnostics for details."
                    Toast.makeText(this, err, Toast.LENGTH_SHORT).show()
                }
                refreshUi()
            }
        }
    }

    private fun refreshUi() {
        isUpdatingUi = true
        try {
            val status = ShizukuController.getStatus(this)
            val snap = lastSnapshot

            when (status) {
                ShizukuController.Status.NOT_INSTALLED -> {
                    binding.txtShizukuTitle.text = "Shizuku binder offline"
                    binding.txtShizukuDetail.text = "If Shizuku is installed, open it and verify it shows Running, then tap Retry."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Open or Retry Shizuku"
                }
                ShizukuController.Status.NOT_RUNNING -> {
                    binding.txtShizukuTitle.text = "Shizuku is stopped"
                    binding.txtShizukuDetail.text = "Open Shizuku and start it via Wireless Debugging."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Open Shizuku to Start"
                }
                ShizukuController.Status.PRE_V11 -> {
                    binding.txtShizukuTitle.text = "Update Shizuku"
                    binding.txtShizukuDetail.text = "Shizuku v13.6.0+ is recommended on HyperOS 3 / Android 16."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Get Latest Shizuku"
                }
                ShizukuController.Status.PERMISSION_DENIED -> {
                    binding.txtShizukuTitle.text = "Permission blocked"
                    binding.txtShizukuDetail.text = "Allow JackFlight inside Shizuku → Authorized applications."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_error)
                    binding.btnShizukuAction.text = "Open Shizuku Settings"
                }
                ShizukuController.Status.PERMISSION_NEEDED -> {
                    binding.txtShizukuTitle.text = "Shizuku running"
                    binding.txtShizukuDetail.text = "Grant JackFlight access to toggle Airplane Mode, Wi-Fi, and Bluetooth."
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_warn)
                    binding.btnShizukuAction.text = "Grant Shizuku Permission"
                }
                ShizukuController.Status.READY -> {
                    val info = snap?.serviceInfo ?: ShizukuController.serviceInfoText ?: ShizukuController.getShizukuUidSafe()
                    binding.txtShizukuTitle.text = "Shizuku connected"
                    binding.txtShizukuDetail.text = "Ready via ${ShizukuController.activeEngine} · $info"
                    binding.dotShizuku.setBackgroundResource(R.drawable.dot_ok)
                    binding.btnShizukuAction.text = "Test Shizuku Connection"
                }
            }

            binding.txtShizukuDiag.text = ShizukuController.buildDiagnosticsSummary(this)

            // Live radio tiles
            binding.txtAirplaneValue.text = if (snap == null) "—" else if (snap.airplaneOn) "ON" else "OFF"
            binding.txtWifiValue.text = if (snap == null) "—" else if (snap.wifiOn) "ON" else "OFF"
            binding.txtBtValue.text = if (snap == null) "—" else if (snap.bluetoothOn) "ON" else "OFF"

            // Headset & pending unlock banner (only when JackFlight actually set Airplane Mode!)
            binding.txtHeadsetValue.text = prefs.lastConnectedType
            binding.bannerPendingUnlock.visibility =
                if (prefs.pendingRestoreOnUnlock && prefs.airplaneSetByApp) View.VISIBLE else View.GONE

            // Battery exemption status
            val exempt = HyperOsHelper.isIgnoringBatteryOptimizations(this)
            binding.txtBatteryStatus.text = if (exempt) "Unrestricted" else "Restricted"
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
