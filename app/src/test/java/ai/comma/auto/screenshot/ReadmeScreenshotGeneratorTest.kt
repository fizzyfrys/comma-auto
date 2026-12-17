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
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.model.WebRtcLinkStats
import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.ui.DetailsDashboardView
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
 * and the production [OpenpilotCanvasRenderer] + [CameraProjector].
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
            rightBlindspot = true,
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
            aEgo = 0.15,
            actuatorsAccel = 0.18,
            dmAwareness = 0.96,
            dmDistracted = false,
            leftBlinker = false,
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

        liveRoadFrame.recycle()
        autospeedRoadFrame.recycle()
        detailedRoadFrame.recycle()
        liveHeadUnit.recycle()
        autospeedHeadUnit.recycle()
        detailedHeadUnit.recycle()
        coolwalkHeadUnit.recycle()
        detailsBmp.recycle()
        phoneBmp.recycle()

        assertTrue(liveFile.exists() && liveFile.length() > 10_000L)
        assertTrue(autospeedFile.exists() && autospeedFile.length() > 10_000L)
        assertTrue(detailedFile.exists() && detailedFile.length() > 10_000L)
        assertTrue(coolwalkFile.exists() && coolwalkFile.length() > 10_000L)
        assertTrue(detailsFile.exists() && detailsFile.length() > 10_000L)
        assertTrue(phoneFile.exists() && phoneFile.length() > 10_000L)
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
        rightBlindspot: Boolean,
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
    ): OpenpilotUiSnapshot {
        val state = OpenpilotUiState()
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.setPreferences(
            isMetric = false,
            cameraMode = CameraMode.AUTO,
            pathTheme = theme,
            hudLayout = hudLayout,
            nightMode = NightMode.OFF,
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
        state.applyCarState(
            vEgo = speedMs,
            vEgoCluster = speedMs,
            vCruiseCluster = cruiseKph,
            steeringAngleDeg = steeringAngleDeg,
            leftBlinker = leftBlinker,
            rightBlinker = false,
            leftBlindspot = false,
            rightBlindspot = rightBlindspot,
            aEgo = aEgo,
            steeringTorque = torqueOutput * 4.0,
            gearShifter = "drive",
            cruiseEnabled = true,
        )
        state.applyControlsState(
            vCruiseDeprecated = cruiseKph,
            curvature = curve * 2.0,
            desiredCurvature = curve * 2.1,
            lateralControlKind = "torqueState",
            lateralSaturated = false,
        )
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
            shouldStop = false,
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
            leadOne = LeadVehicleData(status = true, dRel = leadDist, vRel = -0.8, yRel = leadY, radar = leadRadar),
            leadTwo = null,
        )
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

    private fun createSyntheticRoadCameraBitmap(w: Int, h: Int, snapshot: OpenpilotUiSnapshot): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val horizonY = h * 0.44f

        paint.shader = LinearGradient(
            0f, 0f, 0f, horizonY,
            intArrayOf(0xFF0A1424.toInt(), 0xFF1D3554.toInt(), 0xFF395678.toInt()),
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
        paint.color = 0xFF132033.toInt()
        canvas.drawPath(ridge, paint)

        paint.shader = LinearGradient(
            0f, horizonY, 0f, h.toFloat(),
            intArrayOf(0xFF282E38.toInt(), 0xFF1A1E26.toInt(), 0xFF111318.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, horizonY, w.toFloat(), h.toFloat(), paint)
        paint.shader = null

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
                paint.color = 0xFF2E3848.toInt()
                canvas.drawRoundRect(body, 14f, 14f, paint)

                val glass = RectF(
                    body.left + carW * 0.14f,
                    body.top + carH * 0.10f,
                    body.right - carW * 0.14f,
                    body.top + carH * 0.44f,
                )
                paint.color = 0xFF141B26.toInt()
                canvas.drawRoundRect(glass, 8f, 8f, paint)

                paint.color = 0xDDFF3B30.toInt()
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
            systemNightMode = false,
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

        // Top NavigationTemplate ActionStrip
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

        // Spotify green badge
        paint.color = 0xFF1DB954.toInt()
        canvas.drawCircle(mediaRect.left + 38f, mediaRect.top + 38f, 14f, paint)
        text.color = 0xFFE2E8F0.toInt()
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = 17f
        canvas.drawText("Spotify", mediaRect.left + 64f, mediaRect.top + 44f, text)

        // Album art square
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

        // Progress bar
        val barTop = mediaRect.top + 514f
        paint.color = 0xFF2A3447.toInt()
        canvas.drawRoundRect(RectF(mediaRect.left + 28f, barTop, mediaRect.right - 28f, barTop + 6f), 3f, 3f, paint)
        paint.color = 0xFF1DB954.toInt()
        canvas.drawRoundRect(RectF(mediaRect.left + 28f, barTop, mediaRect.left + 210f, barTop + 6f), 3f, 3f, paint)

        // Vector transport controls (Prev / Pause / Next)
        val ctrlY = mediaRect.top + 594f
        val ctrlCx = mediaRect.centerX()

        // Previous track icon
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

        // Pause circle
        paint.color = Color.WHITE
        canvas.drawCircle(ctrlCx, ctrlY, 32f, paint)
        paint.color = 0xFF0B0E14.toInt()
        canvas.drawRoundRect(RectF(ctrlCx - 10f, ctrlY - 12f, ctrlCx - 3f, ctrlY + 12f), 2f, 2f, paint)
        canvas.drawRoundRect(RectF(ctrlCx + 3f, ctrlY - 12f, ctrlCx + 10f, ctrlY + 12f), 2f, 2f, paint)

        // Next track icon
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

        // CommaAuto tile badge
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

        // Spotify & Maps quick icons in dock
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
        canvas.drawText("openpilot Live View for Android Auto", 32f, 116f, text)

        fill.color = 0xFF1D2432.toInt()
        val livePill = RectF(w - 134f, 68f, w - 32f, 106f)
        canvas.drawRoundRect(livePill, 19f, 19f, fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFF80D8A6.toInt()
        text.textAlign = Paint.Align.CENTER
        text.textSize = 17f
        canvas.drawText("LIVE", livePill.centerX(), livePill.centerY() + 6f, text)
        text.textAlign = Paint.Align.LEFT

        // Sticky Mirror Preview Card
        drawCard(canvas, fill, stroke, 28f, 140f, w - 28f, 594f)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 16f
        canvas.drawText("Mirror Preview (800x480 Standard)", 48f, 176f, text)
        text.color = 0xFF00E5FF.toInt()
        text.textAlign = Paint.Align.RIGHT
        text.textSize = 15f
        canvas.drawText("800x480 Standard", w - 122f, 176f, text)
        text.color = 0xFF80D8A6.toInt()
        canvas.drawText("Auto", w - 48f, 176f, text)
        text.textAlign = Paint.Align.LEFT

        val previewW = w - 96
        val previewH = 382
        canvas.save()
        canvas.translate(48f, 194f)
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

        // Active Tab (Drive) Card 1: Live Projection & Quick Controls
        drawCard(canvas, fill, stroke, 28f, 614f, w - 28f, 926f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 21f
        canvas.drawText("Live Projection & Quick Controls", 48f, 654f, text)

        drawActionChipsRow(canvas, fill, text, 678f, listOf("Live View", "Details", "Record"), filled = true)
        drawActionChipsRow(canvas, fill, text, 730f, listOf("Gallery", "Browser", "Navigate"), filled = false)
        drawActionChipsRow(canvas, fill, text, 782f, listOf("Home: Palo Alto", "Send Work"), filled = false)

        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 14.5f
        canvas.drawText("Link: 192.168.43.1 · 30 fps / 20 Hz · 12ms RTT · 4200 kbps", 48f, 858f, text)
        text.color = 0xFF80D8A6.toInt()
        canvas.drawText("Foreground service ready · Gestures: Fling HUD / Pinch Fit", 48f, 892f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        // Card 2: Weekly Insights & AA Topology Summary
        drawCard(canvas, fill, stroke, 28f, 946f, w - 28f, 1140f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 20f
        canvas.drawText("This Week & Network Topology", 48f, 984f, text)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 16f
        canvas.drawText("This week: 6 drives · 142.8 mi · 118 min · 84% engaged", 48f, 1020f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF80D8A6.toInt()
        text.textSize = 14f
        canvas.drawText("AA Topology: Wireless AA + Phone Hotspot (STA+AP on swlan0)", 48f, 1058f, text)
        text.color = 0xFF9BA6B8.toInt()
        canvas.drawText("comma 4 (mici/ox03c10) · 54°C · DataWatchdog armed", 48f, 1094f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        // Card 3: Quick Status Log
        drawCard(canvas, fill, stroke, 28f, 1160f, w - 28f, 1344f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 19f
        canvas.drawText("Recent Connection Events", 48f, 1196f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 14f
        canvas.drawText("[08:15:02] Found comma 4 (192.168.43.1) via mDNS", 48f, 1232f, text)
        canvas.drawText("[08:15:03] PeerConnection: CONNECTED (H.264 + DataChannel)", 48f, 1262f, text)
        canvas.drawText("[08:15:05] RTCP Stats: 12ms RTT · 4200 kbps · 0 lost", 48f, 1292f, text)
        canvas.drawText("[08:15:06] Auto-camera: ROAD active above 34 mph", 48f, 1322f, text)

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

    private fun drawActionChipsRow(
        canvas: Canvas,
        fill: Paint,
        text: Paint,
        top: Float,
        labels: List<String>,
        filled: Boolean,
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
            text.color = if (filled) 0xFF00E5FF.toInt() else 0xFFF4F7FB.toInt()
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
