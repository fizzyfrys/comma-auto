package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.statusRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template

/** The connection at a glance, and a way to start it again. Nothing here manages the comma. */
class CommaCarStatusScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val snap = orchestrator.uiState.snapshot()
        val unknown = carContext.getString(R.string.info_unknown)
        val device = snap.friendlyDeviceName.ifBlank { unknown }
        val address = orchestrator.knownHost() ?: unknown
        val software = if (snap.sunnypilotDetected) "sunnypilot · ${snap.activeDrivingModelLabel}" else snap.activeDrivingModelLabel
        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.section_connection))
                    .addText(carContext.getString(snap.statusRes()))
                    .addText(carContext.getString(R.string.car_rates_fmt, snap.videoFps, snap.telemetryFps))
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.section_device))
                    .addText("$device · $address")
                    .addText(software.ifBlank { unknown })
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_reconnect))
                    .setOnClickListener {
                        orchestrator.reconnectNow()
                        carContext.carToast(R.string.car_reconnecting)
                        screenManager.popToRoot()
                    }
                    .build(),
            )
            .build()
        return PaneTemplate.Builder(pane)
            .setHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.car_status))
            .build()
    }
}
