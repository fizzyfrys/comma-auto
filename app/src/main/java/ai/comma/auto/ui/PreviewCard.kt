package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.service.CommaSettings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.isVisible

/** The car screen preview above the Drive tab and the display settings. */
internal class PreviewCard(private val shell: PhoneShell) {
    private val activity = shell.activity
    private val card: View = activity.findViewById(R.id.previewCard)
    private val toolbar: View = activity.findViewById(R.id.previewToolbar)
    private val btnSize: View = activity.findViewById(R.id.btnVehicleProfile)
    private val btnLight: View = activity.findViewById(R.id.btnPreviewNight)
    val hud: LiveHudPreviewView = activity.findViewById(R.id.hudPreview)

    init {
        hud.previewMiniature = true
        hud.setOnClickListener { activity.startActivity(LiveViewActivity.createIntent(activity, detailsMode = false)) }
        btnSize.setOnClickListener {
            activity.showChoices(
                R.string.label_preview_size,
                listOf(
                    CommaSettings.DISPLAY_STANDARD_800X480,
                    CommaSettings.DISPLAY_WIDESCREEN_1280X720,
                    CommaSettings.DISPLAY_COOLWALK_TILE,
                ),
                shell.orchestrator.currentSettings().displayProfile,
                { activity.getString(displayProfileLabel(it)) },
            ) { picked ->
                shell.orchestrator.updateSettings { it.copy(displayProfile = picked) }
                shell.refresh()
            }
        }
        btnLight.setOnClickListener {
            activity.showChoices(
                R.string.label_preview_light,
                PreviewLight.entries,
                currentLight(),
                { activity.getString(it.labelRes) },
            ) {
                hud.previewNightOverride = it.night
                shell.refresh()
            }
        }
    }

    /** On a short screen, such as a phone on its side, a fixed preview would leave no room for the controls. */
    fun scrollWithContent() {
        (card.parent as ViewGroup).removeView(card)
        val params = card.layoutParams as LinearLayout.LayoutParams
        params.marginStart = 0
        params.marginEnd = 0
        activity.findViewById<LinearLayout>(R.id.tabContent).addView(card, 0, params)
    }

    fun show(visible: Boolean, withOptions: Boolean) {
        card.isVisible = visible
        toolbar.isVisible = withOptions
    }

    fun refresh(settings: CommaSettings) {
        val size = activity.getString(displayProfileLabel(settings.displayProfile))
        btnSize.contentDescription =
            activity.getString(R.string.setting_value_fmt, activity.getString(R.string.label_preview_size), size)
        btnLight.contentDescription = activity.getString(
            R.string.setting_value_fmt,
            activity.getString(R.string.label_preview_light),
            activity.getString(currentLight().labelRes),
        )
        hud.previewCompactCoolwalk = settings.displayProfile == CommaSettings.DISPLAY_COOLWALK_TILE
        val heightDp = when (settings.displayProfile) {
            CommaSettings.DISPLAY_WIDESCREEN_1280X720 -> 196
            CommaSettings.DISPLAY_COOLWALK_TILE -> 244
            else -> 220
        }
        val height = (heightDp * activity.resources.displayMetrics.density).toInt()
        if (hud.layoutParams.height != height) {
            hud.layoutParams = hud.layoutParams.apply { this.height = height }
        }
    }

    private fun currentLight() = PreviewLight.entries.first { it.night == hud.previewNightOverride }

    private enum class PreviewLight(val night: Boolean?, val labelRes: Int) {
        AUTO(null, R.string.preview_night_auto),
        DAY(false, R.string.preview_night_day),
        NIGHT(true, R.string.preview_night_night),
    }
}
