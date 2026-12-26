package ai.comma.auto.service

import ai.comma.auto.model.OpenpilotUiState
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveEventTest {

    @Test
    fun detectorEmitsDebouncedEventsAndRespectsGpsRedaction() {
        val state = OpenpilotUiState()
        val detector = DriveEventDetector()
        val t0 = 1_700_000_000_000L

        state.applyGps(hasFix = true, latitude = 37.4419, longitude = -122.1430, speedMs = 25.0, bearingDeg = 310.0)
        state.applyLiveMapDataSP(false, 0.0, 0.0, roadName = "I-280 N")
        state.applyCarState(vEgo = 25.0, vEgoCluster = 25.0, vCruiseCluster = 112.0, cruiseEnabled = true)
        state.applySelfdriveState(true, false, "", "", 0, 0, "enabled")
        assertTrue(detector.evaluate(state.snapshot(), nowMs = t0, activeClipId = "clip1", clipOffsetSec = 10).isEmpty())

        // 1. Disengagement while moving
        state.applyCarState(vEgo = 24.0, vEgoCluster = 24.0, vCruiseCluster = 112.0, cruiseEnabled = false, brakePressed = true)
        state.applySelfdriveState(false, false, "", "", 0, 0, "disabled")
        val disengageEvents = detector.evaluate(state.snapshot(), nowMs = t0 + 1_000L, activeClipId = "clip1", clipOffsetSec = 11)
        assertEquals(listOf(DriveEventType.DISENGAGEMENT), disengageEvents.map { it.type })
        assertNull(disengageEvents.first().latitude) // redacted when locationOptIn=false
        assertEquals("clip1", disengageEvents.first().clipId)
        assertEquals(11, disengageEvents.first().clipOffsetSec)

        // 2. Blind-spot + blinker conflict
        state.applyCarState(
            vEgo = 25.0,
            vEgoCluster = 25.0,
            vCruiseCluster = 112.0,
            cruiseEnabled = true,
            leftBlinker = true,
            leftBlindspot = true,
        )
        state.applySelfdriveState(true, false, "", "", 0, 0, "enabled")
        val blindspotEvents = detector.evaluate(state.snapshot(), nowMs = t0 + 2_000L, locationOptIn = true)
        assertTrue(blindspotEvents.any { it.type == DriveEventType.BLINDSPOT_CONFLICT })
        assertEquals(37.4419, blindspotEvents.first { it.type == DriveEventType.BLINDSPOT_CONFLICT }.latitude!!, 1e-4)

        // Within cooldown, repeated blind-spot does not re-emit immediately
        val supressed = detector.evaluate(state.snapshot(), nowMs = t0 + 3_000L)
        assertFalse(supressed.any { it.type == DriveEventType.BLINDSPOT_CONFLICT })

        // 3. Hard brake
        state.applyCarState(vEgo = 20.0, vEgoCluster = 20.0, vCruiseCluster = 112.0, aEgo = -4.2, cruiseEnabled = true)
        val hardBrakeEvents = detector.evaluate(state.snapshot(), nowMs = t0 + 4_000L)
        assertTrue(hardBrakeEvents.any { it.type == DriveEventType.HARD_BRAKE })

        // 4. Critical alert rising edge
        state.applyCarState(vEgo = 20.0, vEgoCluster = 20.0, vCruiseCluster = 112.0, aEgo = -0.2, cruiseEnabled = true)
        state.applySelfdriveState(
            enabled = true,
            experimentalMode = false,
            alertText1 = "BRAKE!",
            alertText2 = "Risk of Collision",
            alertSize = OpenpilotUiState.ALERT_SIZE_FULL,
            alertStatus = OpenpilotUiState.ALERT_STATUS_CRITICAL,
            openpilotState = "enabled",
        )
        val criticalEvents = detector.evaluate(state.snapshot(), nowMs = t0 + 5_000L)
        assertTrue(criticalEvents.any { it.type == DriveEventType.CRITICAL_ALERT })

        // 5. Sustained steering saturation >= 1.5s & Thermal warning
        state.applySelfdriveState(true, false, "", "", 0, 0, "enabled")
        state.applyControlsState(112.0, 0.002, 0.005, "torqueState", lateralSaturated = true)
        state.applyDeviceState("mici", maxTempC = 88.0, thermalStatus = "red")
        val firstSatCheck = detector.evaluate(state.snapshot(), nowMs = t0 + 6_000L)
        assertTrue(firstSatCheck.any { it.type == DriveEventType.THERMAL_WARNING })
        assertFalse(firstSatCheck.any { it.type == DriveEventType.STEER_SATURATED })

        val secondSatCheck = detector.evaluate(state.snapshot(), nowMs = t0 + 7_800L)
        assertTrue(secondSatCheck.any { it.type == DriveEventType.STEER_SATURATED })

        // 6. Manual bookmark preserves GPS only when opted in
        val redactedMark = detector.createManualBookmark(state.snapshot(), nowMs = t0 + 8_000L, locationOptIn = false)
        assertNull(redactedMark.latitude)
        val gpsMark = detector.createManualBookmark(state.snapshot(), note = "Scenic overlook", nowMs = t0 + 9_000L, locationOptIn = true)
        assertNotNull(gpsMark.latitude)
        assertEquals("Scenic overlook", gpsMark.detail)
    }

    @Test
    fun repositoryPersistsFiltersAndExportsCsvAndJsonWithLocationToggle() {
        val tempFile = File.createTempFile("drive_events_test", ".json")
        tempFile.delete()
        try {
            val repo = DriveEventRepository(tempFile)
            val bookmark = DriveEvent(
                id = "ev_1",
                timestampMs = 1_700_000_005_000L,
                type = DriveEventType.MANUAL_BOOKMARK,
                title = "Drive Bookmark",
                detail = "Manual mark",
                speedMs = 26.8224,
                roadName = "I-280 N",
                latitude = 37.4419,
                longitude = -122.1430,
                clipId = "clip_a",
                clipOffsetSec = 14,
            )
            val disengage = DriveEvent(
                id = "ev_2",
                timestampMs = 1_700_000_001_000L,
                type = DriveEventType.DISENGAGEMENT,
                title = "openpilot Disengaged",
                detail = "55 mph",
                speedMs = 24.5,
                roadName = "Page Mill Rd",
                clipId = "clip_a",
                clipOffsetSec = 6,
            )
            repo.addEvent(disengage)
            repo.addEvent(bookmark)

            val all = repo.listEvents()
            assertEquals(listOf("ev_1", "ev_2"), all.map { it.id })
            assertEquals(listOf("ev_1"), repo.listEvents(setOf(DriveEventType.MANUAL_BOOKMARK)).map { it.id })
            assertEquals(listOf("ev_2", "ev_1"), repo.eventsForClip("clip_a").map { it.id })

            val csvRedacted = repo.exportCsv(isMetric = false, includeLocation = false)
            assertFalse(csvRedacted.contains("37.4419"))
            assertTrue(csvRedacted.contains("I-280 N"))

            val csvWithLocation = repo.exportCsv(isMetric = true, includeLocation = true)
            assertTrue(csvWithLocation.contains("37.441900"))
            assertTrue(csvWithLocation.contains("speed_km/h"))

            val jsonRedacted = JSONArray(repo.exportJson(includeLocation = false))
            assertEquals(2, jsonRedacted.length())
            assertFalse(jsonRedacted.getJSONObject(0).has("latitude"))

            assertTrue(repo.deleteEvent("ev_2"))
            assertEquals(1, repo.listEvents().size)
            repo.clearAll()
            assertTrue(repo.listEvents().isEmpty())
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun marksStayWhenManyWarningsFollow() {
        fun event(n: Int, type: DriveEventType) = DriveEvent("$type$n", 1_000_000L + n, type, "", "", 0.0, "")
        fun JSONArray.add(n: Int, type: DriveEventType) = put(DriveEventRepository.encodeEvent(event(n, type), includeLocation = true))
        val file = java.io.File.createTempFile("drive_events_marks_", ".json")
        try {
            // As earlier versions wrote it
            file.writeText(JSONArray().apply { add(0, DriveEventType.MANUAL_BOOKMARK) }.toString(2))
            val repo = DriveEventRepository(file)
            repo.merge(List(250) { event(it + 1, DriveEventType.HARD_BRAKE) })
            repo.addEvent(event(300, DriveEventType.HARD_BRAKE))
            assertEquals(201, repo.listEvents().size)
            assertEquals(DriveEventType.MANUAL_BOOKMARK, repo.listEvents().last().type)

            repo.merge(List(1000) { event(it + 1, DriveEventType.MANUAL_BOOKMARK) })
            val marks = DriveEventRepository(file).listEvents(setOf(DriveEventType.MANUAL_BOOKMARK))
            assertEquals(1000, marks.size)
            assertEquals("the oldest went", 1_000_001L, marks.last().timestampMs)
            assertFalse(java.io.File("${file.path}.tmp").exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun emitsEventsNearEpochZeroAndExportsUtcCsvTimestamps() {
        val detector = DriveEventDetector()
        val state = OpenpilotUiState()
        state.applyCarState(vEgo = 25.0, vEgoCluster = 25.0, vCruiseCluster = 90.0, cruiseEnabled = true, aEgo = -4.5, leftBlinker = true, leftBlindspot = true)
        state.applySelfdriveState(true, false, "", "", 0, 0, "enabled")

        val events = detector.evaluate(state.snapshot(), nowMs = 1_000L)
        assertTrue(events.any { it.type == DriveEventType.BLINDSPOT_CONFLICT })
        assertTrue(events.any { it.type == DriveEventType.HARD_BRAKE })

        val tempFile = java.io.File.createTempFile("drive_events_utc_", ".json")
        tempFile.delete()
        try {
            val repo = DriveEventRepository(tempFile)
            repo.addEvent(
                DriveEvent(
                    id = "ev_utc",
                    timestampMs = 1_735_689_600_000L, // 2025-01-01T00:00:00Z
                    type = DriveEventType.MANUAL_BOOKMARK,
                    title = "UTC Check",
                    detail = "ok",
                    speedMs = 10.0,
                    roadName = "I-280",
                ),
            )
            val csv = repo.exportCsv(isMetric = true, includeLocation = false)
            assertTrue("Expected UTC Z timestamp in CSV:\n$csv", csv.contains("2025-01-01T00:00:00Z"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun tellsWhenOpenpilotEndedTheEngagementItself() {
        fun ended(before: String, alertBefore: String, alertAfter: String, typeAfter: String, brake: Boolean = false): DriveEvent {
            val state = OpenpilotUiState()
            val detector = DriveEventDetector()
            state.applyCarState(vEgo = 25.0, vEgoCluster = 25.0, vCruiseCluster = 112.0, brakePressed = brake)
            state.applySelfdriveState(true, false, "TAKE CONTROL", alertBefore, 2, 1, before)
            detector.evaluate(state.snapshot(), nowMs = 1_000L)
            state.applySelfdriveState(false, false, "", alertAfter, 0, 0, "disabled", alertType = typeAfter)
            return detector.evaluate(state.snapshot(), nowMs = 2_000L).single { it.type == DriveEventType.DISENGAGEMENT }
        }
        val fault = ended("enabled", "", "LKAS Fault", "steerUnavailable/immediateDisable")
        assertEquals("openpilot Stopped Itself", fault.title)
        assertTrue(fault.detail.endsWith("LKAS Fault"))
        assertTrue(ended("softDisabling", "Radar Error", "", "").detail.endsWith("Radar Error"))

        val braked = ended("enabled", "", "", "pedalPressed/userDisable", brake = true)
        assertEquals("openpilot Disengaged", braked.title)
        assertTrue(braked.detail.endsWith("Brake"))
    }

    @Test
    fun bookmarkOnTheCommaCountsOnce() {
        val detector = DriveEventDetector()
        val quiet = OpenpilotUiState().snapshot()
        val confirmed = quiet.copy(alertType = "userBookmark/permanent")
        assertFalse(detector.commaBookmarked(quiet, 1_000L))
        assertTrue(detector.commaBookmarked(confirmed, 2_000L))
        assertFalse(detector.commaBookmarked(confirmed, 2_100L))
        assertFalse(detector.commaBookmarked(quiet, 4_000L))

        detector.createManualBookmark(quiet, nowMs = 5_000L)
        assertFalse(detector.commaBookmarked(confirmed, 6_000L))
        assertFalse(detector.commaBookmarked(quiet, 7_500L))
        assertTrue(detector.commaBookmarked(confirmed, 9_000L))
    }
}
