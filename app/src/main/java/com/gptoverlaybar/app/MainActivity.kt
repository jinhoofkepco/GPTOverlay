package com.gptoverlaybar.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.gptoverlaybar.debug.DebugLog
import com.gptoverlaybar.overlay.OverlayBarService
import com.gptoverlaybar.overlay.OverlayDependencies
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var statusText: TextView
    private lateinit var statusIndicator: TextView
    private lateinit var barStateText: TextView
    private lateinit var captureStateText: TextView
    private lateinit var promptSummaryText: TextView
    private lateinit var permissionButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button
    private var pendingStartBar = false
    private var recoveryRequest = false
    private var projectionRequestInFlight = false

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        projectionRequestInFlight = false
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            try {
                AppGraph.captureController.startSession(result.resultCode, data)
                CaptureRecoveryEvents.complete(true)
                DebugLog.d("MainActivity", "MediaProjection consent granted")
                if (pendingStartBar || OverlayDependencies.visibility == null) {
                    startOverlayService()
                }
                if (recoveryRequest) {
                    window.decorView.postDelayed({ moveTaskToBack(true) }, 350)
                }
            } catch (tr: Throwable) {
                CaptureRecoveryEvents.complete(false)
                DebugLog.e("MainActivity", "failed to start capture session", tr)
                Toast.makeText(this, "화면 캡처를 시작하지 못했습니다.", Toast.LENGTH_LONG).show()
            }
        } else {
            CaptureRecoveryEvents.complete(false)
            DebugLog.e("MainActivity", "MediaProjection consent denied")
            Toast.makeText(this, "화면 캡처 동의가 필요합니다.", Toast.LENGTH_LONG).show()
        }
        pendingStartBar = false
        recoveryRequest = false
        updateBarState()
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        DebugLog.d("MainActivity", "notification permission granted=$granted")
        launchProjectionConsent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppGraph.ensure(this)
        DebugLog.d("MainActivity", "onCreate")
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        statusIndicator = findViewById(R.id.statusIndicator)
        barStateText = findViewById(R.id.barStateText)
        captureStateText = findViewById(R.id.captureStateText)
        promptSummaryText = findViewById(R.id.promptSummaryText)
        permissionButton = findViewById(R.id.permissionButton)
        startButton = findViewById(R.id.startButton)
        stopButton = findViewById(R.id.stopButton)

        permissionButton.setOnClickListener {
            DebugLog.d("MainActivity", "overlay permission button clicked")
            openOverlayPermission()
        }
        startButton.setOnClickListener { startOverlayBar() }
        stopButton.setOnClickListener { stopOverlayBar() }
        findViewById<ImageButton>(R.id.settingsButton).setOnClickListener { openPromptSettings() }
        findViewById<MaterialCardView>(R.id.promptSettingsCard).setOnClickListener {
            openPromptSettings()
        }

        scope.launch {
            AppGraph.promptRepository.categories.collectLatest { categories ->
                val itemCount = categories.sumOf { it.items.size }
                promptSummaryText.text = getString(
                    R.string.prompt_summary_format,
                    categories.size,
                    itemCount
                )
                DebugLog.d(
                    "MainActivity",
                    "prompt summary categories=${categories.size} items=$itemCount"
                )
            }
        }
        scope.launch {
            AppGraph.captureController.isReady.collectLatest { ready ->
                DebugLog.d("MainActivity", "capture ready=$ready")
                updateBarState()
            }
        }

        if (!Settings.canDrawOverlays(this)) {
            DebugLog.d("MainActivity", "overlay permission missing; opening settings")
            openOverlayPermission()
        }
        handleCaptureRecoveryIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCaptureRecoveryIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updatePermissionState()
        updateBarState()
    }

    override fun onDestroy() {
        scope.cancel()
        DebugLog.d("MainActivity", "onDestroy")
        super.onDestroy()
    }

    private fun updatePermissionState() {
        val granted = Settings.canDrawOverlays(this)
        statusText.setText(
            if (granted) R.string.permission_granted else R.string.permission_required
        )
        statusIndicator.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(
                this,
                if (granted) R.color.status_ok else R.color.danger
            )
        )
        permissionButton.setText(if (granted) R.string.action_settings else R.string.action_allow)
        startButton.isEnabled = granted
        DebugLog.d("MainActivity", "overlay permission granted=$granted")
    }

    private fun updateBarState() {
        if (!::barStateText.isInitialized) return
        val running = OverlayDependencies.visibility != null
        val captureReady = AppGraph.captureController.isReady.value
        barStateText.setText(if (running) R.string.bar_running else R.string.bar_stopped)
        captureStateText.setText(
            if (captureReady) R.string.capture_ready else R.string.capture_permission_needed
        )
        captureStateText.setTextColor(
            ContextCompat.getColor(
                this,
                if (captureReady) R.color.status_ok else R.color.text_secondary
            )
        )
        startButton.isEnabled = Settings.canDrawOverlays(this) && !running
        stopButton.isEnabled = running || captureReady
    }

    private fun openPromptSettings() {
        try {
            startActivity(Intent(this, SettingsActivity::class.java))
            DebugLog.d("MainActivity", "settings requested")
        } catch (tr: Throwable) {
            DebugLog.e("MainActivity", "failed to open settings", tr)
        }
    }

    private fun openOverlayPermission() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (tr: Throwable) {
            DebugLog.e("MainActivity", "failed to open overlay permission", tr)
        }
    }

    private fun startOverlayBar() {
        if (!Settings.canDrawOverlays(this)) {
            DebugLog.d("MainActivity", "start requested without overlay permission")
            openOverlayPermission()
            return
        }
        if (AppGraph.captureController.isReady.value) {
            startOverlayService()
            return
        }
        pendingStartBar = true
        requestCaptureConsent()
    }

    private fun requestCaptureConsent() {
        if (AppGraph.captureController.isReady.value) {
            DebugLog.d("MainActivity", "projection already ready; consent request skipped")
            CaptureRecoveryEvents.complete(true)
            if (recoveryRequest) window.decorView.postDelayed({ moveTaskToBack(true) }, 150)
            pendingStartBar = false
            recoveryRequest = false
            updateBarState()
            return
        }
        if (projectionRequestInFlight) {
            DebugLog.d("MainActivity", "projection request already in flight")
            return
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            DebugLog.d("MainActivity", "requesting notification permission")
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchProjectionConsent()
        }
    }

    private fun launchProjectionConsent() {
        if (projectionRequestInFlight) return
        try {
            projectionRequestInFlight = true
            projectionLauncher.launch(AppGraph.captureController.createConsentIntent())
            DebugLog.d("MainActivity", "MediaProjection consent activity launched")
        } catch (tr: Throwable) {
            projectionRequestInFlight = false
            CaptureRecoveryEvents.complete(false)
            DebugLog.e("MainActivity", "failed to launch MediaProjection consent", tr)
            Toast.makeText(this, "화면 캡처 동의 화면을 열지 못했습니다.", Toast.LENGTH_LONG).show()
        }
    }

    private fun startOverlayService() {
        try {
            startService(Intent(this, OverlayBarService::class.java))
            barStateText.setText(R.string.bar_running)
            startButton.isEnabled = false
            stopButton.isEnabled = true
            DebugLog.d("MainActivity", "bar start requested")
        } catch (tr: Throwable) {
            DebugLog.e("MainActivity", "failed to start bar", tr)
        }
    }

    private fun stopOverlayBar() {
        try {
            stopService(Intent(this, OverlayBarService::class.java))
            AppGraph.captureController.stopSession()
            AppGraph.gatewayController.closePanel()
            barStateText.setText(R.string.bar_stopped)
            startButton.isEnabled = Settings.canDrawOverlays(this)
            stopButton.isEnabled = false
            DebugLog.d("MainActivity", "bar and capture stop requested")
        } catch (tr: Throwable) {
            DebugLog.e("MainActivity", "failed to stop bar", tr)
        }
    }

    private fun handleCaptureRecoveryIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_CAPTURE, false) != true) return
        intent.removeExtra(EXTRA_REQUEST_CAPTURE)
        recoveryRequest = true
        pendingStartBar = OverlayDependencies.visibility == null
        DebugLog.d("MainActivity", "capture recovery requested from overlay")
        window.decorView.post { requestCaptureConsent() }
    }

    companion object {
        const val EXTRA_REQUEST_CAPTURE = "request_capture"
    }
}
