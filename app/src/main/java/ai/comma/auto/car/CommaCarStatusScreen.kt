package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.sensorsRes
import ai.comma.auto.ui.speedControlRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The connection at a glance, and a way to start it again. Nothing here manages the comma. */
class CommaCarStatusScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    private var shown: List<String> = emptyList()

    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(REFRESH_MS)
                    if (shown != texts()) invalidate()
                }
            }
        }
    }

    /** Two lines each for the connection, the comma and the car. */
    private fun texts(): List<String> {
        val snap = orchestrator.uiState.snapshot()
        val settings = orchestrator.currentSettings()
        val unknown = carContext.getString(R.string.info_unknown)
        val device = snap.friendlyDeviceName.ifBlank { unknown }
        val address = if (settings.overBluetooth) carContext.getString(R.string.connect_by_bt) else orchestrator.knownHost() ?: unknown
        val software = if (snap.sunnypilotDetected) "sunnypilot · ${snap.activeDrivingModelLabel}" else snap.activeDrivingModelLabel
        // the car that sends data now, not one that another comma was in
        val car = orchestrator.settingsRepo.lastCar()?.takeIf { it.brand == snap.carBrand && it.flags == snap.carFlags }
        return listOf(
            carContext.connectionText(snap, orchestrator.connectProblem),
            if (snap.statsOnly) {
                carContext.getString(R.string.car_stats_only_fmt, snap.telemetryFps)
            } else {
                carContext.getString(R.string.car_rates_fmt, snap.videoFps, snap.telemetryFps)
            },
            "$device · $address",
            software.ifBlank { unknown },
            car?.model ?: unknown,
            car?.let {
                carContext.getString(R.string.car_status_car_fmt, carContext.getString(it.sensorsRes), carContext.getString(it.speedControlRes))
            } ?: unknown,
        )
    }

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val phoneHot = orchestrator.uiState.snapshot().phoneHot
        val texts = texts().also { shown = it }
        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.section_connection))
                    .addText(texts[0])
                    .addText(texts[1])
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.section_device))
                    .addText(texts[2])
                    .addText(texts[3])
                    .build(),
            )
            .addRow( // always there, because Android Auto counts a changed number of rows as another screen
                Row.Builder()
                    .setTitle(carContext.getString(R.string.your_car))
                    .addText(texts[4])
                    .addText(texts[5])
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
            .apply { if (!settings.overBluetooth) addAction(videoAction(settings.statsOnly || phoneHot, phoneHot)) }
            .build()
        return PaneTemplate.Builder(pane)
            .setHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.car_status))
            .build()
    }

    private fun videoAction(statsOnly: Boolean, phoneHot: Boolean): Action = Action.Builder()
        .setTitle(carContext.getString(if (statsOnly) R.string.car_show_video else R.string.stats_only))
        .setOnClickListener {
            if (phoneHot) orchestrator.showVideoAnyway() else orchestrator.setStatsOnly(!statsOnly)
            carContext.carToast(if (statsOnly) R.string.car_video_on else R.string.car_stats_on)
            screenManager.popToRoot()
        }
        .build()

    private companion object {
        const val REFRESH_MS = 3_000L
    }
}
