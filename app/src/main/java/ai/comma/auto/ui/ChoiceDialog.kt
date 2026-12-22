package ai.comma.auto.ui

import ai.comma.auto.R
import android.content.Context
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Lists every option with the [current] one marked. [onPick] runs only when the choice changes. */
internal fun <T> Context.showChoices(
    @StringRes title: Int,
    options: List<T>,
    current: T?,
    label: (T) -> String,
    onPick: (T) -> Unit,
): AlertDialog = MaterialAlertDialogBuilder(this)
    .setTitle(title)
    .setSingleChoiceItems(options.map(label).toTypedArray(), options.indexOf(current)) { dialog, which ->
        dialog.dismiss()
        if (options[which] != current) onPick(options[which])
    }
    .setNegativeButton(R.string.action_cancel, null)
    .show()

/** Keeps a value that came from a backup or an older version in the list. */
internal fun List<Int>.including(current: Int): List<Int> = (this + current).distinct().sorted()
