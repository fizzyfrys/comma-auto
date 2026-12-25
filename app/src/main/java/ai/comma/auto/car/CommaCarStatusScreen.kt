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
        val settings = orchestrator.currentSettings()
        val statsOnly = settings.statsOnly
        val unknown = carContext.getString(R.string.info_unknown)
        val device = snap.friendlyDeviceName.ifBlank { unknown }
        val address = if (settings.overBluetooth) carContext.getString(R.string.connect_by_bt) else orchestrator.knownHost() ?: unknown
        val software = if (snap.sunnypilotDetected) "sunnypilot · ${snap.activeDrivingModelLabel}" else snap.activeDrivingModelLabel
        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.section_connection))
                    .addText(carContext.getString(snap.statusRes()))
                    .addText(
                        if (statsOnly) {
                            carContext.getString(R.string.car_stats_only_fmt, snap.telemetryFps)
                        } else {
                            carContext.getString(R.string.car_rates_fmt, snap.videoFps, snap.telemetryFps)
                        },
                    )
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
            .apply { if (!settings.overBluetooth) addAction(videoAction(statsOnly)) }
            .build()
        return PaneTemplate.Builder(pane)
            .setHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.car_status))
            .build()
    }

    private fun videoAction(statsOnly: Boolean): Action = Action.Builder()
        .setTitle(carContext.getString(if (statsOnly) R.string.car_show_video else R.string.stats_only))
        .setOnClickListener {
            orchestrator.setStatsOnly(!statsOnly)
            carContext.carToast(if (statsOnly) R.string.car_video_on else R.string.car_stats_on)
            screenManager.popToRoot()
        }
        .build()
}
