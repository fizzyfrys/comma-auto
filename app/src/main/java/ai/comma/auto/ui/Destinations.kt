package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.service.SavedPlace
import ai.comma.auto.service.SharedPlaceParser
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Home, work and saved places, and sending one of them or a shared map link to the comma. */
internal class Destinations(shell: PhoneShell) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator

    fun showList() {
        val repo = orchestrator.settingsRepo
        val home = repo.getHomePlace()
        val work = repo.getWorkPlace()
        val saved = repo.getSavedPlaces()
        val recents = repo.getRecentPlaces()

        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        items += activity.getString(R.string.dest_enter)
        actions += { askForPlace(saveSlot = null) }

        if (home != null) {
            items += activity.getString(R.string.dest_send_home_fmt, home.name)
            actions += { send(home) }
        }
        items += activity.getString(if (home != null) R.string.dest_update_home else R.string.dest_set_home_title)
        actions += { askForPlace(saveSlot = "home") }

        if (work != null) {
            items += activity.getString(R.string.dest_send_work_fmt, work.name)
            actions += { send(work) }
        }
        items += activity.getString(if (work != null) R.string.dest_update_work else R.string.dest_set_work_title)
        actions += { askForPlace(saveSlot = "work") }

        for (place in saved) {
            items += activity.getString(R.string.dest_saved_fmt, place.name)
            actions += { send(place) }
        }
        for (place in recents.take(6)) {
            items += activity.getString(R.string.dest_recent_fmt, place.name)
            actions += { send(place) }
        }

        if (orchestrator.uiState.snapshot().navValid) {
            items += activity.getString(R.string.dest_clear)
            actions += {
                orchestrator.clearDestination()
                activity.toast(R.string.msg_dest_clear)
            }
        }

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.dest_title)
            .setItems(items.toTypedArray()) { _, which ->
                actions[which].invoke()
            }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun askForPlace(saveSlot: String?) {
        val title = when (saveSlot) {
            "home" -> R.string.dest_set_home_title
            "work" -> R.string.dest_set_work_title
            else -> R.string.dest_send_title
        }
        val fallbackName = activity.getString(
            when (saveSlot) {
                "home" -> R.string.dest_name_home
                "work" -> R.string.dest_name_work
                else -> R.string.dest_name_default
            },
        )
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.dest_input_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.dest_input_confirm) { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (raw.isEmpty()) return@setPositiveButton
                handleShared(raw, fallbackName = fallbackName, directSlot = saveSlot)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    fun handleShared(rawText: String, fallbackName: String, directSlot: String? = null, onAnswered: () -> Unit = {}) {
        activity.lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                val resolved = SharedPlaceParser.resolveShortLinkIfNeeded(rawText)
                SharedPlaceParser.parseSharedText(resolved, fallbackName = fallbackName)
            }
            if (parsed == null) {
                onAnswered()
                activity.toast(R.string.msg_dest_not_found)
                return@launch
            }
            when (directSlot) {
                "home" -> {
                    orchestrator.settingsRepo.setHomePlace(parsed.copy(tag = "home"))
                    activity.toast(R.string.msg_saved_fmt, parsed.name)
                }
                "work" -> {
                    orchestrator.settingsRepo.setWorkPlace(parsed.copy(tag = "work"))
                    activity.toast(R.string.msg_saved_fmt, parsed.name)
                }
                else -> {
                    val coordSummary = String.format(Locale.US, "%.5f, %.5f", parsed.latitude, parsed.longitude)
                    MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.dest_confirm_title)
                        .setMessage("${parsed.name}\n$coordSummary")
                        .setPositiveButton(R.string.dest_confirm_send) { _, _ ->
                            onAnswered()
                            send(parsed)
                        }
                        .setNeutralButton(R.string.dest_confirm_save) { _, _ ->
                            onAnswered()
                            orchestrator.settingsRepo.addSavedPlace(parsed)
                            activity.toast(R.string.msg_saved_fmt, parsed.name)
                        }
                        .setNegativeButton(R.string.action_cancel) { _, _ -> onAnswered() }
                        .setOnCancelListener { onAnswered() }
                        .show()
                }
            }
        }
    }

    private fun send(place: SavedPlace) {
        if (orchestrator.sendDestination(place)) {
            activity.toast(R.string.msg_dest_sent_fmt, place.name)
        } else {
            activity.toast(R.string.msg_dest_not_connected)
        }
    }
}
