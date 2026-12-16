package ai.comma.auto.car

import ai.comma.auto.service.CommaConnectionOrchestrator
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.model.Toggle

class CommaCarDisplaySettingsScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()

        val themeRow = Row.Builder()
            .setTitle("Path Theme: ${settings.pathTheme.displayName}")
            .addText("1.0 Autospeed accel / Stock Green / Sunny Cyan / Rainbow")
            .setOnClickListener {
                orchestrator.cyclePathTheme()
                invalidate()
            }
            .build()

        val layoutRow = Row.Builder()
            .setTitle("HUD Layout: ${settings.hudLayout.displayName}")
            .addText("Full = every widget, Minimal = speed, MAX, safety cues & alerts")
            .setOnClickListener {
                orchestrator.cycleHudLayout()
                invalidate()
            }
            .build()

        val nightRow = Row.Builder()
            .setTitle("Night Dimming: ${settings.nightMode.displayName}")
            .addText("Auto follows head unit dark mode (with 7pm–6am fallback)")
            .setOnClickListener {
                orchestrator.cycleNightMode()
                invalidate()
            }
            .build()

        val generationRow = Row.Builder()
            .setTitle("openpilot Mode: ${settings.generation.displayName}")
            .addText("1.0+ = always-on autospeed under MAX; Legacy = EXP toggle")
            .setOnClickListener {
                orchestrator.cycleGeneration()
                invalidate()
            }
            .build()

        val badgesToggleRow = Row.Builder()
            .setTitle("Telemetry Pills")
            .addText("Show camera stream, FPS, device & thermal status badges")
            .setToggle(
                Toggle.Builder { checked ->
                    orchestrator.updateSettings { it.copy(showTelemetryBadges = checked) }
                    invalidate()
                }
                    .setChecked(settings.showTelemetryBadges)
                    .build(),
            )
            .build()

        val list = ItemList.Builder()
            .addItem(themeRow)
            .addItem(layoutRow)
            .addItem(nightRow)
            .addItem(generationRow)
            .addItem(badgesToggleRow)
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("HUD & Display Options")
            .setSingleList(list)
            .build()
    }
}
