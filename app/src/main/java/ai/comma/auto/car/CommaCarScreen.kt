package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

class CommaCarScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) = Unit
            },
        )
    }

    override fun onGetTemplate(): Template {
        val settings = orchestrator.currentSettings()

        val cameraAction = Action.Builder()
            .setTitle("Cam: ${settings.cameraMode.displayName}")
            .setOnClickListener {
                val next = orchestrator.cycleCameraMode()
                CarToast.makeText(carContext, "Camera: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val demoAction = Action.Builder()
            .setTitle(if (settings.demoMode) "Live" else "Demo")
            .setOnClickListener {
                val demoOn = orchestrator.toggleDemoMode()
                val msg = if (demoOn) "Demo Simulation enabled" else "Live comma mode enabled"
                CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val setupAction = Action.Builder()
            .setTitle("Setup")
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_settings_gear)).build(),
            )
            .setOnClickListener {
                screenManager.push(CommaCarSettingsScreen(carContext, orchestrator))
            }
            .build()

        val bookmarkAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_bookmark)).build(),
            )
            .setOnClickListener {
                orchestrator.bookmarkMoment()
                CarToast.makeText(carContext, "\u2605 Moment bookmarked", CarToast.LENGTH_SHORT).show()
            }
            .build()

        val actionStrip = ActionStrip.Builder()
            .addAction(cameraAction)
            .apply { if (orchestrator.demoControlsVisible()) addAction(demoAction) }
            .addAction(setupAction)
            .addAction(bookmarkAction)
            .build()

        val themeAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_theme_palette)).build(),
            )
            .setOnClickListener {
                val next = orchestrator.cyclePathTheme()
                CarToast.makeText(carContext, "Path theme: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val reconnectAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_reconnect)).build(),
            )
            .setOnClickListener {
                orchestrator.reconnectNow()
                CarToast.makeText(carContext, "Scanning & reconnecting…", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val layoutAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_hud_layout)).build(),
            )
            .setOnClickListener {
                val next = orchestrator.cycleHudLayout()
                CarToast.makeText(carContext, "HUD layout: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val recordAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_record)).build(),
            )
            .setOnClickListener {
                val recording = orchestrator.toggleRecording()
                val msg = if (recording) "Recording Live Copy MP4" else "Saving Live Copy MP4"
                CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                invalidate()
            }
            .build()

        val mapActionStrip = ActionStrip.Builder()
            .addAction(themeAction)
            .addAction(layoutAction)
            .addAction(recordAction)
            .addAction(reconnectAction)
            .build()

        return NavigationTemplate.Builder()
            .setBackgroundColor(CarColor.createCustom(0xFF0B0E14.toInt(), 0xFF0B0E14.toInt()))
            .setActionStrip(actionStrip)
            .setMapActionStrip(mapActionStrip)
            .build()
    }
}
