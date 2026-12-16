package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.CommaSettings
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class MainActivity : AppCompatActivity() {

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var hudPreview: LiveHudPreviewView
    private lateinit var statusBadge: TextView
    private lateinit var previewHeaderLabel: TextView
    private lateinit var btnVehicleProfile: MaterialButton
    private lateinit var editHost: TextInputEditText
    private lateinit var editPort: TextInputEditText
    private lateinit var switchAutoDiscover: MaterialSwitch
    private lateinit var switchDemoMode: MaterialSwitch
    private lateinit var btnConnect: MaterialButton
    private lateinit var btnScan: MaterialButton
    private lateinit var btnCameraMode: MaterialButton
    private lateinit var btnPathTheme: MaterialButton
    private lateinit var btnHudLayout: MaterialButton
    private lateinit var btnNightMode: MaterialButton
    private lateinit var btnGeneration: MaterialButton
    private lateinit var switchMetric: MaterialSwitch
    private lateinit var switchBadges: MaterialSwitch
    private lateinit var diagnosticsSummary: TextView
    private lateinit var connectionLogText: TextView

    private var updatingUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        orchestrator = CommaAutoApp.orchestrator(this)
        bindViews()
        loadInitialSettings()
        wireInteractions()
    }

    override fun onStart() {
        super.onStart()
        orchestrator.acquireClient()
        hudPreview.bind(orchestrator) { refreshDiagnostics() }
        refreshDiagnostics()
    }

    override fun onStop() {
        hudPreview.unbind()
        orchestrator.releaseClient()
        super.onStop()
    }

    private fun bindViews() {
        hudPreview = findViewById(R.id.hudPreview)
        statusBadge = findViewById(R.id.statusBadge)
        previewHeaderLabel = findViewById(R.id.previewHeaderLabel)
        btnVehicleProfile = findViewById(R.id.btnVehicleProfile)
        editHost = findViewById(R.id.editHost)
        editPort = findViewById(R.id.editPort)
        switchAutoDiscover = findViewById(R.id.switchAutoDiscover)
        switchDemoMode = findViewById(R.id.switchDemoMode)
        btnConnect = findViewById(R.id.btnConnect)
        btnScan = findViewById(R.id.btnScan)
        btnCameraMode = findViewById(R.id.btnCameraMode)
        btnPathTheme = findViewById(R.id.btnPathTheme)
        btnHudLayout = findViewById(R.id.btnHudLayout)
        btnNightMode = findViewById(R.id.btnNightMode)
        btnGeneration = findViewById(R.id.btnGeneration)
        switchMetric = findViewById(R.id.switchMetric)
        switchBadges = findViewById(R.id.switchBadges)
        diagnosticsSummary = findViewById(R.id.diagnosticsSummary)
        connectionLogText = findViewById(R.id.connectionLogText)
    }

    private fun loadInitialSettings() {
        updatingUi = true
        val s = orchestrator.currentSettings()
        editHost.setText(s.manualHost)
        editPort.setText(s.port.toString())
        switchAutoDiscover.isChecked = s.autoDiscover
        switchDemoMode.isChecked = s.demoMode
        switchMetric.isChecked = s.isMetric
        switchBadges.isChecked = s.showTelemetryBadges
        updateButtonLabels(s)
        updatingUi = false
    }

    private fun wireInteractions() {
        btnVehicleProfile.setOnClickListener {
            val next = orchestrator.updateSettings { current ->
                val nextProfile = if (current.displayProfile == CommaSettings.DISPLAY_STANDARD_800X480) {
                    CommaSettings.DISPLAY_WIDESCREEN_1280X720
                } else {
                    CommaSettings.DISPLAY_STANDARD_800X480
                }
                current.copy(displayProfile = nextProfile)
            }
            updateButtonLabels(next)
        }

        switchAutoDiscover.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(autoDiscover = isChecked) }
        }

        switchDemoMode.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(demoMode = isChecked) }
            refreshDiagnostics()
        }

        switchMetric.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(isMetric = isChecked) }
            hudPreview.invalidate()
        }

        switchBadges.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(showTelemetryBadges = isChecked) }
            hudPreview.invalidate()
        }

        btnConnect.setOnClickListener {
            val host = editHost.text?.toString().orEmpty().trim()
            val port = editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 5001
            editPort.setText(port.toString())
            val next = orchestrator.updateSettings {
                it.copy(manualHost = host, port = port, demoMode = false)
            }
            updatingUi = true
            switchDemoMode.isChecked = false
            updatingUi = false
            updateButtonLabels(next)
            orchestrator.reconnectNow()
            refreshDiagnostics()
        }

        btnScan.setOnClickListener {
            editHost.setText("")
            val port = editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 5001
            val next = orchestrator.updateSettings {
                it.copy(manualHost = "", port = port, autoDiscover = true, demoMode = false)
            }
            updatingUi = true
            switchAutoDiscover.isChecked = true
            switchDemoMode.isChecked = false
            updatingUi = false
            updateButtonLabels(next)
            orchestrator.reconnectNow()
            refreshDiagnostics()
        }

        btnCameraMode.setOnClickListener {
            orchestrator.cycleCameraMode()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnHudLayout.setOnClickListener {
            orchestrator.cycleHudLayout()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnNightMode.setOnClickListener {
            orchestrator.cycleNightMode()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnGeneration.setOnClickListener {
            orchestrator.cycleGeneration()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnPathTheme.setOnClickListener {
            orchestrator.cyclePathTheme()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }
    }

    private fun updateButtonLabels(settings: CommaSettings) {
        btnCameraMode.text = "Cam: ${settings.cameraMode.displayName}"
        btnPathTheme.text = "Theme: ${settings.pathTheme.displayName}"
        btnHudLayout.text = "HUD: ${settings.hudLayout.displayName}"
        btnNightMode.text = "Night: ${settings.nightMode.displayName}"
        btnGeneration.text = "openpilot: ${settings.generation.displayName}"
        btnVehicleProfile.text = settings.displayProfile
        previewHeaderLabel.text = "Head Unit Mirror Preview (${settings.displayProfile})"
    }

    private fun refreshDiagnostics() {
        val snap = orchestrator.uiState.snapshot()
        statusBadge.text = snap.phase.label.uppercase()
        val hostStr = snap.activeHost?.let { "$it:${snap.activePort}" } ?: "—"
        val deviceLabel = snap.friendlyDeviceName.ifEmpty { snap.deviceType }
        val deviceInfo = if (deviceLabel.isNotEmpty()) {
            val sensorSuffix = if (snap.sensor.isNotEmpty()) "/${snap.sensor}" else ""
            " ($deviceLabel$sensorSuffix)"
        } else {
            ""
        }
        val modeInfo = when {
            snap.isMadsLatOnly -> "MADS"
            snap.isStockAccLong -> "Lat-Only"
            snap.autospeedActive -> "1.0 Autospeed"
            else -> "openpilot Long"
        }
        val personalityStr = snap.personality?.let { " | ${it.label}" } ?: ""
        val tempStr = if (snap.maxTempC > 0.0) " | ${snap.maxTempC.toInt()}°C" else ""
        diagnosticsSummary.text =
            "Host: $hostStr$deviceInfo | ${snap.videoFps} fps | ${snap.telemetryFps} Hz | $modeInfo$personalityStr$tempStr"
        connectionLogText.text = if (snap.connectionLog.isEmpty()) {
            "Waiting for connection events..."
        } else {
            snap.connectionLog.joinToString("\n")
        }
    }
}
