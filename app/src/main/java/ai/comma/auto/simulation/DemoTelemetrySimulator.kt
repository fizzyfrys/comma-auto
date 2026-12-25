package ai.comma.auto.simulation

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DemoScenario
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.LaneGuardData
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.NavLaneData
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.SunnypilotBlendfulState
import ai.comma.auto.model.SunnypilotIcbmState
import ai.comma.auto.model.SunnypilotModelInfo
import ai.comma.auto.model.SunnypilotSccState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Generates realistic 20 Hz openpilot and sunnypilot telemetry so the HUD, Details view,
 * and Android Auto surface can be previewed and verified indoors without a live comma device.
 */
class DemoTelemetrySimulator(
    private val uiState: OpenpilotUiState,
) {
    private val lock = Any()
    private var simJob: Job? = null
    private var t = 0.0
    private var activeScenario: DemoScenario = DemoScenario.HIGHWAY_AUTO

    fun start(scope: CoroutineScope, scenario: DemoScenario = DemoScenario.HIGHWAY_AUTO) {
        synchronized(lock) {
            simJob?.cancel()
            simJob = null
            activeScenario = scenario
            t = 0.0
            uiState.setConnectionState(
                phase = ConnectionPhase.DEMO_SIMULATION,
                connected = true,
                host = "demo.comma.local",
                port = 5001,
            )
            uiState.addConnectionStatus("Demo simulator active (20 Hz · ${scenario.displayName})")
            uiState.applyDeviceState(
                deviceType = if (scenario == DemoScenario.HIGHWAY_AUTO) "mici" else "tizi",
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
            uiState.applyCarParams(
                brand = if (scenario == DemoScenario.HIGHWAY_AUTO) "rivian" else "toyota",
                flags = 2,
                maxLateralAccel = 2.5,
            )
            uiState.applyOpviewParams(
                isMetric = null,
                speedLimitMode = 2,
                carBrand = if (scenario == DemoScenario.HIGHWAY_AUTO) "rivian" else "toyota",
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
            when (scenario) {
                DemoScenario.SUNNYPILOT_MADS_SCC -> {
                    uiState.applyCarParamsSP(nnlcModelName = "toyota_rav4_nnlc", icbmAvailable = true)
                    uiState.applyModelManagerSP(
                        SunnypilotModelInfo(
                            activeName = "Duck Amigo",
                            internalName = "duck_amigo_20hz",
                            runner = "tinygrad",
                            is20hz = true,
                            nnlcModelName = "toyota_rav4_nnlc",
                        ),
                    )
                }
                DemoScenario.CITY_GREEN_LIGHT -> {
                    uiState.applyCarParamsSP(nnlcModelName = "city_lat_v2", icbmAvailable = false)
                    uiState.applyModelManagerSP(
                        SunnypilotModelInfo(
                            activeName = "Blue Diamond v2",
                            internalName = "blue_diamond_v2",
                            runner = "tinygrad",
                            is20hz = true,
                            nnlcModelName = "city_lat_v2",
                        ),
                    )
                }
                DemoScenario.HIGHWAY_AUTO -> Unit
            }

            simJob = scope.launch {
                while (isActive) {
                    when (activeScenario) {
                        DemoScenario.HIGHWAY_AUTO -> emitFrame(t)
                        DemoScenario.SUNNYPILOT_MADS_SCC -> emitSunnypilotMadsFrame(t)
                        DemoScenario.CITY_GREEN_LIGHT -> emitCityGreenLightFrame(t)
                    }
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
            speedLimitAssistState = "active",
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
            laneLineStds = doubleArrayOf(0.45, 0.14, 0.15, 0.48),
        )
    }

    private fun emitSunnypilotMadsFrame(timeSec: Double) {
        val cycle = timeSec % 20.0
        val curve = 0.0026 * sin(timeSec * 0.5)
        val speedMs = 28.6 + 1.4 * sin(timeSec * 0.4)
        val madsOnlyPhase = cycle in 6.0..12.0
        val sccVisionPhase = cycle in 12.0..17.5
        val sccMapPhase = cycle in 17.5..20.0
        val edgeBlockPhase = cycle in 7.0..9.5
        val limitPromptPhase = cycle in 2.0..5.0
        val longActive = !madsOnlyPhase

        val aEgoVal = when {
            sccVisionPhase || sccMapPhase -> -1.15 * sin(((cycle - 12.0).coerceAtLeast(0.0) / 8.0) * PI)
            else -> 0.28 * sin(timeSec * 0.4)
        }
        val steerAngle = curve * 1550.0
        val desiredCurv = curve * 2.15
        val actualCurv = curve * 1.98

        uiState.applyCarState(
            vEgo = speedMs,
            vEgoCluster = speedMs * 1.01,
            vCruiseCluster = 112.654, // 70 mph
            steeringAngleDeg = steerAngle,
            leftBlinker = edgeBlockPhase,
            rightBlindspot = false,
            aEgo = aEgoVal,
            standstill = false,
            steeringRateDeg = 2.6 * sin(timeSec * 0.8),
            steeringTorque = 0.22 * sin(timeSec * 0.5),
            gearShifter = "drive",
            cruiseEnabled = longActive,
        )
        uiState.applyControlsState(
            vCruiseDeprecated = 112.654,
            curvature = actualCurv,
            desiredCurvature = desiredCurv,
            lateralControlKind = "torqueState",
            lateralSaturated = false,
        )
        uiState.applyVehicleParameters(rollRad = 0.015 * sin(timeSec * 0.3))
        uiState.applyModelMeta(laneChangeState = 0, direction = 0)
        uiState.applyDriverMonitoring(
            faceDetected = true,
            isDistracted = false,
            awareness = 0.96,
            isActiveMode = true,
            headPitchRad = 0.03 * sin(timeSec * 0.25),
            headYawRad = 0.06 * sin(timeSec * 0.4),
            dmPolicy = "vision",
        )
        uiState.applyCarControl(
            longActive = longActive,
            latActive = true,
            actuatorsAccel = aEgoVal,
            targetSteeringAngleDeg = steerAngle + 0.5 * sin(timeSec * 0.7),
        )
        uiState.applyCarOutput(torque = 0.24 * sin(timeSec * 0.5), torqueOutputCan = 0.0)
        uiState.applyCarControlSP(
            LaneGuardData(
                seen = true,
                enabled = true,
                active = edgeBlockPhase,
                pausedReason = "none",
                curvature = if (edgeBlockPhase) -0.00015 else 0.0,
                source = if (edgeBlockPhase) "roadEdge" else "laneLine",
                leftLineGuarded = true,
                rightLineGuarded = true,
                leftEdgeGuarded = true,
                rightEdgeGuarded = false,
                leftGap = if (edgeBlockPhase) 0.38 else 0.72,
                rightGap = 0.84,
            ),
        )
        uiState.applySelfdriveStateSP(
            madsEnabled = true,
            madsActive = true,
            madsState = "enabled",
            madsAvailable = true,
            icbm = SunnypilotIcbmState(
                available = true,
                state = if (sccVisionPhase) "holding" else if (madsOnlyPhase) "inactive" else "preActive",
                sendButton = if (sccVisionPhase) "decrease" else "none",
                vTargetKph = if (sccVisionPhase) 90.12 else 112.654,
            ),
        )
        uiState.applyCarStateSP(speedLimitMs = 29.0576)
        uiState.applyLiveMapDataSP(
            speedLimitAheadValid = true,
            speedLimitAheadMs = 24.5872,
            speedLimitAheadDistanceM = 390.0 - ((timeSec * 7.0) % 210.0),
            roadName = "I-280 / CA-84 Woodside",
        )
        val sccTargetKph = when {
            sccVisionPhase -> 90.12 // 56 mph curve
            sccMapPhase -> 83.68 // 52 mph map curve
            else -> null
        }
        val planSource = when {
            sccVisionPhase -> "sccVision"
            sccMapPhase -> "sccMap"
            else -> "cruise"
        }
        uiState.applyLongitudinalPlanSP(
            vTargetKph = sccTargetKph,
            source = planSource,
            speedLimitMs = if (limitPromptPhase) 31.2928 else 29.0576, // 70 or 65 mph
            speedLimitLastMs = if (limitPromptPhase) 31.2928 else 29.0576,
            speedLimitOffsetMs = 2.2352,
            speedLimitValid = true,
            speedLimitLastValid = true,
            speedLimitFinalLastMs = if (limitPromptPhase) 33.528 else 31.2928, // 75 or 70 mph
            speedLimitSource = "osm",
            speedLimitAssistState = if (limitPromptPhase) "preActive" else "active",
            scc = SunnypilotSccState(
                visionEnabled = true,
                visionActive = sccVisionPhase,
                visionState = if (sccVisionPhase) "active" else "enabled",
                visionTargetKph = if (sccVisionPhase) 90.12 else null,
                visionCurrentLatAccel = curve * speedMs * speedMs,
                visionMaxPredLatAccel = if (sccVisionPhase) 1.95 else 0.72,
                mapEnabled = true,
                mapActive = sccMapPhase,
                mapState = if (sccMapPhase) "active" else "enabled",
                mapTargetKph = if (sccMapPhase) 83.68 else null,
            ),
            greenLightAlert = false,
            leadDepartAlert = false,
        )
        uiState.applyModelDataV2SP(
            SunnypilotBlendfulState(
                seen = true,
                trust = 0.89,
                leftProb = 0.94,
                rightProb = 0.91,
                laneWidth = 3.6,
                goingAround = cycle in 14.0..17.0,
                laneTurnDirection = "none",
                leftEdgeBlock = edgeBlockPhase,
                rightEdgeBlock = false,
            ),
        )
        uiState.applyLongitudinalPlan(
            allowThrottle = longActive && !sccVisionPhase,
            shouldStop = false,
            aTarget = aEgoVal,
            plannedSpeedKph = sccTargetKph,
            source = "e2e",
            personality = DrivingPersonality.RELAXED,
        )
        uiState.applyGps(
            hasFix = true,
            latitude = 37.4280 + timeSec * 0.00009,
            longitude = -122.2480 - timeSec * 0.00005,
            speedMs = speedMs,
            bearingDeg = 315.0,
        )
        uiState.applyNavInstruction(valid = false)
        uiState.applySelfdriveState(
            enabled = longActive,
            experimentalMode = false,
            alertText1 = if (edgeBlockPhase) "Left Edge Blocking Lane Change" else "",
            alertText2 = if (edgeBlockPhase) "Blendful road edge guard" else "",
            alertSize = if (edgeBlockPhase) OpenpilotUiState.ALERT_SIZE_SMALL else OpenpilotUiState.ALERT_SIZE_NONE,
            alertStatus = OpenpilotUiState.ALERT_STATUS_USER_PROMPT,
            openpilotState = if (longActive) "enabled" else "preEnabled",
            personality = DrivingPersonality.RELAXED,
        )
        val demoDurSec = 1140L + timeSec.toLong()
        uiState.updateLiveTrip(
            ai.comma.auto.model.LiveTripMetrics(
                active = true,
                distanceMeters = 28_400.0 + timeSec * speedMs,
                durationSec = demoDurSec,
                engagedSec = (demoDurSec * 0.62).toLong(),
                maxSpeedMs = 31.4,
                peakLatG = 0.22,
                peakLongG = 0.14,
                disengagements = 0,
                bookmarks = 2,
                madsLatSec = (demoDurSec * 0.34).toLong(),
                comfortScore = 94,
                drivingModel = "Duck Amigo",
            ),
        )
        uiState.updateComfortMetrics(94, "SMOOTH")
        uiState.updateStandstillDuration(0)
        emitDemoGeometry(
            curve = curve,
            speedMs = speedMs,
            leadDist = 36.0 + 4.0 * sin(timeSec * 0.35),
            leadRelV = -1.2 * sin(timeSec * 0.35),
            accelXVal = if (sccVisionPhase) -0.7 else 0.35,
            brakeProb = 0.05,
            steerProb = 0.03,
            laneLineStds = doubleArrayOf(0.42, 0.12, 0.14, 0.45),
        )
    }

    private fun emitCityGreenLightFrame(timeSec: Double) {
        val cycle = timeSec % 24.0
        val stopped = cycle in 6.0..15.0
        val greenPhase = cycle in 15.0..18.5
        val closingPhase = cycle in 1.5..5.2

        val speedMs = when {
            cycle < 6.0 -> max(0.0, 14.8 * (1.0 - cycle / 6.0))
            stopped -> 0.0
            cycle < 18.5 -> max(0.0, (cycle - 15.0) * 1.4)
            else -> 5.0 + (cycle - 18.5) * 1.85
        }
        val aEgoVal = when {
            cycle < 6.0 -> -2.1
            stopped -> 0.0
            else -> 1.45
        }
        val standstillSec = if (stopped) (cycle - 6.0).toInt().coerceAtLeast(1) else 0
        val leadDist = when {
            closingPhase -> max(7.0, 24.0 - (cycle - 1.5) * 4.2)
            stopped -> 6.8
            greenPhase -> 7.0 + (cycle - 15.0) * 3.1
            else -> 21.0
        }
        val leadRelV = when {
            closingPhase -> -4.6
            stopped -> 0.0
            greenPhase -> 3.6
            else -> -0.5
        }
        val curve = 0.0005 * sin(timeSec * 0.4)

        uiState.applyCarState(
            vEgo = speedMs,
            vEgoCluster = speedMs,
            vCruiseCluster = 56.327, // 35 mph
            steeringAngleDeg = curve * 1100.0,
            leftBlinker = false,
            rightBlindspot = false,
            aEgo = aEgoVal,
            standstill = stopped,
            steeringRateDeg = 1.4 * sin(timeSec * 0.6),
            steeringTorque = 0.14 * sin(timeSec * 0.5),
            gearShifter = "drive",
            cruiseEnabled = true,
        )
        uiState.applyControlsState(
            vCruiseDeprecated = 56.327,
            curvature = curve,
            desiredCurvature = curve * 1.05,
            lateralControlKind = "angleState",
            lateralSaturated = false,
        )
        uiState.applyVehicleParameters(rollRad = 0.0)
        uiState.applyModelMeta(laneChangeState = 0, direction = 0)
        uiState.applyDriverMonitoring(
            faceDetected = true,
            isDistracted = false,
            awareness = 0.98,
            isActiveMode = true,
            headPitchRad = 0.0,
            headYawRad = 0.0,
            dmPolicy = "vision",
        )
        uiState.applyCarControl(
            longActive = true,
            latActive = true,
            actuatorsAccel = aEgoVal,
            targetSteeringAngleDeg = curve * 1150.0,
        )
        uiState.applyCarOutput(torque = 0.0, torqueOutputCan = 0.0)
        uiState.applyCarControlSP(LaneGuardData(seen = false))
        uiState.applySelfdriveStateSP(
            madsEnabled = true,
            madsActive = true,
            madsState = "enabled",
            madsAvailable = true,
            icbm = SunnypilotIcbmState(available = false),
        )
        uiState.applyLiveMapDataSP(
            speedLimitAheadValid = false,
            speedLimitAheadMs = 0.0,
            speedLimitAheadDistanceM = 0.0,
            roadName = "El Camino Real",
        )
        uiState.applyLongitudinalPlanSP(
            vTargetKph = null,
            source = "cruise",
            speedLimitMs = 15.6464,
            speedLimitLastMs = 15.6464,
            speedLimitOffsetMs = 0.0,
            speedLimitValid = true,
            speedLimitLastValid = true,
            speedLimitFinalLastMs = 15.6464,
            speedLimitSource = "osm",
            speedLimitAssistState = "active",
            scc = SunnypilotSccState(visionEnabled = true, mapEnabled = true),
            greenLightAlert = greenPhase,
            leadDepartAlert = greenPhase,
        )
        uiState.applyModelDataV2SP(
            SunnypilotBlendfulState(
                seen = true,
                trust = 0.82,
                leftProb = 0.89,
                rightProb = 0.86,
                laneWidth = 3.4,
                goingAround = false,
            ),
        )
        uiState.applyLongitudinalPlan(
            allowThrottle = !stopped,
            shouldStop = stopped || closingPhase,
            aTarget = aEgoVal,
            plannedSpeedKph = null,
            source = "e2e",
            personality = DrivingPersonality.STANDARD,
        )
        uiState.applyGps(
            hasFix = true,
            latitude = 37.3940 + timeSec * 0.00003,
            longitude = -122.1260 - timeSec * 0.00002,
            speedMs = speedMs,
            bearingDeg = 318.0,
        )
        uiState.applyNavInstruction(valid = false)
        uiState.applySelfdriveState(
            enabled = true,
            experimentalMode = false,
            alertText1 = if (greenPhase) "Green Light" else "",
            alertText2 = if (greenPhase) "Lead vehicle moving" else "",
            alertSize = if (greenPhase) OpenpilotUiState.ALERT_SIZE_SMALL else OpenpilotUiState.ALERT_SIZE_NONE,
            alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL,
            openpilotState = "enabled",
            personality = DrivingPersonality.STANDARD,
        )
        val demoDurSec = 420L + timeSec.toLong()
        uiState.updateLiveTrip(
            ai.comma.auto.model.LiveTripMetrics(
                active = true,
                distanceMeters = 4_920.0 + timeSec * max(speedMs, 1.0),
                durationSec = demoDurSec,
                engagedSec = (demoDurSec * 0.88).toLong(),
                maxSpeedMs = 17.2,
                peakLatG = 0.16,
                peakLongG = 0.23,
                disengagements = 0,
                bookmarks = 1,
                madsLatSec = (demoDurSec * 0.08).toLong(),
                comfortScore = 89,
                drivingModel = "Blue Diamond v2",
            ),
        )
        uiState.updateComfortMetrics(89, "SMOOTH")
        uiState.updateStandstillDuration(standstillSec)
        emitDemoGeometry(
            curve = curve,
            speedMs = speedMs,
            leadDist = leadDist,
            leadRelV = leadRelV,
            accelXVal = if (closingPhase) -1.1 else 0.45,
            brakeProb = if (closingPhase) 0.34 else 0.05,
            steerProb = 0.03,
            laneLineStds = doubleArrayOf(0.45, 0.15, 0.16, 0.45),
        )
    }

    private fun emitDemoGeometry(
        curve: Double,
        speedMs: Double,
        leadDist: Double,
        leadRelV: Double,
        accelXVal: Double,
        brakeProb: Double,
        steerProb: Double,
        laneLineStds: DoubleArray,
    ) {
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
            accelX[i] = accelXVal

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

        val leadIdx = n / 2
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
            brakeDisengageProb = brakeProb,
            steerOverrideProb = steerProb,
            laneLineStds = laneLineStds,
        )
    }
}
