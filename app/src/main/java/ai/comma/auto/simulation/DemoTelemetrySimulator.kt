package ai.comma.auto.simulation

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.LaneGuardData
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.NavLaneData
import ai.comma.auto.model.OpenpilotUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin

/**
 * Generates realistic 20 Hz openpilot telemetry so the HUD, Details view,
 * and Android Auto surface can be previewed and verified indoors without a live comma device.
 */
class DemoTelemetrySimulator(
    private val uiState: OpenpilotUiState,
) {
    private val lock = Any()
    private var simJob: Job? = null
    private var t = 0.0

    fun start(scope: CoroutineScope) {
        synchronized(lock) {
            simJob?.cancel()
            simJob = null
            uiState.setConnectionState(
                phase = ConnectionPhase.DEMO_SIMULATION,
                connected = true,
                host = "demo.comma.local",
                port = 5001,
            )
            uiState.addConnectionStatus("Demo simulator active (20 Hz highway scene)")
            uiState.applyDeviceState(
                deviceType = "mici",
                maxTempC = 54.0,
                thermalStatus = "green",
                networkType = "wifi",
                memoryUsagePercent = 44,
                cpuTempC = 54.0,
                freeSpacePercent = 72.0,
                networkStrength = "great",
                powerDrawW = 6.8,
                started = true,
            )
            uiState.applyCarParams(brand = "rivian", flags = 2, maxLateralAccel = 2.5)
            uiState.applyOpviewParams(
                isMetric = null,
                speedLimitMode = 2,
                carBrand = "rivian",
                carFlags = 2,
                carMaxLateralAccel = 2.5,
            )
            uiState.applyRoadCameraState(sensor = "ox03c10")
            uiState.applyLiveCalibration(
                rpyCalib = doubleArrayOf(0.0, 0.015, 0.0),
                wideFromDeviceEuler = doubleArrayOf(0.0, 0.0, 0.0),
                calStatus = "calibrated",
                calibHeight = doubleArrayOf(1.22),
                calPerc = 100,
            )
            uiState.applyLinkStats(
                ai.comma.auto.model.WebRtcLinkStats(
                    rttMs = 12,
                    videoBitrateKbps = 4200,
                    packetsLost = 0L,
                    jitterMs = 2,
                ),
            )

            simJob = scope.launch {
                while (isActive) {
                    emitFrame(t)
                    t += 0.05
                    delay(50L)
                }
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            simJob?.cancel()
            simJob = null
        }
    }

    private fun emitFrame(timeSec: Double) {
        val curve = 0.0022 * sin(timeSec * 0.45)
        val speedMs = 29.0 + 1.2 * sin(timeSec * 0.35) // ~65 mph
        val leadDist = 34.0 + 6.0 * sin(timeSec * 0.4)
        val leadRelV = -1.8 * sin(timeSec * 0.4)

        val cycle = timeSec % 24.0
        val alertText1: String
        val alertText2: String
        val alertSize: Int
        val alertStatus: Int
        when {
            cycle in 12.0..15.0 -> {
                alertText1 = "Keep Eyes on Road"
                alertText2 = "Driver Monitoring Active"
                alertSize = OpenpilotUiState.ALERT_SIZE_SMALL
                alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL
            }
            cycle in 20.0..22.5 -> {
                alertText1 = "Autospeed: Slowing for Curve"
                alertText2 = "Set speed is a maximum — target 54 mph"
                alertSize = OpenpilotUiState.ALERT_SIZE_MID
                alertStatus = OpenpilotUiState.ALERT_STATUS_USER_PROMPT
            }
            else -> {
                alertText1 = ""
                alertText2 = ""
                alertSize = OpenpilotUiState.ALERT_SIZE_NONE
                alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL
            }
        }

        val slowingCurve = cycle in 19.5..23.5
        val stopping = cycle >= 22.5
        val aEgoVal = if (slowingCurve) -1.2 * sin((cycle - 19.5) / 4.0 * PI) else 0.4 * sin(timeSec * 0.35)
        val steerAngle = curve * 1400.0
        val desiredCurv = curve * 2.1
        val actualCurv = curve * 1.92

        uiState.applyCarState(
            vEgo = speedMs,
            vEgoCluster = speedMs * 1.015,
            vCruiseCluster = 112.654, // 70 mph in km/h
            steeringAngleDeg = steerAngle,
            leftBlinker = cycle in 3.0..6.0,
            rightBlindspot = cycle in 8.0..10.5,
            aEgo = aEgoVal,
            standstill = false,
            steeringRateDeg = 3.2 * sin(timeSec * 0.9),
            steeringTorque = 0.25 * sin(timeSec * 0.45),
            gearShifter = "drive",
            cruiseEnabled = true,
        )
        uiState.applyControlsState(
            vCruiseDeprecated = 112.654,
            curvature = actualCurv,
            desiredCurvature = desiredCurv,
            lateralControlKind = "angleState",
            lateralSaturated = false,
        )
        uiState.applyVehicleParameters(rollRad = 0.012 * sin(timeSec * 0.25))
        uiState.applyModelMeta(
            laneChangeState = if (cycle in 3.5..5.5) 2 else 0,
            direction = if (cycle in 3.5..5.5) 1 else 0,
        )
        val distracted = cycle in 12.0..15.0
        uiState.applyDriverMonitoring(
            faceDetected = true,
            isDistracted = distracted,
            awareness = if (distracted) 0.42 else 1.0,
            isActiveMode = true,
            headPitchRad = 0.04 * sin(timeSec * 0.3),
            headYawRad = if (distracted) 0.35 else 0.08 * sin(timeSec * 0.5),
            dmPolicy = "vision",
        )
        uiState.applyCarControl(
            longActive = true,
            latActive = true,
            actuatorsAccel = aEgoVal,
            targetSteeringAngleDeg = steerAngle + 0.6 * sin(timeSec * 0.8),
        )
        uiState.applyCarOutput(torque = 0.0, torqueOutputCan = 0.0)
        uiState.applyCarControlSP(
            LaneGuardData(
                seen = true,
                enabled = true,
                active = slowingCurve,
                pausedReason = "none",
                curvature = if (slowingCurve) -0.00018 else 0.0,
                source = if (slowingCurve) "laneLine" else "none",
                leftLineGuarded = true,
                rightLineGuarded = true,
                leftEdgeGuarded = true,
                rightEdgeGuarded = false,
                leftGap = 0.65,
                rightGap = 0.72,
            ),
        )
        uiState.applyLiveMapDataSP(
            speedLimitAheadValid = true,
            speedLimitAheadMs = 24.5872, // 55 mph
            speedLimitAheadDistanceM = 480.0 - ((timeSec * 8.0) % 240.0),
            roadName = "I-280 North",
        )
        uiState.applyLongitudinalPlanSP(
            vTargetKph = null,
            source = "",
            speedLimitMs = 29.0576, // 65 mph
            speedLimitLastMs = 29.0576,
            speedLimitOffsetMs = 2.2352, // +5 mph
            speedLimitValid = true,
            speedLimitLastValid = true,
            speedLimitFinalLastMs = 31.2928, // 70 mph
            speedLimitSource = "osm",
            speedLimitAssistState = "enabled",
        )
        uiState.applyLongitudinalPlan(
            allowThrottle = !slowingCurve,
            shouldStop = stopping,
            aTarget = if (slowingCurve) -1.2 else 0.3,
            plannedSpeedKph = if (slowingCurve && !stopping) 86.9 else null, // ~54 mph
            source = "e2e",
            personality = DrivingPersonality.STANDARD,
        )
        uiState.applyGps(
            hasFix = true,
            latitude = 37.4190 + timeSec * 0.00008,
            longitude = -122.1890 - timeSec * 0.00004,
            speedMs = speedMs,
            bearingDeg = 328.0,
        )
        if (cycle in 13.0..19.0) {
            val navDist = (220.0 - (cycle - 13.0) * 30.0).coerceAtLeast(35.0)
            uiState.applyNavInstruction(
                valid = true,
                primary = "Exit 24 · Page Mill Rd",
                secondary = "Keep right toward Palo Alto",
                maneuverType = "off ramp",
                maneuverModifier = "slight right",
                maneuverDistanceM = navDist,
                distanceRemainingM = 8400.0,
                timeRemainingS = 420.0,
                lanes = listOf(
                    NavLaneData(active = false, directions = listOf("straight")),
                    NavLaneData(active = false, directions = listOf("straight")),
                    NavLaneData(active = true, directions = listOf("right")),
                ),
            )
        } else {
            uiState.applyNavInstruction(valid = false)
        }
        uiState.applySelfdriveState(
            enabled = true,
            experimentalMode = false,
            alertText1 = alertText1,
            alertText2 = alertText2,
            alertSize = alertSize,
            alertStatus = alertStatus,
            openpilotState = "enabled",
            personality = DrivingPersonality.STANDARD,
        )
        val demoDistM = 22_850.0 + timeSec * speedMs
        val demoDurSec = 960L + timeSec.toLong()
        uiState.updateLiveTrip(
            ai.comma.auto.model.LiveTripMetrics(
                active = true,
                distanceMeters = demoDistM,
                durationSec = demoDurSec,
                engagedSec = (demoDurSec * 0.91).toLong(),
                maxSpeedMs = 31.8,
                peakLatG = 0.24,
                peakLongG = 0.19,
                disengagements = 0,
                bookmarks = 1,
            ),
            notify = false,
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
            accelX[i] = if (slowingCurve) -0.8 * sin(frac * PI) else 0.4

            val laneSway = latCurve * 0.92
            for (l in 0 until 4) {
                laneX[l][i] = x
                laneY[l][i] = laneSway + lateralOffsets[l]
                laneZ[l][i] = ai.comma.auto.math.CameraProjector.HEIGHT_INIT
            }
            for (e in 0 until 2) {
                edgeX[e][i] = x
                edgeY[e][i] = laneSway + edgeOffsets[e]
                edgeZ[e][i] = ai.comma.auto.math.CameraProjector.HEIGHT_INIT
            }
        }

        val leadIdx = (n / 2)
        val leadY = -pathY[leadIdx]
        uiState.applyRadarState(
            leadOne = LeadVehicleData(status = true, dRel = leadDist, vRel = leadRelV, yRel = leadY, radar = true),
            leadTwo = null,
        )
        uiState.updateFps(telemetryFps = 20, videoFps = 30)
        uiState.applyModelV2(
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
            roadEdgeStds = doubleArrayOf(0.15, 0.18),
            accelerationX = accelX,
            brakeDisengageProb = if (slowingCurve) 0.18 else 0.04,
            steerOverrideProb = if (distracted) 0.15 else 0.03,
        )
    }
}
