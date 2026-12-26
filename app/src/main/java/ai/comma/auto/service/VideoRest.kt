package ai.comma.auto.service

import android.os.PowerManager

/**
 * Decides when a hot phone goes on without the video. Every change starts the stream again, which costs a few seconds
 * without stats and alerts, so a rest lasts at least ten minutes and never starts or ends in the middle of a warning.
 */
class VideoRest {
    enum class State {
        NONE,

        /** The phone is warm and another app covers the view, so nobody misses the picture. */
        UNSEEN,

        /** The phone is so hot that it slows down. The picture rests even while someone looks. */
        HOT,
    }

    private var state = State.NONE
    private var showAnyway = false
    private var severeSinceMs: Long? = null
    private var coolSinceMs: Long? = null
    private var unseenSinceMs: Long? = null
    private var unseenEndedMs: Long? = null

    /**
     * [heat] is Android's thermal status. [blocked] while a recording or Browser view needs the picture, or without
     * video anyway. [quiet] means that nothing on the screen needs attention.
     */
    @Synchronized
    fun update(nowMs: Long, heat: Int, wanted: Boolean, moving: Boolean, blocked: Boolean, quiet: Boolean): State {
        severeSinceMs = if (heat >= PowerManager.THERMAL_STATUS_SEVERE) severeSinceMs ?: nowMs else null
        coolSinceMs = if (heat <= PowerManager.THERMAL_STATUS_LIGHT) coolSinceMs ?: nowMs else null
        unseenSinceMs = if (wanted) null else unseenSinceMs ?: nowMs
        fun since(startMs: Long?, atLeastMs: Long) = startMs != null && nowMs - startMs >= atLeastMs

        val mayStart = !blocked && !showAnyway && quiet
        val hot = since(severeSinceMs, HOT_AFTER_MS)
        val unseen = heat >= PowerManager.THERMAL_STATUS_MODERATE && moving && since(unseenSinceMs, UNSEEN_AFTER_MS) &&
            (unseenEndedMs == null || since(unseenEndedMs, REST_MS))
        state = when (state) {
            State.NONE -> if (mayStart && hot) State.HOT else if (mayStart && unseen) State.UNSEEN else State.NONE
            State.UNSEEN -> when {
                hot -> State.HOT // the video is off already
                wanted && quiet && severeSinceMs == null -> State.NONE.also { unseenEndedMs = nowMs }
                else -> State.UNSEEN
            }
            State.HOT -> if (quiet && (blocked || since(coolSinceMs, REST_MS))) State.NONE else State.HOT
        }
        return state
    }

    /** No more rests until [reset]. */
    @Synchronized
    fun showAnyway() {
        showAnyway = true
        state = State.NONE
    }

    @Synchronized
    fun reset() {
        state = State.NONE
        showAnyway = false
        severeSinceMs = null
        coolSinceMs = null
        unseenSinceMs = null
        unseenEndedMs = null
    }

    private companion object {
        const val HOT_AFTER_MS = 10_000L
        const val UNSEEN_AFTER_MS = 60_000L
        const val REST_MS = 10L * 60L * 1000L
    }
}
