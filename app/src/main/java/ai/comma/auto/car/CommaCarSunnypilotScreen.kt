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

/**
 * Dedicated Android Auto screen for sunnypilot controls, rolling dashcam loop,
 * co-pilot audio modes, and demo scenarios (depth 4, strictly 6 rows).
 */
class CommaCarSunnypilotScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val snap = orchestrator.uiState.snapshot()

        val saveLoopRow = Row.Builder()
            .setTitle("Save Last 20s Clip")
            .addText(
                if (settings.dashcamLoopBuffer) {
                    "Buffer ready: ${snap.dashcamBufferSec}s · saves starred MP4"
                } else {
                    "Enable Dashcam Loop Buffer below to record rolling clips"
                },
            )
            .setOnClickListener {
                orchestrator.saveDashcamLoopClipAsync("Android Auto") { clip ->
                    val msg = if (clip != null) {
                        "Saved ${clip.durationSec}s dashcam clip"
                    } else {
                        "Buffer empty — enable Dashcam Loop first"
                    }
                    CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                }
            }
            .build()

        val dashcamToggleRow = Row.Builder()
            .setTitle("Dashcam Loop Buffer")
            .addText("Keep rolling 20s RAM buffer for instant saves & alerts")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings { it.copy(dashcamLoopBuffer = checked) }
                    invalidate()
                }
                    .setChecked(settings.dashcamLoopBuffer)
                    .build(),
            )
            .build()

        val audioModeRow = Row.Builder()
            .setTitle("Co-Pilot Audio")
            .addText("${settings.audioCopilotMode.displayName}")
            .addText("Cycle Off / Chimes / Voice Co-Pilot alerts")
            .setOnClickListener {
                val next = orchestrator.cycleAudioCopilotMode()
                CarToast.makeText(carContext, "Audio: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val sunnyHudToggleRow = Row.Builder()
            .setTitle("sunnypilot HUD & Blendful")
            .addText("Show MADS, SCC-V/M, ICBM pills & cyan Blendful ribbon")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings {
                        it.copy(
                            hudSections = it.hudSections.copy(
                                showSunnypilotHud = checked,
                                showBlendfulRibbon = checked,
                            ),
                        )
                    }
                    invalidate()
                }
                    .setChecked(settings.hudSections.showSunnypilotHud && settings.hudSections.showBlendfulRibbon)
                    .build(),
            )
            .build()

        val pillsAndTtcToggleRow = Row.Builder()
            .setTitle("Telemetry Pills & TTC")
            .addText("Show FPS/Hz/temp badges and lead closing-rate TTC")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings {
                        it.copy(
                            showTelemetryBadges = checked,
                            hudSections = it.hudSections.copy(showClosingTtc = checked),
                        )
                    }
                    invalidate()
                }
                    .setChecked(settings.showTelemetryBadges && settings.hudSections.showClosingTtc)
                    .build(),
            )
            .build()

        val scenarioRow = Row.Builder()
            .setTitle("Demo Scenario")
            .addText("${settings.demoScenario.displayName}")
            .addText("Cycle Highway 1.0 / sunnypilot MADS / City Green Light")
            .setOnClickListener {
                val next = orchestrator.cycleDemoScenario()
                CarToast.makeText(carContext, "Scenario: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val list = ItemList.Builder()
            .addItem(saveLoopRow)
            .addItem(dashcamToggleRow)
            .addItem(audioModeRow)
            .addItem(sunnyHudToggleRow)
            .addItem(pillsAndTtcToggleRow)
            .apply { if (orchestrator.demoControlsVisible()) addItem(scenarioRow) }
            .build()

        return ListTemplate.Builder()
            .setTitle("sunnypilot & Dashcam")
            .setHeaderAction(Action.BACK)
            .setSingleList(list)
            .build()
    }
}
