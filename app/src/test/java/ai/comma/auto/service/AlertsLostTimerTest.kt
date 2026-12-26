package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertsLostTimerTest {
    private val timer = AlertsLostTimer()

    private fun lose(atMs: Long, moving: Boolean = true) = timer.onLost(moving, atMs)

    @Test
    fun tenSecondsWithoutDataAreAnnouncedOnceAndSoIsTheReturn() {
        timer.onData()
        assertTrue(lose(1_000))
        assertFalse(timer.isDue(10_000, wanted = true))
        for (retry in 1..10) assertFalse("a retry starts no second clock", lose(1_000L + retry * 1_000L))
        assertTrue(timer.isDue(11_000, wanted = true))
        assertFalse(timer.isDue(12_000, wanted = true))
        assertTrue(timer.wasJustAnnounced(70_999))
        assertFalse(timer.wasJustAnnounced(71_000))
        assertTrue(timer.onData())
        assertFalse(timer.wasJustAnnounced(12_000))
        assertFalse(timer.onData())
    }

    /** Newer openpilot versions end every stream after five minutes. */
    @Test
    fun theRoutineRestartsOfALongDriveStaySilent() {
        timer.onData()
        var now = 0L
        repeat(50) {
            now += 300_000
            assertTrue(lose(now))
            now += 9_000
            assertFalse(timer.isDue(now, wanted = true))
            assertFalse(timer.onData())
            assertFalse("the clock of the ended gap", timer.isDue(now + 1_000, wanted = true))
        }
    }

    @Test
    fun parkingOffStoppingAndSearchingStaySilent() {
        assertFalse("nothing had arrived yet", lose(0))
        timer.onData()
        assertFalse(lose(0, moving = false))
        assertFalse(timer.isDue(20_000, wanted = true))
        assertFalse("still the same loss", lose(21_000))
        assertFalse(timer.onData())

        assertTrue(lose(30_000))
        assertFalse("sounds are off", timer.isDue(40_000, wanted = false))
        assertFalse("and turned on during the loss", timer.isDue(50_000, wanted = true))
        assertFalse(timer.onData())

        assertTrue(lose(60_000))
        timer.clear()
        assertFalse(timer.isDue(70_000, wanted = true))
        assertFalse(timer.onData())
    }

    @Test
    fun aBadConnectionIsAnnouncedAtMostEveryFiveMinutes() {
        timer.onData()
        val announced = (0L until 1_200_000L step 20_000L).filter { at ->
            assertTrue(lose(at))
            timer.isDue(at + 10_000, wanted = true).also { assertEquals("its return", it, timer.onData()) }
        }
        assertEquals(listOf(0L, 300_000L, 600_000L, 900_000L), announced)
    }

    @Test
    fun aLossThatLastsIsAnnouncedAfterTheFiveMinutes() {
        timer.onData()
        lose(0)
        assertTrue(timer.isDue(10_000, wanted = true))
        assertTrue(timer.onData())
        assertTrue(lose(90_000))
        assertFalse(timer.isDue(100_000, wanted = true))
        assertTrue(timer.isWaiting)
        assertTrue(timer.isDue(310_000, wanted = true))
        assertFalse(timer.isWaiting)
        assertTrue(timer.onData())
    }
}
