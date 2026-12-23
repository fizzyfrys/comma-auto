package ai.comma.auto.car

import ai.comma.auto.service.CommaConnectionOrchestrator
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle

class CommaCarSettingsScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val snap = orchestrator.uiState.snapshot()
        val settings = orchestrator.currentSettings()

        val hostInfo = snap.activeHost?.let { "$it:${snap.activePort}" } ?: "Auto-discovery"
        val deviceLabel = snap.friendlyDeviceName.takeIf { it.isNotEmpty() }?.let { " | $it" } ?: ""
        val personalityLabel = snap.personality?.let { " | ${it.label}" } ?: ""
        val recLabel = if (snap.isRecording) " | REC ${snap.recordingDurationSec}s" else ""
        val staleLabel = if (snap.telemetryStale && snap.isConnected) " | STALE" else ""
        val forkModel = if (snap.sunnypilotDetected) "sunnypilot · ${snap.activeDrivingModelLabel}" else snap.activeDrivingModelLabel
        val comfortPart = if (snap.liveTrip.active || snap.isEngaged || snap.isMadsLatOnly) " | C${snap.comfortScore}" else ""
        val statusRow = Row.Builder()
            .setTitle("Status")
            .addText("${snap.phase.label}$deviceLabel$recLabel$staleLabel")
            .addText("$forkModel$comfortPart | $hostInfo | ${snap.videoFps} fps | ${snap.telemetryFps} Hz$personalityLabel")
            .build()

        val reconnectRow = Row.Builder()
            .setTitle("Reconnect & Scan Wi-Fi")
            .addText(
                if (settings.manualHost.isNotEmpty()) {
                    "Configured IP: ${settings.manualHost}:${settings.port}"
                } else {
                    "Auto-discover comma on phone or comma hotspot"
                },
            )
            .setOnClickListener {
                orchestrator.reconnectNow()
                CarToast.makeText(carContext, "Reconnecting to comma…", CarToast.LENGTH_SHORT).show()
                screenManager.pop()
            }
            .build()

        val demoToggleRow = Row.Builder()
            .setTitle("Demo Simulation Mode")
            .addText("Preview openpilot HUD without a comma device")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings { it.copy(demoMode = checked) }
                    invalidate()
                }
                    .setChecked(settings.demoMode)
                    .build(),
            )
            .build()

        val cameraRow = Row.Builder()
            .setTitle("Camera Mode")
            .addText("${settings.cameraMode.displayName}")
            .addText("Tap to cycle Auto / Road / Wide")
            .setOnClickListener {
                orchestrator.cycleCameraMode()
                invalidate()
            }
            .build()

        val displayOptionsRow = Row.Builder()
            .setTitle("HUD & Display Options")
            .addText("${settings.pathTheme.displayName} • ${settings.hudLayout.displayName} • ${settings.generation.displayName}")
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(CommaCarDisplaySettingsScreen(carContext, orchestrator))
            }
            .build()

        val unitsToggleRow = Row.Builder()
            .setTitle("Metric Units (km/h)")
            .addText("Off = imperial (mph), On = metric (km/h)")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings { it.copy(isMetric = checked) }
                    invalidate()
                }
                    .setChecked(settings.isMetric)
                    .build(),
            )
            .build()

        val list = ItemList.Builder()
            .addItem(statusRow)
            .addItem(reconnectRow)
            .apply { if (orchestrator.demoControlsVisible()) addItem(demoToggleRow) }
            .addItem(cameraRow)
            .addItem(displayOptionsRow)
            .addItem(unitsToggleRow)
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("CommaAuto Setup")
            .setSingleList(list)
            .build()
    }
}
