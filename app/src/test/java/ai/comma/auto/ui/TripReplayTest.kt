package ai.comma.auto.ui

import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.RoutePoint
import ai.comma.auto.service.TripSessionRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripReplayTest {

    private fun trip(startSec: Long, endSec: Long) = TripSessionRecord(
        id = "t", startedAtMs = startSec * 1_000, endedAtMs = endSec * 1_000, distanceMeters = 1_000.0,
        durationSec = endSec - startSec, engagedSec = 0, maxSpeedMs = 20.0, peakLatG = 0.0, peakLongG = 0.0,
        disengagements = 0, bookmarks = 0, maxTempC = 0.0, roadName = "", deviceName = "", carBrand = "",
    )

    private fun point(sec: Long, lat: Double, engaged: Boolean = false, mads: Boolean = false, speed: Double = 10.0) =
        RoutePoint(lat, 5.0, speed, engaged, mads, sec * 1_000)

    private fun event(sec: Long, type: DriveEventType = DriveEventType.MANUAL_BOOKMARK, clip: String? = null, offset: Int = 0) =
        DriveEvent("e$sec", sec * 1_000, type, "", "", 0.0, "", clipId = clip, clipOffsetSec = offset)

    private fun clip(id: String, startSec: Long, seconds: Int) =
        RecordedClip(id, "/$id.mp4", "$id.mp4", startSec * 1_000, seconds, 1L, 1280, 720, "comma")

    @Test
    fun positionAndSpeedAreInterpolatedButNotAcrossAGap() {
        val replay = TripReplay(
            trip(100, 400),
            listOf(point(110, 10.0, engaged = true), point(120, 11.0, speed = 20.0), point(300, 12.0, mads = true)),
            emptyList(),
            emptyList(),
        )
        val middle = replay.at(115_000)!!
        assertEquals(10.5, middle.spot.lat, 1e-9)
        assertEquals(15.0, middle.speedMs, 1e-9)
        assertEquals(WhoDrove.OPENPILOT, middle.who)
        assertEquals(WhoDrove.DRIVER, replay.at(120_000)!!.who)
        assertEquals(WhoDrove.STEERING_ONLY, replay.at(300_000)!!.who)

        assertTrue(replay.isGapAfter(1))
        assertNull(replay.at(200_000))
        assertEquals(11.0, replay.lastSpotBefore(200_000)!!.lat, 0.0)
        assertNull("before the first point", replay.at(105_000))
        assertNull(replay.lastSpotBefore(105_000))
        assertNull("after the last point", replay.at(350_000))
    }

    @Test
    fun aThinnedLongRouteIsNotFullOfGaps() {
        val points = (0L..400L).map { point(it * 48, 10.0 + it * 0.01) } + point(400L * 48 + 1_000, 20.0)
        val replay = TripReplay(trip(0, 21_000), points, emptyList(), emptyList())
        assertNotNull(replay.at(24_000))
        assertTrue(replay.isGapAfter(400))
    }

    @Test
    fun openpilotIsNotShownAsDrivingAfterItStopped() {
        val replay = TripReplay(
            trip(0, 60),
            listOf(point(10, 10.0, engaged = true), point(24, 11.0)),
            listOf(event(12, DriveEventType.DISENGAGEMENT)),
            emptyList(),
        )
        assertEquals(WhoDrove.OPENPILOT, replay.at(11_000)!!.who)
        assertEquals(WhoDrove.OPENPILOT_JUST_STOPPED, replay.at(12_000)!!.who)
        assertEquals(WhoDrove.DRIVER, replay.at(24_000)!!.who)
    }

    @Test
    fun eventsAndClipsAreMatchedByTheTripsTime() {
        val replay = TripReplay(
            trip(1_000, 2_000),
            emptyList(),
            listOf(event(2_300), event(2_002), event(1_500, clip = "linked", offset = 135), event(900)),
            listOf(clip("before", 100, 300), clip("around", 900, 300), clip("linked", 1_365, 300), clip("after", 2_100, 60)),
        )
        assertEquals(listOf(1_500_000L, 2_002_000L), replay.events.map { it.timestampMs })
        assertEquals("an event just after the last sample can still be reached", 2_002_000L, replay.endMs)
        assertEquals(listOf("around", "linked"), replay.clips.map { it.id })
        assertEquals(ClipMoment(replay.clips[1], 135), replay.clipAt(1_500_000))
        assertEquals(ClipMoment(replay.clips[0], 150), replay.clipAt(1_050_000))
        assertNull(replay.clipAt(1_200_000))
        assertNull(replay.at(1_500_000))
        assertNull(replay.spotAt(1_500_000))
    }

    @Test
    fun anEventsOwnPlaceIsUsedWhenTheRouteHasNone() {
        val replay = TripReplay(trip(0, 60), emptyList(), listOf(event(30).copy(latitude = 1.0, longitude = 2.0)), emptyList())
        assertEquals(ReplaySpot(1.0, 2.0), replay.spotAt(30_400))
        assertNull(replay.spotAt(40_000))
    }

    @Test
    fun aTripWithoutLengthStillHasATimeline() {
        val replay = TripReplay(trip(5, 5), listOf(point(5, 1.0)), emptyList(), emptyList())
        assertTrue(replay.endMs > replay.startMs)
        assertTrue(replay.points.isEmpty())
    }

    @Test
    fun scaleIsARoundDistanceThatFits() {
        assertEquals(ScaleBar(50.0, 50.0, false), scaleBar(99.0, isMetric = true))
        assertEquals(ScaleBar(2_000.0, 2.0, true), scaleBar(4_900.0, isMetric = true))
        assertEquals(500.0, scaleBar(160.0, isMetric = false).value, 1e-9)
        val half = scaleBar(1_000.0, isMetric = false)
        assertEquals(0.5, half.value, 1e-9)
        assertTrue(half.large)
        for (m in 1..200_000 step 37) for (metric in listOf(true, false)) {
            assertTrue(scaleBar(m.toDouble(), metric).meters in m / 2.6..m * 1.0001)
        }
    }
}
