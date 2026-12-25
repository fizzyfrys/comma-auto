package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.ConnectProblem
import ai.comma.auto.ui.canCapture
import ai.comma.auto.ui.driveStatus
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Row
import androidx.car.app.model.Toggle
import androidx.core.graphics.drawable.IconCompat

/** Shared by the car screens. A row's title must never hold a value: Android Auto counts a changed title as a new screen. */

internal fun CarContext.carToast(@StringRes message: Int, vararg args: Any) =
    CarToast.makeText(this, getString(message, *args), CarToast.LENGTH_SHORT).show()

/** The state of the connection, and why it fails if it does. */
internal fun CarContext.connectionText(snap: OpenpilotUiSnapshot, problem: ConnectProblem?): String =
    if (problem == ConnectProblem.ACCESS_KEY && !snap.canCapture) getString(R.string.car_needs_key) else driveStatus(snap, problem).line(this)

internal fun CarContext.icon(@DrawableRes id: Int): CarIcon =
    CarIcon.Builder(IconCompat.createWithResource(this, id)).build()

internal fun CarContext.toggleRow(
    @StringRes title: Int,
    @StringRes text: Int,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
): Row = Row.Builder()
    .setTitle(getString(title))
    .addText(getString(text))
    .setToggle(Toggle.Builder { onChange(it) }.setChecked(checked).build())
    .build()
