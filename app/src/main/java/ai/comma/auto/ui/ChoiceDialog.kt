package ai.comma.auto.ui

import ai.comma.auto.R
import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Lists every option, with a smaller line of [help] if given, and marks the [current] one. [onPick] runs only when the choice changes. */
internal fun <T> Context.showChoices(
    @StringRes title: Int,
    options: List<T>,
    current: T?,
    label: (T) -> String,
    help: ((T) -> String)? = null,
    onPick: (T) -> Unit,
): AlertDialog = MaterialAlertDialogBuilder(this)
    .setTitle(title)
    .setSingleChoiceItems(options.map { choiceText(label(it), help?.invoke(it)) }.toTypedArray(), options.indexOf(current)) { dialog, which ->
        dialog.dismiss()
        if (options[which] != current) onPick(options[which])
    }
    .setNegativeButton(R.string.action_cancel, null)
    .show()

private fun choiceText(label: String, help: String?): CharSequence {
    if (help == null) return label
    return SpannableString("$label\n$help").apply {
        setSpan(RelativeSizeSpan(0.8f), label.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}

/** Keeps a value that came from a backup or an older version in the list. */
internal fun List<Int>.including(current: Int): List<Int> = (this + current).distinct().sorted()
