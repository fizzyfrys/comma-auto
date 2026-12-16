package ai.comma.auto.protocol

import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.OpenpilotUiState
import org.json.JSONArray
import org.json.JSONObject

class CerealJsonAdapter(
    private val onDisconnectMessage: ((String) -> Unit)? = null,
) {
    private val buffer = StringBuilder()

    fun reset() {
        buffer.setLength(0)
    }

    fun apply(state: OpenpilotUiState, rawMessage: String): Boolean {
        if (rawMessage.isEmpty()) return false
        if (buffer.length + rawMessage.length > MAX_BUFFER_SIZE) {
            buffer.setLength(0)
            return false
        }
        buffer.append(rawMessage)

        var didUpdate = false
        var remaining = buffer.toString()

        while (true) {
            val boundary = remaining.indexOf("}{")
            if (boundary == -1) break
            val jsonPart = remaining.substring(0, boundary + 1)
            if (tryApply(state, jsonPart)) {
                didUpdate = true
            }
            remaining = remaining.substring(boundary + 1)
        }

        val trimmed = remaining.trim()
        if (trimmed.isNotEmpty() && trimmed.endsWith("}")) {
            if (tryApply(state, trimmed)) {
                didUpdate = true
            }
            remaining = ""
        }

        buffer.setLength(0)
        if (remaining.isNotEmpty()) {
            buffer.append(remaining)
        }
        return didUpdate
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

            val data = root.optJSONObject("data") ?: return false
            dispatch(state, type, data)
        } catch (_: Exception) {
            false
        }
    }

    private fun dispatch(state: OpenpilotUiState, type: String, data: JSONObject): Boolean {
        return when (type) {
            "carState" -> {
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
                )
                false
            }

            "selfdriveStateSP" -> {
                val madsObj = data.optJSONObject("mads")
                val madsEnabled = madsObj?.optBoolean("enabled", false)
                    ?: data.optBoolean("madsEnabled", false)
                val madsActive = madsObj?.optBoolean("active", false)
                    ?: data.optBoolean("madsActive", false)
                state.applySelfdriveStateSP(
                    madsEnabled = madsEnabled,
                    madsActive = madsActive,
                )
                false
            }

            "controlsState" -> {
                val vCruise = if (data.has("vCruiseCluster")) {
                    data.optFiniteDouble("vCruiseCluster", 0.0)
                } else {
                    data.optFiniteDouble("vCruise", 0.0)
                }
                state.applyControlsState(vCruise)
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

                val meta = data.optJSONObject("meta")
                if (meta != null) {
                    state.applyModelMeta(
                        laneChangeState = parseLaneChangeState(meta.opt("laneChangeState")),
                        direction = parseLaneChangeDirection(meta.opt("laneChangeDirection")),
                    )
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
                )
                true
            }

            "liveCalibration" -> {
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
                val plannedSpeedKph = minPositiveFiniteSpeedKph(data.optJSONArray("speeds"))
                state.applyLongitudinalPlan(
                    allowThrottle = data.optBoolean("allowThrottle", true),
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
                state.applyDriverMonitoring(
                    faceDetected = data.optBoolean("faceDetected", true),
                    isDistracted = data.optBoolean("isDistracted", false),
                    awareness = data.optFiniteDouble("awarenessStatus", 1.0),
                    isActiveMode = data.optBoolean("isActiveMode", false),
                    sleepWarning = sleepWarning,
                )
                false
            }

            "longitudinalPlanSP" -> {
                val vTargetMs = if (data.has("vTarget")) data.optFiniteDouble("vTarget", -1.0) else -1.0
                val vTargetKph = if (vTargetMs > 0.0) vTargetMs * 3.6 else null
                val source = data.optString("longitudinalPlanSource", "")
                state.applyLongitudinalPlanSP(vTargetKph = vTargetKph, source = source)
                false
            }

            "carControl" -> {
                val actuators = data.optJSONObject("actuators")
                val accel = actuators?.optFiniteDouble("accel", 0.0) ?: 0.0
                state.applyCarControl(
                    longActive = data.optBoolean("longActive", false),
                    latActive = data.optBoolean("latActive", false),
                    actuatorsAccel = accel,
                )
                false
            }

            "opviewParams" -> {
                val isMetric = if (data.has("IsMetric")) {
                    data.optBoolean("IsMetric", false)
                } else if (data.has("isMetric")) {
                    data.optBoolean("isMetric", false)
                } else {
                    null
                }
                state.applyOpviewParams(isMetric)
                false
            }

            "deviceState" -> {
                val deviceType = data.optString("deviceType", "")
                val maxTempC = data.optFiniteDouble("maxTempC", 0.0)
                val thermalStatus = parseThermalStatus(data.opt("thermalStatus"))
                val networkType = data.optString("networkType", "")
                val memoryUsagePercent = data.optInt("memoryUsagePercent", 0)
                state.applyDeviceState(
                    deviceType = deviceType,
                    maxTempC = maxTempC,
                    thermalStatus = thermalStatus,
                    networkType = networkType,
                    memoryUsagePercent = memoryUsagePercent,
                )
                false
            }

            "roadCameraState" -> {
                state.applyRoadCameraState(data.optString("sensor", ""))
                false
            }

            else -> false
        }
    }

    private fun minPositiveFiniteSpeedKph(speeds: JSONArray?): Double? {
        if (speeds == null || speeds.length() == 0) return null
        var minMs = Double.POSITIVE_INFINITY
        for (i in 0 until speeds.length()) {
            val v = speeds.optDouble(i, Double.NaN)
            if (v.isFinite() && v > 0.0 && v < minMs) {
                minMs = v
            }
        }
        return if (minMs.isFinite()) minMs * 3.6 else null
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
        is String -> value.lowercase()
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

    companion object {
        private const val MAX_BUFFER_SIZE = 256 * 1024
        private val NON_FINITE_REGEX = Regex("""\b(?:-?Infinity|NaN)\b""")

        internal fun sanitizeNonFiniteNumbers(raw: String): String {
            return if (raw.contains("NaN") || raw.contains("Infinity")) {
                NON_FINITE_REGEX.replace(raw, "null")
            } else {
                raw
            }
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
