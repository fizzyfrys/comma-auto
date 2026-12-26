package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.ConnectProblem
import android.content.Context
import android.os.Build
import androidx.annotation.ColorRes
import androidx.annotation.StringRes

internal enum class DriveAction(@StringRes val label: Int) {
    ENTER_ADDRESS(R.string.action_enter_address),
    ENTER_KEY(R.string.action_enter_key),
    TRY_AGAIN(R.string.action_try_again),
    CHECK_COMMA(R.string.action_check_comma),
    OPEN_HOTSPOT(R.string.action_hotspot_settings),
    EXIT_DEMO(R.string.action_exit_demo),
    SHOW_VIDEO(R.string.car_show_video),
}

/** The one status line on the Drive tab, with what to do about it. */
internal data class DriveStatus(
    @StringRes val text: Int,
    val name: String = "",
    @ColorRes val color: Int = R.color.comma_text_primary,
    @StringRes val help: Int? = null,
    val action: DriveAction? = null,
) {
    fun line(context: Context): String = if (name.isEmpty()) context.getString(text) else context.getString(text, name)
}

/** True while there is a picture or data worth keeping, real or simulated. */
internal val OpenpilotUiSnapshot.canCapture: Boolean
    get() = phase == ConnectionPhase.CONNECTED || phase == ConnectionPhase.DEMO_SIMULATION

internal fun driveStatus(snap: OpenpilotUiSnapshot, problem: ConnectProblem?): DriveStatus = when {
    snap.phase == ConnectionPhase.DEMO_SIMULATION ->
        DriveStatus(R.string.drive_demo, color = R.color.comma_amber, action = DriveAction.EXIT_DEMO)
    snap.phase == ConnectionPhase.CONNECTED && snap.telemetryStale ->
        DriveStatus(R.string.drive_paused, color = R.color.comma_amber)
    snap.phase == ConnectionPhase.CONNECTED && snap.phoneHot ->
        DriveStatus(R.string.drive_phone_hot, color = R.color.comma_amber, action = DriveAction.SHOW_VIDEO)
    snap.phase == ConnectionPhase.CONNECTED ->
        if (snap.friendlyDeviceName.isBlank()) {
            DriveStatus(R.string.status_live, color = R.color.comma_green_muted)
        } else {
            DriveStatus(R.string.drive_live_fmt, snap.friendlyDeviceName, R.color.comma_green_muted)
        }
    problem == ConnectProblem.ACCESS_KEY ->
        DriveStatus(R.string.drive_needs_key, help = R.string.drive_needs_key_help, action = DriveAction.ENTER_KEY)
    problem == ConnectProblem.NO_ANSWER ->
        DriveStatus(R.string.drive_no_answer, help = R.string.drive_no_answer_help, action = DriveAction.CHECK_COMMA)
    problem == ConnectProblem.NO_NETWORK ->
        DriveStatus(R.string.drive_no_network, help = R.string.drive_no_network_help, action = DriveAction.OPEN_HOTSPOT)
    problem == ConnectProblem.HOT -> DriveStatus(R.string.drive_hot, help = R.string.drive_hot_help)
    problem != null -> DriveStatus(
        R.string.drive_not_found,
        help = when (problem) {
            ConnectProblem.BLUETOOTH_OFF -> R.string.bt_off
            ConnectProblem.BLUETOOTH_PERMISSION ->
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) R.string.way_bt_android else R.string.bt_permission
            else -> if (snap.overBluetooth) R.string.check_not_found_bt else R.string.drive_not_found_help
        },
        action = DriveAction.TRY_AGAIN,
    )
    snap.phase == ConnectionPhase.CONNECTING && !snap.activeHost.isNullOrBlank() ->
        DriveStatus(R.string.drive_connecting_fmt, snap.activeHost)
    snap.phase == ConnectionPhase.DISCONNECTED ->
        DriveStatus(R.string.status_disconnected, action = DriveAction.TRY_AGAIN)
    snap.overBluetooth -> DriveStatus(R.string.drive_searching)
    else -> DriveStatus(R.string.drive_searching, action = DriveAction.ENTER_ADDRESS)
}
