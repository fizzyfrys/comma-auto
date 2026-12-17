package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveInsightsRepositoryTest {

    @Test
    fun accumulatesWeeklyAndLifetimeDrivesAndRollsOverOnNewIsoWeek() {
        val repo = DriveInsightsRepository(RuntimeEnvironment.getApplication())
        repo.clearAll()

        val week1Ms = 1_735_689_600_000L // Jan 1, 2025 UTC

        // Sub-threshold stationary sample does not count as a drive
        repo.recordLiveSample(vEgoMs = 0.0, engaged = false, dtSec = 2.0, nowMs = week1Ms)
        assertEquals(0, repo.summary(week1Ms).weekDrives)

        // Drive 1: 2s @ 20 m/s engaged + 2s @ 20 m/s disengaged -> 50% engagement, 80m + total 6s
        repo.recordLiveSample(vEgoMs = 20.0, engaged = true, dtSec = 2.0, nowMs = week1Ms)
        repo.recordLiveSample(vEgoMs = 20.0, engaged = false, dtSec = 2.0, nowMs = week1Ms)
        repo.markSessionEnded()

        // Drive 2: 4s @ 25 m/s engaged -> +100m
        repo.recordLiveSample(vEgoMs = 25.0, engaged = true, dtSec = 4.0, nowMs = week1Ms)

        val midWeek = repo.summary(week1Ms)
        assertEquals(2, midWeek.weekDrives)
        assertEquals(2, midWeek.lifetimeDrives)
        assertEquals(180.0, midWeek.weekDistanceMeters, 1e-6)
        assertEquals(10L, midWeek.weekDurationSec)
        assertEquals(6L, midWeek.weekEngagedSec)
        assertEquals(60, midWeek.engagementPercent)

        // 8 days later crosses into next ISO week: weekly resets, lifetime stays
        val week2Ms = week1Ms + 8L * 24L * 3600_000L
        val nextWeek = repo.summary(week2Ms)
        assertEquals(0, nextWeek.weekDrives)
        assertEquals(0.0, nextWeek.weekDistanceMeters, 1e-6)
        assertEquals(2, nextWeek.lifetimeDrives)
        assertEquals(180.0, nextWeek.lifetimeDistanceMeters, 1e-6)
    }
}
