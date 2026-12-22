package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity

/** What the tabs of [MainActivity] need from it. */
internal interface PhoneShell {
    val activity: AppCompatActivity
    val orchestrator: CommaConnectionOrchestrator
    val notifications: NotificationPrompt

    /** Shows the current state everywhere, for after something was changed. */
    fun refresh()

    /** Opens the Device tab, ready to type into [field] if one is given. */
    fun openDevice(@IdRes field: Int? = null)
}

internal fun TextView.setTextIfChanged(value: CharSequence) {
    if (!text.contentEquals(value)) text = value
}

/** A row that opens a list of choices and shows the current one. */
internal fun TextView.showSetting(@StringRes label: Int, value: String) =
    setTextIfChanged(context.getString(R.string.setting_value_fmt, context.getString(label), value))

/** A row that opens a screen, with a quieter second line. */
internal fun TextView.showSummary(@StringRes label: Int, summary: String) {
    val title = context.getString(label)
    if (text.contentEquals("$title\n$summary")) return
    text = SpannableStringBuilder("$title\n$summary").apply {
        setSpan(
            ForegroundColorSpan(context.getColor(R.color.comma_text_secondary)),
            title.length,
            length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }
}
