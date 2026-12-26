package ai.comma.auto.screenshot

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.CarFacts
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.ui.TripHistoryActivity
import ai.comma.auto.ui.TripReplayActivity
import ai.comma.auto.ui.YourCarActivity
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.widget.FrameLayout
import android.widget.TextView
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin

/** Draws phone screens with real Android graphics, so that a person can look at them in the pr-screenshots of a build. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneScreenPicturesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val orchestrator by lazy { CommaAutoApp.orchestrator(app) }
    private val now = System.currentTimeMillis()

    @Before
    fun onlyWhereRobolectricCanDraw() = assumeTrue(System.getProperty("os.arch") in setOf("amd64", "x86_64"))

    private fun draw(view: View, name: String, width: Int, height: Int) {
        view.measure(makeMeasureSpec(width, EXACTLY), makeMeasureSpec(height, EXACTLY))
        view.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "docs/screenshots").isDirectory }
        File(root, "docs/screenshots/$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Activity.draw(name: String) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        draw(window.decorView, name, 800, 2000)
    }

    /** A trip of [minutes] that began [daysAgo], with a route, marks and disengagements. */
    private fun drive(daysAgo: Int, minutes: Int): String {
        val start = now - daysAgo * 86_400_000L
        val seconds = minutes * 60
        fun engaged(s: Int) = s % 600 > 120
        for (s in 0..seconds) orchestrator.driveInsights.recordLiveSample(28.0, engaged(s), dtSec = 1.0, nowMs = start + s * 1_000L)
        repeat(3) { orchestrator.driveInsights.recordSessionDisengagement() }
        val trip = orchestrator.driveInsights.markSessionEnded(start + seconds * 1_000L)!!
        for (s in 0..seconds step 5) {
            orchestrator.tripRouteStore.recordPoint(
                37.3 + s * 0.00012, -122.1 + 0.03 * sin(s / 400.0), 28.0, engaged(s), madsOnly = s % 600 in 60..120, nowMs = start + s * 1_000L,
            )
        }
        orchestrator.tripRouteStore.finalizeTrip(trip.id, "I-280 North", "")
        listOf(DriveEventType.DISENGAGEMENT, DriveEventType.MANUAL_BOOKMARK, DriveEventType.HARD_BRAKE, DriveEventType.DISENGAGEMENT)
            .forEachIndexed { i, type ->
                orchestrator.eventRepo.addEvent(
                    DriveEvent("$daysAgo-$i", start + (i + 1) * seconds * 200L, type, type.label, "Brake", 28.0, if (i == 3) "CA-84" else "I-280 North"),
                )
            }
        return trip.id
    }

    @Test
    fun tripsAndReplay() {
        orchestrator.updateSettings { it.copy(vehicleLocationEnabled = true) }
        for (day in 12 downTo 1) drive(day, minutes = 30)
        Robolectric.buildActivity(TripHistoryActivity::class.java).setup().get().draw("phone-trips")
        val latest = orchestrator.driveInsights.listRecentTrips(1).single().id
        Robolectric.buildActivity(TripReplayActivity::class.java, TripReplayActivity.createIntent(app, latest)).setup().get().draw("phone-trip-replay")
    }

    @Test
    fun yourCar() {
        orchestrator.settingsRepo.rememberCar(
            CarFacts(
                "honda", "HONDA_CIVIC_BOSCH", flags = CarFacts.HONDA_BOSCH, radarUnavailable = true, openpilotLongitudinalControl = true,
                alphaLongitudinalAvailable = true, pcmCruise = false, minSteerSpeed = 1.3, minEnableSpeed = -1.0, passive = false, seenAtMs = now,
            ),
        )
        Robolectric.buildActivity(YourCarActivity::class.java).setup().get().draw("phone-your-car")
    }

    @Test
    fun widget() {
        val home = FrameLayout(app).apply { setBackgroundColor(Color.GRAY) }
        fun add(layout: Int, width: Int, height: Int, top: Int, parked: Boolean) {
            val view = LayoutInflater.from(app).inflate(layout, home, false)
            fun fill(id: Int, text: String?) = view.findViewById<TextView>(id).run {
                this.text = text
                visibility = if (text == null) View.GONE else View.VISIBLE
            }
            fill(R.id.widgetStatus, "Not connected")
            fill(R.id.widgetDrive, "Last drive: 23.4 mi · 87% assisted")
            fill(R.id.widgetParked, "Parked Dec 26, 8:14 PM".takeIf { parked })
            home.addView(view, FrameLayout.LayoutParams(width, height).apply { setMargins(20, top, 0, 0) })
        }
        add(R.layout.widget_small, 300, 130, 20, parked = false)
        add(R.layout.widget_small, 300, 280, 180, parked = true)
        add(R.layout.widget_wide, 660, 150, 490, parked = true)
        draw(home, "phone-widget", 720, 680)
    }
}
