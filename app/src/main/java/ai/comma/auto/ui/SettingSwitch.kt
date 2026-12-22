package ai.comma.auto.ui

import android.widget.CompoundButton

/**
 * A switch for a stored value. [onChange] runs only when the user moves it, not when [show] does. The stored
 * value is the source of truth, so Android must not restore the switch after a rotation: that would overwrite
 * changes made meanwhile from the car.
 */
internal class SettingSwitch(private val view: CompoundButton, onChange: (Boolean) -> Unit) {
    private var showing = false

    init {
        view.isSaveEnabled = false
        view.setOnCheckedChangeListener { _, on -> if (!showing) onChange(on) }
    }

    fun show(on: Boolean) {
        showing = true
        view.isChecked = on
        showing = false
    }
}
