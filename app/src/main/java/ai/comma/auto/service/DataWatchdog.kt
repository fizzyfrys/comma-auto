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
    private var lastDataMs: Long = nowMs()

    var restarts: Int = 0
        private set

    var isStale: Boolean = false
        private set

    fun currentRestartAfterMs(): Long {
        val shift = restarts.coerceIn(0, 10)
        return (RESTART_AFTER_MS shl shift).coerceAtMost(MAX_RESTART_AFTER_MS)
    }

    fun connected() {
        lastDataMs = nowMs()
    }

    fun reset() {
        lastDataMs = nowMs()
        restarts = 0
        isStale = false
    }

    /** Records incoming telemetry; returns true when recovering from a stale state. */
    fun onData(): Boolean {
        lastDataMs = nowMs()
        restarts = 0
        val wasStale = isStale
        isStale = false
        return wasStale
    }

    fun check(): WatchdogAction {
        val gap = nowMs() - lastDataMs
        if (gap >= currentRestartAfterMs()) {
            restarts++
            lastDataMs = nowMs()
            isStale = true
            return WatchdogAction.RESTART
        }
        if (gap >= STALE_AFTER_MS && !isStale) {
            isStale = true
            return WatchdogAction.STALE
        }
        return WatchdogAction.NONE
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
