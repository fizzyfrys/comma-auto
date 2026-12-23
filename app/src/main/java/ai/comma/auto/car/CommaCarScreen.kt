package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.ui.canCapture
import ai.comma.auto.ui.labelRes
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

class CommaCarScreen(
    carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : Screen(carContext) {

    /** Which buttons come and go. The template is only sent again when this changes. */
    private data class Buttons(val saveClip: Boolean, val reconnect: Boolean)

    @Volatile
    private var shown: Buttons? = null

    private val stateListener: () -> Unit = {
        if (shown != buttons()) ContextCompat.getMainExecutor(carContext).execute { if (shown != buttons()) invalidate() }
    }

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    orchestrator.uiState.addListener(stateListener)
                    stateListener()
                }

                override fun onStop(owner: LifecycleOwner) = orchestrator.uiState.removeListener(stateListener)
            },
        )
    }

    private fun buttons(): Buttons {
        val phase = orchestrator.uiState.snapshot().phase
        return Buttons(
            saveClip = orchestrator.currentSettings().dashcamLoopBuffer,
            reconnect = phase != ConnectionPhase.CONNECTED && phase != ConnectionPhase.DEMO_SIMULATION,
        )
    }

    override fun onGetTemplate(): Template {
        val buttons = buttons()
        shown = buttons

        val actionStrip = ActionStrip.Builder()
            .addAction(
                iconAction(R.drawable.ic_bookmark) {
                    if (!orchestrator.uiState.snapshot().canCapture) return@iconAction carContext.carToast(R.string.status_disconnected)
                    orchestrator.bookmarkMoment()
                    carContext.carToast(R.string.msg_marked)
                },
            )
            .apply { if (buttons.saveClip) addAction(iconAction(R.drawable.ic_save_clip) { saveClip() }) }
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.label_camera))
                    .setOnClickListener {
                        val next = orchestrator.cycleCameraMode()
                        carContext.carToast(R.string.car_camera_fmt, carContext.getString(next.labelRes))
                    }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_setup))
                    .setIcon(carContext.icon(R.drawable.ic_settings_gear))
                    .setOnClickListener { screenManager.push(CommaCarSettingsScreen(carContext, orchestrator)) }
                    .build(),
            )
            .build()

        val mapActionStrip = ActionStrip.Builder()
            .addAction(
                iconAction(R.drawable.ic_hud_layout) {
                    val next = orchestrator.cycleHudLayout()
                    carContext.carToast(R.string.msg_layout_fmt, carContext.getString(next.labelRes))
                },
            )
            .addAction(
                iconAction(R.drawable.ic_record) {
                    val wasRecording = orchestrator.isRecording()
                    if (!wasRecording && !orchestrator.uiState.snapshot().canCapture) {
                        return@iconAction carContext.carToast(R.string.status_disconnected)
                    }
                    val started = orchestrator.toggleRecording()
                    carContext.carToast(
                        when {
                            wasRecording -> R.string.msg_recording_stopped
                            started -> R.string.msg_recording_started
                            else -> R.string.msg_recording_failed
                        },
                    )
                },
            )
            .apply {
                if (buttons.reconnect) {
                    addAction(
                        iconAction(R.drawable.ic_reconnect) {
                            orchestrator.reconnectNow()
                            carContext.carToast(R.string.car_reconnecting)
                        },
                    )
                }
            }
            .build()

        return NavigationTemplate.Builder()
            .setBackgroundColor(CarColor.createCustom(0xFF0B0E14.toInt(), 0xFF0B0E14.toInt()))
            .setActionStrip(actionStrip)
            .setMapActionStrip(mapActionStrip)
            .build()
    }

    private fun iconAction(icon: Int, onClick: () -> Unit): Action =
        Action.Builder().setIcon(carContext.icon(icon)).setOnClickListener(onClick).build()

    private fun saveClip() {
        orchestrator.saveDashcamLoopClipAsync("Android Auto") { clip ->
            if (clip != null) {
                carContext.carToast(R.string.msg_loop_saved_fmt, clip.durationSec)
            } else {
                carContext.carToast(R.string.msg_loop_empty)
            }
        }
    }
}
