package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Template

/** The optional parts of the HUD: what sunnypilot adds, and the connection details. */
class CommaCarSunnypilotScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val sections = settings.hudSections
        val list = ItemList.Builder()
            .addItem(
                carContext.toggleRow(
                    R.string.scenario_sunnypilot,
                    R.string.car_sunnypilot_text,
                    sections.showSunnypilotHud && sections.showBlendfulRibbon,
                ) { on ->
                    orchestrator.updateSettings {
                        it.copy(hudSections = it.hudSections.copy(showSunnypilotHud = on, showBlendfulRibbon = on))
                    }
                    invalidate()
                },
            )
            .addItem(
                carContext.toggleRow(R.string.car_lead_time, R.string.car_lead_time_text, sections.showClosingTtc) { on ->
                    orchestrator.updateSettings { it.copy(hudSections = it.hudSections.copy(showClosingTtc = on)) }
                    invalidate()
                },
            )
            .addItem(
                carContext.toggleRow(R.string.section_diagnostics, R.string.car_badges_text, settings.showTelemetryBadges) { on ->
                    orchestrator.updateSettings { it.copy(showTelemetryBadges = on) }
                    invalidate()
                },
            )
            .build()

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_hud_extras))
            .setHeaderAction(Action.BACK)
            .setSingleList(list)
            .build()
    }
}
