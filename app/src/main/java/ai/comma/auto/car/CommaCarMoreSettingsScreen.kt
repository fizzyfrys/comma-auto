package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.helpRes
import ai.comma.auto.ui.labelRes
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Template

/** Settings nobody needs to change on the road, so Android Auto only accepts a tap while parked. */
class CommaCarMoreSettingsScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val list = ItemList.Builder()
            .addItem(
                row(R.string.label_framing, settings.videoScaleMode.labelRes, settings.videoScaleMode.helpRes) {
                    orchestrator.cycleVideoScaleMode()
                },
            )
            .addItem(row(R.string.label_hud_size, settings.hudSize.labelRes, settings.hudSize.helpRes) { orchestrator.cycleHudSize() })
            .addItem(
                row(R.string.label_driver_side, settings.driverSide.labelRes, settings.driverSide.helpRes) {
                    orchestrator.cycleDriverSide()
                },
            )
            .addItem(row(R.string.label_night, settings.nightMode.labelRes) { orchestrator.cycleNightMode() })
            .addItem(row(R.string.label_generation, settings.generation.labelRes, R.string.generation_help) { orchestrator.cycleGeneration() })
            .addItem(row(R.string.label_lead, settings.leadIndicatorStyle.labelRes) { orchestrator.cycleLeadIndicatorStyle() })
            .build()

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_more_title))
            .setHeaderAction(Action.BACK)
            .setSingleList(list)
            .build()
    }

    private fun row(
        @StringRes title: Int,
        @StringRes value: Int,
        @StringRes help: Int? = null,
        next: () -> Unit,
    ): Row = Row.Builder()
        .setTitle(carContext.getString(title))
        .addText(carContext.getString(value))
        .apply { if (help != null) addText(carContext.getString(help)) }
        .setOnClickListener(
            ParkedOnlyOnClickListener.create {
                next()
                invalidate()
            },
        )
        .build()
}
