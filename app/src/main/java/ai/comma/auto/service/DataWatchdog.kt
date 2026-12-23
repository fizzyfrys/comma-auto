package ai.comma.auto.service

enum class WatchdogAction {
    NONE,
    STALE,
    RESTART,
}

/**
 * Monitors telemetry message cadence over the WebRTC data channel while video may still be flowing.
 * Flags stale overlays after [STALE_AFTER_MS] and triggers exponential-backoff session restarts
 * starting at [RESTART_AFTER_MS] up to [MAX_RESTART_AFTER_MS].
 */
class DataWatchdog(
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private var lastDataMs: Long = nowMs()

    private var _restarts: Int = 0
    val restarts: Int
        get() = synchronized(lock) { _restarts }

    private var _isStale: Boolean = false
    val isStale: Boolean
        get() = synchronized(lock) { _isStale }

    fun currentRestartAfterMs(): Long = synchronized(lock) {
        currentRestartAfterMsLocked()
    }

    private fun currentRestartAfterMsLocked(): Long {
        val shift = _restarts.coerceIn(0, 10)
        return (RESTART_AFTER_MS shl shift).coerceAtMost(MAX_RESTART_AFTER_MS)
    }

    fun connected() {
        synchronized(lock) {
            lastDataMs = nowMs()
        }
    }

    /**
     * Starts timing a new WebRTC session. Unlike [reset], keeps the restart count so repeated
     * telemetry stalls keep backing off until data actually arrives.
     */
    fun beginSession() {
        synchronized(lock) {
            lastDataMs = nowMs()
            _isStale = false
        }
    }

    fun reset() {
        synchronized(lock) {
            lastDataMs = nowMs()
            _restarts = 0
            _isStale = false
        }
    }

    /** Records incoming telemetry; returns true when recovering from a stale state. */
    fun onData(): Boolean = synchronized(lock) {
        lastDataMs = nowMs()
        _restarts = 0
        val wasStale = _isStale
        _isStale = false
        wasStale
    }

    fun check(): WatchdogAction = synchronized(lock) {
        val now = nowMs()
        val gap = now - lastDataMs
        if (gap < 0L) {
            lastDataMs = now
            return WatchdogAction.NONE
        }
        if (gap >= currentRestartAfterMsLocked()) {
            _restarts++
            lastDataMs = now
            _isStale = true
            return WatchdogAction.RESTART
        }
        if (gap >= STALE_AFTER_MS && !_isStale) {
            _isStale = true
            return WatchdogAction.STALE
        }
        WatchdogAction.NONE
    }

    companion object {
        const val STALE_AFTER_MS = 1_500L
        const val RESTART_AFTER_MS = 4_000L
        const val MAX_RESTART_AFTER_MS = 30_000L

        fun isTakeover(reason: String): Boolean {
            return reason.startsWith("Another device", ignoreCase = true) ||
                reason.contains("Another client", ignoreCase = true)
        }
    }
}
