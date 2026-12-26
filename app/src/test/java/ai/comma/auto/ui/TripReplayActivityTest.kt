package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.FileProvider
import com.google.android.material.slider.Slider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class TripReplayActivityTest {

    private val app = RuntimeEnvironment.getApplication()
    private val orchestrator = CommaAutoApp.orchestrator(app)
    private val start = 1_760_000_000_000L

    /** FileProvider remembers the folder of whichever test asked first, and every test has its own. */
    @Before
    @After
    fun forgetFileProviderFolders() {
        ReflectionHelpers.getStaticField<MutableMap<*, *>>(FileProvider::class.java, "sCache").clear()
    }

    /** Two minutes with a mark 60 s in, which a recording covers from 30 s. */
    private fun saveTrip(location: Boolean): String {
        orchestrator.updateSettings { it.copy(vehicleLocationEnabled = location, isMetric = true) }
        for (s in 0..120) orchestrator.driveInsights.recordLiveSample(20.0, engaged = true, dtSec = 1.0, nowMs = start + s * 1_000L)
        val trip = orchestrator.driveInsights.markSessionEnded(start + 120_000L)!!
        if (location) {
            for (s in 0..120 step 5) {
                orchestrator.tripRouteStore.recordPoint(37.0 + s * 0.0002, -122.0, 20.0, engaged = true, madsOnly = false, nowMs = start + s * 1_000L)
            }
            orchestrator.tripRouteStore.finalizeTrip(trip.id, "", "")
        }
        orchestrator.eventRepo.addEvent(
            DriveEvent("e", start + 60_000L, DriveEventType.MANUAL_BOOKMARK, "Deer", "", 20.0, "Main St", clipId = "c", clipOffsetSec = 30),
        )
        val file = orchestrator.clipStore.allocateClipFile("c").apply { writeBytes(ByteArray(10)) }
        orchestrator.clipStore.saveMetadata(RecordedClip("c", file.absolutePath, "c.mp4", start + 30_000L, 60, 10L, 1280, 720, "comma"))
        return trip.id
    }

    private fun open(tripId: String): ActivityController<TripReplayActivity> =
        Robolectric.buildActivity(TripReplayActivity::class.java, TripReplayActivity.createIntent(app, tripId))
            .setup().also { waitUntil { it.get().findViewById<View>(R.id.replaySlider).isEnabled } }

    private fun waitUntil(done: () -> Boolean) {
        repeat(300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(10)
        }
        assertTrue("not loaded in time", done())
    }

    private fun TripReplayActivity.text(id: Int) = findViewById<TextView>(id).text.toString()

    @Test
    fun anEventMovesTheTimeAndLeadsToTheRecordingAndTheMap() {
        val controller = open(saveTrip(location = true))
        val activity = controller.get()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.replayRoute).visibility)
        assertFalse(activity.findViewById<View>(R.id.btnReplayRecording).isEnabled)

        activity.findViewById<ViewGroup>(R.id.replayEvents).getChildAt(0).performClick()
        assertEquals(60f, activity.findViewById<Slider>(R.id.replaySlider).value, 0f)
        assertTrue(activity.text(R.id.txtReplayMoment).endsWith("72 km/h · openpilot was driving"))
        assertTrue(activity.text(R.id.txtReplayRecording).endsWith("This moment is at 0:30."))

        activity.findViewById<View>(R.id.btnReplayMaps).performClick()
        assertEquals("geo:37.012000,-122.000000?q=37.012000,-122.000000(CommaAuto)", shadowOf(activity).nextStartedActivity.dataString)
        activity.findViewById<View>(R.id.btnReplayRecording).performClick()
        val video = requireNotNull(shadowOf(activity).nextStartedActivity) { ShadowToast.getTextOfLatestToast() ?: "no toast" }
        assertEquals(Intent.ACTION_VIEW, video.action)
        assertEquals("video/mp4", video.type)

        controller.recreate()
        waitUntil { controller.get().findViewById<View>(R.id.replaySlider).isEnabled }
        assertEquals(60f, controller.get().findViewById<Slider>(R.id.replaySlider).value, 0f)
    }

    @Test
    fun playbackRunsFastAndStopsWithTheScreen() {
        val controller = open(saveTrip(location = true))
        val activity = controller.get()
        val slider = activity.findViewById<Slider>(R.id.replaySlider)
        activity.findViewById<View>(R.id.btnReplayPlay).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(40f, slider.value, 2f)
        assertEquals("Pause", activity.text(R.id.btnReplayPlay))

        controller.pause().stop()
        val stoppedAt = slider.value
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertEquals(stoppedAt, slider.value, 0f)
        assertEquals("Play at 20× speed", activity.text(R.id.btnReplayPlay))

        controller.start().resume()
        activity.findViewById<View>(R.id.btnReplayPlay).performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals("stops at the end", 120f, slider.value, 0f)
        assertEquals("Play at 20× speed", activity.text(R.id.btnReplayPlay))
    }

    @Test
    fun aTripWithoutALocationStillShowsItsEvents() {
        val activity = open(saveTrip(location = false)).get()
        assertEquals(View.GONE, activity.findViewById<View>(R.id.replayRoute).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.btnReplayMaps).visibility)
        assertTrue(activity.text(R.id.txtReplayNoRoute).contains("location is off"))
        assertEquals(1, activity.findViewById<ViewGroup>(R.id.replayEvents).childCount)
    }

    @Test
    fun aTripThatIsGoneClosesTheScreen() {
        val controller = Robolectric.buildActivity(TripReplayActivity::class.java, TripReplayActivity.createIntent(app, "gone")).setup()
        waitUntil { controller.get().isFinishing }
    }

    @Test
    fun aTripCardOpensTheReplay() {
        val id = saveTrip(location = false)
        val history = Robolectric.buildActivity(TripHistoryActivity::class.java).setup().get()
        history.findViewById<ViewGroup>(R.id.tripsContainer).getChildAt(0).performClick()
        val opened = shadowOf(history).nextStartedActivity
        assertEquals(TripReplayActivity::class.java.name, opened.component?.className)
        assertEquals(id, opened.getStringExtra("trip_id"))
    }
}
