package ai.comma.auto.service

import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.LinkQualityGrade
import ai.comma.auto.model.DemoScenario
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.HudSectionVisibility
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.SunnypilotBlendfulState
import ai.comma.auto.model.WebRtcLinkStats
import ai.comma.auto.protocol.CerealJsonAdapter
import ai.comma.auto.recording.RollingClipBuffer
import ai.comma.auto.server.BrowserViewServer
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SunnypilotAndUniqueFeaturesTest {

    private val baseSnapshot = OpenpilotUiState().snapshot()

    @Test
    fun cerealJsonAdapterParsesSunnypilotMessages() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()

        adapter.apply(
            state,
            """{"type":"selfdriveStateSP","data":{"mads":{"enabled":true,"active":true,"state":"enabled","available":true},"intelligentCruiseButtonManagement":{"state":"holding","sendButton":"decrease","vTarget":90.0}}}""",
        )
        adapter.apply(
            state,
            """{"type":"longitudinalPlanSP","data":{"longitudinalPlanSource":"sccVision","speedLimit":29.0,"smartCruiseControl":{"vision":{"enabled":true,"active":true,"state":"active","vTarget":25.0,"currentLateralAccel":1.2,"maxPredictedLateralAccel":1.9},"map":{"enabled":true,"active":false,"state":"enabled","vTarget":0.0}},"e2eAlerts":{"greenLightAlert":true,"leadDepartAlert":true}}}""",
        )
        adapter.apply(
            state,
            """{"type":"modelDataV2SP","data":{"blendfulTrust":0.87,"blendfulLeftProb":0.95,"blendfulRightProb":0.91,"blendfulLaneWidth":3.6,"blendfulGoingAround":true,"laneTurnDirection":"left","leftLaneChangeEdgeBlock":true,"rightLaneChangeEdgeBlock":false}}""",
        )
        adapter.apply(
            state,
            """{"type":"modelManagerSP","data":{"activeBundle":{"displayName":"Duck Amigo","internalName":"duck_amigo_20hz","runner":"tinygrad","is20hz":true}}}""",
        )
        adapter.apply(
            state,
            """{"type":"carParamsSP","data":{"intelligentCruiseButtonManagementAvailable":true,"neuralNetworkLateralControl":{"model":{"name":"toyota_rav4_nnlc","path":"/data/models/nnlc.onnx"}}}}""",
        )
        adapter.apply(
            state,
            """{"type":"carStateSP","data":{"speedLimit":24.5}}""",
        )
        adapter.apply(
            state,
            """{"type":"gpsLocationSP","data":{"hasFix":true,"latitude":37.42,"longitude":-122.19,"speed":22.0,"bearingDeg":310.0}}""",
        )

        val snap = state.snapshot()
        assertTrue(snap.sunnypilotDetected)
        assertTrue(snap.madsEnabled)
        assertTrue(snap.madsActive)
        assertEquals("holding", snap.icbm.state)
        assertEquals("decrease", snap.icbm.sendButton)
        assertTrue(snap.icbm.available)
        assertTrue(snap.scc.visionActive)
        assertEquals(90.0, snap.scc.visionTargetKph ?: 0.0, 0.01)
        assertTrue(snap.greenLightAlert)
        assertTrue(snap.spLeadDepartAlert)
        assertEquals(0.87, snap.blendful.trust, 0.01)
        assertTrue(snap.blendful.goingAround)
        assertTrue(snap.blendful.leftEdgeBlock)
        assertEquals("Duck Amigo", snap.spModel.activeName)
        assertEquals("tinygrad", snap.spModel.runner)
        assertEquals("toyota_rav4_nnlc", snap.spModel.nnlcModelName)
        assertTrue(snap.gpsFix)
        assertEquals(37.42, snap.gpsLat, 0.001)
    }

    @Test
    fun rideComfortScorerDifferentiatesSmoothAndRoughDriving() {
        val scorer = RideComfortScorer()
        var now = 1_000L
        repeat(10) {
            scorer.ingest(22.0, 0.1, 0.2, 4.0, false, now)
            now += 100L
        }
        val smoothScore = scorer.liveScore()
        assertTrue("Expected smooth score >= 90, got $smoothScore", smoothScore >= 90)
        assertEquals("SMOOTH", scorer.gradeLabel(smoothScore))

        repeat(12) {
            val accel = if (it % 2 == 0) -4.6 else 1.8
            scorer.ingest(22.0, accel, 1.9, 95.0, true, now)
            now += 100L
        }
        val roughScore = scorer.liveScore()
        assertTrue("Expected rough score < 70, got $roughScore", roughScore < 70)

        scorer.reset()
        assertEquals(100, scorer.liveScore())
        assertEquals(100, scorer.sessionAverageScore())
    }

    @Test
    fun tripRouteStoreRecordsExportsGpxAndClearsForPrivacy() {
        val file = File.createTempFile("route_test_", ".json").apply { deleteOnExit() }
        val store = TripRouteStore(file)
        assertTrue(store.recordPoint(37.4200, -122.1900, 20.0, engaged = true, madsOnly = false, nowMs = 1_000L))
        assertTrue(store.recordPoint(37.4210, -122.1910, 21.0, engaged = false, madsOnly = true, nowMs = 5_000L))
        val route = store.finalizeTrip("t1", "I-280 North", "Duck Amigo")
        assertNotNull(route)
        assertEquals(1, store.listRoutes().size)

        val gpx = store.exportGpx("t1")
        assertTrue(gpx.contains("""<gpx version="1.1""""))
        assertTrue(gpx.contains("<trkpt"))
        assertTrue(gpx.contains("engaged"))
        assertTrue(gpx.contains("mads"))

        store.clearAll()
        assertTrue(store.listRoutes().isEmpty())
        assertFalse(store.exportGpx().contains("<trkpt"))
    }

    @Test
    fun readinessEvaluatorDetectsOfflineReadyAndWarnings() {
        val settings = CommaSettings()
        val offline = ReadinessEvaluator.evaluate(baseSnapshot.copy(phase = ConnectionPhase.DISCONNECTED, isConnected = false), settings)
        assertEquals(ReadinessStatus.OFFLINE, offline.overallStatus)

        val readySnap = baseSnapshot.copy(
            phase = ConnectionPhase.CONNECTED,
            isConnected = true,
            sunnypilotDetected = true,
            deviceSeen = true,
            maxTempC = 58.0,
            freeSpacePercent = 70.0,
            calStatus = "calibrated",
            calPerc = 100,
            gpsFix = true,
            speedLimitValid = true,
            speedLimitMs = 29.0,
            speedLimitSource = "osm",
            videoFps = 25,
            linkStats = WebRtcLinkStats(rttMs = 14, videoBitrateKbps = 4000),
        )
        val ready = ReadinessEvaluator.evaluate(readySnap, settings)
        assertEquals(ReadinessStatus.READY, ready.overallStatus)
        assertTrue(ready.summaryLine.contains("sunnypilot"))

        // Without video there are no frames to count, so only the delay and live stats matter
        fun statsOnly(rttMs: Int) = readySnap.copy(statsOnly = true, videoFps = 0, linkStats = WebRtcLinkStats(rttMs = rttMs))
        assertEquals(LinkQualityGrade.EXCELLENT, statsOnly(5).linkQuality)
        assertEquals(ReadinessStatus.READY, ReadinessEvaluator.evaluate(statsOnly(5), settings).overallStatus)
        assertEquals(LinkQualityGrade.POOR, statsOnly(400).linkQuality)
        assertEquals(LinkQualityGrade.UNKNOWN, statsOnly(-1).linkQuality)
        assertEquals(LinkQualityGrade.POOR, statsOnly(5).copy(telemetryStale = true).linkQuality)
        assertEquals("video that stopped is still a problem", LinkQualityGrade.POOR, statsOnly(5).copy(statsOnly = false).linkQuality)

        // Bluetooth carries no calibration or GPS, which is no reason for a warning
        val overBluetooth = statsOnly(-1).copy(overBluetooth = true, calStatus = "", gpsFix = false, telemetryFps = 5)
        assertEquals(ReadinessStatus.READY, ReadinessEvaluator.evaluate(overBluetooth, settings).overallStatus)

        val warnSnap = readySnap.copy(maxTempC = 92.0, freeSpacePercent = 8.0)
        val warn = ReadinessEvaluator.evaluate(warnSnap, settings)
        assertEquals(ReadinessStatus.ATTENTION, warn.overallStatus)
    }

    @Test
    fun rollingClipBufferEnforcesFrameAndByteLimits() {
        val buf = RollingClipBuffer(maxFrames = 3, maxBytes = 25L)
        buf.pushFrame(ByteArray(10) { 1 }, 320, 180, "I-280", nowMs = 1_000L)
        buf.pushFrame(ByteArray(10) { 2 }, 320, 180, "I-280", nowMs = 2_000L)
        buf.pushFrame(ByteArray(10) { 3 }, 320, 180, "I-280", nowMs = 3_000L)
        assertEquals(2, buf.frameCount())
        assertEquals(20L, buf.totalSizeBytes())
        assertEquals(1, buf.bufferedSeconds())

        buf.clear()
        assertEquals(0, buf.frameCount())
        assertEquals(0L, buf.totalSizeBytes())
        assertEquals(0, buf.bufferedSeconds())
    }

    @Test
    fun driveInsightsComputesModelShowdownLeaderboard() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("comma_auto_insights", Context.MODE_PRIVATE).edit().clear().commit()
        val repo = DriveInsightsRepository(ctx)

        repo.recordLiveSample(
            vEgoMs = 25.0,
            engaged = true,
            dtSec = 5.0,
            nowMs = 10_000L,
            roadName = "I-280",
            madsLatOnly = false,
            comfortScore = 92,
            drivingModel = "Duck Amigo",
            forkName = "sunnypilot",
        )
        repo.recordLiveSample(
            vEgoMs = 25.0,
            engaged = true,
            dtSec = 5.0,
            nowMs = 15_000L,
            roadName = "I-280",
            madsLatOnly = false,
            comfortScore = 92,
            drivingModel = "Duck Amigo",
            forkName = "sunnypilot",
        )
        repo.recordLiveSample(
            vEgoMs = 25.0,
            engaged = false,
            dtSec = 5.0,
            nowMs = 20_000L,
            roadName = "I-280",
            madsLatOnly = true,
            comfortScore = 90,
            drivingModel = "Duck Amigo",
            forkName = "sunnypilot",
        )
        val ended = repo.markSessionEnded(25_000L)
        assertNotNull(ended)

        val board = repo.computeModelLeaderboard()
        assertEquals(1, board.size)
        assertEquals("Duck Amigo", board[0].modelName)
        assertEquals("sunnypilot", board[0].forkName)
        assertTrue(board[0].avgMadsPct > 0)
        assertTrue(board[0].avgComfortScore >= 85)
    }

    @Test
    fun detectorsEmitNewSafetyAndSunnypilotCues() {
        val eventDetector = DriveEventDetector()
        val cueDetector = SafetyCueDetector()

        val base = baseSnapshot.copy(
            vEgo = 22.0,
            leftBlinker = true,
            blendful = SunnypilotBlendfulState(seen = true, leftEdgeBlock = true),
            leadOne = LeadVehicleData(status = true, dRel = 14.0, vRel = -6.0, radar = true),
        )
        val events = eventDetector.evaluate(base, nowMs = 10_000L)
        assertTrue(events.any { it.type == DriveEventType.ROAD_EDGE_BLOCK })
        assertTrue(events.any { it.type == DriveEventType.CLOSING_FAST })

        // First call seeds state
        cueDetector.evaluate(
            baseSnapshot.copy(vEgo = 0.0, madsEnabled = true, madsActive = true, madsState = "enabled"),
            nowMs = 1_000L,
        )
        val cues = cueDetector.evaluate(
            base.copy(
                greenLightAlert = true,
                madsEnabled = true,
                madsActive = false,
                madsState = "paused",
            ),
            nowMs = 10_000L,
        )
        assertTrue(SafetyCue.ROAD_EDGE_BLOCK in cues)
        assertTrue(SafetyCue.CLOSING_FAST in cues)
        assertTrue(SafetyCue.GREEN_LIGHT in cues)
        assertTrue(SafetyCue.MADS_PAUSED in cues)
        assertTrue(SafetyCueDetector.spokenPhraseFor(SafetyCue.CLOSING_FAST, base)?.contains("Closing") == true)
        assertEquals("Green light", SafetyCueDetector.spokenPhraseFor(SafetyCue.GREEN_LIGHT, base))
    }

    @Test
    fun settingsBackupCodecRoundTripsNewFieldsAndMigratesV1Chimes() {
        val orig = CommaSettings(
            activePreset = HudPreset.SUNNYPILOT,
            audioCopilotMode = AudioCopilotMode.VOICE_COPILOT,
            audioSafetyChimes = true,
            dashcamLoopBuffer = true,
            demoScenario = DemoScenario.CITY_GREEN_LIGHT,
            hudSections = HudSectionVisibility(
                showSunnypilotHud = true,
                showBlendfulRibbon = false,
                showClosingTtc = true,
            ),
        )
        val json = SettingsBackupCodec.exportJson(orig, emptyList(), null, null, emptyList())
        val restored = SettingsBackupCodec.importJson(json)
        assertNotNull(restored)
        assertEquals(HudPreset.SUNNYPILOT, restored!!.settings.activePreset)
        assertEquals(AudioCopilotMode.VOICE_COPILOT, restored.settings.audioCopilotMode)
        assertTrue(restored.settings.dashcamLoopBuffer)
        assertEquals(DemoScenario.CITY_GREEN_LIGHT, restored.settings.demoScenario)
        assertFalse(restored.settings.hudSections.showBlendfulRibbon)

        val warnings = SettingsBackupCodec.exportJson(restored.settings.copy(audioCopilotMode = AudioCopilotMode.WARNINGS), emptyList(), null, null, emptyList())
        assertEquals(AudioCopilotMode.WARNINGS, SettingsBackupCodec.importJson(warnings, CommaSettings())!!.settings.audioCopilotMode)

        val legacyV1 = """{"version":1,"settings":{"audioSafetyChimes":true}}"""
        val migrated = SettingsBackupCodec.importJson(legacyV1)
        assertNotNull(migrated)
        assertEquals(AudioCopilotMode.CHIMES, migrated!!.settings.audioCopilotMode)
        assertTrue(migrated.settings.audioSafetyChimes)
    }

    @Test
    fun browserViewServerServesV3EndpointsAndSunnypilotState() {
        val stateJson = BrowserViewServer.buildStateJson(
            baseSnapshot.copy(
                sunnypilotDetected = true,
                madsEnabled = true,
                madsActive = true,
                comfortScore = 93,
                comfortLabel = "SMOOTH",
                greenLightAlert = true,
            ),
        )
        val obj = JSONObject(stateJson)
        assertEquals(93, obj.getInt("comfortScore"))
        assertTrue(obj.getJSONObject("sunnypilot").getBoolean("detected"))
        assertTrue(obj.getJSONObject("sunnypilot").getBoolean("greenLightAlert"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = BrowserViewServer(
            port = 0,
            snapshotProvider = { baseSnapshot.copy(sunnypilotDetected = true) },
            videoBitmapProvider = { null },
            showBadgesProvider = { true },
            ipAddressProvider = { "127.0.0.1" },
            modelsJsonProvider = { """[{"modelName":"Duck Amigo","trips":2}]""" },
            routesJsonProvider = { """{"activeCount":2,"routes":[]}""" },
            gpxProvider = { """<?xml version="1.0"?><gpx version="1.1"></gpx>""" },
        )
        try {
            val baseUrl = server.start(scope)
            assertNotNull(baseUrl)
            assertTrue(fetch("$baseUrl/api/models").contains("Duck Amigo"))
            assertTrue(fetch("$baseUrl/api/routes").contains("activeCount"))
            assertTrue(fetch("$baseUrl/api/trip.gpx").contains("<gpx"))
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    private fun fetch(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 2000
        conn.readTimeout = 2000
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
