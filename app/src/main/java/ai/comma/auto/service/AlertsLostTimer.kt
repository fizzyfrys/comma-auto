package ai.comma.auto.service

/**
 * Decides when to say that this app's alerts have stopped, and that they are back. Parking, unplugging and the routine
 * reconnect of newer openpilot versions every five minutes stay silent. Only knows that data stopped, not why.
 */
class AlertsLostTimer {
    private enum class State { NO_DATA_YET, DATA, LOST, LOST_WHILE_MOVING, ANNOUNCED }

    private var state = State.NO_DATA_YET
    private var lostAtMs = 0L
    private var announcedAtMs: Long? = null

    /** True while a loss may still have to be announced, so [isDue] must be asked again. */
    @get:Synchronized
    val isWaiting: Boolean get() = state == State.LOST_WHILE_MOVING

    /** True if the caller should ask [isDue] after [AFTER_MS]. Retries during the same loss don't start again. */
    @Synchronized
    fun onLost(moving: Boolean, nowMs: Long): Boolean {
        if (state != State.DATA) return false
        lostAtMs = nowMs
        state = if (moving) State.LOST_WHILE_MOVING else State.LOST
        return moving
    }

    /** True exactly once for a loss that lasted long enough. If not [wanted] now, this loss is never announced. */
    @Synchronized
    fun isDue(nowMs: Long, wanted: Boolean): Boolean {
        if (state != State.LOST_WHILE_MOVING || nowMs - lostAtMs < AFTER_MS) return false
        if (!wanted) {
            state = State.LOST
            return false
        }
        if (announcedAtMs?.let { nowMs - it < REPEAT_AFTER_MS } == true) return false // later, if it lasts
        announcedAtMs = nowMs
        state = State.ANNOUNCED
        return true
    }

    /** True if the loss that ends now was announced. */
    @Synchronized
    fun onData(): Boolean = (state == State.ANNOUNCED).also { state = State.DATA }

    @Synchronized
    fun wasJustAnnounced(nowMs: Long): Boolean = state == State.ANNOUNCED && announcedAtMs?.let { nowMs - it < NOTE_MS } == true

    @Synchronized
    fun clear() {
        state = State.NO_DATA_YET
        announcedAtMs = null
    }

    companion object {
        const val AFTER_MS = 10_000L
        private const val REPEAT_AFTER_MS = 5L * 60L * 1000L
        private const val NOTE_MS = 60_000L
    }
}
