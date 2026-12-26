package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Robolectric only for the JSON classes of Android. */
@RunWith(RobolectricTestRunner::class)
class WeekSummaryTest {
    private val now = 1_790_000_000_000L
    private val day = 24L * 60 * 60 * 1000
    private var ids = 0

    private fun trip(daysAgo: Int, km: Double, stops: Int = 0) = TripSessionRecord(
        id = "t${ids++}", startedAtMs = now - daysAgo * day, endedAtMs = now - daysAgo * day, distanceMeters = km * 1000,
        durationSec = 100, engagedSec = 60, maxSpeedMs = 30.0, peakLatG = 0.0, peakLongG = 0.0, disengagements = stops,
        bookmarks = 0, maxTempC = 0.0, roadName = "", deviceName = "", carBrand = "", madsLatSec = 20,
    )

    private fun event(
        daysAgo: Int,
        road: String = "",
        lat: Double? = null,
        itself: Boolean = false,
        type: DriveEventType = DriveEventType.DISENGAGEMENT,
    ) = DriveEvent(
        id = "e${ids++}", timestampMs = now - daysAgo * day - ids, type = type,
        title = if (itself) DriveEventDetector.TITLE_STOPPED_ITSELF else "openpilot Disengaged",
        detail = "", speedMs = 20.0, roadName = road, latitude = lat, longitude = lat?.let { -122.0 },
    )

    private fun summary(trips: List<TripSessionRecord>, events: List<DriveEvent> = emptyList(), location: Boolean = true) =
        WeekSummary.of(trips, events.sortedByDescending { it.timestampMs }, location, now)

    @Test
    fun comparesTheLastSevenDaysWithTheSevenBefore() {
        val s = summary(listOf(trip(1, 60.0, stops = 3), trip(6, 40.0), trip(2, 0.0), trip(8, 200.0, stops = 4), trip(15, 500.0)))
        assertEquals(2, s.week.drives) // the car was only on for one of them
        assertEquals(80, s.week.assistedPercent)
        assertEquals(3.0, s.week.disengagementsPer100(metric = true)!!, 0.001)
        assertEquals(4.828, s.week.disengagementsPer100(metric = false)!!, 0.001)
        assertEquals(2.0, s.before!!.disengagementsPer100(metric = true)!!, 0.001)
        assertTrue(s.tripsComplete)
    }

    @Test
    fun noRateFromLittleDriving() {
        assertNull(summary(listOf(trip(1, 49.0, stops = 5))).week.disengagementsPer100(metric = true))
    }

    @Test
    fun saysWhenTripsOrEventsAreNoLongerKept() {
        val busyWeek = List(50) { trip(it / 10, 10.0) }
        assertFalse(summary(busyWeek).tripsComplete)
        assertNull(summary(busyWeek).before)
        val busyTwoWeeks = List(50) { trip(it / 5, 10.0) }
        assertTrue(summary(busyTwoWeeks).tripsComplete)
        assertNull(summary(busyTwoWeeks).before)
        assertNotNull(summary(busyTwoWeeks.drop(1)).before)

        assertTrue(summary(listOf(trip(1, 10.0, stops = 1)), listOf(event(1))).eventsComplete)
        assertFalse("cleared by the user", summary(listOf(trip(1, 10.0, stops = 2)), listOf(event(1))).eventsComplete)
        assertTrue("others do not push them out", summary(emptyList(), List(200) { event(2, type = DriveEventType.HARD_BRAKE) }).eventsComplete)
        assertFalse(summary(emptyList(), List(400) { event(2) }).eventsComplete)
    }

    @Test
    fun groupsByRoadNameAndOtherwiseByNearbySpot() {
        val events = listOf(
            event(1, "I-280 N", itself = true), event(2, "I-280 N"), event(3, " I-280 N", lat = 37.5),
            event(1, "Page Mill Rd"),
            // about 111 m apart, so all four are within 200 m of the ones in the middle but not of each other
            event(1, lat = 37.000), event(2, lat = 37.001), event(3, lat = 37.002, itself = true), event(4, lat = 37.003),
            event(1, lat = 38.0), event(8, "I-280 N"), event(1),
            event(1, "I-280 N", type = DriveEventType.HARD_BRAKE),
        )
        val s = summary(emptyList(), events)
        assertEquals(listOf("I-280 N" to 3, "" to 3), s.places.map { it.roadName to it.times })
        assertEquals(listOf(1, 1), s.places.map { it.stoppedItself })
        assertNull(s.places[0].latitude)
        assertTrue(s.places[1].latitude in listOf(37.001, 37.002))
        assertEquals(1, s.unplaced)

        val off = summary(emptyList(), events, location = false)
        assertEquals(listOf("I-280 N"), off.places.map { it.roadName })
        assertEquals(6, off.unplaced)
    }

    @Test
    fun recentDisengagementsAreNotPushedOutByWarnings() {
        val file = File.createTempFile("events", ".json").apply { delete() }
        try {
            val repo = DriveEventRepository(file)
            val kept = event(3)
            repo.addEvent(kept)
            repo.addEvent(event(20))
            repo.addEvent(event(3, type = DriveEventType.THERMAL_WARNING))
            repeat(200) { repo.addEvent(event(1, type = DriveEventType.THERMAL_WARNING)) }
            repo.addEvent(event(0, type = DriveEventType.MANUAL_BOOKMARK))
            val events = DriveEventRepository(file).listEvents()
            assertEquals(202, events.size)
            assertEquals(kept, events.last())
            assertEquals(DriveEventType.MANUAL_BOOKMARK, events.first().type)
        } finally {
            file.delete()
        }
    }
}
