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
        val statusRow = Row.Builder()
            .setTitle("Status: ${snap.phase.label}")
            .addText("Target: $hostInfo | Video: ${snap.videoFps} fps | Data: ${snap.telemetryFps} Hz")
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
            .setTitle("Camera Mode: ${settings.cameraMode.displayName}")
            .addText("Tap to cycle Auto / Road / Wide")
            .setOnClickListener {
                orchestrator.cycleCameraMode()
                invalidate()
            }
            .build()

        val themeRow = Row.Builder()
            .setTitle("Path Theme: ${settings.pathTheme.displayName}")
            .addText("Tap to cycle Stock Green / Sunny Cyan / Dragon Rainbow")
            .setOnClickListener {
                orchestrator.cyclePathTheme()
                invalidate()
            }
            .build()

        val unitsToggleRow = Row.Builder()
            .setTitle("Metric Units (km/h)")
            .addText("Off = mph (US Honda Accord / CR-V Hybrid)")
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
            .addItem(demoToggleRow)
            .addItem(cameraRow)
            .addItem(themeRow)
            .addItem(unitsToggleRow)
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("CommaAuto Setup")
            .setSingleList(list)
            .build()
    }
}
