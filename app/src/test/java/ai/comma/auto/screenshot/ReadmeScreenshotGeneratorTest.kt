package ai.comma.auto.screenshot

import ai.comma.auto.math.CameraProjector
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudSectionVisibility
import ai.comma.auto.model.LaneGuardData
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.NavLaneData
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.SunnypilotBlendfulState
import ai.comma.auto.model.SunnypilotIcbmState
import ai.comma.auto.model.SunnypilotModelInfo
import ai.comma.auto.model.SunnypilotSccState
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.model.WebRtcLinkStats
import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.DriveInsightsSummary
import ai.comma.auto.service.TripSessionRecord
import ai.comma.auto.ui.DetailsDashboardView
import ai.comma.auto.ui.DriveSummaryChartView
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Generates high-resolution README UI screenshots using Robolectric Native Graphics
 * and the production [OpenpilotCanvasRenderer], [DetailsDashboardView], [DriveSummaryChartView],
 * and [CameraProjector].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadmeScreenshotGeneratorTest {

    @Test
    fun generateReadmeScreenshots() {
        val outDir = resolveScreenshotsDir()
        val renderer = OpenpilotCanvasRenderer().apply {
            timeProvider = { 12 * 3600_000L + 15 * 60_000L }
        }

        val liveSnap = buildHighwaySnapshot(
            speedMs = 29.05, // ~65 mph
            cruiseKph = 112.654, // 70 mph
            leadDist = 32.0,
            leadRadar = true,
            curve = 0.0007,
            steeringAngleDeg = -6.0,
            experimental = false,
            streamType = CameraStreamType.ROAD,
            theme = PathColorTheme.AUTOSPEED,
            hudLayout = HudLayout.FULL,
            leadIndicatorStyle = LeadIndicatorStyle.CHEVRON,
            plannedSpeedKph = null,
            vTargetKph = null,
            planSource = "e2e",
            personality = DrivingPersonality.STANDARD,
            aEgo = 0.65,
            actuatorsAccel = 0.65,
            dmAwareness = 0.92,
            dmDistracted = false,
            leftBlinker = false,
            leftBlindspot = false,
            rightBlindspot = false,
            laneChangeState = 0,
            laneChangeDir = 0,
            alertText1 = "",
            alertText2 = "",
            alertSize = OpenpilotUiState.ALERT_SIZE_NONE,
            alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL,
            tempC = 54.0,
            roadName = "I-280 North",
            speedLimitMs = 29.0576, // 65 mph
            torqueOutput = -0.24,
            bearingDeg = 318.0, // NW
        )

        val autospeedSnap = buildHighwaySnapshot(
            speedMs = 27.27, // ~61 mph
            cruiseKph = 112.654, // MAX 70 mph
            leadDist = 24.0,
            leadRadar = false,
            curve = -0.0021,
            steeringAngleDeg = -14.0,
            experimental = false,
            streamType = CameraStreamType.WIDE_ROAD,
            theme = PathColorTheme.AUTOSPEED,
            hudLayout = HudLayout.FULL,
            leadIndicatorStyle = LeadIndicatorStyle.CHEVRON,
            plannedSpeedKph = 86.904, // AUTO 54 mph
            vTargetKph = null,
            planSource = "e2e",
            personality = DrivingPersonality.STANDARD,
            aEgo = -1.35,
            actuatorsAccel = -1.35,
            dmAwareness = 0.42,
            dmDistracted = true,
            leftBlinker = true,
            leftBlindspot = true,
            rightBlindspot = false,
            laneChangeState = 1,
            laneChangeDir = 1,
            alertText1 = "Autospeed: Slowing for Curve",
            alertText2 = "Set speed is a maximum — target 54 mph",
            alertSize = OpenpilotUiState.ALERT_SIZE_MID,
            alertStatus = OpenpilotUiState.ALERT_STATUS_USER_PROMPT,
            tempC = 56.0,
            roadName = "I-280 North",
            speedLimitMs = 24.5872, // 55 mph
            speedLimitAheadValid = true,
            speedLimitAheadMs = 20.1168, // 45 mph ahead
            speedLimitAheadDistM = 180.0,
            navPrimary = "US-101 South",
            navSecondary = "Exit 14B · San Jose",
            navType = "off ramp",
            navModifier = "right",
            navDistanceM = 240.0,
            torqueOutput = 0.42,
            bearingDeg = 318.0,
        )

        val detailedSnap = buildHighwaySnapshot(
            speedMs = 30.40, // ~68 mph
            cruiseKph = 112.654, // MAX 70 mph
            leadDist = 28.0,
            leadRadar = true,
            curve = -0.0014,
            steeringAngleDeg = -10.5,
            experimental = false,
            streamType = CameraStreamType.ROAD,
            theme = PathColorTheme.SUNNY_CYAN,
            hudLayout = HudLayout.DETAILED,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            plannedSpeedKph = null,
            vTargetKph = 104.607,
            planSource = "turnSpeedControl",
            personality = DrivingPersonality.AGGRESSIVE,
            aEgo = 0.95,
            actuatorsAccel = 0.90,
            dmAwareness = 0.96,
            dmDistracted = false,
            leftBlinker = false,
            leftBlindspot = false,
            rightBlindspot = false,
            laneChangeState = 0,
            laneChangeDir = 0,
            alertText1 = "",
            alertText2 = "",
            alertSize = OpenpilotUiState.ALERT_SIZE_NONE,
            alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL,
            tempC = 58.0,
            roadName = "US-101 Express",
            speedLimitMs = 29.0576, // 65 mph
            torqueOutput = -0.35,
            laneGuardActive = true,
            navPrimary = "CA-85 South",
            navSecondary = "Cupertino / Saratoga",
            navType = "fork",
            navModifier = "left",
            navDistanceM = 320.0,
            bearingDeg = 285.0, // W
            liveTrip = ai.comma.auto.model.LiveTripMetrics(
                active = true,
                distanceMeters = 29_612.0, // 18.4 mi
                durationSec = 1320,
                engagedSec = 1214, // 92%
                maxSpeedMs = 31.3,
                peakLatG = 0.28,
                peakLongG = 0.22,
                disengagements = 0,
                bookmarks = 2,
            ),
            hudToastText = "★ BOOKMARKED · 68 mph",
            hudToastColor = 0xFFFFD54F.toInt(),
        )

        val nightLeadSnap = buildHighwaySnapshot(
            speedMs = 0.0,
            cruiseKph = 56.327, // 35 mph
            leadDist = 9.5,
            leadVRel = 3.2,
            leadRadar = true,
            curve = 0.0,
            steeringAngleDeg = 0.5,
            experimental = false,
            streamType = CameraStreamType.WIDE_ROAD,
            theme = PathColorTheme.STOCK_GREEN,
            hudLayout = HudLayout.FULL,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            plannedSpeedKph = null,
            vTargetKph = null,
            planSource = "e2e",
            personality = DrivingPersonality.RELAXED,
            aEgo = 0.0,
            actuatorsAccel = 0.0,
            dmAwareness = 0.98,
            dmDistracted = false,
            leftBlinker = false,
            leftBlindspot = false,
            rightBlindspot = false,
            laneChangeState = 0,
            laneChangeDir = 0,
            alertText1 = "",
            alertText2 = "",
            alertSize = OpenpilotUiState.ALERT_SIZE_NONE,
            alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL,
            tempC = 48.0,
            roadName = "University Ave",
            speedLimitMs = 15.6464, // 35 mph
            torqueOutput = 0.02,
            bearingDeg = 90.0, // E
            nightMode = NightMode.ALWAYS,
            standstill = true,
            leadDeparting = true,
            recording = true,
            recordingSec = 258,
            hudToastText = "★ BOOKMARKED · 0 mph",
            hudToastColor = 0xFFFFD54F.toInt(),
        )

        val liveFile = File(outDir, "head-unit-live-hud.png")
        val liveRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, liveSnap)
        val liveHeadUnit = renderHeadUnitScreenshot(renderer, liveSnap, liveRoadFrame, "Cam: Auto")
        savePng(liveHeadUnit, liveFile)

        val autospeedFile = File(outDir, "head-unit-autospeed-alert.png")
        val autospeedRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, autospeedSnap)
        val autospeedHeadUnit = renderHeadUnitScreenshot(renderer, autospeedSnap, autospeedRoadFrame, "Cam: Wide")
        savePng(autospeedHeadUnit, autospeedFile)

        val detailedFile = File(outDir, "head-unit-detailed-hud.png")
        val detailedRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, detailedSnap)
        val detailedHeadUnit = renderHeadUnitScreenshot(renderer, detailedSnap, detailedRoadFrame, "Cam: Auto")
        savePng(detailedHeadUnit, detailedFile)

        val coolwalkFile = File(outDir, "head-unit-coolwalk-spotify.png")
        val coolwalkHeadUnit = renderCoolwalkSplitScreenshot(renderer, liveSnap, liveRoadFrame)
        savePng(coolwalkHeadUnit, coolwalkFile)

        val nightLeadFile = File(outDir, "head-unit-lead-departure-night.png")
        val nightRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, nightLeadSnap, isNight = true)
        val nightHeadUnit = renderHeadUnitScreenshot(renderer, nightLeadSnap, nightRoadFrame, "Cam: Wide", systemNightMode = true)
        savePng(nightHeadUnit, nightLeadFile)

        val detailsSnap = buildDetailsDashboardSnapshot(detailedSnap)
        val detailsFile = File(outDir, "phone-details-dashboard.png")
        val detailsBmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        DetailsDashboardView(RuntimeEnvironment.getApplication()).renderSnapshot(
            Canvas(detailsBmp),
            1280f,
            720f,
            detailsSnap,
            detailedRoadFrame,
        )
        savePng(detailsBmp, detailsFile)

        val phoneFile = File(outDir, "phone-companion-app.png")
        val phoneBmp = renderPhoneCompanionScreenshot(renderer, liveSnap, liveRoadFrame)
        savePng(phoneBmp, phoneFile)

        val analyticsFile = File(outDir, "phone-trip-analytics.png")
        val analyticsBmp = renderPhoneTripAnalyticsScreenshot()
        savePng(analyticsBmp, analyticsFile)

        val sunnypilotSnap = detailedSnap.copy(
            sunnypilotDetected = true,
            madsEnabled = true,
            madsActive = true,
            madsState = "enabled",
            madsAvailable = true,
            enabled = true,
            longActive = true,
            latActive = true,
            roadName = "I-280 / CA-84 Woodside",
            pathTheme = PathColorTheme.SUNNY_CYAN,
            hudLayout = HudLayout.DETAILED,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            leadOne = LeadVehicleData(status = true, dRel = 20.5, vRel = -4.9, yRel = 0.0, radar = true),
            vEgo = 26.8,
            longitudinalPlanSource = "sccVision",
            vTargetKph = 90.12,
            scc = SunnypilotSccState(
                visionEnabled = true,
                visionActive = true,
                visionState = "active",
                visionTargetKph = 90.12,
                visionCurrentLatAccel = 1.1,
                visionMaxPredLatAccel = 1.9,
                mapEnabled = true,
            ),
            icbm = SunnypilotIcbmState(
                available = true,
                state = "holding",
                sendButton = "decrease",
                vTargetKph = 90.12,
            ),
            blendful = SunnypilotBlendfulState(
                seen = true,
                trust = 0.89,
                leftProb = 0.94,
                rightProb = 0.91,
                laneWidth = 3.6,
                goingAround = false,
                leftEdgeBlock = false,
                rightEdgeBlock = false,
            ),
            spModel = SunnypilotModelInfo(
                activeName = "Duck Amigo",
                internalName = "duck_amigo_20hz",
                runner = "tinygrad",
                is20hz = true,
                nnlcModelName = "toyota_rav4_nnlc",
            ),
            comfortScore = 94,
            comfortLabel = "SMOOTH",
            laneLineStds = doubleArrayOf(0.42, 0.12, 0.14, 0.45),
            liveTrip = detailedSnap.liveTrip.copy(
                madsLatSec = 310L,
                comfortScore = 94,
                drivingModel = "Duck Amigo",
            ),
        )

        val sunnypilotFile = File(outDir, "head-unit-sunnypilot-hud.png")
        val sunnypilotRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, sunnypilotSnap)
        val sunnypilotHeadUnit = renderHeadUnitScreenshot(renderer, sunnypilotSnap, sunnypilotRoadFrame, "Cam: Auto")
        savePng(sunnypilotHeadUnit, sunnypilotFile)

        val browserFile = File(outDir, "browser-view-cockpit.png")
        val browserBmp = renderBrowserViewCockpitScreenshot(renderer, sunnypilotSnap, sunnypilotRoadFrame)
        savePng(browserBmp, browserFile)

        liveRoadFrame.recycle()
        autospeedRoadFrame.recycle()
        detailedRoadFrame.recycle()
        nightRoadFrame.recycle()
        sunnypilotRoadFrame.recycle()
        liveHeadUnit.recycle()
        autospeedHeadUnit.recycle()
        detailedHeadUnit.recycle()
        coolwalkHeadUnit.recycle()
        nightHeadUnit.recycle()
        sunnypilotHeadUnit.recycle()
        detailsBmp.recycle()
        phoneBmp.recycle()
        analyticsBmp.recycle()
        browserBmp.recycle()

        assertTrue(liveFile.exists() && liveFile.length() > 10_000L)
        assertTrue(autospeedFile.exists() && autospeedFile.length() > 10_000L)
        assertTrue(detailedFile.exists() && detailedFile.length() > 10_000L)
        assertTrue(coolwalkFile.exists() && coolwalkFile.length() > 10_000L)
        assertTrue(nightLeadFile.exists() && nightLeadFile.length() > 10_000L)
        assertTrue(detailsFile.exists() && detailsFile.length() > 10_000L)
        assertTrue(phoneFile.exists() && phoneFile.length() > 10_000L)
        assertTrue(analyticsFile.exists() && analyticsFile.length() > 10_000L)
        assertTrue(browserFile.exists() && browserFile.length() > 10_000L)
    }

    private fun buildDetailsDashboardSnapshot(base: OpenpilotUiSnapshot): OpenpilotUiSnapshot {
        val state = OpenpilotUiState()
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.applyLinkStats(WebRtcLinkStats(rttMs = 12, videoBitrateKbps = 4200, packetsLost = 0L, jitterMs = 2))
        state.setPreferences(
            isMetric = false,
            cameraMode = base.cameraMode,
            pathTheme = base.pathTheme,
            hudLayout = HudLayout.DETAILED,
            nightMode = NightMode.OFF,
            generation = base.generation,
            videoScaleMode = base.videoScaleMode,
            speedLimitStyle = base.speedLimitStyle,
            leadIndicatorStyle = base.leadIndicatorStyle,
            clockMode = base.clockMode,
            hudSections = base.hudSections,
        )
        state.setStreamType(base.streamType)
        state.applyDeviceState(
            deviceType = base.deviceType,
            maxTempC = base.maxTempC,
            thermalStatus = "green",
            networkType = "wifi",
            memoryUsagePercent = base.memoryUsagePercent,
            cpuTempC = base.cpuTempC,
            freeSpacePercent = base.freeSpacePercent,
            networkStrength = base.networkStrength,
            powerDrawW = base.powerDrawW,
        )
        state.applyRoadCameraState(base.sensor)
        state.applyLiveCalibration(base.rpyCalib, base.wideFromDeviceEuler, base.calStatus, base.calibHeight, base.calPerc)
        state.applyRadarState(base.leadOne, base.leadTwo)
        state.applyCarOutput(base.torqueOutput, base.torqueOutput)
        state.applyCarControlSP(base.laneGuard)
        state.applyLongitudinalPlanSP(
            vTargetKph = base.vTargetKph,
            source = base.longitudinalPlanSource,
            speedLimitMs = base.speedLimitMs,
            speedLimitLastMs = base.speedLimitLastMs,
            speedLimitValid = base.speedLimitValid,
            speedLimitLastValid = base.speedLimitLastValid,
            speedLimitFinalLastMs = base.speedLimitFinalLastMs,
            speedLimitSource = base.speedLimitSource,
            speedLimitAssistState = base.speedLimitAssistState,
        )
        state.applyLiveMapDataSP(
            speedLimitAheadValid = base.speedLimitAheadValid,
            speedLimitAheadMs = base.speedLimitAheadMs,
            speedLimitAheadDistanceM = base.speedLimitAheadDistanceM,
            roadName = base.roadName,
        )
        state.applyGps(
            hasFix = true,
            latitude = 37.4419,
            longitude = -122.1430,
            speedMs = base.vEgo,
            bearingDeg = base.gpsBearingDeg,
        )
        state.updateLiveTrip(base.liveTrip)
        state.applyDriverMonitoring(
            faceDetected = true,
            isDistracted = false,
            awareness = base.dmAwareness,
            isActiveMode = true,
            headPitchRad = -0.02,
            headYawRad = 0.04,
            dmPolicy = "vision",
        )
        state.applySelfdriveState(true, false, "", "", 0, 0, "enabled", base.personality)
        for (i in 0 until 120) {
            val t = i / 12.0
            val curvWant = -0.0014 + 0.0009 * sin(t)
            val curvGot = -0.0013 + 0.00085 * sin(t - 0.25)
            val accelCmd = 0.25 + 0.65 * cos(t * 0.7)
            val accelAct = 0.20 + 0.60 * cos(t * 0.7 - 0.2)
            state.applyCarState(
                vEgo = base.vEgo,
                vEgoCluster = base.vEgoCluster,
                vCruiseCluster = base.vCruiseCluster,
                steeringAngleDeg = -10.5 + 4.0 * sin(t),
                aEgo = accelAct,
                steeringRateDeg = 6.2 * cos(t),
                steeringTorque = -1.4 * sin(t),
                gearShifter = "drive",
                cruiseEnabled = true,
            )
            state.applyControlsState(base.vCruiseCluster, curvGot, curvWant, "torqueState", false)
            state.applyCarControl(longActive = true, latActive = true, actuatorsAccel = accelCmd, targetSteeringAngleDeg = -11.7 + 4.0 * sin(t))
            state.applyModelV2(
                pathX = base.pathX,
                pathY = base.pathY,
                pathZ = base.pathZ,
                laneLineX = base.laneLineX,
                laneLineY = base.laneLineY,
                laneLineZ = base.laneLineZ,
                laneLineProbs = base.laneLineProbs,
                roadEdgeX = base.roadEdgeX,
                roadEdgeY = base.roadEdgeY,
                roadEdgeZ = base.roadEdgeZ,
                roadEdgeStds = base.roadEdgeStds,
                accelerationX = base.accelerationX,
                brakeDisengageProb = 0.04,
                steerOverrideProb = 0.03,
            )
        }
        state.updateFps(telemetryFps = 20, videoFps = 30)
        return state.snapshot()
    }

    private fun resolveScreenshotsDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val repoRoot = if (cwd.name == "app") cwd.parentFile else cwd
        return File(repoRoot, "docs/screenshots").apply { mkdirs() }
    }

    private fun savePng(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun buildHighwaySnapshot(
        speedMs: Double,
        cruiseKph: Double,
        leadDist: Double,
        leadRadar: Boolean,
        curve: Double,
        steeringAngleDeg: Double,
        experimental: Boolean,
        streamType: CameraStreamType,
        theme: PathColorTheme,
        hudLayout: HudLayout,
        leadIndicatorStyle: LeadIndicatorStyle,
        plannedSpeedKph: Double?,
        vTargetKph: Double?,
        planSource: String,
        personality: DrivingPersonality,
        aEgo: Double,
        actuatorsAccel: Double,
        dmAwareness: Double,
        dmDistracted: Boolean,
        leftBlinker: Boolean,
        leftBlindspot: Boolean = false,
        rightBlindspot: Boolean = false,
        laneChangeState: Int,
        laneChangeDir: Int,
        alertText1: String,
        alertText2: String,
        alertSize: Int,
        alertStatus: Int,
        tempC: Double,
        roadName: String = "",
        speedLimitMs: Double = 0.0,
        speedLimitAheadValid: Boolean = false,
        speedLimitAheadMs: Double = 0.0,
        speedLimitAheadDistM: Double = 0.0,
        navPrimary: String = "",
        navSecondary: String = "",
        navType: String = "",
        navModifier: String = "",
        navDistanceM: Double = 0.0,
        torqueOutput: Double = 0.0,
        laneGuardActive: Boolean = false,
        bearingDeg: Double? = null,
        nightMode: NightMode = NightMode.OFF,
        standstill: Boolean = false,
        leadVRel: Double = -0.8,
        leadDeparting: Boolean = false,
        recording: Boolean = false,
        recordingSec: Int = 0,
        liveTrip: ai.comma.auto.model.LiveTripMetrics = ai.comma.auto.model.LiveTripMetrics(),
        hudToastText: String = "",
        hudToastColor: Int = 0xFF00E5FF.toInt(),
    ): OpenpilotUiSnapshot {
        val state = OpenpilotUiState()
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.setPreferences(
            isMetric = false,
            cameraMode = CameraMode.AUTO,
            pathTheme = theme,
            hudLayout = hudLayout,
            nightMode = nightMode,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
            videoScaleMode = VideoScaleMode.FILL_SCREEN,
            speedLimitStyle = SpeedLimitStyle.MUTCD_US,
            leadIndicatorStyle = leadIndicatorStyle,
            clockMode = ClockMode.HOUR_12,
            hudSections = HudSectionVisibility(),
        )
        state.setStreamType(streamType)
        state.applyDeviceState(
            deviceType = "mici",
            maxTempC = tempC,
            thermalStatus = "green",
            networkType = "wifi",
            memoryUsagePercent = 44,
            cpuTempC = tempC + 4.0,
            freeSpacePercent = 64.0,
            networkStrength = "good",
            powerDrawW = 5.2,
        )
        state.applyRoadCameraState("ox03c10")
        state.applyLiveCalibration(
            rpyCalib = doubleArrayOf(0.0, 0.015, 0.0),
            wideFromDeviceEuler = doubleArrayOf(0.0, 0.0, 0.0),
            calStatus = "calibrated",
            calibHeight = doubleArrayOf(1.22),
            calPerc = 100,
        )
        if (bearingDeg != null) {
            state.applyGps(
                hasFix = true,
                latitude = 37.4419,
                longitude = -122.1430,
                speedMs = maxOf(speedMs, 3.0),
                bearingDeg = bearingDeg,
            )
        }
        // Populate 16 samples of realistic G-force history for the friction circle
        for (k in 0 until 16) {
            val frac = k / 15.0
            val sampleCurve = curve * frac
            val sampleAccel = aEgo * frac
            state.applyCarState(
                vEgo = speedMs,
                vEgoCluster = speedMs,
                vCruiseCluster = cruiseKph,
                steeringAngleDeg = steeringAngleDeg,
                leftBlinker = leftBlinker,
                rightBlinker = false,
                leftBlindspot = leftBlindspot,
                rightBlindspot = rightBlindspot,
                aEgo = sampleAccel,
                standstill = standstill,
                steeringTorque = torqueOutput * 4.0,
                gearShifter = "drive",
                cruiseEnabled = true,
            )
            state.applyControlsState(
                vCruiseDeprecated = cruiseKph,
                curvature = sampleCurve * 2.0,
                desiredCurvature = sampleCurve * 2.1,
                lateralControlKind = "torqueState",
                lateralSaturated = false,
            )
        }
        state.applyCarControl(
            longActive = true,
            latActive = true,
            actuatorsAccel = actuatorsAccel,
            targetSteeringAngleDeg = steeringAngleDeg - 1.2,
        )
        state.applyCarOutput(torque = torqueOutput, torqueOutputCan = torqueOutput)
        if (laneGuardActive) {
            state.applyCarControlSP(
                LaneGuardData(
                    seen = true,
                    enabled = true,
                    active = true,
                    curvature = 0.00025,
                    source = "model",
                    leftLineGuarded = true,
                ),
            )
        }
        state.applyLongitudinalPlanSP(
            vTargetKph = vTargetKph,
            source = planSource,
            speedLimitMs = speedLimitMs,
            speedLimitLastMs = speedLimitMs,
            speedLimitValid = speedLimitMs > 0.0,
            speedLimitLastValid = speedLimitMs > 0.0,
            speedLimitFinalLastMs = speedLimitMs,
            speedLimitSource = if (speedLimitMs > 0.0) "mapd" else "none",
            speedLimitAssistState = if (speedLimitMs > 0.0) "active" else "disabled",
        )
        state.applyLiveMapDataSP(
            speedLimitAheadValid = speedLimitAheadValid,
            speedLimitAheadMs = speedLimitAheadMs,
            speedLimitAheadDistanceM = speedLimitAheadDistM,
            roadName = roadName,
        )
        state.applyLongitudinalPlan(
            allowThrottle = aEgo >= -0.2,
            shouldStop = standstill,
            aTarget = aEgo,
            fcw = false,
            plannedSpeedKph = plannedSpeedKph,
            source = planSource,
            personality = personality,
        )
        if (navPrimary.isNotEmpty()) {
            state.applyNavInstruction(
                valid = true,
                primary = navPrimary,
                secondary = navSecondary,
                maneuverType = navType,
                maneuverModifier = navModifier,
                maneuverDistanceM = navDistanceM,
                distanceRemainingM = 6_400.0,
                timeRemainingS = 310.0,
                lanes = listOf(
                    NavLaneData(active = false, directions = listOf("straight")),
                    NavLaneData(active = true, directions = listOf(navModifier.ifEmpty { "right" })),
                ),
            )
        }
        state.applyDriverMonitoring(
            faceDetected = true,
            isDistracted = dmDistracted,
            awareness = dmAwareness,
            isActiveMode = true,
            sleepWarning = false,
            headPitchRad = -0.02,
            headYawRad = if (dmDistracted) 0.4 else 0.04,
            dmPolicy = "vision",
        )
        state.applyModelMeta(laneChangeState = laneChangeState, direction = laneChangeDir)
        state.applySelfdriveState(
            enabled = true,
            experimentalMode = experimental,
            alertText1 = alertText1,
            alertText2 = alertText2,
            alertSize = alertSize,
            alertStatus = alertStatus,
            openpilotState = "enabled",
            personality = personality,
        )

        val n = 33
        val pathX = DoubleArray(n)
        val pathY = DoubleArray(n)
        val pathZ = DoubleArray(n)
        val accelX = DoubleArray(n)
        val laneX = Array(4) { DoubleArray(n) }
        val laneY = Array(4) { DoubleArray(n) }
        val laneZ = Array(4) { DoubleArray(n) }
        val edgeX = Array(2) { DoubleArray(n) }
        val edgeY = Array(2) { DoubleArray(n) }
        val edgeZ = Array(2) { DoubleArray(n) }

        val lateralOffsets = doubleArrayOf(-5.2, -1.85, 1.85, 5.2)
        val edgeOffsets = doubleArrayOf(-6.4, 6.4)

        for (i in 0 until n) {
            val frac = i / (n - 1.0)
            val x = 100.0 * frac * frac
            val latCurve = curve * x * x
            pathX[i] = x
            pathY[i] = latCurve
            pathZ[i] = 0.0
            accelX[i] = if (aEgo < 0.0) aEgo * sin(frac * PI) else aEgo
            val laneSway = latCurve * 0.94
            for (l in 0 until 4) {
                laneX[l][i] = x
                laneY[l][i] = laneSway + lateralOffsets[l]
                laneZ[l][i] = CameraProjector.HEIGHT_INIT
            }
            for (e in 0 until 2) {
                edgeX[e][i] = x
                edgeY[e][i] = laneSway + edgeOffsets[e]
                edgeZ[e][i] = CameraProjector.HEIGHT_INIT
            }
        }

        val leadIdx = CameraProjector.getPathLengthIdx(pathX, leadDist)
        val leadY = -pathY[leadIdx]
        state.applyRadarState(
            leadOne = LeadVehicleData(status = true, dRel = leadDist, vRel = leadVRel, yRel = leadY, radar = leadRadar),
            leadTwo = null,
        )
        state.setLeadDeparting(leadDeparting)
        if (recording) state.setRecordingState(true, recordingSec)
        if (liveTrip.active) state.updateLiveTrip(liveTrip)
        if (hudToastText.isNotEmpty()) {
            state.showHudToast(
                text = hudToastText,
                accentColor = hudToastColor,
                durationMs = 60_000L,
            )
        }
        state.updateFps(telemetryFps = 20, videoFps = 30)
        state.applyModelV2(
            pathX = pathX,
            pathY = pathY,
            pathZ = pathZ,
            laneLineX = laneX,
            laneLineY = laneY,
            laneLineZ = laneZ,
            laneLineProbs = doubleArrayOf(0.45, 0.95, 0.96, 0.42),
            roadEdgeX = edgeX,
            roadEdgeY = edgeY,
            roadEdgeZ = edgeZ,
            roadEdgeStds = doubleArrayOf(0.14, 0.16),
            accelerationX = accelX,
            brakeDisengageProb = 0.04,
            steerOverrideProb = 0.03,
        )
        state.applyLinkStats(WebRtcLinkStats(rttMs = 12, videoBitrateKbps = 4200, packetsLost = 0L, jitterMs = 2))
        state.addConnectionStatus("[08:15:02] Found comma 4 (192.168.43.1) via mDNS")
        state.addConnectionStatus("[08:15:03] Signaling http://192.168.43.1:5001/stream...")
        state.addConnectionStatus("[08:15:03] PeerConnection: CONNECTED (H.264 + DataChannel)")
        return state.snapshot()
    }

    private fun createSyntheticRoadCameraBitmap(
        w: Int,
        h: Int,
        snapshot: OpenpilotUiSnapshot,
        isNight: Boolean = false,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val horizonY = h * 0.44f

        paint.shader = LinearGradient(
            0f, 0f, 0f, horizonY,
            if (isNight) {
                intArrayOf(0xFF020409.toInt(), 0xFF091221.toInt(), 0xFF142138.toInt())
            } else {
                intArrayOf(0xFF0A1424.toInt(), 0xFF1D3554.toInt(), 0xFF395678.toInt())
            },
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), horizonY + 1f, paint)
        paint.shader = null

        val ridge = Path().apply {
            moveTo(0f, horizonY)
            lineTo(w * 0.16f, horizonY - 34f)
            lineTo(w * 0.34f, horizonY - 12f)
            lineTo(w * 0.56f, horizonY - 42f)
            lineTo(w * 0.78f, horizonY - 18f)
            lineTo(w.toFloat(), horizonY - 28f)
            lineTo(w.toFloat(), horizonY)
            close()
        }
        paint.color = if (isNight) 0xFF070C15.toInt() else 0xFF132033.toInt()
        canvas.drawPath(ridge, paint)

        paint.shader = LinearGradient(
            0f, horizonY, 0f, h.toFloat(),
            if (isNight) {
                intArrayOf(0xFF12161E.toInt(), 0xFF0C0E14.toInt(), 0xFF07080C.toInt())
            } else {
                intArrayOf(0xFF282E38.toInt(), 0xFF1A1E26.toInt(), 0xFF111318.toInt())
            },
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, horizonY, w.toFloat(), h.toFloat(), paint)
        paint.shader = null

        if (isNight) {
            // Subtle streetlamp reflections on wet night asphalt
            paint.color = 0x33FFD180
            canvas.drawCircle(w * 0.22f, horizonY - 18f, 12f, paint)
            canvas.drawCircle(w * 0.76f, horizonY - 22f, 14f, paint)
            paint.color = 0x220DF87A
            canvas.drawCircle(w * 0.38f, horizonY - 36f, 18f, paint)
        }

        val transform = CameraProjector.calcFrameMatrix(w.toFloat(), h.toFloat(), snapshot)
        val clip = RectF(-500f, -500f, w + 500f, h + 500f)
        val pathX = snapshot.pathX
        val lead = snapshot.leadOne
        if (lead != null && lead.status) {
            val idx = CameraProjector.getPathLengthIdx(pathX, lead.dRel)
            val pt = CameraProjector.mapToScreen(
                transform,
                clip,
                lead.dRel,
                -lead.yRel,
                snapshot.pathZ[idx] + CameraProjector.HEIGHT_INIT,
            )
            if (pt != null) {
                val carW = (3600f / lead.dRel.toFloat()).coerceIn(60f, 240f)
                val carH = carW * 0.62f
                val body = RectF(pt.x - carW / 2f, pt.y - carH * 0.78f, pt.x + carW / 2f, pt.y + carH * 0.22f)
                paint.color = if (isNight) 0xFF1A202B.toInt() else 0xFF2E3848.toInt()
                canvas.drawRoundRect(body, 14f, 14f, paint)

                val glass = RectF(
                    body.left + carW * 0.14f,
                    body.top + carH * 0.10f,
                    body.right - carW * 0.14f,
                    body.top + carH * 0.44f,
                )
                paint.color = if (isNight) 0xFF0B0F17.toInt() else 0xFF141B26.toInt()
                canvas.drawRoundRect(glass, 8f, 8f, paint)

                paint.color = if (isNight) 0xFFFF453A.toInt() else 0xDDFF3B30.toInt()
                canvas.drawRoundRect(
                    RectF(body.left + carW * 0.08f, body.top + carH * 0.54f, body.left + carW * 0.24f, body.top + carH * 0.68f),
                    4f, 4f, paint,
                )
                canvas.drawRoundRect(
                    RectF(body.right - carW * 0.24f, body.top + carH * 0.54f, body.right - carW * 0.08f, body.top + carH * 0.68f),
                    4f, 4f, paint,
                )
            }
        }
        return bmp
    }

    private fun renderHeadUnitScreenshot(
        renderer: OpenpilotCanvasRenderer,
        snapshot: OpenpilotUiSnapshot,
        roadFrame: Bitmap,
        cameraActionLabel: String,
        systemNightMode: Boolean = false,
    ): Bitmap {
        val w = 1280
        val h = 720
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val railW = 92
        val visibleArea = Rect(railW, 74, w, h)

        canvas.save()
        canvas.translate(railW.toFloat(), 0f)
        val surfaceVisible = Rect(0, 74, w - railW, h)
        val surfaceStable = Rect(0, 74, w - railW - 88, h)
        renderer.render(
            canvas = canvas,
            width = w - railW,
            height = h,
            visibleArea = surfaceVisible,
            snapshot = snapshot,
            videoBitmap = roadFrame,
            showTelemetryBadges = true,
            stableArea = surfaceStable,
            systemNightMode = systemNightMode,
        )
        canvas.restore()

        drawAaDockRail(canvas, paint, railW, h, "5G · WI-FI")

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 18f
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = 0x44FFFFFF
        }

        // Top NavigationTemplate ActionStrip (3 titled actions + 4th icon-only Bookmark star)
        val pills = listOf(cameraActionLabel, if (snapshot.legacyExperimental) "Live" else "Demo", "Setup")
        var px = visibleArea.left + 20f
        val py = 16f
        for (label in pills) {
            val pw = textPaint.measureText(label) + 40f
            val rect = RectF(px, py, px + pw, py + 44f)
            paint.color = 0xDC141923.toInt()
            canvas.drawRoundRect(rect, 22f, 22f, paint)
            canvas.drawRoundRect(rect, 22f, 22f, strokePaint)
            textPaint.color = Color.WHITE
            canvas.drawText(label, rect.centerX(), rect.centerY() + 6f, textPaint)
            px += pw + 12f
        }
        // 4th ActionStrip item: icon-only ★ Bookmark button
        val starRect = RectF(px, py, px + 48f, py + 44f)
        paint.color = 0xDC141923.toInt()
        canvas.drawRoundRect(starRect, 22f, 22f, paint)
        canvas.drawRoundRect(starRect, 22f, 22f, strokePaint)
        textPaint.color = 0xFFFFD54F.toInt()
        textPaint.textSize = 20f
        canvas.drawText("★", starRect.centerX(), starRect.centerY() + 7f, textPaint)

        // 4-action MapActionStrip (Theme, Layout, Record, Reconnect)
        val bx = w - 72f
        val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0xFFFFD54F.toInt()
        }
        for ((idx, by) in listOf(h - 258f, h - 196f, h - 134f, h - 72f).withIndex()) {
            val rect = RectF(bx, by, bx + 48f, by + 48f)
            paint.color = 0xDC141923.toInt()
            canvas.drawRoundRect(rect, 24f, 24f, paint)
            canvas.drawRoundRect(rect, 24f, 24f, strokePaint)
            when (idx) {
                0 -> {
                    textPaint.color = 0xFF00E5FF.toInt()
                    textPaint.textSize = 20f
                    canvas.drawText("◈", rect.centerX(), rect.centerY() + 7f, textPaint)
                }
                1 -> {
                    val cx = rect.centerX()
                    val cy = rect.centerY()
                    val gap = 2.5f
                    val cell = 6.5f
                    canvas.drawRoundRect(RectF(cx - gap - cell, cy - gap - cell, cx - gap, cy - gap), 1.5f, 1.5f, iconFill)
                    canvas.drawRoundRect(RectF(cx + gap, cy - gap - cell, cx + gap + cell, cy - gap), 1.5f, 1.5f, iconFill)
                    canvas.drawRoundRect(RectF(cx - gap - cell, cy + gap, cx - gap, cy + gap + cell), 1.5f, 1.5f, iconFill)
                    canvas.drawRoundRect(RectF(cx + gap, cy + gap, cx + gap + cell, cy + gap + cell), 1.5f, 1.5f, iconFill)
                }
                2 -> {
                    paint.color = 0xFFFF5252.toInt()
                    canvas.drawCircle(rect.centerX(), rect.centerY(), 8f, paint)
                    canvas.drawCircle(rect.centerX(), rect.centerY(), 12.5f, strokePaint)
                }
                else -> {
                    textPaint.color = 0xFF80D8A6.toInt()
                    textPaint.textSize = 20f
                    canvas.drawText("↻", rect.centerX(), rect.centerY() + 7f, textPaint)
                }
            }
        }

        return out
    }

    /**
     * Renders an Android Auto Coolwalk split-screen mockup: CommaAuto running in the compact left tile
     * alongside Spotify on the right and a Google Maps Heads-Up Turn Notification (HUN) at the top.
     */
    private fun renderCoolwalkSplitScreenshot(
        renderer: OpenpilotCanvasRenderer,
        snapshot: OpenpilotUiSnapshot,
        roadFrame: Bitmap,
    ): Bitmap {
        val w = 1280
        val h = 720
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(0xFF070A10.toInt())

        val railW = 92
        drawAaDockRail(canvas, paint, railW, h, "WIRELESS AA")

        val pad = 16f
        val mainLeft = railW + pad
        val mainTop = pad
        val mainRight = 834f
        val mainBottom = h - pad
        val mainRect = RectF(mainLeft, mainTop, mainRight, mainBottom)
        val mainClip = Path().apply { addRoundRect(mainRect, 24f, 24f, Path.Direction.CW) }

        canvas.save()
        canvas.clipPath(mainClip)
        canvas.translate(mainRect.left, mainRect.top)
        val tileW = mainRect.width().toInt()
        val tileH = mainRect.height().toInt()
        renderer.render(
            canvas = canvas,
            width = tileW,
            height = tileH,
            visibleArea = Rect(0, 88, tileW, tileH),
            snapshot = snapshot,
            videoBitmap = roadFrame,
            showTelemetryBadges = true,
            stableArea = Rect(0, 88, tileW - 64, tileH),
            systemNightMode = false,
        )
        canvas.restore()

        val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0xFF283449.toInt()
        }
        canvas.drawRoundRect(mainRect, 24f, 24f, cardStroke)

        // Google Maps Heads-Up Turn Notification (HUN) over top of active navigation tile
        val hunRect = RectF(mainLeft + 18f, mainTop + 14f, mainRight - 18f, mainTop + 76f)
        paint.color = 0xEE0B5734.toInt()
        canvas.drawRoundRect(hunRect, 18f, 18f, paint)
        cardStroke.color = 0xFF26A669.toInt()
        canvas.drawRoundRect(hunRect, 18f, 18f, cardStroke)

        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = 20f
        }
        canvas.drawText("↱  400 ft", hunRect.left + 20f, hunRect.top + 31f, text)
        text.textSize = 14f
        text.color = 0xFFD9F7E6.toInt()
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        canvas.drawText("Google Maps · Exit 14B toward I-280 North · 11 min remaining", hunRect.left + 20f, hunRect.top + 52f, text)

        // Right Coolwalk Spotify Media Tile
        val mediaRect = RectF(mainRight + pad, mainTop, w - pad, mainBottom)
        paint.color = 0xFF141922.toInt()
        canvas.drawRoundRect(mediaRect, 24f, 24f, paint)
        cardStroke.color = 0xFF283449.toInt()
        canvas.drawRoundRect(mediaRect, 24f, 24f, cardStroke)

        paint.color = 0xFF1DB954.toInt()
        canvas.drawCircle(mediaRect.left + 38f, mediaRect.top + 38f, 14f, paint)
        text.color = 0xFFE2E8F0.toInt()
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = 17f
        canvas.drawText("Spotify", mediaRect.left + 64f, mediaRect.top + 44f, text)

        val artRect = RectF(mediaRect.left + 28f, mediaRect.top + 76f, mediaRect.right - 28f, mediaRect.top + 390f)
        paint.shader = LinearGradient(
            artRect.left, artRect.top, artRect.right, artRect.bottom,
            intArrayOf(0xFF1B3B5A.toInt(), 0xFF2A6F6B.toInt(), 0xFF0E1B2B.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(artRect, 18f, 18f, paint)
        paint.shader = null

        text.textSize = 24f
        text.color = Color.WHITE
        canvas.drawText("Midnight City", mediaRect.left + 28f, mediaRect.top + 442f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.textSize = 17f
        text.color = 0xFF9BA6B8.toInt()
        canvas.drawText("M83 · Hurry Up, We're Dreaming", mediaRect.left + 28f, mediaRect.top + 472f, text)

        val barTop = mediaRect.top + 514f
        paint.color = 0xFF2A3447.toInt()
        canvas.drawRoundRect(RectF(mediaRect.left + 28f, barTop, mediaRect.right - 28f, barTop + 6f), 3f, 3f, paint)
        paint.color = 0xFF1DB954.toInt()
        canvas.drawRoundRect(RectF(mediaRect.left + 28f, barTop, mediaRect.left + 210f, barTop + 6f), 3f, 3f, paint)

        val ctrlY = mediaRect.top + 594f
        val ctrlCx = mediaRect.centerX()

        paint.color = 0xFFE2E8F0.toInt()
        val prevX = ctrlCx - 96f
        canvas.drawRoundRect(RectF(prevX - 13f, ctrlY - 11f, prevX - 9f, ctrlY + 11f), 2f, 2f, paint)
        val prevTri = Path().apply {
            moveTo(prevX - 7f, ctrlY)
            lineTo(prevX + 11f, ctrlY - 11f)
            lineTo(prevX + 11f, ctrlY + 11f)
            close()
        }
        canvas.drawPath(prevTri, paint)

        paint.color = Color.WHITE
        canvas.drawCircle(ctrlCx, ctrlY, 32f, paint)
        paint.color = 0xFF0B0E14.toInt()
        canvas.drawRoundRect(RectF(ctrlCx - 10f, ctrlY - 12f, ctrlCx - 3f, ctrlY + 12f), 2f, 2f, paint)
        canvas.drawRoundRect(RectF(ctrlCx + 3f, ctrlY - 12f, ctrlCx + 10f, ctrlY + 12f), 2f, 2f, paint)

        paint.color = 0xFFE2E8F0.toInt()
        val nextX = ctrlCx + 96f
        val nextTri = Path().apply {
            moveTo(nextX + 7f, ctrlY)
            lineTo(nextX - 11f, ctrlY - 11f)
            lineTo(nextX - 11f, ctrlY + 11f)
            close()
        }
        canvas.drawPath(nextTri, paint)
        canvas.drawRoundRect(RectF(nextX + 9f, ctrlY - 11f, nextX + 13f, ctrlY + 11f), 2f, 2f, paint)

        return out
    }

    private fun drawAaDockRail(canvas: Canvas, paint: Paint, railW: Int, h: Int, subLabel: String) {
        paint.color = 0xFF10141D.toInt()
        canvas.drawRect(0f, 0f, railW.toFloat(), h.toFloat(), paint)
        paint.color = 0xFF283142.toInt()
        paint.strokeWidth = 2f
        canvas.drawLine(railW.toFloat(), 0f, railW.toFloat(), h.toFloat(), paint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = 0xFFE8EEF7.toInt()
            textSize = 19f
        }
        canvas.drawText("9:41", railW / 2f, 44f, textPaint)
        textPaint.color = 0xFF80D8A6.toInt()
        textPaint.textSize = 11f
        canvas.drawText(subLabel, railW / 2f, 68f, textPaint)

        paint.color = 0xFF1E293B.toInt()
        canvas.drawRoundRect(RectF(16f, 120f, 76f, 180f), 16f, 16f, paint)
        paint.color = 0xFF0DF87A.toInt()
        val logoPath = Path().apply {
            moveTo(46f, 132f)
            lineTo(64f, 166f)
            lineTo(54f, 166f)
            lineTo(46f, 148f)
            lineTo(38f, 166f)
            lineTo(28f, 166f)
            close()
        }
        canvas.drawPath(logoPath, paint)

        paint.color = 0xFF192434.toInt()
        canvas.drawRoundRect(RectF(16f, 200f, 76f, 260f), 16f, 16f, paint)
        paint.color = 0xFF1DB954.toInt()
        canvas.drawCircle(46f, 230f, 14f, paint)

        paint.color = 0xFF192434.toInt()
        canvas.drawRoundRect(RectF(16f, 280f, 76f, 340f), 16f, 16f, paint)
        paint.color = 0xFF4285F4.toInt()
        canvas.drawCircle(46f, 310f, 13f, paint)

        paint.color = 0xFF9BA6B8.toInt()
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                canvas.drawCircle(31f + c * 15f, h - 72f + r * 15f, 3.5f, paint)
            }
        }
    }

    private fun renderPhoneCompanionScreenshot(
        renderer: OpenpilotCanvasRenderer,
        snapshot: OpenpilotUiSnapshot,
        roadFrame: Bitmap,
    ): Bitmap {
        val w = 720
        val h = 1480
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)

        canvas.drawColor(0xFF0B0E14.toInt())

        // Status bar
        text.color = 0xFFCBD5E1.toInt()
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = 18f
        canvas.drawText("9:41", 32f, 36f, text)
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText("5G  Wi-Fi  94%", w - 32f, 36f, text)
        text.textAlign = Paint.Align.LEFT

        // App Header
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 32f
        canvas.drawText("CommaAuto", 32f, 88f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 18f
        canvas.drawText("openpilot Live View for Android Auto", 32f, 114f, text)

        fill.color = 0xFF1D2432.toInt()
        val livePill = RectF(w - 134f, 66f, w - 32f, 104f)
        canvas.drawRoundRect(livePill, 19f, 19f, fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFF80D8A6.toInt()
        text.textAlign = Paint.Align.CENTER
        text.textSize = 17f
        canvas.drawText("LIVE", livePill.centerX(), livePill.centerY() + 6f, text)
        text.textAlign = Paint.Align.LEFT

        // Sticky Mirror Preview Card
        drawCard(canvas, fill, stroke, 28f, 134f, w - 28f, 578f)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 16f
        canvas.drawText("Mirror Preview (800x480 Standard)", 48f, 170f, text)
        text.color = 0xFF00E5FF.toInt()
        text.textAlign = Paint.Align.RIGHT
        text.textSize = 15f
        canvas.drawText("800x480 Standard", w - 122f, 170f, text)
        text.color = 0xFF80D8A6.toInt()
        canvas.drawText("Auto", w - 48f, 170f, text)
        text.textAlign = Paint.Align.LEFT

        val previewW = w - 96
        val previewH = 368
        canvas.save()
        canvas.translate(48f, 188f)
        canvas.clipRect(0, 0, previewW, previewH)
        renderer.render(
            canvas = canvas,
            width = previewW,
            height = previewH,
            visibleArea = null,
            snapshot = snapshot,
            videoBitmap = roadFrame,
            showTelemetryBadges = true,
            systemNightMode = false,
        )
        canvas.restore()

        // Active Tab (Drive) Card 1: Live Projection & Quick Controls (with ★ Mark + Snapshot + Trip readout)
        drawCard(canvas, fill, stroke, 28f, 594f, w - 28f, 964f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 20f
        canvas.drawText("Live Projection & Quick Controls", 48f, 632f, text)

        drawActionChipsRow(canvas, fill, text, 652f, listOf("Live View", "Details", "Record"), filled = true)
        drawActionChipsRow(canvas, fill, text, 700f, listOf("Gallery", "Browser", "Navigate"), filled = false)
        drawActionChipsRow(canvas, fill, text, 748f, listOf("Home: Palo Alto", "Send Work"), filled = false)
        drawActionChipsRow(
            canvas,
            fill,
            text,
            796f,
            listOf("★ Mark", "Snapshot"),
            filled = false,
            textColors = listOf(0xFFFFD54F.toInt(), 0xFF80D8A6.toInt()),
        )

        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 14f
        canvas.drawText("Link: 192.168.43.1 · 30 fps / 20 Hz · EXCELLENT · 12ms · 4200 kbps", 48f, 864f, text)
        text.color = 0xFF80D8A6.toInt()
        canvas.drawText("Trip: 18.4 mi · 92% engaged · 0.28G peak · 2 marks", 48f, 896f, text)
        text.color = 0xFF9BA6B8.toInt()
        canvas.drawText("Preset: Highway Cruise · Chimes ON · Auto-Star Events", 48f, 928f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        // Card 2: Weekly Insights & AA Topology Summary
        drawCard(canvas, fill, stroke, 28f, 980f, w - 28f, 1156f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 19f
        canvas.drawText("This Week & Network Topology", 48f, 1016f, text)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 15.5f
        canvas.drawText("This week: 6 drives · 142.8 mi · 118 min · 84% engaged", 48f, 1050f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF80D8A6.toInt()
        text.textSize = 13.5f
        canvas.drawText("AA Topology: Wireless AA + Phone Hotspot (STA+AP on swlan0)", 48f, 1086f, text)
        text.color = 0xFF9BA6B8.toInt()
        canvas.drawText("Saved logs: 12 drive event(s) · 8 trip session(s)", 48f, 1120f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        // Card 3: Recent Connection Events
        drawCard(canvas, fill, stroke, 28f, 1172f, w - 28f, 1348f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 19f
        canvas.drawText("Recent Connection Events", 48f, 1208f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 13.5f
        canvas.drawText("[08:15:02] Found comma 4 (192.168.43.1) via mDNS", 48f, 1244f, text)
        canvas.drawText("[08:15:03] PeerConnection: CONNECTED (H.264 + DataChannel)", 48f, 1276f, text)
        canvas.drawText("[08:15:05] Auto-camera: ROAD · Event detector armed", 48f, 1308f, text)

        // Bottom Navigation Bar (4 tabs)
        fill.color = 0xFF141923.toInt()
        canvas.drawRect(0f, h - 112f, w.toFloat(), h.toFloat(), fill)
        stroke.color = 0xFF2B3548.toInt()
        canvas.drawLine(0f, h - 112f, w.toFloat(), h - 112f, stroke)

        val tabs = listOf("Drive", "Connect", "HUD", "Drives")
        val colW = w / 4f
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textAlign = Paint.Align.CENTER
        for ((idx, label) in tabs.withIndex()) {
            val cx = colW * idx + colW / 2f
            val active = idx == 0
            if (active) {
                fill.color = 0xFF1D2C3A.toInt()
                canvas.drawRoundRect(RectF(cx - 52f, h - 94f, cx + 52f, h - 46f), 24f, 24f, fill)
            }
            fill.color = if (active) 0xFF00E5FF.toInt() else 0xFF9BA6B8.toInt()
            canvas.drawCircle(cx, h - 70f, 8f, fill)
            text.color = if (active) 0xFF00E5FF.toInt() else 0xFF9BA6B8.toInt()
            text.textSize = 15f
            canvas.drawText(label, cx, h - 22f, text)
        }
        text.textAlign = Paint.Align.LEFT

        return out
    }

    private fun renderPhoneTripAnalyticsScreenshot(): Bitmap {
        val w = 720
        val h = 1480
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)

        canvas.drawColor(0xFF0B0E14.toInt())

        // Status bar
        text.color = 0xFFCBD5E1.toInt()
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = 18f
        canvas.drawText("9:41", 32f, 36f, text)
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText("5G  Wi-Fi  94%", w - 32f, 36f, text)
        text.textAlign = Paint.Align.LEFT

        // Top Bar
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 19f
        canvas.drawText("← Back", 32f, 92f, text)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 25f
        canvas.drawText("Trip Analytics & Events", 128f, 94f, text)

        fill.color = 0xFF1A2332.toInt()
        val gpxBtn = RectF(w - 252f, 64f, w - 166f, 104f)
        canvas.drawRoundRect(gpxBtn, 20f, 20f, fill)
        stroke.color = 0xFF00C8FF.toInt()
        canvas.drawRoundRect(gpxBtn, 20f, 20f, stroke)
        text.textAlign = Paint.Align.CENTER
        text.textSize = 15f
        text.color = 0xFF00E5FF.toInt()
        canvas.drawText("GPX", gpxBtn.centerX(), gpxBtn.centerY() + 5f, text)

        fill.color = 0xFF1A2332.toInt()
        val exportBtn = RectF(w - 156f, 64f, w - 28f, 104f)
        canvas.drawRoundRect(exportBtn, 20f, 20f, fill)
        stroke.color = 0xFF2B3548.toInt()
        canvas.drawRoundRect(exportBtn, 20f, 20f, stroke)
        text.textAlign = Paint.Align.CENTER
        text.textSize = 15f
        text.color = 0xFF00E5FF.toInt()
        canvas.drawText("Export CSV", exportBtn.centerX(), exportBtn.centerY() + 5f, text)
        text.textAlign = Paint.Align.LEFT

        // Build realistic sample trips & events using production DriveSummaryChartView
        val baseTime = 1_765_400_000_000L
        val sampleTrips = listOf(
            TripSessionRecord("t7", baseTime, baseTime + 1320_000, 45_705.0, 1320, 810, 32.0, 0.28, 0.21, 0, 2, 58.0, "US-101 Express", "comma 3X", "TOYOTA", 420, 94, "Duck Amigo", "sunnypilot"),
            TripSessionRecord("t6", baseTime - 86_400_000, baseTime - 85_100_000, 31_540.0, 1140, 740, 30.5, 0.24, 0.19, 1, 2, 56.0, "I-280 North", "comma 3X", "TOYOTA", 280, 91, "Duck Amigo", "sunnypilot"),
            TripSessionRecord("t5", baseTime - 172_800_000, baseTime - 171_900_000, 19_600.0, 960, 710, 26.0, 0.34, 0.25, 1, 1, 59.0, "Page Mill Rd", "comma 4", "RIVIAN", 0, 86, "Blue Diamond v2", "sunnypilot"),
            TripSessionRecord("t4", baseTime - 259_200_000, baseTime - 257_800_000, 38_900.0, 1480, 1346, 31.2, 0.21, 0.16, 0, 2, 55.0, "CA-85 South", "comma 4", "RIVIAN", 0, 89, "Blue Diamond v2", "sunnypilot"),
            TripSessionRecord("t3", baseTime - 345_600_000, baseTime - 344_800_000, 14_200.0, 780, 412, 22.0, 0.31, 0.29, 2, 1, 53.0, "University Ave", "comma 4", "RIVIAN", 0, 84, "openpilot", "openpilot"),
            TripSessionRecord("t2", baseTime - 432_000_000, baseTime - 430_600_000, 42_100.0, 1390, 1251, 31.5, 0.22, 0.17, 0, 1, 57.0, "I-280 South", "comma 4", "RIVIAN", 0, 92, "Duck Amigo", "sunnypilot"),
            TripSessionRecord("t1", baseTime - 518_400_000, baseTime - 517_200_000, 27_400.0, 1080, 896, 29.0, 0.25, 0.18, 1, 0, 54.0, "Foothill Expy", "comma 4", "RIVIAN", 0, 88, "openpilot", "openpilot"),
        )
        val sampleEvents = listOf(
            DriveEvent("e1", baseTime, DriveEventType.MANUAL_BOOKMARK, "Drive Bookmark", "68 mph · US-101 Express · ENABLED", 30.4, "US-101 Express", clipId = "c1", clipOffsetSec = 42),
            DriveEvent("e2", baseTime - 3600_000, DriveEventType.ROAD_EDGE_BLOCK, "Road Edge Block", "Blendful left shoulder guard · I-280 North", 27.3, "I-280 North", clipId = "c2", clipOffsetSec = 18),
            DriveEvent("e3", baseTime - 7200_000, DriveEventType.CLOSING_FAST, "Closing Fast", "TTC 2.4s at 48 mph · Page Mill Rd", 21.5, "Page Mill Rd"),
        )
        val insights = DriveInsightsSummary(
            weekDrives = 7,
            weekDistanceMeters = 229_814.0,
            weekDurationSec = 8150L,
            weekEngagedSec = 7009L,
            lifetimeDrives = 48,
            lifetimeDistanceMeters = 1_450_000.0,
        )

        val chartTop = 128f
        val chartH = 380f
        canvas.save()
        canvas.translate(28f, chartTop)
        DriveSummaryChartView(RuntimeEnvironment.getApplication()).renderChart(
            canvas = canvas,
            w = w - 56f,
            h = chartH,
            trips = sampleTrips,
            events = sampleEvents,
            insights = insights,
            isMetric = false,
        )
        canvas.restore()

        // Filter row
        drawActionChipsRow(
            canvas = canvas,
            fill = fill,
            text = text,
            top = 528f,
            labels = listOf("All", "Bookmarks", "Disengages", "Safety"),
            filled = false,
            textColors = listOf(0xFF00E5FF.toInt(), 0xFF9BA6B8.toInt(), 0xFF9BA6B8.toInt(), 0xFF9BA6B8.toInt()),
        )

        // Driving Model Showdown section
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 20f
        canvas.drawText("Driving Model Showdown", 32f, 602f, text)

        var my = 618f
        val showdownRows = listOf(
            Triple("Duck Amigo · sunnypilot · 3 trips", "74.2 mi · 94% assisted (63% ENG / 31% MADS) · C92 · 0.8 dis/100mi", 0xFF00E5FF.toInt()),
            Triple("Blue Diamond v2 · sunnypilot · 2 trips", "36.3 mi · 83% assisted (83% ENG / 0% MADS) · C88 · 2.8 dis/100mi", 0xFF80D8A6.toInt()),
        )
        for ((head, sub, col) in showdownRows) {
            drawCard(canvas, fill, stroke, 28f, my, w - 28f, my + 82f)
            text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            text.textSize = 15.5f
            text.color = col
            canvas.drawText(head, 48f, my + 31f, text)
            text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            text.textSize = 13f
            text.color = 0xFF9BA6B8.toInt()
            canvas.drawText(sub, 48f, my + 60f, text)
            my += 92f
        }

        // Event Timeline section
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 20f
        canvas.drawText("Event Timeline", 32f, my + 24f, text)

        var ey = my + 40f
        for (ev in sampleEvents) {
            drawCard(canvas, fill, stroke, 28f, ey, w - 28f, ey + 82f)
            text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            text.textSize = 15f
            text.color = ev.type.badgeColor
            canvas.drawText("${ev.type.label.uppercase(java.util.Locale.US)}  ·  ${ev.title}", 48f, ey + 30f, text)

            text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            text.textSize = 13.5f
            text.color = 0xFF9BA6B8.toInt()
            val clipTag = if (!ev.clipId.isNullOrEmpty()) " · Clip @${ev.clipOffsetSec}s" else ""
            canvas.drawText("${ev.detail}$clipTag", 48f, ey + 60f, text)
            ey += 92f
        }

        // Recent Trips section
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 20f
        canvas.drawText("Recent Trips", 32f, ey + 28f, text)
        var ty = ey + 44f
        for (trip in sampleTrips.take(3)) {
            drawCard(canvas, fill, stroke, 28f, ty, w - 28f, ty + 88f)
            text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            text.textSize = 15.5f
            text.color = 0xFFF4F7FB.toInt()
            val madsStr = if (trip.madsPercent > 0) " · ${trip.madsPercent}% MADS" else ""
            canvas.drawText(
                String.format(
                    java.util.Locale.US,
                    "%s · %.1f mi · %d%% eng%s",
                    trip.roadName,
                    trip.distanceMiles,
                    trip.engagementPercent,
                    madsStr,
                ),
                48f,
                ty + 32f,
                text,
            )
            text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            text.textSize = 13f
            text.color = 0xFF9BA6B8.toInt()
            canvas.drawText(
                String.format(
                    java.util.Locale.US,
                    "%d min · %.2fG · C%d · %s · %d marks · %d disengages",
                    trip.durationSec / 60L,
                    maxOf(trip.peakLatG, trip.peakLongG),
                    trip.comfortScore,
                    trip.drivingModel,
                    trip.bookmarks,
                    trip.disengagements,
                ),
                48f,
                ty + 62f,
                text,
            )
            ty += 98f
        }

        return out
    }

    private fun renderBrowserViewCockpitScreenshot(
        renderer: OpenpilotCanvasRenderer,
        snapshot: OpenpilotUiSnapshot,
        roadFrame: Bitmap,
    ): Bitmap {
        val w = 1440
        val h = 860
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)

        canvas.drawColor(0xFF0B0E14.toInt())

        // Browser Top Chrome Bar
        fill.color = 0xFF121722.toInt()
        canvas.drawRect(0f, 0f, w.toFloat(), 84f, fill)
        stroke.color = 0xFF232C3F.toInt()
        canvas.drawLine(0f, 84f, w.toFloat(), 84f, stroke)

        fill.color = 0xFF0DF87A.toInt()
        canvas.drawCircle(38f, 42f, 9f, fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 22f
        canvas.drawText("CommaAuto · Cockpit v3", 60f, 49f, text)

        // Control pills along top right of cockpit header
        val ctrlLabels = listOf("Cam", "HUD", "Sunny", "Scene", "★ Mark", "Save 20s", "GPX", "● REC")
        var px = w - 28f
        text.textAlign = Paint.Align.CENTER
        text.textSize = 14f
        for (idx in ctrlLabels.indices.reversed()) {
            val lbl = ctrlLabels[idx]
            val bw = text.measureText(lbl) + 26f
            val left = px - bw
            val btnRect = RectF(left, 22f, px, 62f)
            fill.color = if (lbl == "★ Mark") 0xFF2B2312.toInt() else 0xFF1B2333.toInt()
            canvas.drawRoundRect(btnRect, 20f, 20f, fill)
            stroke.color = when (lbl) {
                "★ Mark" -> 0xFFFFD54F.toInt()
                "Sunny", "Save 20s" -> 0xFF00C8FF.toInt()
                else -> 0xFF2E3B52.toInt()
            }
            canvas.drawRoundRect(btnRect, 20f, 20f, stroke)
            text.color = when (lbl) {
                "★ Mark" -> 0xFFFFD54F.toInt()
                "● REC" -> 0xFFFF5252.toInt()
                "GPX" -> 0xFF80D8A6.toInt()
                "Sunny", "Save 20s" -> 0xFF00E5FF.toInt()
                else -> 0xFFE2E8F0.toInt()
            }
            canvas.drawText(lbl, btnRect.centerX(), btnRect.centerY() + 5f, text)
            px = left - 8f
        }
        text.textAlign = Paint.Align.LEFT

        // Left: Live HUD Video Stream Frame (rendered with production OpenpilotCanvasRenderer)
        val streamRect = RectF(28f, 108f, 976f, 642f)
        val streamClip = Path().apply { addRoundRect(streamRect, 18f, 18f, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(streamClip)
        canvas.translate(streamRect.left, streamRect.top)
        renderer.render(
            canvas = canvas,
            width = streamRect.width().toInt(),
            height = streamRect.height().toInt(),
            visibleArea = null,
            snapshot = snapshot,
            videoBitmap = roadFrame,
            showTelemetryBadges = true,
            systemNightMode = false,
        )
        canvas.restore()
        stroke.color = 0xFF2B3548.toInt()
        canvas.drawRoundRect(streamRect, 18f, 18f, stroke)

        // Bottom Left: Recent Event Timeline Cards under MJPEG player
        drawCard(canvas, fill, stroke, 28f, 660f, 976f, 832f)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 17f
        canvas.drawText("Live Safety, Loop Clip & Model Feed (/api/events · /api/models)", 48f, 694f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.textSize = 13.5f
        text.color = 0xFF00E5FF.toInt()
        canvas.drawText("◈ LOOP CLIP  [12:16] Auto-saved 20s MP4 · Duck Amigo · C94 SMOOTH", 48f, 732f, text)
        text.color = 0xFF0DF87A.toInt()
        canvas.drawText("▲ GREEN LIGHT [12:13] Lead moving · El Camino Real · MADS Ready", 48f, 764f, text)
        text.color = 0xFFFF7043.toInt()
        canvas.drawText("! EDGE BLOCK [12:10] Blendful left shoulder guard · I-280 / CA-84", 48f, 796f, text)

        // Right Sidebar: Cockpit v3 Telemetry Panel
        drawCard(canvas, fill, stroke, 996f, 108f, w - 28f, 832f)
        var sy = 148f
        val sx = 1022f
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 14f
        canvas.drawText("SUNNYPILOT & TELEMETRY", sx, sy, text)
        sy += 24f

        val kvPairs = listOf(
            Triple("MODEL / FORK", "Duck Amigo · sunnypilot", 0xFF00E5FF.toInt()),
            Triple("MADS / ICBM", "MADS ACTIVE · Holding", 0xFF0DF87A.toInt()),
            Triple("SCC-V / BLENDFUL", "56 mph curve · 89% trust", 0xFF00E5FF.toInt()),
            Triple("RIDE COMFORT", "94/100 · SMOOTH", 0xFF80D8A6.toInt()),
            Triple("LEAD GAP / TTC", "1.1 s · TTC 4.2s", 0xFFFFD54F.toInt()),
            Triple("LINK / CPU", "EXCELLENT 12ms · 54°C", 0xFFF4F7FB.toInt()),
            Triple("SHOWDOWN", "Duck Amigo 94% ast · C94", 0xFFFFD54F.toInt()),
        )
        for ((k, v, c) in kvPairs) {
            fill.color = 0xFF0E131D.toInt()
            val rowRect = RectF(sx, sy, w - 54f, sy + 48f)
            canvas.drawRoundRect(rowRect, 12f, 12f, fill)
            text.textSize = 12f
            text.color = 0xFF9BA6B8.toInt()
            text.textAlign = Paint.Align.LEFT
            canvas.drawText(k, rowRect.left + 14f, rowRect.centerY() + 4f, text)
            text.textSize = 14f
            text.color = c
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText(v, rowRect.right - 14f, rowRect.centerY() + 5f, text)
            sy += 56f
        }
        text.textAlign = Paint.Align.LEFT

        // LAN Server URL footer box in sidebar
        fill.color = 0xFF0E131D.toInt()
        val urlBox = RectF(sx, 574f, w - 54f, 810f)
        canvas.drawRoundRect(urlBox, 14f, 14f, fill)
        stroke.color = 0xFF243047.toInt()
        canvas.drawRoundRect(urlBox, 14f, 14f, stroke)

        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 15f
        canvas.drawText("Cockpit v3 Endpoints (Port 8088)", urlBox.left + 16f, urlBox.top + 30f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF80D8A6.toInt()
        text.textSize = 13f
        canvas.drawText("http://192.168.43.100:8088/", urlBox.left + 16f, urlBox.top + 62f, text)
        text.color = 0xFF9BA6B8.toInt()
        canvas.drawText("GET  /api/state     (sunnypilot+TTC)", urlBox.left + 16f, urlBox.top + 92f, text)
        canvas.drawText("GET  /api/models    (Model Showdown)", urlBox.left + 16f, urlBox.top + 120f, text)
        canvas.drawText("GET  /api/routes    (Opt-in canvas)", urlBox.left + 16f, urlBox.top + 148f, text)
        canvas.drawText("GET  /api/trip.gpx  (GPX 1.1 export)", urlBox.left + 16f, urlBox.top + 176f, text)
        canvas.drawText("POST /api/action?cmd=save_loop", urlBox.left + 16f, urlBox.top + 204f, text)

        return out
    }

    private fun drawActionChipsRow(
        canvas: Canvas,
        fill: Paint,
        text: Paint,
        top: Float,
        labels: List<String>,
        filled: Boolean,
        textColors: List<Int>? = null,
    ) {
        val left = 48f
        val totalW = 720f - 96f
        val gap = 10f
        val btnW = (totalW - gap * (labels.size - 1)) / labels.size
        text.textAlign = Paint.Align.CENTER
        text.textSize = 15f
        for ((i, label) in labels.withIndex()) {
            val l = left + i * (btnW + gap)
            val rect = RectF(l, top, l + btnW, top + 38f)
            fill.color = if (filled) 0xFF1D2432.toInt() else 0xFF10151F.toInt()
            canvas.drawRoundRect(rect, 19f, 19f, fill)
            text.color = textColors?.getOrNull(i) ?: if (filled) 0xFF00E5FF.toInt() else 0xFFF4F7FB.toInt()
            canvas.drawText(label, rect.centerX(), rect.centerY() + 5f, text)
        }
        text.textAlign = Paint.Align.LEFT
    }

    private fun drawCard(canvas: Canvas, fill: Paint, stroke: Paint, l: Float, t: Float, r: Float, b: Float) {
        val rect = RectF(l, t, r, b)
        fill.color = 0xFF141923.toInt()
        canvas.drawRoundRect(rect, 24f, 24f, fill)
        stroke.color = 0xFF2B3548.toInt()
        canvas.drawRoundRect(rect, 24f, 24f, stroke)
    }

    private fun drawTextField(
        canvas: Canvas,
        fill: Paint,
        stroke: Paint,
        text: Paint,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        hint: String,
        value: String,
    ) {
        val rect = RectF(l, t, r, b)
        fill.color = 0xFF0E131C.toInt()
        canvas.drawRoundRect(rect, 14f, 14f, fill)
        stroke.color = 0xFF3B4861.toInt()
        canvas.drawRoundRect(rect, 14f, 14f, stroke)

        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 12f
        canvas.drawText(hint, l + 14f, t + 20f, text)

        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 18f
        canvas.drawText(value, l + 14f, t + 48f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun drawSwitchRow(
        canvas: Canvas,
        fill: Paint,
        text: Paint,
        x: Float,
        y: Float,
        right: Float,
        label: String,
        checked: Boolean,
    ) {
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 17f
        canvas.drawText(label, x, y + 22f, text)

        val sw = 54f
        val sh = 30f
        val sx = right - sw
        val rect = RectF(sx, y, right, y + sh)
        fill.color = if (checked) 0xFF80D8A6.toInt() else 0xFF323D52.toInt()
        canvas.drawRoundRect(rect, sh / 2f, sh / 2f, fill)

        fill.color = if (checked) 0xFF0B0E14.toInt() else 0xFF9BA6B8.toInt()
        val knobCx = if (checked) right - 15f else sx + 15f
        canvas.drawCircle(knobCx, y + sh / 2f, 11f, fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
}
