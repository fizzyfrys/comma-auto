package ai.comma.auto.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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
    DRIVER("driver", "DRIVER"),
}

enum class CameraMode(val displayName: String) {
    AUTO("Auto"),
    ROAD("Road"),
    WIDE_ROAD("Wide"),
    DRIVER("Driver");

    fun next(): CameraMode = when (this) {
        AUTO -> ROAD
        ROAD -> WIDE_ROAD
        WIDE_ROAD -> DRIVER
        DRIVER -> AUTO
    }
}

/** openpilot driving personality; [bars] mirrors the follow-distance bars on the comma UI. */
enum class DrivingPersonality(val label: String, val bars: Int) {
    AGGRESSIVE("AGGRESSIVE", 1),
    STANDARD("STANDARD", 2),
    RELAXED("RELAXED", 3),
}

/** FULL shows every glanceable widget, MINIMAL keeps only speed, MAX, safety cues and alerts. */
enum class HudLayout(val displayName: String) {
    FULL("Full"),
    MINIMAL("Minimal");

    fun next(): HudLayout = if (this == FULL) MINIMAL else FULL
}

enum class NightMode(val displayName: String) {
    OFF("Off"),
    AUTO("Auto"),
    ALWAYS("Always");

    fun next(): NightMode = when (this) {
        OFF -> AUTO
        AUTO -> ALWAYS
        ALWAYS -> OFF
    }
}

/**
 * openpilot 1.0 made end-to-end speed control ("autospeed", formerly Experimental Mode)
 * standard and always on, with the set speed acting as a maximum. LEGACY keeps the
 * pre-1.0 behaviour where Experimental Mode is an explicit per-drive toggle.
 */
enum class OpenpilotGeneration(val displayName: String) {
    V1_AUTOSPEED("1.0+ Autospeed"),
    LEGACY("Legacy 0.9–0.11");

    fun next(): OpenpilotGeneration = if (this == V1_AUTOSPEED) LEGACY else V1_AUTOSPEED
}

enum class PathColorTheme(val displayName: String) {
    AUTOSPEED("1.0 Autospeed"),
    STOCK_GREEN("Stock Green"),
    SUNNY_CYAN("Sunny Cyan"),
    DRAGON_RAINBOW("Dragon Rainbow");

    fun next(): PathColorTheme = when (this) {
        AUTOSPEED -> STOCK_GREEN
        STOCK_GREEN -> SUNNY_CYAN
        SUNNY_CYAN -> DRAGON_RAINBOW
        DRAGON_RAINBOW -> AUTOSPEED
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
    val personality: DrivingPersonality? = null,
    val leftBlinker: Boolean = false,
    val rightBlinker: Boolean = false,
    val leftBlindspot: Boolean = false,
    val rightBlindspot: Boolean = false,
    val aEgo: Double = 0.0,
    val standstill: Boolean = false,
    val gasPressed: Boolean = false,
    val brakePressed: Boolean = false,
    val dmSeen: Boolean = false,
    val dmFaceDetected: Boolean = true,
    val dmDistracted: Boolean = false,
    val dmAwareness: Double = 1.0,
    val shouldStop: Boolean = false,
    val aTarget: Double = 0.0,
    val laneChangeState: Int = 0,
    val laneChangeDirection: Int = 0,
    val hudLayout: HudLayout = HudLayout.FULL,
    val nightMode: NightMode = NightMode.OFF,
    val generation: OpenpilotGeneration = OpenpilotGeneration.V1_AUTOSPEED,
    val carControlSeen: Boolean = false,
    val latActive: Boolean = false,
    val actuatorsAccel: Double = 0.0,
    val madsEnabled: Boolean = false,
    val madsActive: Boolean = false,
    val fcw: Boolean = false,
    val plannedSpeedKph: Double? = null,
    val stockPlanSource: String = "",
    val dmIsActiveMode: Boolean = false,
    val dmSleepWarning: Boolean = false,
    val calPerc: Int = 100,
    val thermalStatus: String = "",
    val networkType: String = "",
    val memoryUsagePercent: Int = 0,
) {
    val friendlyDeviceName: String
        get() = when (deviceType.lowercase()) {
            "mici" -> "comma 4"
            "tizi" -> "comma 3X"
            "tici" -> "comma 3"
            "pc" -> "PC"
            else -> deviceType
        }

    val isMadsLatOnly: Boolean
        get() = !enabled && (madsActive || (carControlSeen && latActive && !longActive))

    val isStockAccLong: Boolean
        get() = enabled && carControlSeen && latActive && !longActive

    val hasOpenpilotLong: Boolean
        get() = !isStockAccLong &&
            !isMadsLatOnly &&
            (longActive || !carControlSeen || experimentalMode || stockPlanSource == "e2e")

    /** True when the end-to-end planner is choosing speed (always on in 1.0+). */
    val autospeedActive: Boolean
        get() = (generation == OpenpilotGeneration.V1_AUTOSPEED && hasOpenpilotLong) ||
            experimentalMode ||
            stockPlanSource == "e2e"

    /** Pre-1.0 per-drive Experimental Mode (drives the orange EXP styling). */
    val legacyExperimental: Boolean
        get() = generation == OpenpilotGeneration.LEGACY && experimentalMode

    val isEngaged: Boolean
        get() = status != EngagementStatus.DISENGAGED

    val isStopping: Boolean
        get() = autospeedActive && isEngaged && shouldStop && !standstill

    val isStopped: Boolean
        get() = isEngaged && standstill

    val effectiveAccelMs2: Double
        get() = when {
            abs(aEgo) > 0.01 -> aEgo
            abs(actuatorsAccel) > 0.01 -> actuatorsAccel
            else -> aTarget
        }

    val autospeedTargetDisplay: Int?
        get() {
            if (!autospeedActive || !isEngaged || hasActiveReducedTarget || isStopped || isStopping || !isCruiseSet) {
                return null
            }
            val planned = plannedSpeedKph ?: return null
            if (planned > 1.0 && planned < rawCruiseKph - 5.0) {
                val converted = if (isMetric) planned else planned * KM_TO_MILE
                return converted.roundToInt()
            }
            return null
        }

    val isCalibrating: Boolean
        get() = calStatus.isNotEmpty() && calStatus != "calibrated"

    val effectiveAlertText1: String
        get() = when {
            alertSize != OpenpilotUiState.ALERT_SIZE_NONE && alertText1.isNotEmpty() -> alertText1
            fcw -> "BRAKE!"
            dmSleepWarning -> "Sleep Detected"
            else -> ""
        }

    val effectiveAlertText2: String
        get() = when {
            alertSize != OpenpilotUiState.ALERT_SIZE_NONE && alertText1.isNotEmpty() -> alertText2
            fcw -> "Forward Collision Warning"
            dmSleepWarning -> "Always-on driver monitoring warning"
            else -> ""
        }

    val effectiveAlertSize: Int
        get() = when {
            alertSize != OpenpilotUiState.ALERT_SIZE_NONE && alertText1.isNotEmpty() -> alertSize
            fcw || dmSleepWarning -> OpenpilotUiState.ALERT_SIZE_MID
            else -> OpenpilotUiState.ALERT_SIZE_NONE
        }

    val effectiveAlertStatus: Int
        get() = when {
            alertSize != OpenpilotUiState.ALERT_SIZE_NONE && alertText1.isNotEmpty() -> alertStatus
            fcw -> OpenpilotUiState.ALERT_STATUS_CRITICAL
            dmSleepWarning -> OpenpilotUiState.ALERT_STATUS_USER_PROMPT
            else -> OpenpilotUiState.ALERT_STATUS_NORMAL
        }

    /** Time gap to the primary lead in seconds, or null when not meaningful. */
    val leadTimeGapSec: Double?
        get() {
            val lead = leadOne ?: return null
            if (!lead.status || vEgo < 2.0) return null
            return lead.dRel / vEgo
        }

    val isLaneChanging: Boolean
        get() = laneChangeState > 0 && laneChangeDirection > 0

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
    private var pathTheme: PathColorTheme = PathColorTheme.AUTOSPEED
    private var isConnected: Boolean = false
    private var activeHost: String? = null
    private var activePort: Int = 5001
    private var telemetryFps: Int = 0
    private var videoFps: Int = 0
    private val connectionLog = ArrayDeque<String>(MAX_LOG_LINES)
    private var version: Long = 0L

    private var personality: DrivingPersonality? = null
    private var leftBlinker: Boolean = false
    private var rightBlinker: Boolean = false
    private var leftBlindspot: Boolean = false
    private var rightBlindspot: Boolean = false
    private var aEgo: Double = 0.0
    private var standstill: Boolean = false
    private var gasPressed: Boolean = false
    private var brakePressed: Boolean = false
    private var dmSeen: Boolean = false
    private var dmFaceDetected: Boolean = true
    private var dmDistracted: Boolean = false
    private var dmAwareness: Double = 1.0
    private var shouldStop: Boolean = false
    private var aTarget: Double = 0.0
    private var laneChangeState: Int = 0
    private var laneChangeDirection: Int = 0
    private var hudLayout: HudLayout = HudLayout.FULL
    private var nightMode: NightMode = NightMode.OFF
    private var generation: OpenpilotGeneration = OpenpilotGeneration.V1_AUTOSPEED
    private var carControlSeen: Boolean = false
    private var latActive: Boolean = false
    private var actuatorsAccel: Double = 0.0
    private var madsEnabled: Boolean = false
    private var madsActive: Boolean = false
    private var fcw: Boolean = false
    private var plannedSpeedKph: Double? = null
    private var stockPlanSource: String = ""
    private var dmIsActiveMode: Boolean = false
    private var dmSleepWarning: Boolean = false
    private var calPerc: Int = 100
    private var thermalStatus: String = ""
    private var networkType: String = ""
    private var memoryUsagePercent: Int = 0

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
            personality = personality,
            leftBlinker = leftBlinker,
            rightBlinker = rightBlinker,
            leftBlindspot = leftBlindspot,
            rightBlindspot = rightBlindspot,
            aEgo = aEgo,
            standstill = standstill,
            gasPressed = gasPressed,
            brakePressed = brakePressed,
            dmSeen = dmSeen,
            dmFaceDetected = dmFaceDetected,
            dmDistracted = dmDistracted,
            dmAwareness = dmAwareness,
            shouldStop = shouldStop,
            aTarget = aTarget,
            laneChangeState = laneChangeState,
            laneChangeDirection = laneChangeDirection,
            hudLayout = hudLayout,
            nightMode = nightMode,
            generation = generation,
            carControlSeen = carControlSeen,
            latActive = latActive,
            actuatorsAccel = actuatorsAccel,
            madsEnabled = madsEnabled,
            madsActive = madsActive,
            fcw = fcw,
            plannedSpeedKph = plannedSpeedKph,
            stockPlanSource = stockPlanSource,
            dmIsActiveMode = dmIsActiveMode,
            dmSleepWarning = dmSleepWarning,
            calPerc = calPerc,
            thermalStatus = thermalStatus,
            networkType = networkType,
            memoryUsagePercent = memoryUsagePercent,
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
        hudLayout: HudLayout? = null,
        nightMode: NightMode? = null,
        generation: OpenpilotGeneration? = null,
    ) {
        synchronized(lock) {
            if (hudLayout != null) this.hudLayout = hudLayout
            if (nightMode != null) this.nightMode = nightMode
            if (generation != null) this.generation = generation
            if (isMetric != null) this.isMetric = isMetric
            if (cameraMode != null) {
                this.cameraMode = cameraMode
                this.streamType = when (cameraMode) {
                    CameraMode.ROAD -> CameraStreamType.ROAD
                    CameraMode.WIDE_ROAD -> CameraStreamType.WIDE_ROAD
                    CameraMode.DRIVER -> CameraStreamType.DRIVER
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
            personality = null
            leftBlinker = false
            rightBlinker = false
            leftBlindspot = false
            rightBlindspot = false
            aEgo = 0.0
            standstill = false
            gasPressed = false
            brakePressed = false
            dmSeen = false
            dmFaceDetected = true
            dmDistracted = false
            dmAwareness = 1.0
            shouldStop = false
            aTarget = 0.0
            laneChangeState = 0
            laneChangeDirection = 0
            carControlSeen = false
            latActive = false
            actuatorsAccel = 0.0
            madsEnabled = false
            madsActive = false
            fcw = false
            plannedSpeedKph = null
            stockPlanSource = ""
            dmIsActiveMode = false
            dmSleepWarning = false
            calPerc = 100
            thermalStatus = ""
            networkType = ""
            memoryUsagePercent = 0
        }
        dispatchListeners()
    }

    fun applyCarState(
        vEgo: Double,
        vEgoCluster: Double,
        vCruiseCluster: Double,
        steeringAngleDeg: Double = 0.0,
        leftBlinker: Boolean = false,
        rightBlinker: Boolean = false,
        leftBlindspot: Boolean = false,
        rightBlindspot: Boolean = false,
        aEgo: Double = 0.0,
        standstill: Boolean = false,
        gasPressed: Boolean = false,
        brakePressed: Boolean = false,
    ) {
        synchronized(lock) {
            this.leftBlinker = leftBlinker
            this.rightBlinker = rightBlinker
            this.leftBlindspot = leftBlindspot
            this.rightBlindspot = rightBlindspot
            this.aEgo = aEgo
            this.standstill = standstill
            this.gasPressed = gasPressed
            this.brakePressed = brakePressed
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
        personality: DrivingPersonality? = null,
    ) {
        synchronized(lock) {
            if (personality != null) this.personality = personality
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

    fun applySelfdriveStateSP(madsEnabled: Boolean, madsActive: Boolean) {
        synchronized(lock) {
            this.madsEnabled = madsEnabled
            this.madsActive = madsActive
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
        calPerc: Int = 100,
    ) {
        synchronized(lock) {
            this.rpyCalib = rpyCalib
            this.wideFromDeviceEuler = wideFromDeviceEuler
            this.calStatus = calStatus
            this.calibHeight = calibHeight
            this.calPerc = calPerc.coerceIn(0, 100)
        }
    }

    fun applyRadarState(leadOne: LeadVehicleData?, leadTwo: LeadVehicleData?) {
        synchronized(lock) {
            this.leadOne = leadOne
            this.leadTwo = leadTwo
        }
    }

    fun applyDriverMonitoring(
        faceDetected: Boolean,
        isDistracted: Boolean,
        awareness: Double,
        isActiveMode: Boolean = false,
        sleepWarning: Boolean = false,
    ) {
        synchronized(lock) {
            this.dmSeen = true
            this.dmFaceDetected = faceDetected
            this.dmDistracted = isDistracted
            this.dmAwareness = awareness.coerceIn(0.0, 1.0)
            this.dmIsActiveMode = isActiveMode
            this.dmSleepWarning = sleepWarning
        }
    }

    /** [direction]: 0 none, 1 left, 2 right. [laneChangeState]: 0 off, 1 pre, 2 starting, 3 finishing. */
    fun applyModelMeta(laneChangeState: Int, direction: Int) {
        synchronized(lock) {
            this.laneChangeState = laneChangeState
            this.laneChangeDirection = direction
        }
    }

    fun applyLongitudinalPlan(
        allowThrottle: Boolean,
        shouldStop: Boolean = false,
        aTarget: Double = 0.0,
        fcw: Boolean = false,
        plannedSpeedKph: Double? = null,
        source: String = "",
        personality: DrivingPersonality? = null,
    ) {
        synchronized(lock) {
            this.shouldStop = shouldStop
            this.aTarget = aTarget
            this.allowThrottle = allowThrottle
            this.fcw = fcw
            this.plannedSpeedKph = plannedSpeedKph
            if (source.isNotEmpty()) this.stockPlanSource = source
            if (personality != null) this.personality = personality
        }
    }

    fun applyLongitudinalPlanSP(vTargetKph: Double?, source: String) {
        synchronized(lock) {
            this.vTargetKph = vTargetKph
            this.longitudinalPlanSource = source
        }
    }

    fun applyCarControl(
        longActive: Boolean,
        latActive: Boolean = false,
        actuatorsAccel: Double = 0.0,
    ) {
        synchronized(lock) {
            this.carControlSeen = true
            this.longActive = longActive
            this.latActive = latActive
            this.actuatorsAccel = actuatorsAccel
        }
    }

    fun applyOpviewParams(isMetric: Boolean?) {
        if (isMetric == null) return
        synchronized(lock) {
            this.isMetric = isMetric
        }
    }

    fun applyDeviceState(
        deviceType: String,
        maxTempC: Double,
        thermalStatus: String = "",
        networkType: String = "",
        memoryUsagePercent: Int = 0,
    ) {
        synchronized(lock) {
            if (deviceType.isNotEmpty()) this.deviceType = deviceType
            if (maxTempC > 0.0) this.maxTempC = maxTempC
            if (thermalStatus.isNotEmpty()) this.thermalStatus = thermalStatus
            if (networkType.isNotEmpty()) this.networkType = networkType
            if (memoryUsagePercent > 0) this.memoryUsagePercent = memoryUsagePercent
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
