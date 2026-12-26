package ai.comma.auto.service

import ai.comma.auto.model.HudLayout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A backup of trips, marks and routes, from one phone to the next. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveBackupTest {
    private val now = System.currentTimeMillis()

    private fun trip(id: String, startedAtMs: Long = now - 60_000) = TripSessionRecord(
        id = id, startedAtMs = startedAtMs, endedAtMs = startedAtMs + 50_000, distanceMeters = 1200.0, durationSec = 50, engagedSec = 40,
        maxSpeedMs = 30.0, peakLatG = 0.1, peakLongG = 0.2, disengagements = 1, bookmarks = 2, maxTempC = 60.0, roadName = "I-280 N",
        deviceName = "comma 4", carBrand = "honda", madsLatSec = 5, comfortScore = 90, drivingModel = "model", forkName = "sunnypilot",
    )

    private fun mark(id: String) =
        DriveEvent(id, now - 1_000, DriveEventType.MANUAL_BOOKMARK, "Mark", "detail", 20.0, "I-280 N", 37.4419, -122.143, "clip", 3)

    private fun route(id: String) = StoredTripRoute(
        id, now - 60_000, "I-280 N", "model",
        listOf(RoutePoint(37.4419, -122.143, 20.0, true, false, now - 60_000), RoutePoint(37.5, -122.2, 21.0, false, true, now - 50_000)),
    )

    private val drives = DriveData(listOf(trip("t")), listOf(mark("m")), listOf(route("t")), 12, 34_567.0)

    private fun backup(location: Boolean, data: DriveData = drives) = SettingsBackupCodec.exportJson(
        CommaSettings(vehicleLocationEnabled = location), emptyList(), null, null, emptyList(), CommaSettings(hudLayout = HudLayout.MINIMAL), data,
    )

    private fun damaged(change: JSONObject.() -> Unit) = SettingsBackupCodec.importJson(JSONObject(backup(true)).apply(change).toString())!!.drives

    @Test
    fun everyBlockComesBackTheSame() {
        val restored = SettingsBackupCodec.importJson(backup(location = true))!!
        assertEquals(drives, restored.drives)
        assertEquals(HudLayout.MINIMAL, restored.customStyle!!.hudLayout)
        assertTrue(restored.settings.vehicleLocationEnabled)
    }

    @Test
    fun withLocationOffNoCoordinateIsSavedOrRestored() {
        val text = backup(location = false)
        for (hidden in listOf("37.4", "122.1", "latitude", "\"lat\"", "routes")) assertFalse(hidden, text.contains(hidden))

        val forged = JSONObject(backup(location = true)).apply { getJSONObject("settings").put("vehicleLocationEnabled", false) }
        val restored = SettingsBackupCodec.importJson(forged.toString())!!.drives
        assertTrue(restored.routes.isEmpty())
        assertNull(restored.events.single().latitude)
    }

    @Test
    fun skipsWhatIsDamagedAndKeepsTheRest() {
        val future = now + 400L * 24 * 60 * 60 * 1000
        assertEquals(
            listOf("t"),
            damaged {
                getJSONArray("trips").put("text").put(JSONObject()).put(DriveInsightsRepository.encodeTrip(trip("future", future)))
                    .put(DriveInsightsRepository.encodeTrip(trip("long").copy(durationSec = Long.MAX_VALUE)))
            }.trips.map { it.id },
        )
        assertEquals(
            listOf("m"),
            damaged {
                getJSONArray("events").put(JSONObject().put("id", "x").put("type", "UNKNOWN"))
                    .put(DriveEventRepository.encodeEvent(mark("future").copy(timestampMs = future), true))
            }.events.map { it.id },
        )
        assertNull(damaged { getJSONArray("events").getJSONObject(0).put("latitude", 999) }.events.single().latitude)
        assertEquals(500, damaged { getJSONArray("events").getJSONObject(0).put("title", "x".repeat(100_000)) }.events.single().title.length)
        assertTrue(damaged { getJSONArray("routes").getJSONObject(0).getJSONArray("points").getJSONObject(0).put("lat", 999) }.routes.isEmpty())
        val point = JSONObject().put("lat", 37.0).put("lon", -122.0).put("ts", now)
        assertTrue(damaged { getJSONArray("routes").getJSONObject(0).put("points", JSONArray(List(601) { point })) }.routes.isEmpty())
        assertEquals(DriveData(), damaged { for (key in listOf("trips", "events", "routes", "lifetimeDrives", "lifetimeDistanceMeters")) put(key, "?") })
        assertEquals(0, damaged { put("lifetimeDrives", -1) }.lifetimeDrives)
        assertNull(SettingsBackupCodec.importJson("{\"settings\":" + "[".repeat(200_000)))
        assertNull(SettingsBackupCodec.importJson("""{"trips":[]}"""))
    }

    @Test
    fun restoringAddsToWhatIsHereAndTwiceChangesNothing() {
        val orchestrator = CommaConnectionOrchestrator(RuntimeEnvironment.getApplication())
        orchestrator.updateSettings { it.copy(accessKey = "secret-key", commaApPassphrase = "secret-ap", wifiDirectPassphrase = "secret-direct") }
        orchestrator.settingsRepo.saveHost(SavedCommaHost("Mine", "192.0.2.1", 5001))
        orchestrator.eventRepo.addEvent(mark("m").copy(title = "Already here"))
        orchestrator.driveInsights.recordLiveSample(vEgoMs = 25.0, engaged = true, dtSec = 4.0) // a trip is open
        val hosts = List(10) { SavedCommaHost("b$it", "192.0.2.${it + 10}", 5001) }
        val text = SettingsBackupCodec.exportJson(CommaSettings(vehicleLocationEnabled = true), hosts, null, null, emptyList(), null, drives.copy(events = listOf(mark("m"), mark("m2"))))

        repeat(2) {
            assertTrue(orchestrator.importSettingsBackup(text))
            assertEquals(listOf("t"), orchestrator.driveInsights.listRecentTrips().map { it.id })
            assertEquals(mapOf("m" to "Already here", "m2" to "Mark"), orchestrator.eventRepo.listEvents().associate { it.id to it.title })
            assertEquals(listOf(route("t")), orchestrator.tripRouteStore.listRoutes())
            assertEquals(12, orchestrator.driveInsights.summary().lifetimeDrives)
            assertEquals(34_567.0, orchestrator.driveInsights.summary().lifetimeDistanceMeters, 0.0)
            assertTrue(orchestrator.driveInsights.currentTripMetrics().active)
            assertEquals(10, orchestrator.settingsRepo.getSavedHosts().size)
            assertEquals("Mine", orchestrator.settingsRepo.getSavedHosts().first().name)
        }
        assertEquals("secret-key", orchestrator.currentSettings().accessKey)
        assertEquals("secret-ap", orchestrator.currentSettings().commaApPassphrase)
        val again = orchestrator.exportSettingsBackup()
        for (secret in listOf("secret", "accessKey", "assphrase", "viewKey", orchestrator.settingsRepo.browserViewKey())) assertFalse(secret, again.contains(secret))
        assertEquals("a new phone gets the same", 2, SettingsBackupCodec.importJson(again)!!.drives.events.size)

        assertFalse(orchestrator.importSettingsBackup("""{"trips":[]}"""))
        assertEquals(1, orchestrator.driveInsights.listRecentTrips().size)
    }
}
