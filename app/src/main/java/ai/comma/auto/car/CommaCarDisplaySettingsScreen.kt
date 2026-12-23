package ai.comma.auto.car

import ai.comma.auto.service.CommaConnectionOrchestrator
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

        val presetRow = Row.Builder()
            .setTitle("HUD Preset")
            .addText("${settings.activePreset.displayName}")
            .addText("Highway / Pro / SunnyPilot / Stealth / City Wide")
            .setOnClickListener {
                orchestrator.cyclePreset()
                invalidate()
            }
            .build()

        val themeRow = Row.Builder()
            .setTitle("Path Theme")
            .addText("${settings.pathTheme.displayName}")
            .addText("1.0 Autospeed accel / Stock Green / Sunny Cyan / Rainbow")
            .setOnClickListener {
                orchestrator.cyclePathTheme()
                invalidate()
            }
            .build()

        val layoutRow = Row.Builder()
            .setTitle("HUD Layout")
            .addText("${settings.hudLayout.displayName}")
            .addText("Full / Detailed (RiView cards) / Minimal (core safety)")
            .setOnClickListener {
                orchestrator.cycleHudLayout()
                invalidate()
            }
            .build()

        val speedLimitRow = Row.Builder()
            .setTitle("Speed Limit Sign")
            .addText("${settings.speedLimitStyle.displayName}")
            .addText("Auto / US MUTCD / Canada MAX / EU Vienna / Off")
            .setOnClickListener {
                orchestrator.cycleSpeedLimitStyle()
                invalidate()
            }
            .build()

        val sunnypilotRow = Row.Builder()
            .setTitle("sunnypilot & Dashcam…")
            .addText("Save 20s clip, Loop Buffer, Audio Co-Pilot, Blendful")
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(CommaCarSunnypilotScreen(carContext, orchestrator))
            }
            .build()

        val moreRow = Row.Builder()
            .setTitle("More HUD & Capture…")
            .addText("Framing, Night Dim, openpilot Mode, Lead Style, REC, Browser")
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(CommaCarMoreSettingsScreen(carContext, orchestrator))
            }
            .build()

        val list = ItemList.Builder()
            .addItem(presetRow)
            .addItem(themeRow)
            .addItem(layoutRow)
            .addItem(speedLimitRow)
            .addItem(sunnypilotRow)
            .addItem(moreRow)
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("HUD & Display Options")
            .setSingleList(list)
            .build()
    }
}
