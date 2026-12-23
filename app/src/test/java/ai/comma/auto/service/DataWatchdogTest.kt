package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DataWatchdogTest {

    @Test
    fun flagsStaleAfter1500MsAndExponentiallyBacksOffRestarts() {
        var now = 10_000L
        val watchdog = DataWatchdog { now }
        watchdog.connected()

        assertEquals(WatchdogAction.NONE, watchdog.check())
        assertFalse(watchdog.isStale)

        now += DataWatchdog.STALE_AFTER_MS
        assertEquals(WatchdogAction.STALE, watchdog.check())
        assertTrue(watchdog.isStale)

        // Subsequent check while stale but below RESTART_AFTER_MS returns NONE
        now += 500L
        assertEquals(WatchdogAction.NONE, watchdog.check())

        // Cross 4000ms restart threshold -> restarts = 1, next backoff = 8000ms
        now += DataWatchdog.RESTART_AFTER_MS - 1_900L
        assertEquals(WatchdogAction.RESTART, watchdog.check())
        assertEquals(1, watchdog.restarts)
        assertEquals(8_000L, watchdog.currentRestartAfterMs())

        // Cross 8000ms -> restarts = 2, next = 16000ms
        now += 8_000L
        assertEquals(WatchdogAction.RESTART, watchdog.check())
        assertEquals(2, watchdog.restarts)
        assertEquals(16_000L, watchdog.currentRestartAfterMs())

        // Cross 16000ms -> restarts = 3, next = 30000ms (capped at MAX_RESTART_AFTER_MS)
        now += 16_000L
        assertEquals(WatchdogAction.RESTART, watchdog.check())
        assertEquals(3, watchdog.restarts)
        assertEquals(DataWatchdog.MAX_RESTART_AFTER_MS, watchdog.currentRestartAfterMs())

        // Incoming data recovers stale flag and resets exponential backoff
        now += 500L
        val recovered = watchdog.onData()
        assertTrue(recovered)
        assertFalse(watchdog.isStale)
        assertEquals(0, watchdog.restarts)
        assertEquals(DataWatchdog.RESTART_AFTER_MS, watchdog.currentRestartAfterMs())
        assertFalse(watchdog.onData())
    }

    @Test
    fun detectsTakeoverDisconnectReasons() {
        assertTrue(DataWatchdog.isTakeover("Another device connected"))
        assertTrue(DataWatchdog.isTakeover("another client took over"))
        assertFalse(DataWatchdog.isTakeover("Stream closed"))
    }

    @Test
    fun newSessionKeepsBackoffUntilDataArrives() {
        var now = 0L
        val watchdog = DataWatchdog { now }
        now += DataWatchdog.RESTART_AFTER_MS
        assertEquals(WatchdogAction.RESTART, watchdog.check())

        watchdog.beginSession()
        assertFalse(watchdog.isStale)
        assertEquals(1, watchdog.restarts)
        assertEquals(8_000L, watchdog.currentRestartAfterMs())

        watchdog.onData()
        assertEquals(0, watchdog.restarts)
    }
}
