package ai.comma.auto.widget

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.service.ParkedLocation
import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.view.View
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 30])
class HomeWidgetTest {
    private val app = RuntimeEnvironment.getApplication() as CommaAutoApp
    private val manager = AppWidgetManager.getInstance(app)
    private val spot = ParkedLocation(37.5, -122.25, 1_735_689_600_000L)

    private fun place(): Int = shadowOf(manager).createWidget(CommaWidgetProvider::class.java, R.layout.widget_small)

    private fun view(id: Int, view: Int): TextView = shadowOf(manager).getViewFor(id).findViewById(view)

    private fun waitFor(id: Int, view: Int, expected: String?) {
        val deadline = System.currentTimeMillis() + 5_000
        fun shown() = view(id, view).takeIf { it.visibility == View.VISIBLE }?.text?.toString()
        while (shown() != expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        assertEquals(expected, shown())
    }

    @Test
    fun followsTheAppAndTheParkedLineGoesWithTheLocationSetting() {
        val id = place()
        waitFor(id, R.id.widgetStatus, "Not connected")
        assertNull(view(id, R.id.widgetParked).takeIf { it.visibility == View.VISIBLE })

        val orchestrator = app.orchestrator
        orchestrator.updateSettings { it.copy(vehicleLocationEnabled = true) }
        orchestrator.settingsRepo.saveParkedLocation(spot)
        orchestrator.uiState.notifyNow()
        val parked = app.getString(R.string.widget_parked_fmt, ai.comma.auto.ui.parkedTime(spot.timestampMs))
        waitFor(id, R.id.widgetParked, parked)
        val deadline = System.currentTimeMillis() + 5_000 // the test draws line by line, and the tap comes last
        while (!view(id, R.id.widgetParked).hasOnClickListeners() && System.currentTimeMillis() < deadline) Thread.sleep(10)
        view(id, R.id.widgetParked).performClick()
        assertTrue(shadowOf(app).nextStartedActivity.dataString!!.startsWith("geo:37.500000,-122.250000?q="))

        orchestrator.updateSettings { it.copy(vehicleLocationEnabled = false) }
        waitFor(id, R.id.widgetParked, null)

        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true)
        waitFor(id, R.id.widgetStatus, "Live")
        orchestrator.uiState.setConnectionState(ConnectionPhase.DEMO_SIMULATION, connected = true)
        waitFor(id, R.id.widgetStatus, "Demo: simulated driving")

        // After Android has ended the app, the next start takes back what it said last
        HomeWidget(app).start()
        waitFor(id, R.id.widgetStatus, "Not connected")
    }

    @Test
    fun saysLiveOnlyWhileTheConnectionIsMeantToLast() {
        val live = app.orchestrator.uiState.apply { setConnectionState(ConnectionPhase.CONNECTED, connected = true) }.snapshot()
        fun content(ending: Boolean, spot: ParkedLocation) = app.widgetContent(live, null, ending, metric = false, trip = null, spot = spot)
        assertEquals(WidgetContent("Live", null, null, null), content(ending = false, spot))
        assertEquals("Not connected", content(ending = true, spot).status)
        assertTrue(content(ending = true, spot).parked!!.startsWith("Parked "))
        assertTrue(content(ending = true, spot.copy(moving = true)).parked!!.startsWith("Car last seen "))
    }

    @Test
    fun nothingIsDrawnWithoutAWidget() {
        app.orchestrator.uiState.notifyNow()
        Thread.sleep(100)
        val listeners = org.robolectric.util.ReflectionHelpers.getField<Collection<*>>(app.orchestrator.uiState, "listeners")
        assertEquals(0, listeners.size)
        CommaWidgetProvider().onUpdate(app, manager, intArrayOf())
        assertEquals(1, listeners.size)
        CommaWidgetProvider().onDisabled(app)
        assertEquals(0, listeners.size)
    }

    @Test
    @Config(sdk = [30])
    fun olderAndroidGetsTheWideLayoutWhenThereIsRoom() {
        val id = place()
        val options = Bundle().apply { putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 300) }
        manager.updateAppWidgetOptions(id, options)
        val wide = app.packageName + ":layout/widget_wide"
        CommaWidgetProvider().onAppWidgetOptionsChanged(app, manager, id, options)
        val deadline = System.currentTimeMillis() + 5_000
        fun layout() = app.resources.getResourceName(shadowOf(manager).getViewFor(id).sourceLayoutResId)
        while (layout() != wide && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(wide, layout())
    }
}
