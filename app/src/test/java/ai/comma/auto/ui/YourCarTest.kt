package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.CarFacts
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.protocol.CerealJsonAdapter
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.isVisible
import org.json.JSONObject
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class YourCarTest {
    private val app = RuntimeEnvironment.getApplication()
    private val repo = CommaAutoApp.orchestrator(app).settingsRepo

    /** Field names as in opendbc/car/car.capnp. */
    private val civic = """{"brand":"honda","carFingerprint":"HONDA_CIVIC_BOSCH","flags":4,"radarUnavailable":true,
        "openpilotLongitudinalControl":false,"alphaLongitudinalAvailable":true,"pcmCruise":true,"minEnableSpeed":-1.0,
        "minSteerSpeed":0.0,"fuzzyFingerprint":false,"dashcamOnly":false,"passive":false,"carVin":"1HGSECRET"}"""

    private fun receive(data: String): CarFacts? {
        var found: CarFacts? = null
        CerealJsonAdapter(onCarFacts = { found = it }).apply(OpenpilotUiState(), """{"type":"carParams","data":$data}""")
        return found
    }

    private fun CarFacts.values(metric: Boolean = false) = app.carRows(this, metric).associate { it.title to it.value }
    private fun CarFacts.emergency() = app.carRows(this, false).single { it.title == R.string.car_aeb }

    @Test
    fun readsWhatOpenpilotSaysAndNeverStoresTheVin() {
        val car = receive(civic)!!
        assertTrue(car.isComplete)
        assertEquals("Honda Civic Bosch", car.model)
        assertEquals("Honda CRV 5G", car.copy(fingerprint = "HONDA_CRV_5G").model)
        val values = car.values()
        assertEquals("Camera only", values[R.string.car_sensors])
        assertEquals("The car's own cruise control", values[R.string.car_speed])
        assertFalse("SECRET" in car.toJson().toString())
        assertEquals(car, CarFacts.from(JSONObject(car.toJson().toString()), car.seenAtMs))
        assertNull("not recognised", receive("""{"brand":"mock","carFingerprint":"MOCK"}"""))
    }

    @Test
    fun missingDetailsAreUnknown() {
        val values = receive("""{"brand":"honda","flags":16,"maxLateralAccel":1.2}""")!!.values()
        assertEquals("Honda", values[R.string.car_model])
        assertEquals(setOf("Unknown"), values.minus(R.string.car_model).values.toSet())
        val nulls = receive("""{"brand":"honda","radarUnavailable":null,"openpilotLongitudinalControl":"no","minSteerSpeed":NaN}""")!!
        assertEquals(setOf("Unknown"), nulls.values().minus(R.string.car_model).values.toSet())
        assertEquals("Unknown", CarFacts("ford", openpilotLongitudinalControl = true).emergency().value)
    }

    @Test
    fun emergencyBrakingFollowsWhoControlsTheBrakes() {
        val car = receive(civic)!!.copy(openpilotLongitudinalControl = true)
        assertEquals("Expect it to be off", car.emergency().value)
        assertTrue("radar" in car.emergency().detail)
        assertEquals("Expect it to be off", car.copy(flags = 12).emergency().value)
        assertFalse("radar" in car.copy(flags = 12).emergency().detail)
        assertEquals("May be off", car.copy(brand = "hyundai").emergency().value)

        val nidec = car.copy(flags = 16, alphaLongitudinalAvailable = false)
        for (other in listOf(nidec, car.copy(openpilotLongitudinalControl = false), car.copy(passive = true))) {
            assertEquals("This app can't tell", other.emergency().value)
            assertTrue("can't check" in other.emergency().detail)
        }
    }

    @Test
    fun lowestSpeedsUseTheChosenUnitAndRoundUp() {
        val car = receive(civic)!!.copy(minSteerSpeed = 70 / 3.6, minEnableSpeed = 11.403990745544434)
        assertEquals("From 44 mph", car.values()[R.string.car_steer])
        assertEquals("From 70 km/h", car.values(metric = true)[R.string.car_steer])
        assertEquals("From 26 mph", car.values()[R.string.car_engage])
        assertEquals("You and the car", car.copy(passive = true).values()[R.string.car_speed])
    }

    @Test
    fun bluetoothKeepsWhatWifiToldAboutTheSameCar() {
        val wifi = receive(civic)!!.copy(seenAtMs = 1_000)
        val bluetooth = CarFacts(
            "honda", flags = 4, seenAtMs = 2_000, openpilotLongitudinalControl = wifi.openpilotLongitudinalControl, passive = wifi.passive,
        )
        repo.rememberCar(bluetooth)
        assertEquals(bluetooth, repo.lastCar())
        repo.rememberCar(wifi)
        repo.rememberCar(bluetooth)
        assertEquals(wifi, repo.lastCar())
        repo.rememberCar(wifi.copy(seenAtMs = 90_000_000))
        assertEquals(90_000_000L, repo.lastCar()?.seenAtMs)
        // Who brakes decides what the page says about emergency braking, so an older answer must not stay
        val switched = bluetooth.copy(openpilotLongitudinalControl = wifi.openpilotLongitudinalControl != true)
        repo.rememberCar(switched)
        assertEquals(switched, repo.lastCar())
        repo.rememberCar(CarFacts("toyota", flags = 1))
        assertEquals("toyota", repo.lastCar()?.brand)
    }

    @Test
    fun screenOpensFromTheDeviceTabAndShowsTheLastCar() {
        val main = Robolectric.buildActivity(MainActivity::class.java).create().get()
        main.findViewById<View>(R.id.btnYourCar).performClick()
        assertEquals(Intent(main, YourCarActivity::class.java).component, shadowOf(main).nextStartedActivity.component)

        val empty = Robolectric.buildActivity(YourCarActivity::class.java).setup().get()
        assertFalse(empty.findViewById<View>(R.id.carCard).isVisible)
        assertTrue(empty.findViewById<View>(R.id.txtCarNote).isVisible)

        repo.rememberCar(receive(civic)!!.copy(openpilotLongitudinalControl = true))
        val controller = Robolectric.buildActivity(YourCarActivity::class.java).setup()
        val activity = controller.get()
        assertFalse(activity.findViewById<View>(R.id.txtCarNote).isVisible)
        assertTrue(activity.findViewById<View>(R.id.hondaCard).isVisible)
        val rows = activity.findViewById<ViewGroup>(R.id.carRows).children.toList()
        assertEquals(6, rows.size)
        assertTrue(rows.all { it.isScreenReaderFocusable })
        assertEquals("Expect it to be off", rows.last().findViewById<TextView>(R.id.txtFactValue).text)
        assertEquals("openpilot lists your car as a Bosch model with a radar.", activity.findViewById<TextView>(R.id.txtHondaType).text)
        controller.pause().stop().destroy()
    }
}
