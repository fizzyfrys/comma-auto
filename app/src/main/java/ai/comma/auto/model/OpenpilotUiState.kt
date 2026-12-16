package ai.comma.auto.model

import kotlin.math.max

const val SET_SPEED_NA = 255.0
const val KM_TO_MILE = 0.621371
const val MS_TO_KPH = 3.6
const val MS_TO_MPH = 2.23694

enum class EngagementStatus {
    DISENGAGED,
    ENGAGED,
    OVERRIDE,
}

enum class CameraStreamType(val wireName: String, val label: String) {
    ROAD("road", "ROAD"),
    WIDE_ROAD("wideRoad", "WIDE"),
}

enum class CameraMode(val displayName: String) {
    AUTO("Auto"),
    ROAD("Road"),
    WIDE_ROAD("Wide");

    fun next(): CameraMode = when (this) {
        AUTO -> ROAD
        ROAD -> WIDE_ROAD
        WIDE_ROAD -> AUTO
    }
}

enum class PathColorTheme(val displayName: String) {
    STOCK_GREEN("Stock Green"),
    SUNNY_CYAN("Sunny Cyan"),
    DRAGON_RAINBOW("Dragon Rainbow");

    fun next(): PathColorTheme = when (this) {
        STOCK_GREEN -> SUNNY_CYAN
        SUNNY_CYAN -> DRAGON_RAINBOW
        DRAGON_RAINBOW -> STOCK_GREEN
    }
}

enum class ConnectionPhase(val label: String) {
    DISCONNECTED("Disconnected"),
    DISCOVERING("Discovering"),
    CONNECTING("Connecting"),
    CONNECTED("Live"),
    DEMO_SIMULATION("Demo Sim"),
}

data class LeadVehicleData(
    val status: Boolean = false,
    val dRel: Double = 0.0,
    val vRel: Double = 0.0,
    val yRel: Double = 0.0,
)

data class OpenpilotUiSnapshot(
    val phase: ConnectionPhase,
    val status: EngagementStatus,
    val started: Boolean,
    val vEgo: Double,
    val vEgoCluster: Double,
    val vCruiseCluster: Double,
    val vEgoClusterSeen: Boolean,
    val steeringAngleDeg: Double,
    val vCruiseDeprecated: Double,
    val enabled: Boolean,
    val experimentalMode: Boolean,
    val alertText1: String,
    val alertText2: String,
    val alertSize: Int,
    val alertStatus: Int,
    val openpilotState: String,
    val pathX: DoubleArray,
    val pathY: DoubleArray,
    val pathZ: DoubleArray,
    val laneLineX: Array<DoubleArray>,
    val laneLineY: Array<DoubleArray>,
    val laneLineZ: Array<DoubleArray>,
    val laneLineProbs: DoubleArray,
    val roadEdgeX: Array<DoubleArray>,
    val roadEdgeY: Array<DoubleArray>,
    val roadEdgeZ: Array<DoubleArray>,
    val roadEdgeStds: DoubleArray,
    val accelerationX: DoubleArray,
    val rpyCalib: DoubleArray,
    val wideFromDeviceEuler: DoubleArray,
    val calStatus: String,
    val calibHeight: DoubleArray,
    val leadOne: LeadVehicleData?,
    val leadTwo: LeadVehicleData?,
    val allowThrottle: Boolean,
    val throttleBlend: Double,
    val longActive: Boolean,
    val vTargetKph: Double?,
    val longitudinalPlanSource: String,
    val deviceType: String,
    val sensor: String,
    val maxTempC: Double,
    val isMetric: Boolean,
    val streamType: CameraStreamType,
    val cameraMode: CameraMode,
    val pathTheme: PathColorTheme,
    val isConnected: Boolean,
    val activeHost: String?,
    val activePort: Int,
    val telemetryFps: Int,
    val videoFps: Int,
    val connectionLog: List<String>,
    val version: Long,
) {
    val displaySpeed: Double
        get() {
            val rawMs = if (vEgoClusterSeen) vEgoCluster else vEgo
            val factor = if (isMetric) MS_TO_KPH else MS_TO_MPH
            return max(0.0, rawMs * factor)
        }

    val rawCruiseKph: Double
        get() {
            val cluster = vCruiseCluster
            return if (cluster > 0.0 && cluster < SET_SPEED_NA) cluster else vCruiseDeprecated
        }

    val isCruiseAvailable: Boolean
        get() = vCruiseCluster >= 0.0 || vCruiseDeprecated > 0.0

    val isCruiseSet: Boolean
        get() = rawCruiseKph > 0.0 && rawCruiseKph < SET_SPEED_NA - 0.5

    val setSpeed: Double
        get() {
            if (!isCruiseSet) return 0.0
            val kph = displayedSetSpeedKph()
            return if (isMetric) kph else kph * KM_TO_MILE
        }

    /**
     * RiView-inspired active target speed display: when longitudinal control is active
     * and the planner targets a lower speed (curve/SCC/speed-limit assist), surface it cleanly.
     */
    val hasActiveReducedTarget: Boolean
        get() {
            val target = vTargetKph ?: return false
            return longActive &&
                longitudinalPlanSource.isNotEmpty() &&
                longitudinalPlanSource != "cruise" &&
                target > 0.0 &&
                target < rawCruiseKph - 0.5
        }

    fun displayedSetSpeedKph(): Double {
        val cruise = rawCruiseKph
        if (hasActiveReducedTarget) {
            val target = vTargetKph ?: cruise
            return minOf(cruise, target)
        }
        return cruise
    }
}

class OpenpilotUiState {
    private val lock = Any()
    private val listeners = LinkedHashSet<() -> Unit>()

    private var phase: ConnectionPhase = ConnectionPhase.DISCONNECTED
    private var status: EngagementStatus = EngagementStatus.DISENGAGED
    private var started: Boolean = false

    private var vEgo: Double = 0.0
    private var vEgoCluster: Double = 0.0
    private var vCruiseCluster: Double = 0.0
    private var vEgoClusterSeen: Boolean = false
    private var steeringAngleDeg: Double = 0.0
    private var vCruiseDeprecated: Double = 0.0

    private var enabled: Boolean = false
    private var experimentalMode: Boolean = false
    private var alertText1: String = ""
    private var alertText2: String = ""
    private var alertSize: Int = ALERT_SIZE_NONE
    private var alertStatus: Int = ALERT_STATUS_NORMAL
    private var openpilotState: String = ""

    private var pathX: DoubleArray = DoubleArray(0)
    private var pathY: DoubleArray = DoubleArray(0)
    private var pathZ: DoubleArray = DoubleArray(0)

    private var laneLineX: Array<DoubleArray> = Array(4) { DoubleArray(0) }
    private var laneLineY: Array<DoubleArray> = Array(4) { DoubleArray(0) }
    private var laneLineZ: Array<DoubleArray> = Array(4) { DoubleArray(0) }
    private var laneLineProbs: DoubleArray = DoubleArray(4)

    private var roadEdgeX: Array<DoubleArray> = Array(2) { DoubleArray(0) }
    private var roadEdgeY: Array<DoubleArray> = Array(2) { DoubleArray(0) }
    private var roadEdgeZ: Array<DoubleArray> = Array(2) { DoubleArray(0) }
    private var roadEdgeStds: DoubleArray = DoubleArray(2)

    private var accelerationX: DoubleArray = DoubleArray(0)

    private var rpyCalib: DoubleArray = DoubleArray(0)
    private var wideFromDeviceEuler: DoubleArray = DoubleArray(0)
    private var calStatus: String = ""
    private var calibHeight: DoubleArray = DoubleArray(0)

    private var leadOne: LeadVehicleData? = null
    private var leadTwo: LeadVehicleData? = null

    private var allowThrottle: Boolean = true
    private var throttleBlend: Double = 1.0

    private var longActive: Boolean = false
    private var vTargetKph: Double? = null
    private var longitudinalPlanSource: String = ""

    private var deviceType: String = ""
    private var sensor: String = ""
    private var maxTempC: Double = 0.0

    private var isMetric: Boolean = false
    private var streamType: CameraStreamType = CameraStreamType.ROAD
    private var cameraMode: CameraMode = CameraMode.AUTO
    private var pathTheme: PathColorTheme = PathColorTheme.STOCK_GREEN
    private var isConnected: Boolean = false
    private var activeHost: String? = null
    private var activePort: Int = 5001
    private var telemetryFps: Int = 0
    private var videoFps: Int = 0
    private val connectionLog = ArrayDeque<String>(MAX_LOG_LINES)
    private var version: Long = 0L

    fun addListener(listener: () -> Unit) {
        synchronized(lock) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: () -> Unit) {
        synchronized(lock) {
            listeners.remove(listener)
        }
    }

    private fun dispatchListeners() {
        val copy: List<() -> Unit>
        synchronized(lock) {
            version++
            copy = listeners.toList()
        }
        for (listener in copy) {
            listener()
        }
    }

    fun notifyNow() {
        dispatchListeners()
    }

    fun snapshot(): OpenpilotUiSnapshot = synchronized(lock) {
        OpenpilotUiSnapshot(
            phase = phase,
            status = status,
            started = started,
            vEgo = vEgo,
            vEgoCluster = vEgoCluster,
            vCruiseCluster = vCruiseCluster,
            vEgoClusterSeen = vEgoClusterSeen,
            steeringAngleDeg = steeringAngleDeg,
            vCruiseDeprecated = vCruiseDeprecated,
            enabled = enabled,
            experimentalMode = experimentalMode,
            alertText1 = alertText1,
            alertText2 = alertText2,
            alertSize = alertSize,
            alertStatus = alertStatus,
            openpilotState = openpilotState,
            pathX = pathX.copyOf(),
            pathY = pathY.copyOf(),
            pathZ = pathZ.copyOf(),
            laneLineX = Array(4) { i -> laneLineX[i].copyOf() },
            laneLineY = Array(4) { i -> laneLineY[i].copyOf() },
            laneLineZ = Array(4) { i -> laneLineZ[i].copyOf() },
            laneLineProbs = laneLineProbs.copyOf(),
            roadEdgeX = Array(2) { i -> roadEdgeX[i].copyOf() },
            roadEdgeY = Array(2) { i -> roadEdgeY[i].copyOf() },
            roadEdgeZ = Array(2) { i -> roadEdgeZ[i].copyOf() },
            roadEdgeStds = roadEdgeStds.copyOf(),
            accelerationX = accelerationX.copyOf(),
            rpyCalib = rpyCalib.copyOf(),
            wideFromDeviceEuler = wideFromDeviceEuler.copyOf(),
            calStatus = calStatus,
            calibHeight = calibHeight.copyOf(),
            leadOne = leadOne,
            leadTwo = leadTwo,
            allowThrottle = allowThrottle,
            throttleBlend = throttleBlend,
            longActive = longActive,
            vTargetKph = vTargetKph,
            longitudinalPlanSource = longitudinalPlanSource,
            deviceType = deviceType,
            sensor = sensor,
            maxTempC = maxTempC,
            isMetric = isMetric,
            streamType = streamType,
            cameraMode = cameraMode,
            pathTheme = pathTheme,
            isConnected = isConnected,
            activeHost = activeHost,
            activePort = activePort,
            telemetryFps = telemetryFps,
            videoFps = videoFps,
            connectionLog = connectionLog.toList(),
            version = version,
        )
    }

    fun addConnectionStatus(line: String) {
        synchronized(lock) {
            if (connectionLog.size >= MAX_LOG_LINES) {
                connectionLog.removeFirst()
            }
            connectionLog.addLast(line)
        }
        dispatchListeners()
    }

    fun setConnectionState(
        phase: ConnectionPhase,
        connected: Boolean,
        host: String? = null,
        port: Int = 5001,
    ) {
        synchronized(lock) {
            this.phase = phase
            this.isConnected = connected
            if (host != null) this.activeHost = host
            this.activePort = port
            if (!connected && phase == ConnectionPhase.DISCONNECTED) {
                this.telemetryFps = 0
                this.videoFps = 0
            }
        }
        dispatchListeners()
    }

    fun setPreferences(
        isMetric: Boolean? = null,
        cameraMode: CameraMode? = null,
        pathTheme: PathColorTheme? = null,
    ) {
        synchronized(lock) {
            if (isMetric != null) this.isMetric = isMetric
            if (cameraMode != null) {
                this.cameraMode = cameraMode
                this.streamType = when (cameraMode) {
                    CameraMode.ROAD -> CameraStreamType.ROAD
                    CameraMode.WIDE_ROAD -> CameraStreamType.WIDE_ROAD
                    CameraMode.AUTO -> this.streamType
                }
            }
            if (pathTheme != null) this.pathTheme = pathTheme
        }
        dispatchListeners()
    }

    fun setStreamType(type: CameraStreamType) {
        synchronized(lock) {
            if (this.streamType == type) return
            this.streamType = type
        }
        dispatchListeners()
    }

    fun updateFps(telemetryFps: Int? = null, videoFps: Int? = null) {
        synchronized(lock) {
            if (telemetryFps != null) this.telemetryFps = telemetryFps
            if (videoFps != null) this.videoFps = videoFps
        }
    }

    fun resetTelemetry() {
        synchronized(lock) {
            status = EngagementStatus.DISENGAGED
            started = false
            vEgo = 0.0
            vEgoCluster = 0.0
            vCruiseCluster = 0.0
            vEgoClusterSeen = false
            steeringAngleDeg = 0.0
            vCruiseDeprecated = 0.0
            enabled = false
            experimentalMode = false
            alertText1 = ""
            alertText2 = ""
            alertSize = ALERT_SIZE_NONE
            alertStatus = ALERT_STATUS_NORMAL
            openpilotState = ""
            pathX = DoubleArray(0)
            pathY = DoubleArray(0)
            pathZ = DoubleArray(0)
            laneLineX = Array(4) { DoubleArray(0) }
            laneLineY = Array(4) { DoubleArray(0) }
            laneLineZ = Array(4) { DoubleArray(0) }
            laneLineProbs = DoubleArray(4)
            roadEdgeX = Array(2) { DoubleArray(0) }
            roadEdgeY = Array(2) { DoubleArray(0) }
            roadEdgeZ = Array(2) { DoubleArray(0) }
            roadEdgeStds = DoubleArray(2)
            accelerationX = DoubleArray(0)
            rpyCalib = DoubleArray(0)
            wideFromDeviceEuler = DoubleArray(0)
            calStatus = ""
            calibHeight = DoubleArray(0)
            leadOne = null
            leadTwo = null
            allowThrottle = true
            throttleBlend = 1.0
            longActive = false
            vTargetKph = null
            longitudinalPlanSource = ""
            telemetryFps = 0
            videoFps = 0
        }
        dispatchListeners()
    }

    fun applyCarState(
        vEgo: Double,
        vEgoCluster: Double,
        vCruiseCluster: Double,
        steeringAngleDeg: Double = 0.0,
    ) {
        synchronized(lock) {
            this.vEgo = vEgo
            this.vEgoCluster = vEgoCluster
            this.vCruiseCluster = vCruiseCluster
            this.steeringAngleDeg = steeringAngleDeg
            if (!this.vEgoClusterSeen && vEgoCluster != 0.0) {
                this.vEgoClusterSeen = true
            }
        }
    }

    fun applySelfdriveState(
        enabled: Boolean,
        experimentalMode: Boolean,
        alertText1: String,
        alertText2: String,
        alertSize: Int,
        alertStatus: Int,
        openpilotState: String,
    ) {
        synchronized(lock) {
            this.enabled = enabled
            this.experimentalMode = experimentalMode
            this.alertText1 = alertText1
            this.alertText2 = alertText2
            this.alertSize = alertSize
            this.alertStatus = alertStatus
            this.openpilotState = openpilotState
            this.started = true
            this.status = when {
                openpilotState == "preEnabled" || openpilotState == "overriding" -> EngagementStatus.OVERRIDE
                enabled -> EngagementStatus.ENGAGED
                else -> EngagementStatus.DISENGAGED
            }
        }
    }

    fun applyControlsState(vCruiseDeprecated: Double) {
        synchronized(lock) {
            this.vCruiseDeprecated = vCruiseDeprecated
        }
    }

    fun applyModelV2(
        pathX: DoubleArray,
        pathY: DoubleArray,
        pathZ: DoubleArray,
        laneLineX: Array<DoubleArray>,
        laneLineY: Array<DoubleArray>,
        laneLineZ: Array<DoubleArray>,
        laneLineProbs: DoubleArray,
        roadEdgeX: Array<DoubleArray>,
        roadEdgeY: Array<DoubleArray>,
        roadEdgeZ: Array<DoubleArray>,
        roadEdgeStds: DoubleArray,
        accelerationX: DoubleArray,
    ) {
        synchronized(lock) {
            this.pathX = pathX
            this.pathY = pathY
            this.pathZ = pathZ
            this.laneLineX = laneLineX
            this.laneLineY = laneLineY
            this.laneLineZ = laneLineZ
            this.laneLineProbs = laneLineProbs
            this.roadEdgeX = roadEdgeX
            this.roadEdgeY = roadEdgeY
            this.roadEdgeZ = roadEdgeZ
            this.roadEdgeStds = roadEdgeStds
            this.accelerationX = accelerationX

            val target = if (allowThrottle) 1.0 else 0.0
            val alpha = 0.05 / (0.25 + 0.05) // 20 Hz model rate, tau = 0.25s
            throttleBlend += alpha * (target - throttleBlend)
        }
        dispatchListeners()
    }

    fun applyLiveCalibration(
        rpyCalib: DoubleArray,
        wideFromDeviceEuler: DoubleArray,
        calStatus: String,
        calibHeight: DoubleArray,
    ) {
        synchronized(lock) {
            this.rpyCalib = rpyCalib
            this.wideFromDeviceEuler = wideFromDeviceEuler
            this.calStatus = calStatus
            this.calibHeight = calibHeight
        }
    }

    fun applyRadarState(leadOne: LeadVehicleData?, leadTwo: LeadVehicleData?) {
        synchronized(lock) {
            this.leadOne = leadOne
            this.leadTwo = leadTwo
        }
    }

    fun applyLongitudinalPlan(allowThrottle: Boolean) {
        synchronized(lock) {
            this.allowThrottle = allowThrottle
        }
    }

    fun applyLongitudinalPlanSP(vTargetKph: Double?, source: String) {
        synchronized(lock) {
            this.vTargetKph = vTargetKph
            this.longitudinalPlanSource = source
        }
    }

    fun applyCarControl(longActive: Boolean) {
        synchronized(lock) {
            this.longActive = longActive
        }
    }

    fun applyOpviewParams(isMetric: Boolean?) {
        if (isMetric == null) return
        synchronized(lock) {
            this.isMetric = isMetric
        }
    }

    fun applyDeviceState(deviceType: String, maxTempC: Double) {
        synchronized(lock) {
            if (deviceType.isNotEmpty()) this.deviceType = deviceType
            if (maxTempC > 0.0) this.maxTempC = maxTempC
        }
    }

    fun applyRoadCameraState(sensor: String) {
        if (sensor.isEmpty()) return
        synchronized(lock) {
            this.sensor = sensor
        }
    }

    companion object {
        const val MAX_LOG_LINES = 8

        const val ALERT_SIZE_NONE = 0
        const val ALERT_SIZE_SMALL = 1
        const val ALERT_SIZE_MID = 2
        const val ALERT_SIZE_FULL = 3

        const val ALERT_STATUS_NORMAL = 0
        const val ALERT_STATUS_USER_PROMPT = 1
        const val ALERT_STATUS_CRITICAL = 2
    }
}
