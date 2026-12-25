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
        repo.recordLiveSample(
            vEgoMs = 20.0,
            engaged = true,
            dtSec = 2.0,
            nowMs = week1Ms,
            roadName = "US-101 N",
            deviceName = "comma 4",
            latG = 0.22,
            longG = 0.14,
            maxTempC = 54.0,
        )
        repo.recordLiveSample(
            vEgoMs = 20.0,
            engaged = false,
            dtSec = 2.0,
            nowMs = week1Ms + 2_000L,
            roadName = "US-101 N",
        )
        repo.recordSessionBookmark()
        repo.recordSessionDisengagement()
        val liveTrip = repo.currentTripMetrics()
        assertEquals(true, liveTrip.active)
        assertEquals(80.0, liveTrip.distanceMeters, 1e-6)
        assertEquals(1, liveTrip.bookmarks)
        assertEquals(1, liveTrip.disengagements)

        val savedTrip = repo.markSessionEnded(week1Ms + 15_000L)
        assertEquals("US-101 N", savedTrip?.roadName)
        assertEquals(1, repo.listRecentTrips().size)
        val csv = repo.exportTripsCsv(isMetric = false)
        assertEquals(true, csv.contains("US-101 N"))

        // Drive 2: 4s @ 25 m/s engaged -> +100m
        repo.recordLiveSample(vEgoMs = 25.0, engaged = true, dtSec = 4.0, nowMs = week1Ms + 20_000L)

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

    @Test
    fun aSavedTripThatContinuesStaysOneTripAndOneDrive() {
        val app = RuntimeEnvironment.getApplication()
        val repo = DriveInsightsRepository(app)
        repo.clearAll()
        val start = 1_735_689_600_000L
        repo.recordLiveSample(vEgoMs = 20.0, engaged = true, dtSec = 4.0, nowMs = start)
        val saved = repo.markSessionEnded(start + 1_000L, keepOpen = true)!!
        assertEquals("kept if the app is killed now", listOf(saved), DriveInsightsRepository(app).listRecentTrips())

        repo.recordLiveSample(vEgoMs = 20.0, engaged = true, dtSec = 4.0, nowMs = start + 60_000L)
        repo.markSessionEnded(start + 180_000L)
        val trip = repo.listRecentTrips().single()
        assertEquals(saved.id, trip.id)
        assertEquals(160.0, trip.distanceMeters, 1e-6)
        assertEquals(start + 60_000L, trip.endedAtMs)
        assertEquals(1, repo.summary(start).lifetimeDrives)

        repo.recordLiveSample(vEgoMs = 20.0, engaged = true, dtSec = 4.0, nowMs = start + 200_000L)
        repo.markSessionEnded(start + 210_000L)
        assertEquals(2, repo.listRecentTrips().size)
        assertEquals(2, repo.summary(start).lifetimeDrives)
    }

    @Test
    fun isoWeekKeyUsesWeekBasedYearAndCsvUsesUtcTimestamps() {
        val dec30_2024Utc = 1_735_516_800_000L // 2024-12-30T00:00:00Z (ISO week 2025-W01)
        val jan01_2025Utc = 1_735_689_600_000L // 2025-01-01T00:00:00Z (ISO week 2025-W01)
        assertEquals(202501, DriveInsightsRepository.isoWeekKey(dec30_2024Utc))
        assertEquals(202501, DriveInsightsRepository.isoWeekKey(jan01_2025Utc))

        val repo = DriveInsightsRepository(RuntimeEnvironment.getApplication())
        repo.clearAll()
        repo.recordLiveSample(vEgoMs = 20.0, engaged = true, dtSec = 3.0, nowMs = jan01_2025Utc, roadName = "I-280")
        repo.markSessionEnded(jan01_2025Utc + 10_000L)
        val csv = repo.exportTripsCsv(isMetric = true)
        org.junit.Assert.assertTrue("Expected UTC Z timestamp in CSV:\n$csv", csv.contains("2025-01-01T00:00:00Z"))
    }
}
