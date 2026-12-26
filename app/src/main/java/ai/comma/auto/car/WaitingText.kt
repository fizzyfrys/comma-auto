package ai.comma.auto.car

import ai.comma.auto.R
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.ConnectProblem
import ai.comma.auto.ui.driveStatus
import androidx.car.app.CarContext

/** The car view's two texts while no data arrives. */
internal data class WaitingText(val title: String, val text: String? = null)

/**
 * A short gap is routine, because newer openpilot versions end every stream after five minutes, and a comma that is
 * starting up looks just like one that is gone. So at first only a problem that waiting does not solve is named.
 * [sinceDataMs] is null before the first data. [alertsJustLost] is true for a while after the sound that says so.
 */
internal fun CarContext.waitingText(
    snap: OpenpilotUiSnapshot,
    problem: ConnectProblem?,
    sinceDataMs: Long?,
    searchingMs: Long,
    alertsJustLost: Boolean = false,
): WaitingText {
    if (sinceDataMs != null && sinceDataMs < ROUTINE_GAP_MS) return WaitingText(getString(R.string.car_reconnecting))
    val waiting = getString(R.string.car_waiting)
    val shown = when {
        problem == null || problem in MAY_BE_STARTING && searchingMs < START_UP_MS ->
            WaitingText(waiting, getString(R.string.car_waiting_text).takeIf { searchingMs < START_UP_MS })
        else -> WaitingText(connectionText(snap, problem), driveStatus(snap, problem).help?.let { getString(it) })
    }
    return if (alertsJustLost) shown.copy(text = getString(R.string.car_alerts_paused_text)) else shown
}

private val MAY_BE_STARTING = setOf(ConnectProblem.NOT_FOUND, ConnectProblem.NO_ANSWER)
private const val ROUTINE_GAP_MS = 10_000L
private const val START_UP_MS = 150_000L
