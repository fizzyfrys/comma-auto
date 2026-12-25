package ai.comma.auto.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripRouteStoreTest {

    private fun newStore() = TripRouteStore(File.createTempFile("routes_", ".json").apply { deleteOnExit() })

    @Test
    fun longDriveKeepsItsDestinationWithinPointCap() {
        val store = newStore()
        val seconds = 3 * 60 * 60
        for (s in 0..seconds step 3) { // ~30 m/s due north for three hours
            store.recordPoint(37.0 + s * 0.00027, -122.0, 30.0, engaged = true, madsOnly = false, nowMs = 1_000L + s * 1000L)
        }
        val route = store.finalizeTrip("long", "I-5", "")!!
        assertTrue(route.points.size <= 600)
        assertEquals(1_000L, route.points.first().timestampMs)
        assertTrue(route.points.last().timestampMs >= 1_000L + (seconds - 60) * 1000L)
    }

    @Test
    fun aSavedRouteThatContinuesIsReplaced() {
        val store = newStore()
        fun drive(vararg seconds: Int) = seconds.forEach {
            store.recordPoint(37.0 + it * 0.001, -122.0, 20.0, engaged = true, madsOnly = false, nowMs = it * 1_000L)
        }
        drive(10, 20)
        store.finalizeTrip("t", "", "", keepOpen = true)
        assertEquals(2, store.listRoutes().single().points.size)
        drive(30)
        store.finalizeTrip("t", "", "")
        assertEquals(3, store.listRoutes().single().points.size)
        assertEquals(0, store.activePointCount())
    }

    @Test
    fun discardedTripDoesNotLeakIntoNextOne() {
        val store = newStore()
        store.recordPoint(37.0, -122.0, 5.0, engaged = false, madsOnly = false, nowMs = 1_000L)
        store.discardActive()
        assertEquals(0, store.activePointCount())
    }
}
