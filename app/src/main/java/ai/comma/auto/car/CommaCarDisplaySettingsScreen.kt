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
            .addText("Full / Detailed (RiView cards) / Minimal (core safety)")
            .setOnClickListener {
                orchestrator.cycleHudLayout()
                invalidate()
            }
            .build()

        val speedLimitRow = Row.Builder()
            .setTitle("Speed Limit Sign: ${settings.speedLimitStyle.displayName}")
            .addText("Auto / US MUTCD / Canada MAX / EU Vienna / Off")
            .setOnClickListener {
                orchestrator.cycleSpeedLimitStyle()
                invalidate()
            }
            .build()

        val framingRow = Row.Builder()
            .setTitle("Video Framing: ${settings.videoScaleMode.displayName}")
            .addText("Fill Screen crops edges; Full Camera keeps original FOV")
            .setOnClickListener {
                orchestrator.cycleVideoScaleMode()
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

        val moreRow = Row.Builder()
            .setTitle("More HUD & Capture…")
            .addText("openpilot Mode, Lead Style, Pills, Live Copy REC, Browser View")
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(CommaCarMoreSettingsScreen(carContext, orchestrator))
            }
            .build()

        val list = ItemList.Builder()
            .addItem(themeRow)
            .addItem(layoutRow)
            .addItem(speedLimitRow)
            .addItem(framingRow)
            .addItem(nightRow)
            .addItem(moreRow)
            .build()

        return ListTemplate.Builder()
            .setHeaderAction(Action.BACK)
            .setTitle("HUD & Display Options")
            .setSingleList(list)
            .build()
    }
}
