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
 * Secondary head unit options pushed from [CommaCarDisplaySettingsScreen].
 * Kept strictly at 6 rows to respect Android Auto's 6-item driving list cap.
 */
class CommaCarMoreSettingsScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val snap = orchestrator.uiState.snapshot()

        val generationRow = Row.Builder()
            .setTitle("openpilot Mode: ${settings.generation.displayName}")
            .addText("1.0+ = autospeed standard | Legacy = optional Experimental Mode")
            .setOnClickListener {
                val next = orchestrator.cycleGeneration()
                CarToast.makeText(carContext, "openpilot mode: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val leadRow = Row.Builder()
            .setTitle("Lead Indicator: ${settings.leadIndicatorStyle.displayName}")
            .addText("Chevron = classic marker | Box = openpilot/RiView target frame")
            .setOnClickListener {
                val next = orchestrator.cycleLeadIndicatorStyle()
                CarToast.makeText(carContext, "Lead indicator: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val badgesToggleRow = Row.Builder()
            .setTitle("Telemetry Pills")
            .addText("Show camera source, FPS/Hz, temp & latency badges")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings { it.copy(showTelemetryBadges = checked) }
                    invalidate()
                }
                    .setChecked(settings.showTelemetryBadges)
                    .build(),
            )
            .build()

        val chimesToggleRow = Row.Builder()
            .setTitle("Safety Chimes")
            .addText("Audio cues for engage, blind-spot & lead move")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings { it.copy(audioSafetyChimes = checked) }
                    invalidate()
                }
                    .setChecked(settings.audioSafetyChimes)
                    .build(),
            )
            .build()

        val recordToggleRow = Row.Builder()
            .setTitle("Record Live Copy")
            .addText(
                if (snap.isRecording) {
                    "Recording HUD + road video (${snap.recordingDurationSec}s)"
                } else {
                    "Save composited HUD MP4 clips to this phone"
                },
            )
            .setToggle(
                Toggle.Builder { _ ->
                    val started = orchestrator.toggleRecording()
                    val msg = if (started) "Recording Live Copy MP4" else "Saving Live Copy MP4"
                    CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                    invalidate()
                }
                    .setChecked(orchestrator.isRecording())
                    .build(),
            )
            .build()

        val browserToggleRow = Row.Builder()
            .setTitle("Browser View")
            .addText(snap.browserViewUrl ?: "Serve live MJPEG HUD + telemetry JSON on LAN")
            .setToggle(
                Toggle.Builder { _ ->
                    val url = orchestrator.toggleBrowserView()
                    val msg = if (url != null) "Browser View: $url" else "Browser View stopped"
                    CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show()
                    invalidate()
                }
                    .setChecked(orchestrator.isBrowserViewRunning())
                    .build(),
            )
            .build()

        val list = ItemList.Builder()
            .addItem(generationRow)
            .addItem(leadRow)
            .addItem(badgesToggleRow)
            .addItem(chimesToggleRow)
            .addItem(recordToggleRow)
            .addItem(browserToggleRow)
            .build()

        return ListTemplate.Builder()
            .setTitle("More HUD & Capture")
            .setHeaderAction(Action.BACK)
            .setSingleList(list)
            .build()
    }
}
