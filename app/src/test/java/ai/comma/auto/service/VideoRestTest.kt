package ai.comma.auto.service

import ai.comma.auto.service.VideoRest.State
import android.os.PowerManager.THERMAL_STATUS_LIGHT
import android.os.PowerManager.THERMAL_STATUS_MODERATE
import android.os.PowerManager.THERMAL_STATUS_NONE
import android.os.PowerManager.THERMAL_STATUS_SEVERE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class VideoRestTest {
    private val rest = VideoRest()
    private var now = 0L
    private var state = State.NONE
    private var restarts = 0

    /** Asks twice a second, as the connection does. */
    private fun run(
        seconds: Double,
        heat: Int,
        wanted: Boolean = true,
        moving: Boolean = true,
        blocked: Boolean = false,
        quiet: Boolean = true,
    ): State {
        repeat((seconds * 2).toInt()) {
            now += 500
            val next = rest.update(now, heat, wanted, moving, blocked, quiet)
            if ((next == State.NONE) != (state == State.NONE)) restarts++
            state = next
        }
        return state
    }

    @Test
    fun aHotPhoneRestsUntilItWasCoolForTenMinutes() {
        assertEquals(State.NONE, run(9.0, THERMAL_STATUS_SEVERE))
        run(0.5, THERMAL_STATUS_LIGHT)
        assertEquals("a short peak", State.NONE, run(10.0, THERMAL_STATUS_SEVERE))
        assertEquals(State.HOT, run(1.0, THERMAL_STATUS_SEVERE))
        assertEquals(State.HOT, run(540.0, THERMAL_STATUS_LIGHT))
        assertEquals("a new peak starts the ten minutes again", State.HOT, run(1.0, THERMAL_STATUS_MODERATE))
        assertEquals(State.HOT, run(600.0, THERMAL_STATUS_LIGHT))
        assertEquals(State.NONE, run(1.0, THERMAL_STATUS_LIGHT))
        assertEquals(2, restarts)
    }

    @Test
    fun aWarmPhoneRestsOnlyWhileNobodyLooksAndTheCarMoves() {
        assertEquals(State.NONE, run(3_600.0, THERMAL_STATUS_LIGHT, wanted = false))
        assertEquals(State.NONE, run(3_600.0, THERMAL_STATUS_MODERATE, wanted = true))
        assertEquals(State.NONE, run(3_600.0, THERMAL_STATUS_MODERATE, wanted = false, moving = false))
        assertEquals(State.UNSEEN, run(0.5, THERMAL_STATUS_MODERATE, wanted = false))
        assertEquals(State.NONE, run(0.5, THERMAL_STATUS_MODERATE, wanted = true))
        assertEquals("not again at once", State.NONE, run(599.0, THERMAL_STATUS_MODERATE, wanted = false))
        assertEquals(State.UNSEEN, run(1.5, THERMAL_STATUS_MODERATE, wanted = false))
        assertEquals("too hot to come back", State.HOT, run(11.0, THERMAL_STATUS_SEVERE, wanted = true))
    }

    @Test
    fun recordingWarningsAndTheUserKeepTheVideo() {
        assertEquals(State.NONE, run(300.0, THERMAL_STATUS_SEVERE, blocked = true))
        assertEquals(State.NONE, run(300.0, THERMAL_STATUS_SEVERE, wanted = false, quiet = false))
        assertEquals(State.HOT, run(0.5, THERMAL_STATUS_SEVERE))
        assertEquals("not in the middle of a warning", State.HOT, run(900.0, THERMAL_STATUS_NONE, quiet = false))
        rest.showAnyway()
        state = State.NONE
        assertEquals(State.NONE, run(7_200.0, THERMAL_STATUS_SEVERE, wanted = false))
        rest.reset()
        assertEquals(State.HOT, run(11.0, THERMAL_STATUS_SEVERE))
    }

    /** Every restart costs seconds without stats and alerts, so not even the worst input may cause many. */
    @Test
    fun noInputMakesTheStreamStartAgainAndAgain() {
        for (seed in 1..200) {
            val random = Random(seed)
            rest.reset()
            state = State.NONE
            restarts = 0
            var seconds = 0
            val blocked = seed % 8 == 0 // a recording lasts, so it doesn't come and go every few seconds
            while (seconds < 4 * 3_600) {
                val step = random.nextInt(1, if (seed % 2 == 0) 20 else 700)
                run(
                    step.toDouble(), random.nextInt(0, 5), wanted = random.nextBoolean(), moving = random.nextInt(4) > 0,
                    blocked = blocked, quiet = random.nextInt(4) > 0,
                )
                seconds += step
            }
            // Within any ten minutes: at most one return from Maps, and one rest because of heat right after it
            assertTrue("seed $seed: $restarts restarts in 4 hours", restarts <= 4 * 6 * 3)
        }
    }

    @Test
    fun aRecordingThatStartsDuringARestBringsTheVideoBack() {
        assertEquals(State.HOT, run(10.5, THERMAL_STATUS_SEVERE))
        assertEquals(State.NONE, run(60.0, THERMAL_STATUS_SEVERE, blocked = true))
        assertEquals(2, restarts)
    }
}
