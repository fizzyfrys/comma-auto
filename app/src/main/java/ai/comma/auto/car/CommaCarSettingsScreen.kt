package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.labelRes
import ai.comma.auto.ui.statusRes
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template

/** At most six rows, which is all Android Auto shows while driving. */
class CommaCarSettingsScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val status = orchestrator.uiState.snapshot().statusRes()
        val list = ItemList.Builder()
            .addItem(link(R.string.car_status, carContext.getString(status)) { CommaCarStatusScreen(carContext, orchestrator) })
            .addItem(
                link(R.string.settings_display, carContext.getString(settings.hudLayout.labelRes)) {
                    CommaCarDisplaySettingsScreen(carContext, orchestrator)
                },
            )
            .addItem(
                link(R.string.car_sound, carContext.getString(settings.audioCopilotMode.labelRes)) {
                    CommaCarSoundScreen(carContext, orchestrator)
                },
            )
            .addItem(
                carContext.toggleRow(R.string.switch_metric, R.string.car_units_text, settings.isMetric) { on ->
                    orchestrator.updateSettings { it.copy(isMetric = on) }
                    invalidate()
                },
            )
            .apply {
                if (!orchestrator.demoControlsVisible()) return@apply
                addItem(
                    carContext.toggleRow(R.string.car_demo, R.string.car_demo_text, settings.demoMode) { on ->
                        orchestrator.updateSettings { it.copy(demoMode = on) }
                        invalidate()
                    },
                )
                addItem(
                    Row.Builder()
                        .setTitle(carContext.getString(R.string.label_demo_scenario))
                        .addText(carContext.getString(settings.demoScenario.labelRes))
                        .setOnClickListener {
                            orchestrator.cycleDemoScenario()
                            invalidate()
                        }
                        .build(),
                )
            }
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.car_setup))
            .setSingleList(list)
            .build()
    }

    private fun link(@StringRes title: Int, text: String, screen: () -> Screen): Row = Row.Builder()
        .setTitle(carContext.getString(title))
        .addText(text)
        .setBrowsable(true)
        .setOnClickListener { screenManager.push(screen()) }
        .build()
}
