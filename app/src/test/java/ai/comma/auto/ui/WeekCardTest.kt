package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventDetector
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.StopPlace
import ai.comma.auto.service.WeekStats
import ai.comma.auto.service.WeekSummary
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeekCardTest {
    private val controller = Robolectric.buildActivity(TripHistoryActivity::class.java)
    private val activity get() = controller.get()
    private val places get() = activity.findViewById<ViewGroup>(R.id.weekPlaces)

    private fun text(id: Int) = activity.findViewById<TextView>(id).text.toString()

    private fun stats(km: Double, stops: Int) = WeekStats(4, km * 1000, 80, stops)

    private fun summary(week: WeekStats, before: WeekStats? = null, places: List<StopPlace> = emptyList(), complete: Boolean = true) =
        WeekSummary(week, before, complete, complete, places, 0)

    @Test
    fun loadsWhatIsStored() {
        val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
        val now = System.currentTimeMillis()
        orchestrator.driveInsights.run {
            repeat(3) { recordLiveSample(vEgoMs = 25.0, engaged = true, dtSec = 4.0, nowMs = now + it) }
            recordSessionDisengagement()
            markSessionEnded(now)
        }
        repeat(2) {
            val title = if (it == 0) DriveEventDetector.TITLE_STOPPED_ITSELF else "openpilot Disengaged"
            orchestrator.eventRepo.addEvent(DriveEvent("$it", now - 5, DriveEventType.DISENGAGEMENT, title, "", 20.0, "I-280 N"))
        }
        controller.create().start().resume()
        val deadline = System.currentTimeMillis() + 5_000
        while (text(R.id.txtWeek).isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        assertEquals(
            "1 drive · 0.2 mi · 100% assisted\n1 disengagement. That is too little driving to work out how often.",
            text(R.id.txtWeek),
        )
        val road = places.getChildAt(0) as TextView
        assertEquals("I-280 N, 2 times\nopenpilot stopped itself: 1 · you took over: 1", road.text.toString())
        assertFalse(road.isClickable)
    }

    @Test
    fun comparesOnlyWithEnoughDrivingAndOpensASpotOnTap() {
        controller.create()
        activity.showWeek(summary(stats(100.0, 3), stats(200.0, 8), listOf(StopPlace("", 37.5, -122.25, 4, 0))), metric = true)
        assertEquals(
            "4 drives · 100.0 km · 80% assisted\n3.0 disengagements per 100 km\n1.0 fewer than in the 7 days before. Assisted was 80% then.",
            text(R.id.txtWeek),
        )
        assertEquals(View.GONE, activity.findViewById<View>(R.id.txtWeekPlacesNote).visibility)
        val spot = places.getChildAt(0) as TextView
        assertEquals("Near the same spot, 4 times\nyou took over: 4", spot.text.toString())
        assertNull(shadowOf(activity).nextStartedActivity)
        spot.performClick()
        assertTrue(shadowOf(activity).nextStartedActivity.dataString!!.startsWith("geo:37.500000,-122.250000?q=37.500000,-122.250000("))

        activity.showWeek(summary(stats(100.0, 3), stats(20.0, 8), complete = false), metric = true)
        assertEquals(
            "4 drives · 100.0 km · 80% assisted\n3.0 disengagements per 100 km\nNot the whole week: the app keeps only your latest trips.",
            text(R.id.txtWeek),
        )
        assertEquals(0, places.childCount)
        activity.showWeek(summary(stats(100.0, 3), stats(100.0, 3)), metric = true)
        assertTrue(text(R.id.txtWeek).endsWith("The same as in the 7 days before. Assisted was 80% then."))
        activity.showWeek(summary(stats(100.0, 3), stats(20.0, 8), complete = false), metric = true)
        assertTrue(text(R.id.txtWeekPlacesNote).contains("no longer kept"))
    }
}
