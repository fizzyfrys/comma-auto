package ai.comma.auto.protocol

import ai.comma.auto.model.CarFacts
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.LaneGuardData
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.NavLaneData
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.SunnypilotBlendfulState
import ai.comma.auto.model.SunnypilotIcbmState
import ai.comma.auto.model.SunnypilotModelInfo
import ai.comma.auto.model.SunnypilotSccState
import org.json.JSONArray
import org.json.JSONObject

class CerealJsonAdapter(
    private val onDisconnectMessage: ((String) -> Unit)? = null,
    private val onNavInstructionUpdate: (() -> Unit)? = null,
    private val onMicrophone: (pcm16: ByteArray, sampleRate: Int) -> Unit = { _, _ -> },
    private val onCarFacts: (CarFacts) -> Unit = {},
) {
    private val lock = Any()
    private val buffer = StringBuilder()

    private var gpsSource: String? = null
    private var allowThrottleSeen = false

    fun reset() {
        synchronized(lock) {
            buffer.setLength(0)
            gpsSource = null
            allowThrottleSeen = false
        }
    }

    fun apply(state: OpenpilotUiState, rawMessage: String): Boolean {
        if (rawMessage.isEmpty()) return false
        synchronized(lock) {
            val source: CharSequence = if (buffer.isEmpty()) {
                if (rawMessage.length > MAX_BUFFER_SIZE) {
                    return false
                }
                rawMessage
            } else {
                if (buffer.length + rawMessage.length > MAX_BUFFER_SIZE) {
                    buffer.setLength(0)
                    return false
                }
                buffer.append(rawMessage)
                buffer
            }

            var didUpdate = false
            var objStart = -1
            var depth = 0
            var inString = false
            var escaped = false

            for (i in 0 until source.length) {
                val c = source[i]
                if (depth == 0) {
                    if (c == '{') {
                        objStart = i
                        depth = 1
                        inString = false
                        escaped = false
                    }
                } else {
                    if (inString) {
                        if (escaped) {
                            escaped = false
                        } else if (c == '\\') {
                            escaped = true
                        } else if (c == '"') {
                            inString = false
                        }
                    } else {
                        when (c) {
                            '"' -> inString = true
                            '{' -> depth++
                            '}' -> {
                                depth--
                                if (depth == 0 && objStart >= 0) {
                                    val jsonObj = source.subSequence(objStart, i + 1).toString()
                                    if (tryApply(state, jsonObj)) {
                                        didUpdate = true
                                    }
                                    objStart = -1
                                }
                            }
                        }
                    }
                }
            }

            if (depth > 0 && objStart >= 0) {
                if (source === buffer) {
                    if (objStart > 0) {
                        buffer.delete(0, objStart)
                    }
                } else {
                    buffer.append(source, objStart, source.length)
                }
            } else {
                buffer.setLength(0)
            }
            return didUpdate
        }
    }

    private fun tryApply(state: OpenpilotUiState, raw: String): Boolean {
        return try {
            val sanitized = sanitizeNonFiniteNumbers(raw)
            val root = JSONObject(sanitized)
            val type = root.optString("type", "")
            if (type.isEmpty()) return false

            if (type == "disconnect") {
                val reason = root.opt("data")?.toString().orEmpty()
                onDisconnectMessage?.invoke(reason)
                return false
            }

            if (type == "onroadEvents") {
                val events = root.optJSONArray("data") ?: return false
                var overrideLong = false
                val blockers = ArrayList<String>()
                for (i in 0 until events.length()) {
                    val ev = events.optJSONObject(i) ?: continue
                    if (ev.optBoolean("overrideLongitudinal", false)) overrideLong = true
                    if (ev.optBoolean("noEntry", false)) notReadyText(ev.optString("name", ""))?.let(blockers::add)
                }
                state.applyOnroadEvents(overrideLong, blockers.firstOrNull { it != OpenpilotUiState.NOT_READY } ?: blockers.firstOrNull())
                return false
            }

            val data = root.optJSONObject("data") ?: return false
            if (type == "navInstruction") {
                val valid = if (root.has("valid")) root.optBoolean("valid", true) else true
                dispatchNavInstruction(state, data, valid)
                onNavInstructionUpdate?.invoke()
                return false
            }

            dispatch(state, type, data)
        } catch (_: Exception) {
            false
        }
    }

    private fun dispatch(state: OpenpilotUiState, type: String, data: JSONObject): Boolean {
        return when (type) {
            "rawAudioData" -> {
                val pcm = runCatching { android.util.Base64.decode(data.optString("pcm16"), android.util.Base64.DEFAULT) }.getOrNull()
                if (pcm != null && pcm.isNotEmpty()) onMicrophone(pcm, data.optInt("sampleRate", 16_000))
                false
            }

            "carState" -> {
                val cruiseState = data.optJSONObject("cruiseState")
                val cruiseEnabled = cruiseState?.optBoolean("enabled", false) ?: false
                state.applyCarState(
                    vEgo = data.optFiniteDouble("vEgo", 0.0),
                    vEgoCluster = data.optFiniteDouble("vEgoCluster", 0.0),
                    vCruiseCluster = data.optFiniteDouble("vCruiseCluster", 0.0),
                    steeringAngleDeg = data.optFiniteDouble("steeringAngleDeg", 0.0),
                    leftBlinker = data.optBoolean("leftBlinker", false),
                    rightBlinker = data.optBoolean("rightBlinker", false),
                    leftBlindspot = data.optBoolean("leftBlindspot", false),
                    rightBlindspot = data.optBoolean("rightBlindspot", false),
                    aEgo = data.optFiniteDouble("aEgo", 0.0),
                    standstill = data.optBoolean("standstill", false),
                    gasPressed = data.optBoolean("gasPressed", false),
                    brakePressed = data.optBoolean("brakePressed", false),
                    steeringRateDeg = data.optFiniteDouble("steeringRateDeg", 0.0),
                    steeringTorque = data.optFiniteDouble("steeringTorque", 0.0),
                    gearShifter = data.optString("gearShifter", ""),
                    cruiseEnabled = cruiseEnabled,
                    cruiseAvailable = cruiseState?.takeIf { it.has("available") }?.optBoolean("available", true),
                )
                false
            }

            "selfdriveState" -> {
                state.applySelfdriveState(
                    enabled = data.optBoolean("enabled", false),
                    experimentalMode = data.optBoolean("experimentalMode", false),
                    alertText1 = data.optString("alertText1", ""),
                    alertText2 = data.optString("alertText2", ""),
                    alertSize = parseAlertSize(data.opt("alertSize")),
                    alertStatus = parseAlertStatus(data.opt("alertStatus")),
                    openpilotState = data.optString("state", ""),
                    personality = parsePersonality(data.opt("personality")),
                    alertType = data.optString("alertType", ""),
                    hasExperimentalSwitch = when {
                        data.has("experimentalMode") -> true
                        data.optJSONObject("deprecated")?.has("experimentalMode") == true -> false
                        else -> null
                    },
                )
                false
            }

            "selfdriveStateSP" -> {
                val madsObj = data.optJSONObject("mads")
                val madsEnabled = madsObj?.optBoolean("enabled", false)
                    ?: data.optBoolean("madsEnabled", false)
                val madsActive = madsObj?.optBoolean("active", false)
                    ?: data.optBoolean("madsActive", false)
                val madsState = parseMadsState(madsObj?.opt("state"), madsEnabled, madsActive)
                val madsAvailable = madsObj?.optBoolean("available", madsEnabled) ?: madsEnabled
                val icbmObj = data.optJSONObject("intelligentCruiseButtonManagement")
                val icbm = icbmObj?.let { parseIcbmState(it) }
                state.applySelfdriveStateSP(
                    madsEnabled = madsEnabled,
                    madsActive = madsActive,
                    madsState = madsState,
                    madsAvailable = madsAvailable,
                    icbm = icbm,
                )
                false
            }

            "controlsState" -> {
                val vCruise = when {
                    data.has("vCruiseCluster") -> data.optFiniteDouble("vCruiseCluster", 0.0)
                    data.has("vCruiseDEPRECATED") -> data.optFiniteDouble("vCruiseDEPRECATED", 0.0)
                    else -> data.optFiniteDouble("vCruise", 0.0)
                }
                val latStateObj = data.optJSONObject("lateralControlState")
                var latKind = ""
                var latSaturated = false
                if (latStateObj != null) {
                    val keys = latStateObj.keys()
                    if (keys.hasNext()) {
                        latKind = keys.next()
                        latSaturated = latStateObj.optJSONObject(latKind)?.optBoolean("saturated", false) ?: false
                    }
                }
                state.applyControlsState(
                    vCruiseDeprecated = vCruise,
                    curvature = data.optFiniteDouble("curvature", 0.0),
                    desiredCurvature = data.optFiniteDouble("desiredCurvature", 0.0),
                    lateralControlKind = latKind,
                    lateralSaturated = latSaturated,
                )
                false
            }

            "modelV2" -> {
                val pos = data.optJSONObject("position")
                val pathX = pos?.optJSONArray("x").toDoubleArray()
                val pathY = pos?.optJSONArray("y").toDoubleArray()
                val pathZ = pos?.optJSONArray("z").toDoubleArray()

                val laneLinesArr = data.optJSONArray("laneLines")
                val laneX = Array(4) { i ->
                    laneLinesArr?.optJSONObject(i)?.optJSONArray("x").toDoubleArray()
                }
                val laneY = Array(4) { i ->
                    laneLinesArr?.optJSONObject(i)?.optJSONArray("y").toDoubleArray()
                }
                val laneZ = Array(4) { i ->
                    laneLinesArr?.optJSONObject(i)?.optJSONArray("z").toDoubleArray()
                }
                val laneProbs = data.optJSONArray("laneLineProbs").toDoubleArray(expectedSize = 4)
                val laneStds = if (data.has("laneLineStds")) {
                    data.optJSONArray("laneLineStds").toDoubleArray(expectedSize = 4)
                } else {
                    null
                }

                val roadEdgesArr = data.optJSONArray("roadEdges")
                val edgeX = Array(2) { i ->
                    roadEdgesArr?.optJSONObject(i)?.optJSONArray("x").toDoubleArray()
                }
                val edgeY = Array(2) { i ->
                    roadEdgesArr?.optJSONObject(i)?.optJSONArray("y").toDoubleArray()
                }
                val edgeZ = Array(2) { i ->
                    roadEdgesArr?.optJSONObject(i)?.optJSONArray("z").toDoubleArray()
                }
                val edgeStds = data.optJSONArray("roadEdgeStds").toDoubleArray(expectedSize = 2)

                val accelX = data.optJSONObject("acceleration")?.optJSONArray("x").toDoubleArray()

                var brakeDisengageProb: Double? = null
                var steerOverrideProb: Double? = null
                val meta = data.optJSONObject("meta")
                if (meta != null) {
                    state.applyModelMeta(
                        laneChangeState = parseLaneChangeState(meta.opt("laneChangeState")),
                        direction = parseLaneChangeDirection(meta.opt("laneChangeDirection")),
                    )
                    val preds = meta.optJSONObject("disengagePredictions")
                    if (preds != null) {
                        brakeDisengageProb = maxFiniteInArray(preds.optJSONArray("brakeDisengageProbs"))
                        steerOverrideProb = maxFiniteInArray(preds.optJSONArray("steerOverrideProbs"))
                    }
                }

                state.applyModelV2(
                    pathX = pathX,
                    pathY = pathY,
                    pathZ = pathZ,
                    laneLineX = laneX,
                    laneLineY = laneY,
                    laneLineZ = laneZ,
                    laneLineProbs = laneProbs,
                    roadEdgeX = edgeX,
                    roadEdgeY = edgeY,
                    roadEdgeZ = edgeZ,
                    roadEdgeStds = edgeStds,
                    accelerationX = accelX,
                    brakeDisengageProb = brakeDisengageProb,
                    steerOverrideProb = steerOverrideProb,
                    laneLineStds = laneStds,
                )
                true
            }

            "liveCalibration", "extrinsicsCalibration" -> {
                val calStatus = parseCalStatus(data.opt("calStatus"))
                val calPerc = data.optInt("calPerc", if (calStatus == "calibrated") 100 else 0)
                    .coerceIn(0, 100)
                state.applyLiveCalibration(
                    rpyCalib = data.optJSONArray("rpyCalib").toDoubleArray(),
                    wideFromDeviceEuler = data.optJSONArray("wideFromDeviceEuler").toDoubleArray(),
                    calStatus = calStatus,
                    calibHeight = data.optJSONArray("height").toDoubleArray(),
                    calPerc = calPerc,
                )
                false
            }

            "radarState" -> {
                state.applyRadarState(
                    leadOne = parseLead(data.optJSONObject("leadOne")),
                    leadTwo = parseLead(data.optJSONObject("leadTwo")),
                )
                false
            }

            "longitudinalPlan" -> {
                // Newer planners never set this field, so false means something only after a true.
                val allowThrottle = data.optBoolean("allowThrottle", true)
                if (allowThrottle) allowThrottleSeen = true
                val plannedSpeedKph = slowdownTargetKph(data.optJSONArray("speeds"))
                state.applyLongitudinalPlan(
                    allowThrottle = allowThrottle || !allowThrottleSeen,
                    shouldStop = data.optBoolean("shouldStop", false),
                    aTarget = data.optFiniteDouble("aTarget", 0.0),
                    fcw = data.optBoolean("fcw", false),
                    plannedSpeedKph = plannedSpeedKph,
                    source = data.optString("longitudinalPlanSource", ""),
                    personality = parsePersonality(data.opt("personality")),
                )
                false
            }

            "driverMonitoringState" -> {
                val alertLevel = data.optString("alertLevel", "")
                val sleepWarning = data.optBoolean("isSleeping", false) ||
                    data.optBoolean("sleepDetected", false) ||
                    alertLevel.equals("sleep", ignoreCase = true)

                val vision = data.optJSONObject("visionPolicyState")
                if (vision != null) {
                    val activePolicy = data.optString("activePolicy", "")
                    val asleep = vision.optJSONObject("alwaysOnSleep")?.optBoolean("warning", false) == true
                    val awarenessSource = data.optJSONObject("wheeltouchPolicyState")
                        ?.takeIf { activePolicy == "wheeltouch" } ?: vision
                    val pose = vision.optJSONObject("pose")
                    val pitch = pose?.optFiniteDouble("pitch", 0.0) ?: 0.0
                    val yaw = pose?.optFiniteDouble("yaw", 0.0) ?: 0.0
                    val awarenessPct = awarenessSource.optFiniteDouble("awarenessPercent", 100.0)
                    state.applyDriverMonitoring(
                        faceDetected = vision.optBoolean("faceDetected", false),
                        isDistracted = vision.optBoolean("isDistracted", data.optBoolean("isDistracted", awarenessPct < 60.0)),
                        awareness = (awarenessPct / 100.0).coerceIn(0.0, 1.0),
                        isActiveMode = activePolicy == "vision",
                        sleepWarning = sleepWarning || asleep,
                        isRhd = data.optBoolean("isRHD", false),
                        headPitchRad = pitch,
                        headYawRad = yaw,
                        dmPolicy = activePolicy,
                    )
                } else {
                    state.applyDriverMonitoring(
                        faceDetected = data.optBoolean("faceDetected", true),
                        isDistracted = data.optBoolean("isDistracted", false),
                        awareness = data.optFiniteDouble("awarenessStatus", 1.0),
                        isActiveMode = data.optBoolean("isActiveMode", false),
                        sleepWarning = sleepWarning,
                        isRhd = data.optBoolean("isRHD", false),
                    )
                }
                false
            }

            "longitudinalPlanSP" -> {
                val vTargetMs = if (data.has("vTarget")) data.optFiniteDouble("vTarget", -1.0) else -1.0
                val vTargetKph = if (vTargetMs > 0.0) vTargetMs * 3.6 else null
                val source = parseLongPlanSourceSp(data.opt("longitudinalPlanSource"))

                val sccObj = data.optJSONObject("smartCruiseControl")
                val sccState = sccObj?.let { parseSccState(it) }

                val e2eObj = data.optJSONObject("e2eAlerts")
                val greenLightAlert = e2eObj?.optBoolean("greenLightAlert", false)
                val leadDepartAlert = e2eObj?.optBoolean("leadDepartAlert", false)

                val slObj = data.optJSONObject("speedLimit")
                if (slObj != null) {
                    val resolver = slObj.optJSONObject("resolver")
                    val assist = slObj.optJSONObject("assist")
                    state.applyLongitudinalPlanSP(
                        vTargetKph = vTargetKph,
                        source = source,
                        speedLimitMs = resolver?.optFiniteDouble("speedLimit", 0.0),
                        speedLimitLastMs = resolver?.optFiniteDouble("speedLimitLast", 0.0) ?: 0.0,
                        speedLimitOffsetMs = resolver?.optFiniteDouble("speedLimitOffset", 0.0) ?: 0.0,
                        speedLimitValid = resolver?.optBoolean("speedLimitValid", false) ?: false,
                        speedLimitLastValid = resolver?.optBoolean("speedLimitLastValid", false) ?: false,
                        speedLimitFinalLastMs = resolver?.optFiniteDouble("speedLimitFinalLast", 0.0) ?: 0.0,
                        speedLimitSource = parseSpeedLimitSource(resolver?.opt("source")),
                        speedLimitAssistState = parseSpeedLimitAssistState(assist?.opt("state")),
                        scc = sccState,
                        greenLightAlert = greenLightAlert,
                        leadDepartAlert = leadDepartAlert,
                    )
                } else {
                    state.applyLongitudinalPlanSP(
                        vTargetKph = vTargetKph,
                        source = source,
                        scc = sccState,
                        greenLightAlert = greenLightAlert,
                        leadDepartAlert = leadDepartAlert,
                    )
                }
                false
            }

            "liveMapDataSP" -> {
                state.applyLiveMapDataSP(
                    speedLimitAheadValid = data.optBoolean("speedLimitAheadValid", false),
                    speedLimitAheadMs = data.optFiniteDouble("speedLimitAhead", 0.0),
                    speedLimitAheadDistanceM = data.optFiniteDouble("speedLimitAheadDistance", 0.0),
                    roadName = data.optString("roadName", ""),
                )
                false
            }

            "carControl" -> {
                val actuators = data.optJSONObject("actuators")
                val accel = actuators?.optFiniteDouble("accel", 0.0) ?: 0.0
                val targetSteer = actuators?.optFiniteDouble("steeringAngleDeg", 0.0) ?: 0.0
                state.applyCarControl(
                    longActive = data.optBoolean("longActive", false),
                    latActive = data.optBoolean("latActive", false),
                    actuatorsAccel = accel,
                    targetSteeringAngleDeg = targetSteer,
                )
                false
            }

            "carControlSP" -> {
                val lg = data.optJSONObject("laneGuard")
                if (lg != null) {
                    state.applyCarControlSP(
                        LaneGuardData(
                            seen = true,
                            enabled = lg.optBoolean("enabled", false),
                            active = lg.optBoolean("active", false),
                            pausedReason = lg.optString("pausedReason", "none"),
                            curvature = lg.optFiniteDouble("curvature", 0.0),
                            source = lg.optString("source", "none"),
                            leftLineGuarded = lg.optBoolean("leftLineGuarded", false),
                            rightLineGuarded = lg.optBoolean("rightLineGuarded", false),
                            leftEdgeGuarded = lg.optBoolean("leftEdgeGuarded", false),
                            rightEdgeGuarded = lg.optBoolean("rightEdgeGuarded", false),
                            leftGap = lg.optFiniteDouble("leftGap", 0.0),
                            rightGap = lg.optFiniteDouble("rightGap", 0.0),
                        ),
                    )
                }
                val madsObj = data.optJSONObject("mads")
                val icbmObj = data.optJSONObject("intelligentCruiseButtonManagement")
                if (madsObj != null || icbmObj != null) {
                    val madsEnabled = madsObj?.optBoolean("enabled", false) ?: false
                    val madsActive = madsObj?.optBoolean("active", false) ?: false
                    val madsState = parseMadsState(madsObj?.opt("state"), madsEnabled, madsActive)
                    val madsAvailable = madsObj?.optBoolean("available", madsEnabled) ?: madsEnabled
                    val icbm = icbmObj?.let { parseIcbmState(it) }
                    if (madsObj != null) {
                        state.applySelfdriveStateSP(
                            madsEnabled = madsEnabled,
                            madsActive = madsActive,
                            madsState = madsState,
                            madsAvailable = madsAvailable,
                            icbm = icbm,
                        )
                    } else {
                        state.markSunnypilotDetected()
                    }
                }
                false
            }

            "carOutput" -> {
                val out = data.optJSONObject("actuatorsOutput")
                val torque = out?.optFiniteDouble("torque", 0.0) ?: 0.0
                val torqueCan = out?.optFiniteDouble("torqueOutputCan", 0.0) ?: 0.0
                state.applyCarOutput(torque = torque, torqueOutputCan = torqueCan)
                false
            }

            "carParams" -> {
                val brand = data.optString("brand", "")
                val flags = data.optInt("flags", 0)
                val maxLat = if (data.has("maxLateralAccel")) {
                    data.optFiniteDouble("maxLateralAccel", -1.0).takeIf { it > 0.1 }
                } else {
                    null
                }
                state.applyCarParams(brand = brand, flags = flags, maxLateralAccel = maxLat)
                CarFacts.from(data, System.currentTimeMillis())?.let(onCarFacts)
                false
            }

            "vehicleParameters", "liveParameters" -> {
                state.applyVehicleParameters(rollRad = data.optFiniteDouble("roll", 0.0))
                false
            }

            "opviewParams" -> {
                val isMetric = when {
                    data.has("IsMetric") -> data.optBoolean("IsMetric", false)
                    data.has("isMetric") -> data.optBoolean("isMetric", false)
                    else -> null
                }
                val speedLimitMode = if (data.has("SpeedLimitMode")) data.optInt("SpeedLimitMode", 0) else null
                val forceTorqueSteer = if (data.has("RivianForceTorqueSteer")) data.optBoolean("RivianForceTorqueSteer", false) else null
                val trueVEgoUi = if (data.has("TrueVEgoUI")) data.optBoolean("TrueVEgoUI", false) else null
                val liveSpeedCorrection = if (data.has("SPLiveSpeedCorrectionEnabled")) {
                    data.optBoolean("SPLiveSpeedCorrectionEnabled", false)
                } else {
                    null
                }
                val cruiseSpeedOffsetKph = if (data.has("SPCruiseSpeedOffset")) {
                    data.optInt("SPCruiseSpeedOffset", 0)
                } else {
                    null
                }
                val carBrand = data.optString("CarBrand", "").takeIf { it.isNotEmpty() }
                val carFlags = if (data.has("CarFlags")) data.optInt("CarFlags", 0) else null
                val carMaxLat = if (data.has("CarMaxLateralAccel")) {
                    data.optFiniteDouble("CarMaxLateralAccel", -1.0).takeIf { it > 0.1 }
                } else {
                    null
                }
                state.applyOpviewParams(
                    isMetric = isMetric,
                    speedLimitMode = speedLimitMode,
                    forceTorqueSteer = forceTorqueSteer,
                    trueVEgoUi = trueVEgoUi,
                    liveSpeedCorrection = liveSpeedCorrection,
                    cruiseSpeedOffsetKph = cruiseSpeedOffsetKph,
                    carBrand = carBrand,
                    carFlags = carFlags,
                    carMaxLateralAccel = carMaxLat,
                )
                false
            }

            "deviceState" -> {
                val deviceType = data.optString("deviceType", "")
                val maxTempC = data.optFiniteDouble("maxTempC", 0.0)
                val cpuTempC = parseCpuTempC(data.opt("cpuTempC"))
                val thermalStatus = parseThermalStatus(data.opt("thermalStatus"))
                val networkType = data.optString("networkType", "")
                val memoryUsagePercent = data.optInt("memoryUsagePercent", 0)
                val freeSpacePercent = if (data.has("freeSpacePercent")) {
                    data.optFiniteDouble("freeSpacePercent", -1.0)
                } else {
                    -1.0
                }
                val networkStrength = data.optString("networkStrength", "")
                val powerDrawW = if (data.has("powerDrawW")) {
                    data.optFiniteDouble("powerDrawW", -1.0)
                } else {
                    -1.0
                }
                val started = if (data.has("started")) data.optBoolean("started", false) else null
                state.applyDeviceState(
                    deviceType = deviceType,
                    maxTempC = maxTempC,
                    thermalStatus = thermalStatus,
                    networkType = networkType,
                    memoryUsagePercent = memoryUsagePercent,
                    cpuTempC = cpuTempC,
                    freeSpacePercent = freeSpacePercent,
                    networkStrength = networkStrength,
                    powerDrawW = powerDrawW,
                    started = started,
                )
                false
            }

            "roadCameraState", "narrowRoadCameraState" -> {
                state.applyRoadCameraState(data.optString("sensor", ""))
                false
            }

            "gpsLocationExternal", "gpsLocation", "gpsLocationSP" -> {
                if (type == "gpsLocationSP") {
                    state.markSunnypilotDetected()
                }
                val lat = data.optFiniteDouble("latitude", Double.NaN)
                val lon = data.optFiniteDouble("longitude", Double.NaN)
                val validCoords = lat.isFinite() && lon.isFinite()
                val hasFix = if (data.has("hasFix")) {
                    data.optBoolean("hasFix", false) && validCoords
                } else {
                    validCoords && (lat != 0.0 || lon != 0.0)
                }
                // Several receivers may report at once; one without a fix must not hide one that has it,
                // and sunnypilot's fused position wins over the raw ones.
                val current = gpsSource
                if (current != null && current != type && (!hasFix || current == "gpsLocationSP")) return false
                gpsSource = type.takeIf { hasFix }
                val bearing = if (data.has("bearingDeg")) data.optFiniteDouble("bearingDeg", Double.NaN) else Double.NaN
                state.applyGps(
                    hasFix = hasFix,
                    latitude = if (validCoords) lat else 0.0,
                    longitude = if (validCoords) lon else 0.0,
                    speedMs = data.optFiniteDouble("speed", 0.0),
                    bearingDeg = if (bearing.isFinite()) bearing else null,
                )
                false
            }

            "modelDataV2SP" -> {
                state.applyModelDataV2SP(
                    SunnypilotBlendfulState(
                        seen = true,
                        trust = data.optFiniteDouble("blendfulTrust", 0.0).coerceIn(0.0, 1.0),
                        leftProb = data.optFiniteDouble("blendfulLeftProb", 0.0).coerceIn(0.0, 1.0),
                        rightProb = data.optFiniteDouble("blendfulRightProb", 0.0).coerceIn(0.0, 1.0),
                        laneWidth = data.optFiniteDouble("blendfulLaneWidth", 3.5).coerceIn(2.0, 6.0),
                        goingAround = data.optBoolean("blendfulGoingAround", false),
                        laneTurnDirection = parseTurnDirection(data.opt("laneTurnDirection")),
                        leftEdgeBlock = data.optBoolean("leftLaneChangeEdgeBlock", false),
                        rightEdgeBlock = data.optBoolean("rightLaneChangeEdgeBlock", false),
                    ),
                )
                false
            }

            "modelManagerSP" -> {
                val bundle = data.optJSONObject("activeBundle") ?: data.optJSONObject("selectedBundle")
                if (bundle != null) {
                    val activeName = bundle.optString("displayName", "")
                        .ifEmpty { bundle.optString("internalName", "") }
                    state.applyModelManagerSP(
                        SunnypilotModelInfo(
                            activeName = activeName,
                            internalName = bundle.optString("internalName", ""),
                            runner = parseModelRunner(bundle.opt("runner")),
                            is20hz = bundle.optBoolean("is20hz", false),
                        ),
                    )
                } else {
                    state.markSunnypilotDetected()
                }
                false
            }

            "carParamsSP" -> {
                val nnlcObj = data.optJSONObject("neuralNetworkLateralControl")
                val modelObj = nnlcObj?.optJSONObject("model")
                val nnlcName = modelObj?.optString("name", "")
                    ?.ifEmpty { modelObj.optString("path", "").substringAfterLast('/') }
                    .orEmpty()
                val icbmAvail = data.optBoolean("intelligentCruiseButtonManagementAvailable", false)
                state.applyCarParamsSP(nnlcModelName = nnlcName, icbmAvailable = icbmAvail)
                false
            }

            "carStateSP" -> {
                val speedLimitMs = data.optFiniteDouble("speedLimit", 0.0)
                state.applyCarStateSP(speedLimitMs = speedLimitMs)
                false
            }

            "navRoute" -> {
                val coords = data.optJSONArray("coordinates")
                state.applyNavRoute(coords?.length() ?: 0)
                false
            }

            "navDestinationResult" -> {
                state.applyNavDestinationResult(
                    ok = data.optBoolean("ok", false),
                    error = data.optString("error", ""),
                )
                false
            }

            else -> false
        }
    }

    private fun dispatchNavInstruction(state: OpenpilotUiState, data: JSONObject, valid: Boolean) {
        if (!valid) {
            state.applyNavInstruction(valid = false)
            return
        }
        val lanesList = ArrayList<NavLaneData>()
        val lanesArr = data.optJSONArray("lanes")
        if (lanesArr != null) {
            for (i in 0 until lanesArr.length()) {
                val laneObj = lanesArr.optJSONObject(i) ?: continue
                val dirsArr = laneObj.optJSONArray("directions")
                val dirs = ArrayList<String>()
                if (dirsArr != null) {
                    for (j in 0 until dirsArr.length()) {
                        val d = dirsArr.optString(j, "")
                        if (d.isNotEmpty()) dirs.add(d)
                    }
                }
                lanesList.add(
                    NavLaneData(
                        active = laneObj.optBoolean("active", false),
                        directions = dirs,
                    ),
                )
            }
        }
        state.applyNavInstruction(
            valid = true,
            primary = data.optString("maneuverPrimaryText", ""),
            secondary = data.optString("maneuverSecondaryText", ""),
            maneuverType = data.optString("maneuverType", ""),
            maneuverModifier = data.optString("maneuverModifier", ""),
            maneuverDistanceM = data.optFiniteDouble("maneuverDistance", 0.0),
            distanceRemainingM = data.optFiniteDouble("distanceRemaining", 0.0),
            timeRemainingS = data.optFiniteDouble("timeRemaining", 0.0),
            lanes = lanesList,
        )
    }

    private fun parseCpuTempC(value: Any?): Double = when (value) {
        is JSONArray -> maxFiniteInArray(value)
        is Number -> value.toDouble().takeIf { it.isFinite() } ?: 0.0
        else -> 0.0
    }

    private fun maxFiniteInArray(arr: JSONArray?): Double {
        if (arr == null || arr.length() == 0) return 0.0
        var maxVal = 0.0
        for (i in 0 until arr.length()) {
            val v = arr.optDouble(i, Double.NaN)
            if (v.isFinite() && v > maxVal) {
                maxVal = v
            }
        }
        return maxVal
    }

    /** The end of the planned speeds if they clearly go down. The first one is only the present speed. */
    private fun slowdownTargetKph(speeds: JSONArray?): Double? {
        val planned = speeds.toDoubleArray()
        return if (planned.isNotEmpty() && planned.last() < planned.first() - 0.5) planned.last() * 3.6 else null
    }

    /** Short text for an event that keeps openpilot from being engaged, or null for normal or momentary ones. */
    private fun notReadyText(event: String): String? = when (event) {
        "wrongGear", "reverseGear", "pedalPressed", "buttonCancel", "steerDisengage", "resumeBlocked" -> null
        "doorOpen" -> "DOOR OPEN"
        "seatbeltNotLatched" -> "SEATBELT"
        "parkBrake" -> "PARKING BRAKE"
        "brakeHold" -> "BRAKE HOLD"
        "espDisabled" -> "ESC OFF"
        "calibrationIncomplete", "calibrationRecalibrating" -> "CALIBRATING"
        "radarFault", "radarTempUnavailable" -> "RADAR FAULT"
        "accFaulted" -> "CRUISE FAULT"
        "wrongCarMode" -> "CRUISE OFF"
        "steerUnavailable", "steerTempUnavailable" -> "STEER FAULT"
        "belowEngageSpeed" -> "TOO SLOW"
        "tooDistracted" -> "LOCKED OUT"
        else -> OpenpilotUiState.NOT_READY
    }

    private fun parseLead(obj: JSONObject?): LeadVehicleData? {
        if (obj == null) return null
        val status = obj.optBoolean("status", false) || obj.optBoolean("present", false)
        if (!status) return LeadVehicleData(status = false)
        return LeadVehicleData(
            status = true,
            dRel = obj.optFiniteDouble("dRel", 0.0),
            vRel = obj.optFiniteDouble("vRel", 0.0),
            yRel = obj.optFiniteDouble("yRel", 0.0),
            radar = obj.optBoolean("radar", false),
        )
    }

    internal fun parsePersonality(value: Any?): DrivingPersonality? = when (value) {
        is Number -> when (value.toInt()) {
            0 -> DrivingPersonality.AGGRESSIVE
            1 -> DrivingPersonality.STANDARD
            2 -> DrivingPersonality.RELAXED
            else -> null
        }
        is String -> when (value.lowercase()) {
            "aggressive" -> DrivingPersonality.AGGRESSIVE
            "standard" -> DrivingPersonality.STANDARD
            "relaxed" -> DrivingPersonality.RELAXED
            else -> null
        }
        else -> null
    }

    internal fun parseThermalStatus(value: Any?): String = when (value) {
        is String -> when (val name = value.lowercase()) { // openpilot renamed these; the app uses the old names
            "ok" -> "green"
            "warmdeprecated" -> "yellow"
            "overheated" -> "red"
            "critical" -> "danger"
            else -> name
        }
        is Number -> when (value.toInt()) {
            0 -> "green"
            1 -> "yellow"
            2 -> "red"
            3 -> "danger"
            else -> value.toString()
        }
        else -> ""
    }

    internal fun parseLaneChangeState(value: Any?): Int = when (value) {
        is Number -> value.toInt().coerceIn(0, 3)
        is String -> when (value) {
            "preLaneChange" -> 1
            "laneChangeStarting" -> 2
            "laneChangeFinishing" -> 3
            else -> 0
        }
        else -> 0
    }

    internal fun parseLaneChangeDirection(value: Any?): Int = when (value) {
        is Number -> value.toInt().coerceIn(0, 2)
        is String -> when (value) {
            "left" -> 1
            "right" -> 2
            else -> 0
        }
        else -> 0
    }

    private fun parseAlertSize(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        is String -> when (value) {
            "small" -> OpenpilotUiState.ALERT_SIZE_SMALL
            "mid" -> OpenpilotUiState.ALERT_SIZE_MID
            "full" -> OpenpilotUiState.ALERT_SIZE_FULL
            else -> OpenpilotUiState.ALERT_SIZE_NONE
        }
        else -> OpenpilotUiState.ALERT_SIZE_NONE
    }

    private fun parseAlertStatus(value: Any?): Int = when (value) {
        is Number -> value.toInt()
        is String -> when (value) {
            "userPrompt" -> OpenpilotUiState.ALERT_STATUS_USER_PROMPT
            "critical" -> OpenpilotUiState.ALERT_STATUS_CRITICAL
            else -> OpenpilotUiState.ALERT_STATUS_NORMAL
        }
        else -> OpenpilotUiState.ALERT_STATUS_NORMAL
    }

    private fun parseCalStatus(value: Any?): String = when (value) {
        is String -> value
        is Number -> when (value.toInt()) {
            1 -> "calibrated"
            0 -> "uncalibrated"
            else -> value.toString()
        }
        else -> ""
    }

    private fun parseMadsState(value: Any?, enabled: Boolean, active: Boolean): String = when (value) {
        is String -> value.ifEmpty { if (active) "enabled" else if (enabled) "paused" else "disabled" }
        is Number -> when (value.toInt()) {
            0 -> "disabled"
            1 -> "paused"
            2 -> "enabled"
            3 -> "softDisabling"
            4 -> "overriding"
            else -> if (active) "enabled" else "disabled"
        }
        else -> when {
            active -> "enabled"
            enabled -> "paused"
            else -> "disabled"
        }
    }

    private fun parseIcbmState(obj: JSONObject): SunnypilotIcbmState {
        val state = when (val raw = obj.opt("state")) {
            is String -> raw.ifEmpty { "inactive" }
            is Number -> when (raw.toInt()) {
                0 -> "inactive"
                1 -> "preActive"
                2 -> "increasing"
                3 -> "decreasing"
                4 -> "holding"
                else -> "inactive"
            }
            else -> "inactive"
        }
        val sendBtn = when (val raw = obj.opt("sendButton")) {
            is String -> raw.ifEmpty { "none" }
            is Number -> when (raw.toInt()) {
                0 -> "none"
                1 -> "increase"
                2 -> "decrease"
                else -> "none"
            }
            else -> "none"
        }
        val vTargetMs = if (obj.has("vTarget")) obj.optFiniteDouble("vTarget", -1.0) else -1.0
        return SunnypilotIcbmState(
            available = true,
            state = state,
            sendButton = sendBtn,
            vTargetKph = if (vTargetMs > 0.0) vTargetMs * 3.6 else null,
        )
    }

    private fun parseSccState(obj: JSONObject): SunnypilotSccState {
        val vObj = obj.optJSONObject("vision")
        val mObj = obj.optJSONObject("map")

        val vState = when (val raw = vObj?.opt("state")) {
            is String -> raw.ifEmpty { "disabled" }
            is Number -> when (raw.toInt()) {
                0 -> "disabled"
                1 -> "enabled"
                2 -> "entering"
                3 -> "turning"
                4 -> "leaving"
                5 -> "overriding"
                else -> "disabled"
            }
            else -> "disabled"
        }
        val vTargetMs = if (vObj != null && vObj.has("vTarget")) vObj.optFiniteDouble("vTarget", -1.0) else -1.0

        val mState = when (val raw = mObj?.opt("state")) {
            is String -> raw.ifEmpty { "disabled" }
            is Number -> when (raw.toInt()) {
                0 -> "disabled"
                1 -> "enabled"
                2 -> "turning"
                3 -> "overriding"
                else -> "disabled"
            }
            else -> "disabled"
        }
        val mTargetMs = if (mObj != null && mObj.has("vTarget")) mObj.optFiniteDouble("vTarget", -1.0) else -1.0

        return SunnypilotSccState(
            visionEnabled = vObj?.optBoolean("enabled", false) ?: false,
            visionActive = vObj?.optBoolean("active", false) ?: false,
            visionState = vState,
            visionTargetKph = if (vTargetMs > 0.0) vTargetMs * 3.6 else null,
            visionCurrentLatAccel = vObj?.optFiniteDouble("currentLateralAccel", 0.0) ?: 0.0,
            visionMaxPredLatAccel = vObj?.optFiniteDouble("maxPredictedLateralAccel", 0.0) ?: 0.0,
            mapEnabled = mObj?.optBoolean("enabled", false) ?: false,
            mapActive = mObj?.optBoolean("active", false) ?: false,
            mapState = mState,
            mapTargetKph = if (mTargetMs > 0.0) mTargetMs * 3.6 else null,
        )
    }

    private fun parseLongPlanSourceSp(value: Any?): String = when (value) {
        is String -> value
        is Number -> when (value.toInt()) {
            0 -> "cruise"
            1 -> "sccVision"
            2 -> "sccMap"
            3 -> "speedLimitAssist"
            else -> ""
        }
        else -> ""
    }

    private fun parseSpeedLimitSource(value: Any?): String = when (value) {
        is String -> value.ifEmpty { "none" }
        is Number -> when (value.toInt()) {
            0 -> "none"
            1 -> "car"
            2 -> "map"
            else -> "none"
        }
        else -> "none"
    }

    private fun parseSpeedLimitAssistState(value: Any?): String = when (value) {
        is String -> value.ifEmpty { "disabled" }
        is Number -> when (value.toInt()) {
            0 -> "disabled"
            1 -> "inactive"
            2 -> "preActive"
            3 -> "pending"
            4 -> "adapting"
            5 -> "active"
            else -> "disabled"
        }
        else -> "disabled"
    }

    private fun parseTurnDirection(value: Any?): String = when (value) {
        is String -> value.ifEmpty { "none" }
        is Number -> when (value.toInt()) {
            1 -> "turnLeft"
            2 -> "turnRight"
            else -> "none"
        }
        else -> "none"
    }

    private fun parseModelRunner(value: Any?): String = when (value) {
        is String -> value
        is Number -> when (value.toInt()) {
            0 -> "snpe"
            1 -> "tinygrad"
            2 -> "stock"
            else -> ""
        }
        else -> ""
    }

    companion object {
        private const val MAX_BUFFER_SIZE = 256 * 1024

        private fun isJsonTokenBoundary(c: Char): Boolean {
            return c == ':' || c == ',' || c == '[' || c == ']' || c == '{' || c == '}' || c.isWhitespace()
        }

        internal fun sanitizeNonFiniteNumbers(raw: String): String {
            if (!raw.contains("NaN") && !raw.contains("Infinity")) {
                return raw
            }
            val len = raw.length
            val sb = StringBuilder(len)
            var inString = false
            var escaped = false
            var i = 0
            while (i < len) {
                val c = raw[i]
                if (inString) {
                    sb.append(c)
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                    i++
                    continue
                }
                if (c == '"') {
                    inString = true
                    sb.append(c)
                    i++
                    continue
                }
                val prevOk = i == 0 || isJsonTokenBoundary(raw[i - 1])
                if (prevOk) {
                    when {
                        (c == '-' || c == '+') && raw.startsWith("Infinity", i + 1) &&
                            (i + 9 == len || isJsonTokenBoundary(raw[i + 9])) -> {
                            sb.append("null")
                            i += 9
                            continue
                        }
                        c == 'I' && raw.startsWith("Infinity", i) &&
                            (i + 8 == len || isJsonTokenBoundary(raw[i + 8])) -> {
                            sb.append("null")
                            i += 8
                            continue
                        }
                        c == 'N' && raw.startsWith("NaN", i) &&
                            (i + 3 == len || isJsonTokenBoundary(raw[i + 3])) -> {
                            sb.append("null")
                            i += 3
                            continue
                        }
                    }
                }
                sb.append(c)
                i++
            }
            return sb.toString()
        }

        private fun JSONObject.optFiniteDouble(key: String, fallback: Double): Double {
            if (!has(key) || isNull(key)) return fallback
            val value = optDouble(key, fallback)
            return if (value.isFinite()) value else fallback
        }

        private fun JSONArray?.toDoubleArray(expectedSize: Int = -1): DoubleArray {
            if (this == null) {
                return if (expectedSize > 0) DoubleArray(expectedSize) else DoubleArray(0)
            }
            val size = if (expectedSize > 0) expectedSize else length()
            val out = DoubleArray(size)
            val limit = minOf(size, length())
            for (i in 0 until limit) {
                val v = optDouble(i, 0.0)
                out[i] = if (v.isFinite()) v else 0.0
            }
            return out
        }
    }
}
