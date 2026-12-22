package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.labelRes
import ai.comma.auto.ui.matchingPreset
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template

class CommaCarDisplaySettingsScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val list = ItemList.Builder()
            .addItem(cycle(R.string.label_style, settings.matchingPreset()?.labelRes ?: R.string.style_custom) { orchestrator.cyclePreset() })
            .addItem(cycle(R.string.label_layout, settings.hudLayout.labelRes) { orchestrator.cycleHudLayout() })
            .addItem(cycle(R.string.label_path, settings.pathTheme.labelRes) { orchestrator.cyclePathTheme() })
            .addItem(cycle(R.string.label_sign, settings.speedLimitStyle.labelRes) { orchestrator.cycleSpeedLimitStyle() })
            .addItem(link(R.string.car_hud_extras, R.string.car_hud_extras_text) { CommaCarSunnypilotScreen(carContext, orchestrator) })
            .addItem(link(R.string.action_more, R.string.car_more_text) { CommaCarMoreSettingsScreen(carContext, orchestrator) })
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.settings_display))
            .setSingleList(list)
            .build()
    }

    private fun cycle(@StringRes title: Int, @StringRes value: Int, next: () -> Unit): Row = Row.Builder()
        .setTitle(carContext.getString(title))
        .addText(carContext.getString(value))
        .setOnClickListener {
            next()
            invalidate()
        }
        .build()

    private fun link(@StringRes title: Int, @StringRes text: Int, screen: () -> Screen): Row = Row.Builder()
        .setTitle(carContext.getString(title))
        .addText(carContext.getString(text))
        .setBrowsable(true)
        .setOnClickListener { screenManager.push(screen()) }
        .build()
}
