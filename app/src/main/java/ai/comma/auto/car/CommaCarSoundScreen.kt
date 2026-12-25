package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.labelRes
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Template

class CommaCarSoundScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()
        val browserUrl = orchestrator.uiState.snapshot().browserViewUrl
        val list = ItemList.Builder()
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.label_sounds))
                    .addText(carContext.getString(settings.audioCopilotMode.labelRes))
                    .setOnClickListener {
                        orchestrator.cycleAudioCopilotMode()
                        invalidate()
                    }
                    .build(),
            )
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.action_test_sound))
                    .setOnClickListener(
                        ParkedOnlyOnClickListener.create {
                            carContext.carToast(if (orchestrator.playTestSound()) R.string.msg_test_sound else R.string.msg_test_sound_off)
                        },
                    )
                    .build(),
            )
            .addItem(
                carContext.toggleRow(R.string.switch_dashcam_loop, R.string.car_loop_text, settings.dashcamLoopBuffer) { on ->
                    orchestrator.updateSettings { it.copy(dashcamLoopBuffer = on) }
                    invalidate()
                },
            )
            .addItem(
                Row.Builder()
                    .setTitle(carContext.getString(R.string.action_browser))
                    .addText(browserUrl ?: carContext.getString(R.string.car_browser_off))
                    .setOnClickListener(ParkedOnlyOnClickListener.create { toggleBrowserView() })
                    .build(),
            )
            .build()
        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle(carContext.getString(R.string.car_sound))
            .setSingleList(list)
            .build()
    }

    private fun toggleBrowserView() {
        val url = orchestrator.toggleBrowserView()
        val message = if (url != null) carContext.getString(R.string.msg_browser_on_fmt, url) else carContext.getString(R.string.msg_browser_off)
        CarToast.makeText(carContext, message, CarToast.LENGTH_LONG).show()
        invalidate()
    }
}
