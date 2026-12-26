package ai.comma.auto.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

const val SET_SPEED_NA = 255.0
const val KM_TO_MILE = 0.621371
const val MS_TO_KPH = 3.6
const val MS_TO_MPH = 2.23694
const val GRAVITY_MS2 = 9.81

enum class EngagementStatus {
    DISENGAGED,
    ENGAGED,
    OVERRIDE,
    LONG_ONLY,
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

    /** [driverAllowed] is true only while the comma's owner has switched the driver camera on there. */
    fun next(driverAllowed: Boolean = false): CameraMode = when (this) {
        AUTO -> ROAD
        ROAD -> WIDE_ROAD
        WIDE_ROAD -> if (driverAllowed) DRIVER else AUTO
        DRIVER -> AUTO
    }

    /** The driver camera is never remembered: each app start, restore or withdrawn permission returns to Auto. */
    fun withoutDriver(): CameraMode = if (this == DRIVER) AUTO else this
}

/** Network transport strategy for reaching comma webrtcd without burning mobile hotspot data. */
enum class ConnectivityMode(val displayName: String, val shortLabel: String) {
    AUTO_LAN("Auto LAN / Hotspot", "Auto LAN"),
    WIFI_DIRECT_AP("Wi-Fi Direct Virtual AP", "P2P AP"),
    COMMA_AP_SCOPED("Comma's private network", "Comma network"),
    BLUETOOTH("Bluetooth, stats only", "Bluetooth");

    /** The app makes or joins a Wi-Fi network of its own for these. */
    val isDirectLink: Boolean get() = this == WIFI_DIRECT_AP || this == COMMA_AP_SCOPED

    fun next(): ConnectivityMode = when (this) {
        AUTO_LAN -> WIFI_DIRECT_AP
        WIFI_DIRECT_AP -> COMMA_AP_SCOPED
        COMMA_AP_SCOPED -> AUTO_LAN
        BLUETOOTH -> AUTO_LAN
    }
}

/** openpilot driving personality; [bars] mirrors the follow-distance bars on the comma UI. */
enum class DrivingPersonality(val label: String, val bars: Int) {
    AGGRESSIVE("AGGRESSIVE", 1),
    STANDARD("STANDARD", 2),
    RELAXED("RELAXED", 3),
}

/** FULL shows every glanceable widget, DETAILED adds RiView steering/lead/status telemetry, MINIMAL keeps core cues. */
enum class HudLayout(val displayName: String) {
    FULL("Full"),
    DETAILED("Detailed"),
    MINIMAL("Minimal");

    fun next(): HudLayout = when (this) {
        FULL -> DETAILED
        DETAILED -> MINIMAL
        MINIMAL -> FULL
    }
}

/** AUTOMATIC keeps the camera's shape with at most a small crop and puts the information beside or around it. */
enum class VideoScaleMode(val displayName: String) {
    AUTOMATIC("Automatic"),
    FILL_SCREEN("Fill Screen"),
    FULL_CAMERA("Full Camera");

    fun next(): VideoScaleMode = when (this) {
        AUTOMATIC -> FILL_SCREEN
        FILL_SCREEN -> FULL_CAMERA
        FULL_CAMERA -> AUTOMATIC
    }
}

enum class HudSize(val factor: Float) {
    SMALL(0.85f),
    NORMAL(1f),
    LARGE(1.25f);

    fun next(): HudSize = when (this) {
        SMALL -> NORMAL
        NORMAL -> LARGE
        LARGE -> SMALL
    }
}

/** Where the driver sits, so speed, limits and status go to that side of the screen. */
enum class DriverSide {
    LEFT,
    RIGHT;

    fun next(): DriverSide = if (this == LEFT) RIGHT else LEFT
}

enum class SpeedLimitStyle(val displayName: String) {
    AUTO("Auto"),
    MUTCD_US("US MUTCD"),
    CANADA_MAX("Canada MAX"),
    VIENNA_EU("EU Vienna"),
    OFF("Off");

    fun next(): SpeedLimitStyle = when (this) {
        AUTO -> MUTCD_US
        MUTCD_US -> CANADA_MAX
        CANADA_MAX -> VIENNA_EU
        VIENNA_EU -> OFF
        OFF -> AUTO
    }
}

enum class LeadIndicatorStyle(val displayName: String) {
    CHEVRON("Chevron"),
    BOX("Box");

    fun next(): LeadIndicatorStyle = if (this == CHEVRON) BOX else CHEVRON
}

enum class ClockMode(val displayName: String) {
    HOUR_12("12-hour"),
    HOUR_24("24-hour"),
    OFF("Off");

    fun next(): ClockMode = when (this) {
        HOUR_12 -> HOUR_24
        HOUR_24 -> OFF
        OFF -> HOUR_12
    }
}

enum class LateralSteeringMode(val label: String) {
    ANGLE("ANGLE"),
    TORQUE("TORQUE"),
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

enum class HudPreset(val displayName: String, val shortName: String) {
    HIGHWAY("Highway Cruise", "Highway"),
    TELEMETRY_PRO("Telemetry Pro", "Pro"),
    SUNNYPILOT("SunnyPilot Pro", "Sunny"),
    NIGHT_STEALTH("Night Stealth", "Stealth"),
    CITY_WIDE("City Wide", "City");

    fun next(): HudPreset = when (this) {
        HIGHWAY -> TELEMETRY_PRO
        TELEMETRY_PRO -> SUNNYPILOT
        SUNNYPILOT -> NIGHT_STEALTH
        NIGHT_STEALTH -> CITY_WIDE
        CITY_WIDE -> HIGHWAY
    }
}

enum class AudioCopilotMode(val displayName: String) {
    OFF("Off"),
    WARNINGS("Warnings only"),
    CHIMES("Chimes"),
    VOICE_COPILOT("Voice Co-Pilot");

    fun next(): AudioCopilotMode = when (this) {
        OFF -> WARNINGS
        WARNINGS -> CHIMES
        CHIMES -> VOICE_COPILOT
        VOICE_COPILOT -> OFF
    }
}

enum class DemoScenario(val displayName: String) {
    HIGHWAY_AUTO("Highway 1.0"),
    SUNNYPILOT_MADS_SCC("sunnypilot MADS + SCC-V"),
    CITY_GREEN_LIGHT("City Green Light");

    fun next(): DemoScenario = when (this) {
        HIGHWAY_AUTO -> SUNNYPILOT_MADS_SCC
        SUNNYPILOT_MADS_SCC -> CITY_GREEN_LIGHT
        CITY_GREEN_LIGHT -> HIGHWAY_AUTO
    }
}

enum class LinkQualityGrade(val label: String) {
    EXCELLENT("EXCELLENT"),
    GOOD("GOOD"),
    FAIR("FAIR"),
    POOR("POOR"),
    UNKNOWN("–"),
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
    val radar: Boolean = false,
)

data class NavLaneData(
    val active: Boolean = false,
    val directions: List<String> = emptyList(),
)

data class LaneGuardData(
    val seen: Boolean = false,
    val enabled: Boolean = false,
    val active: Boolean = false,
    val pausedReason: String = "none",
    val curvature: Double = 0.0,
    val source: String = "none",
    val leftLineGuarded: Boolean = false,
    val rightLineGuarded: Boolean = false,
    val leftEdgeGuarded: Boolean = false,
    val rightEdgeGuarded: Boolean = false,
    val leftGap: Double = 0.0,
    val rightGap: Double = 0.0,
)

data class SunnypilotSccState(
    val visionEnabled: Boolean = false,
    val visionActive: Boolean = false,
    val visionState: String = "disabled",
    val visionTargetKph: Double? = null,
    val visionCurrentLatAccel: Double = 0.0,
    val visionMaxPredLatAccel: Double = 0.0,
    val mapEnabled: Boolean = false,
    val mapActive: Boolean = false,
    val mapState: String = "disabled",
    val mapTargetKph: Double? = null,
)

data class SunnypilotIcbmState(
    val available: Boolean = false,
    val state: String = "inactive",
    val sendButton: String = "none",
    val vTargetKph: Double? = null,
)

data class SunnypilotBlendfulState(
    val seen: Boolean = false,
    val trust: Double = 0.0,
    val leftProb: Double = 0.0,
    val rightProb: Double = 0.0,
    val laneWidth: Double = 3.5,
    val goingAround: Boolean = false,
    val laneTurnDirection: String = "none",
    val leftEdgeBlock: Boolean = false,
    val rightEdgeBlock: Boolean = false,
)

data class SunnypilotModelInfo(
    val activeName: String = "",
    val internalName: String = "",
    val runner: String = "",
    val is20hz: Boolean = false,
    val nnlcModelName: String = "",
)

data class HudSectionVisibility(
    val showRoadName: Boolean = true,
    val showSpeedLimit: Boolean = true,
    val showTorqueBar: Boolean = true,
    val showConfidenceBall: Boolean = true,
    val showNavGuidance: Boolean = true,
    val showStatusBar: Boolean = true,
    val showGForceMeter: Boolean = true,
    val showCompass: Boolean = true,
    val showTripStrip: Boolean = true,
    val showSunnypilotHud: Boolean = true,
    val showBlendfulRibbon: Boolean = true,
    val showClosingTtc: Boolean = true,
)

data class LiveTripMetrics(
    val active: Boolean = false,
    val distanceMeters: Double = 0.0,
    val durationSec: Long = 0L,
    val engagedSec: Long = 0L,
    val maxSpeedMs: Double = 0.0,
    val peakLatG: Double = 0.0,
    val peakLongG: Double = 0.0,
    val disengagements: Int = 0,
    val bookmarks: Int = 0,
    val madsLatSec: Long = 0L,
    val comfortScore: Int = 100,
    val drivingModel: String = "",
) {
    val distanceKm: Double get() = distanceMeters / 1000.0
    val distanceMiles: Double get() = distanceKm * KM_TO_MILE
    val engagementPercent: Int
        get() = if (durationSec > 0L) {
            ((engagedSec.toDouble() / durationSec.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
    val assistedPercent: Int
        get() = if (durationSec > 0L) {
            (((engagedSec + madsLatSec).toDouble() / durationSec.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        } else {
            0
        }
    val avgSpeedMs: Double
        get() = if (durationSec > 0L) distanceMeters / durationSec.toDouble() else 0.0
}

data class HudToast(
    val text: String = "",
    val accentColor: Int = 0xFF00E5FF.toInt(),
    val expiresAtMs: Long = 0L,
)

data class WebRtcLinkStats(
    val rttMs: Int = -1,
    val videoBitrateKbps: Int = 0,
    val packetsLost: Long = 0L,
    val jitterMs: Int = 0,
) {
    fun qualityGrade(videoFps: Int): LinkQualityGrade = when {
        rttMs < 0 && videoFps <= 0 -> LinkQualityGrade.UNKNOWN
        rttMs in 0..35 && jitterMs <= 15 && videoFps >= 20 -> LinkQualityGrade.EXCELLENT
        rttMs in 0..80 && jitterMs <= 35 && videoFps >= 12 -> LinkQualityGrade.GOOD
        rttMs in 0..160 && videoFps >= 6 -> LinkQualityGrade.FAIR
        else -> LinkQualityGrade.POOR
    }
}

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
    // Watchdog & session status
    val telemetryStale: Boolean = false,
    val isRecording: Boolean = false,
    val recordingDurationSec: Int = 0,
    val browserViewUrl: String? = null,
    // New HUD preferences
    val videoScaleMode: VideoScaleMode = VideoScaleMode.AUTOMATIC,
    val hudSize: HudSize = HudSize.NORMAL,
    val driverSide: DriverSide = DriverSide.LEFT,
    /** Only driving data is sent, so the HUD draws its own road instead of waiting for video. */
    val statsOnly: Boolean = false,
    /** The video rests because this phone is hot. */
    val phoneHot: Boolean = false,
    val overBluetooth: Boolean = false,
    val speedLimitStyle: SpeedLimitStyle = SpeedLimitStyle.AUTO,
    val leadIndicatorStyle: LeadIndicatorStyle = LeadIndicatorStyle.CHEVRON,
    val clockMode: ClockMode = ClockMode.HOUR_12,
    val hudSections: HudSectionVisibility = HudSectionVisibility(),
    // Speed limit & road name (sunnypilot / EVPilot)
    val speedLimitMs: Double = 0.0,
    val speedLimitLastMs: Double = 0.0,
    val speedLimitOffsetMs: Double = 0.0,
    val speedLimitValid: Boolean = false,
    val speedLimitLastValid: Boolean = false,
    val speedLimitFinalLastMs: Double = 0.0,
    val speedLimitSource: String = "none",
    val speedLimitAssistState: String = "disabled",
    val speedLimitMode: Int = OpenpilotUiState.SPEED_LIMIT_MODE_OFF,
    val speedLimitAheadValid: Boolean = false,
    val speedLimitAheadMs: Double = 0.0,
    val speedLimitAheadDistanceM: Double = 0.0,
    val roadName: String = "",
    val trueVEgoUi: Boolean = false,
    val liveSpeedCorrection: Boolean = false,
    val cruiseSpeedOffsetKph: Int = 0,
    // Steering, torque, lateral mode & lane guard
    val targetSteeringAngleDeg: Double = 0.0,
    val steeringRateDeg: Double = 0.0,
    val steeringTorque: Double = 0.0,
    val gearShifter: String = "",
    val cruiseEnabled: Boolean = false,
    val overrideLongitudinal: Boolean = false,
    /** Why openpilot cannot be engaged now, or null if it can or the comma did not say. */
    val notReadyReason: String? = null,
    /** Which alert the comma shows, as "event/type". Empty when it does not say. */
    val alertType: String = "",
    /** The comma's own reason when openpilot, not the driver, ended the last engagement. */
    val openpilotStopReason: String? = null,
    val curvature: Double = 0.0,
    val desiredCurvature: Double = 0.0,
    val lateralControlKind: String = "",
    val lateralSaturated: Boolean = false,
    val torqueOutput: Double = 0.0,
    val maxLateralAccel: Double = 2.5,
    val roadRollRad: Double = 0.0,
    val carBrand: String = "",
    val carFlags: Int = 0,
    val lateralMode: LateralSteeringMode? = null,
    val laneGuard: LaneGuardData = LaneGuardData(),
    // Driver monitoring pose & model confidence
    val dmRotationDeg: Double = 90.0,
    val dmPolicy: String = "",
    val confidenceSeen: Boolean = false,
    val brakeDisengageProb: Double = 0.0,
    val steerOverrideProb: Double = 0.0,
    val modelConfidence: Double = 1.0,
    // Device health
    val deviceSeen: Boolean = false,
    val cpuTempC: Double = 0.0,
    val freeSpacePercent: Double = 100.0,
    val networkStrength: String = "unknown",
    val powerDrawW: Double = 0.0,
    // GPS & navigation telemetry
    val gpsSeen: Boolean = false,
    val gpsFix: Boolean = false,
    val gpsLat: Double = 0.0,
    val gpsLon: Double = 0.0,
    val gpsBearingDeg: Double = 0.0,
    val gpsSpeedMs: Double = 0.0,
    val navValid: Boolean = false,
    val navPrimary: String = "",
    val navSecondary: String = "",
    val navManeuverType: String = "",
    val navManeuverModifier: String = "",
    val navManeuverDistanceM: Double = 0.0,
    val navDistanceRemainingM: Double = 0.0,
    val navTimeRemainingS: Double = 0.0,
    val navLanes: List<NavLaneData> = emptyList(),
    val navRouteCount: Int = 0,
    val navDestinationError: String = "",
    // 10s trace history buffers (up to 200 samples @ 20 Hz)
    val latAccelWantHistory: FloatArray = FloatArray(0),
    val latAccelGotHistory: FloatArray = FloatArray(0),
    val accelCmdHistory: FloatArray = FloatArray(0),
    val accelActualHistory: FloatArray = FloatArray(0),
    val linkStats: WebRtcLinkStats = WebRtcLinkStats(),
    val topologySummary: String = "",
    val driverCameraAllowed: Boolean = false,
    val microphoneAllowed: Boolean = false,
    val microphoneOn: Boolean = false,
    val overspeedTolerance: Int = 0,
    val leadDeparting: Boolean = false,
    val hudToast: HudToast = HudToast(),
    val liveTrip: LiveTripMetrics = LiveTripMetrics(),
    val gForceLatHistory: FloatArray = FloatArray(0),
    val gForceLongHistory: FloatArray = FloatArray(0),
    val rttHistory: IntArray = IntArray(0),
    // sunnypilot & unique feature state
    val sunnypilotDetected: Boolean = false,
    val madsState: String = "disabled",
    val madsAvailable: Boolean = false,
    val scc: SunnypilotSccState = SunnypilotSccState(),
    val icbm: SunnypilotIcbmState = SunnypilotIcbmState(),
    val blendful: SunnypilotBlendfulState = SunnypilotBlendfulState(),
    val spModel: SunnypilotModelInfo = SunnypilotModelInfo(),
    val greenLightAlert: Boolean = false,
    val spLeadDepartAlert: Boolean = false,
    val standstillDurationSec: Int = 0,
    val comfortScore: Int = 100,
    val comfortLabel: String = "SMOOTH",
    val dashcamBufferSec: Int = 0,
    val laneLineStds: DoubleArray = DoubleArray(4) { 0.2 },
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
        get() = enabled && status != EngagementStatus.OVERRIDE && carControlSeen && latActive && !longActive

    val isLongOnly: Boolean
        get() = status == EngagementStatus.LONG_ONLY

    val isAnyAssisted: Boolean
        get() = isEngaged || isMadsLatOnly

    val isMadsPaused: Boolean
        get() = madsEnabled && !madsActive && (
            madsState.equals("paused", ignoreCase = true) ||
                madsState.equals("overriding", ignoreCase = true) ||
                madsState.equals("softDisabling", ignoreCase = true)
            )

    val activeDrivingModelLabel: String
        get() = spModel.activeName.ifBlank { if (sunnypilotDetected) "sunnypilot" else "openpilot" }

    val hasOpenpilotLong: Boolean
        get() = !isStockAccLong &&
            !isMadsLatOnly &&
            (longActive || !carControlSeen || experimentalMode || stockPlanSource == "e2e")

    /** True when the end-to-end planner is choosing speed (always on where Experimental Mode is gone). */
    val autospeedActive: Boolean
        get() = hasOpenpilotLong &&
            (generation == OpenpilotGeneration.V1_AUTOSPEED || experimentalMode || stockPlanSource == "e2e")

    /** Experimental Mode where the comma still has a switch for it (drives the orange EXP styling). */
    val legacyExperimental: Boolean
        get() = generation == OpenpilotGeneration.LEGACY && experimentalMode

    val isEngaged: Boolean
        get() = status != EngagementStatus.DISENGAGED

    val isStopping: Boolean
        get() = hasOpenpilotLong && isEngaged && shouldStop && !standstill

    val isStopped: Boolean
        get() = isEngaged && standstill

    val speedConv: Double
        get() = if (isMetric) MS_TO_KPH else MS_TO_MPH

    /** Distance to a car ahead in the chosen unit; feet in steps of 5, so that the number does not flicker. */
    fun leadDistanceText(meters: Double): String =
        if (isMetric) "${meters.roundToInt()} m" else "${(meters * METERS_TO_FEET / 5.0).roundToInt() * 5} ft"

    val effectiveAccelMs2: Double
        get() = when {
            abs(aEgo) > 0.01 -> aEgo
            abs(actuatorsAccel) > 0.01 -> actuatorsAccel
            else -> aTarget
        }

    val activeSpeedLimitMs: Double?
        get() = when {
            speedLimitValid && speedLimitMs > 0.0 -> speedLimitMs
            speedLimitLastValid && speedLimitLastMs > 0.0 -> speedLimitLastMs
            else -> null
        }

    val isOverspeed: Boolean
        get() {
            val limit = activeSpeedLimitMs ?: return false
            val finalMs = if (speedLimitFinalLastMs > 0.0) speedLimitFinalLastMs else limit
            return displaySpeed.roundToInt() > (finalMs * speedConv).roundToInt() + overspeedTolerance
        }

    /** The wheel button ('+' or '-') sunnypilot waits for before it takes over a new limit, or null. */
    val speedLimitConfirmButton: Char?
        get() {
            if (speedLimitAssistState != "preActive" || !isCruiseSet || speedLimitFinalLastMs <= 0.0) return null
            // With PCM cruise or on a comma four, sunnypilot says in words what to do, which may be something else.
            if (effectiveAlertSize != OpenpilotUiState.ALERT_SIZE_NONE) return null
            val set = (if (isMetric) rawCruiseKph else rawCruiseKph * KM_TO_MILE).roundToInt()
            val limit = (speedLimitFinalLastMs * speedConv).roundToInt()
            return if (set < limit) '+' else if (set > limit) '-' else null
        }

    /** What the comma itself calls too hot. It works normally up to 96 °C. */
    val isDeviceHot: Boolean
        get() = thermalStatus.equals("red", ignoreCase = true) ||
            thermalStatus.equals("danger", ignoreCase = true) ||
            (thermalStatus.isBlank() && maxTempC >= 96.0)

    val lateralG: Double
        get() = latAccelGot / GRAVITY_MS2

    val longitudinalG: Double
        get() = effectiveAccelMs2 / GRAVITY_MS2

    val totalG: Double
        get() = hypot(lateralG, longitudinalG)

    val compassCardinal: String
        get() {
            if (!gpsFix || !gpsBearingDeg.isFinite()) return ""
            val norm = ((gpsBearingDeg % 360.0) + 360.0) % 360.0
            val idx = ((norm + 22.5) / 45.0).toInt() % 8
            return COMPASS_CARDINALS[idx]
        }

    val isBlindspotDangerLeft: Boolean
        get() = leftBlinker && leftBlindspot

    val isBlindspotDangerRight: Boolean
        get() = rightBlinker && rightBlindspot

    val isRoadEdgeBlockedLeft: Boolean
        get() = leftBlinker && blendful.leftEdgeBlock

    val isRoadEdgeBlockedRight: Boolean
        get() = rightBlinker && blendful.rightEdgeBlock

    val leadTtcSec: Double?
        get() {
            val lead = leadOne ?: return null
            if (!lead.status || lead.vRel >= -1.5 || lead.dRel <= 1.0 || vEgo <= 4.0) return null
            return (lead.dRel / -lead.vRel).takeIf { it in 0.2..6.0 }
        }

    val isClosingFast: Boolean
        get() = leadTtcSec != null && leadTtcSec!! <= 3.5

    val activeSlowdownReason: String?
        get() = when {
            scc.visionActive || longitudinalPlanSource == "sccVision" -> "SCC-V CURVE"
            scc.mapActive || longitudinalPlanSource == "sccMap" -> "SCC-M MAP"
            longitudinalPlanSource == "speedLimitAssist" || speedLimitAssistState == "adapting" -> "SLA LIMIT"
            autospeedTargetDisplay != null && !allowThrottle -> "AUTO SLOW"
            else -> null
        }

    val linkQuality: LinkQualityGrade
        get() = linkStats.qualityGrade(
            when {
                !statsOnly -> videoFps
                telemetryStale || linkStats.rttMs < 0 -> 0
                else -> Int.MAX_VALUE // no video was asked for, so only the delay counts
            },
        )

    val effectiveSteeringMode: LateralSteeringMode?
        get() {
            if (!latActive) return null
            lateralMode?.let { return it }
            return when (lateralControlKind) {
                "angleState" -> LateralSteeringMode.ANGLE
                "torqueState" -> LateralSteeringMode.TORQUE
                else -> null
            }
        }

    val latAccelWant: Double
        get() = desiredCurvature * vEgo * vEgo

    val latAccelGot: Double
        get() = curvature * vEgo * vEgo

    /**
     * Normalized curved torque bar value in [-1.0, 1.0], matching openpilot's mici/onroad/torque_bar.py.
     * Angle/curvature controllers estimate lateral demand with road-roll compensation.
     */
    val torqueBarValue: Double
        get() = if (lateralControlKind == "angleState" || lateralControlKind == "curvatureState") {
            if (!latActive) {
                0.0
            } else {
                val v2 = vEgo * vEgo
                val actual = curvature * v2
                val desired = desiredCurvature * v2
                val rollFade = ((vEgo - 5.0) / 10.0).coerceIn(0.0, 1.0)
                val rollCompensation = roadRollRad * GRAVITY_MS2 * rollFade
                val maxLat = maxLateralAccel.coerceAtLeast(0.5)
                ((actual - rollCompensation + (desired - actual)) / maxLat).coerceIn(-1.0, 1.0)
            }
        } else {
            (-torqueOutput).coerceIn(-1.0, 1.0)
        }

    val showsLaneGuard: Boolean
        get() = laneGuard.seen && laneGuard.enabled && latActive

    val laneGuardPush: Double
        get() = (laneGuard.curvature * vEgo * vEgo / LANE_GUARD_FULL_SCALE).coerceIn(-1.0, 1.0)

    val networkStrengthBars: Int
        get() = when (networkStrength.lowercase()) {
            "great" -> 4
            "good" -> 3
            "moderate" -> 2
            "poor" -> 1
            else -> 0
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
            val rawMs = when {
                vEgoClusterSeen && !trueVEgoUi -> vEgoCluster
                liveSpeedCorrection -> vEgo - cruiseSpeedOffsetKph / MS_TO_KPH
                else -> vEgo
            }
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

    companion object {
        private const val LANE_GUARD_FULL_SCALE = 0.4
        private const val METERS_TO_FEET = 3.28084
        private val COMPASS_CARDINALS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    }
}

private class FloatRingBuffer(private val capacity: Int) {
    private val data = FloatArray(capacity)
    private var head = 0
    private var size = 0

    fun push(value: Float) {
        val safe = if (value.isFinite()) value else 0f
        if (size < capacity) {
            data[(head + size) % capacity] = safe
            size++
        } else {
            data[head] = safe
            head = (head + 1) % capacity
        }
    }

    fun clear() {
        head = 0
        size = 0
    }

    fun toFloatArray(): FloatArray {
        if (size == 0) return EMPTY_FLOAT_ARRAY
        val out = FloatArray(size)
        val firstChunk = minOf(size, capacity - head)
        System.arraycopy(data, head, out, 0, firstChunk)
        if (size > firstChunk) {
            System.arraycopy(data, 0, out, firstChunk, size - firstChunk)
        }
        return out
    }

    companion object {
        private val EMPTY_FLOAT_ARRAY = FloatArray(0)
    }
}

private class IntRingBuffer(private val capacity: Int) {
    private val data = IntArray(capacity)
    private var head = 0
    private var size = 0

    fun push(value: Int) {
        if (size < capacity) {
            data[(head + size) % capacity] = value
            size++
        } else {
            data[head] = value
            head = (head + 1) % capacity
        }
    }

    fun clear() {
        head = 0
        size = 0
    }

    fun toIntArray(): IntArray {
        if (size == 0) return EMPTY_INT_ARRAY
        val out = IntArray(size)
        val firstChunk = minOf(size, capacity - head)
        System.arraycopy(data, head, out, 0, firstChunk)
        if (size > firstChunk) {
            System.arraycopy(data, 0, out, firstChunk, size - firstChunk)
        }
        return out
    }

    companion object {
        private val EMPTY_INT_ARRAY = IntArray(0)
    }
}

class OpenpilotUiState {
    private val lock = Any()
    private val listeners = LinkedHashSet<() -> Unit>()
    private val frameListeners = LinkedHashSet<() -> Unit>()

    @Volatile
    private var cachedSnapshot: OpenpilotUiSnapshot? = null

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
    private var hasExperimentalSwitch: Boolean? = null
    private var alertText1: String = ""
    private var alertText2: String = ""
    private var alertSize: Int = ALERT_SIZE_NONE
    private var alertStatus: Int = ALERT_STATUS_NORMAL
    private var openpilotState: String = ""
    private var alertType: String = ""
    private var openpilotStopReason: String? = null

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

    // Watchdog & session status
    private var telemetryStale: Boolean = false
    private var isRecording: Boolean = false
    private var recordingDurationSec: Int = 0
    private var browserViewUrl: String? = null

    // Preferences
    private var videoScaleMode: VideoScaleMode = VideoScaleMode.AUTOMATIC
    private var hudSize: HudSize = HudSize.NORMAL
    private var driverSide: DriverSide = DriverSide.LEFT
    private var statsOnly: Boolean = false
    private var phoneHot: Boolean = false
    private var overBluetooth: Boolean = false
    private var speedLimitStyle: SpeedLimitStyle = SpeedLimitStyle.AUTO
    private var leadIndicatorStyle: LeadIndicatorStyle = LeadIndicatorStyle.CHEVRON
    private var clockMode: ClockMode = ClockMode.HOUR_12
    private var hudSections: HudSectionVisibility = HudSectionVisibility()

    // Speed limit & road name
    private var speedLimitMs: Double = 0.0
    private var speedLimitLastMs: Double = 0.0
    private var speedLimitOffsetMs: Double = 0.0
    private var speedLimitValid: Boolean = false
    private var speedLimitLastValid: Boolean = false
    private var speedLimitFinalLastMs: Double = 0.0
    private var speedLimitSource: String = "none"
    private var speedLimitAssistState: String = "disabled"
    private var planSpeedLimitSeen: Boolean = false
    private var speedLimitMode: Int = SPEED_LIMIT_MODE_OFF
    private var speedLimitAheadValid: Boolean = false
    private var speedLimitAheadMs: Double = 0.0
    private var speedLimitAheadDistanceM: Double = 0.0
    private var roadName: String = ""
    private var trueVEgoUi: Boolean = false
    private var liveSpeedCorrection: Boolean = false
    private var cruiseSpeedOffsetKph: Int = 0

    // Steering / torque / lateral mode / lane guard
    private var targetSteeringAngleDeg: Double = 0.0
    private var steeringRateDeg: Double = 0.0
    private var steeringTorque: Double = 0.0
    private var gearShifter: String = ""
    private var cruiseEnabled: Boolean = false
    private var cruiseAvailable: Boolean? = null
    private var notReadyReason: String? = null
    private var overrideLongitudinal: Boolean = false
    private var curvature: Double = 0.0
    private var desiredCurvature: Double = 0.0
    private var lateralControlKind: String = ""
    private var lateralSaturated: Boolean = false
    private var torqueOutput: Double = 0.0
    private var maxLateralAccel: Double = 2.5
    private var roadRollRad: Double = 0.0
    private var carBrand: String = ""
    private var carFlags: Int = 0
    private var forceTorqueSteer: Boolean = false
    private var zeroTorqueCanCount: Int = ZERO_TORQUE_HOLD
    private var lateralMode: LateralSteeringMode? = null
    private var laneGuard: LaneGuardData = LaneGuardData()

    // DM head pose & model confidence
    private var dmRotationDeg: Double = 90.0
    private var dmPolicy: String = ""
    private var confidenceSeen: Boolean = false
    private var brakeDisengageProb: Double = 0.0
    private var steerOverrideProb: Double = 0.0
    private var modelConfidence: Double = 1.0

    // Device health
    private var deviceSeen: Boolean = false
    private var cpuTempC: Double = 0.0
    private var freeSpacePercent: Double = 100.0
    private var networkStrength: String = "unknown"
    private var powerDrawW: Double = 0.0

    // GPS & navigation
    private var gpsSeen: Boolean = false
    private var gpsFix: Boolean = false
    private var gpsLat: Double = 0.0
    private var gpsLon: Double = 0.0
    private var gpsBearingDeg: Double = 0.0
    private var gpsSpeedMs: Double = 0.0
    private var navValid: Boolean = false
    private var navPrimary: String = ""
    private var navSecondary: String = ""
    private var navManeuverType: String = ""
    private var navManeuverModifier: String = ""
    private var navManeuverDistanceM: Double = 0.0
    private var navDistanceRemainingM: Double = 0.0
    private var navTimeRemainingS: Double = 0.0
    private var navLanes: List<NavLaneData> = emptyList()
    private var navRouteCount: Int = 0
    private var navDestinationError: String = ""

    // 10-second trace ring buffers
    private val latAccelWantHistory = FloatRingBuffer(TRACE_HISTORY_LENGTH)
    private val latAccelGotHistory = FloatRingBuffer(TRACE_HISTORY_LENGTH)
    private val accelCmdHistory = FloatRingBuffer(TRACE_HISTORY_LENGTH)
    private val accelActualHistory = FloatRingBuffer(TRACE_HISTORY_LENGTH)
    private var linkStats: WebRtcLinkStats = WebRtcLinkStats()
    private var topologySummary: String = ""
    private var driverCameraAllowed: Boolean = false
    private var microphoneAllowed: Boolean = false
    private var microphoneOn: Boolean = false
    private var overspeedTolerance: Int = 0
    private var leadDeparting: Boolean = false
    private var hudToast: HudToast = HudToast()
    private var liveTrip: LiveTripMetrics = LiveTripMetrics()
    private val gForceLatHistory = FloatRingBuffer(GFORCE_HISTORY_LENGTH)
    private val gForceLongHistory = FloatRingBuffer(GFORCE_HISTORY_LENGTH)
    private val rttHistory = IntRingBuffer(RTT_HISTORY_LENGTH)

    // sunnypilot & unique feature state
    private var sunnypilotDetected: Boolean = false
    private var madsState: String = "disabled"
    private var madsAvailable: Boolean = false
    private var scc: SunnypilotSccState = SunnypilotSccState()
    private var icbm: SunnypilotIcbmState = SunnypilotIcbmState()
    private var blendful: SunnypilotBlendfulState = SunnypilotBlendfulState()
    private var spModel: SunnypilotModelInfo = SunnypilotModelInfo()
    private var greenLightAlert: Boolean = false
    private var spLeadDepartAlert: Boolean = false
    private var standstillDurationSec: Int = 0
    private var comfortScore: Int = 100
    private var comfortLabel: String = "SMOOTH"
    private var dashcamBufferSec: Int = 0
    private var laneLineStds: DoubleArray = DoubleArray(4) { 0.2 }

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

    fun addFrameListener(listener: () -> Unit) {
        synchronized(lock) {
            frameListeners.add(listener)
        }
    }

    fun removeFrameListener(listener: () -> Unit) {
        synchronized(lock) {
            frameListeners.remove(listener)
        }
    }

    fun hasFrameListeners(): Boolean = synchronized(lock) { frameListeners.isNotEmpty() }

    fun notifyVideoFrame() {
        val copy: List<() -> Unit>
        synchronized(lock) {
            copy = frameListeners.toList()
        }
        for (listener in copy) {
            listener()
        }
    }

    private fun dispatchListeners() {
        val copy: List<() -> Unit>
        synchronized(lock) {
            version++
            cachedSnapshot = null
            copy = listeners.toList()
        }
        for (listener in copy) {
            listener()
        }
    }

    fun notifyNow() {
        dispatchListeners()
    }

    fun snapshot(): OpenpilotUiSnapshot {
        cachedSnapshot?.let { return it }
        return synchronized(lock) {
            cachedSnapshot ?: buildSnapshotLocked().also { cachedSnapshot = it }
        }
    }

    private fun buildSnapshotLocked(): OpenpilotUiSnapshot = OpenpilotUiSnapshot(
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
        pathX = pathX,
        pathY = pathY,
        pathZ = pathZ,
        laneLineX = laneLineX,
        laneLineY = laneLineY,
        laneLineZ = laneLineZ,
        laneLineProbs = laneLineProbs,
        roadEdgeX = roadEdgeX,
        roadEdgeY = roadEdgeY,
        roadEdgeZ = roadEdgeZ,
        roadEdgeStds = roadEdgeStds,
        accelerationX = accelerationX,
        rpyCalib = rpyCalib,
        wideFromDeviceEuler = wideFromDeviceEuler,
        calStatus = calStatus,
        calibHeight = calibHeight,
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
        generation = when (hasExperimentalSwitch) {
            true -> OpenpilotGeneration.LEGACY
            false -> OpenpilotGeneration.V1_AUTOSPEED
            null -> generation
        },
        carControlSeen = carControlSeen,
        latActive = latActive,
        actuatorsAccel = actuatorsAccel,
        madsEnabled = madsEnabled,
        madsActive = madsActive,
        madsState = madsState,
        madsAvailable = madsAvailable,
        fcw = fcw && enabled, // the planner predicts crashes while the driver drives too; openpilot warns only when engaged
        plannedSpeedKph = plannedSpeedKph,
        stockPlanSource = stockPlanSource,
        dmIsActiveMode = dmIsActiveMode,
        dmSleepWarning = dmSleepWarning,
        calPerc = calPerc,
        thermalStatus = thermalStatus,
        networkType = networkType,
        memoryUsagePercent = memoryUsagePercent,
        telemetryStale = telemetryStale,
        isRecording = isRecording,
        recordingDurationSec = recordingDurationSec,
        browserViewUrl = browserViewUrl,
        videoScaleMode = videoScaleMode,
        hudSize = hudSize,
        driverSide = driverSide,
        statsOnly = statsOnly,
        phoneHot = phoneHot,
        overBluetooth = overBluetooth,
        speedLimitStyle = speedLimitStyle,
        leadIndicatorStyle = leadIndicatorStyle,
        clockMode = clockMode,
        hudSections = hudSections,
        speedLimitMs = speedLimitMs,
        speedLimitLastMs = speedLimitLastMs,
        speedLimitOffsetMs = speedLimitOffsetMs,
        speedLimitValid = speedLimitValid,
        speedLimitLastValid = speedLimitLastValid,
        speedLimitFinalLastMs = speedLimitFinalLastMs,
        speedLimitSource = speedLimitSource,
        speedLimitAssistState = speedLimitAssistState,
        speedLimitMode = speedLimitMode,
        speedLimitAheadValid = speedLimitAheadValid,
        speedLimitAheadMs = speedLimitAheadMs,
        speedLimitAheadDistanceM = speedLimitAheadDistanceM,
        roadName = roadName,
        trueVEgoUi = trueVEgoUi,
        liveSpeedCorrection = liveSpeedCorrection,
        cruiseSpeedOffsetKph = cruiseSpeedOffsetKph,
        targetSteeringAngleDeg = targetSteeringAngleDeg,
        steeringRateDeg = steeringRateDeg,
        steeringTorque = steeringTorque,
        gearShifter = gearShifter,
        cruiseEnabled = cruiseEnabled,
        overrideLongitudinal = overrideLongitudinal,
        notReadyReason = if (cruiseAvailable == false && (notReadyReason == null || notReadyReason == NOT_READY)) "CRUISE OFF" else notReadyReason,
        alertType = alertType,
        openpilotStopReason = openpilotStopReason,
        curvature = curvature,
        desiredCurvature = desiredCurvature,
        lateralControlKind = lateralControlKind,
        lateralSaturated = lateralSaturated,
        torqueOutput = torqueOutput,
        maxLateralAccel = maxLateralAccel,
        roadRollRad = roadRollRad,
        carBrand = carBrand,
        carFlags = carFlags,
        lateralMode = lateralMode,
        laneGuard = laneGuard,
        dmRotationDeg = dmRotationDeg,
        dmPolicy = dmPolicy,
        confidenceSeen = confidenceSeen,
        brakeDisengageProb = brakeDisengageProb,
        steerOverrideProb = steerOverrideProb,
        modelConfidence = modelConfidence,
        deviceSeen = deviceSeen,
        cpuTempC = cpuTempC,
        freeSpacePercent = freeSpacePercent,
        networkStrength = networkStrength,
        powerDrawW = powerDrawW,
        gpsSeen = gpsSeen,
        gpsFix = gpsFix,
        gpsLat = gpsLat,
        gpsLon = gpsLon,
        gpsBearingDeg = gpsBearingDeg,
        gpsSpeedMs = gpsSpeedMs,
        navValid = navValid,
        navPrimary = navPrimary,
        navSecondary = navSecondary,
        navManeuverType = navManeuverType,
        navManeuverModifier = navManeuverModifier,
        navManeuverDistanceM = navManeuverDistanceM,
        navDistanceRemainingM = navDistanceRemainingM,
        navTimeRemainingS = navTimeRemainingS,
        navLanes = navLanes,
        navRouteCount = navRouteCount,
        navDestinationError = navDestinationError,
        latAccelWantHistory = latAccelWantHistory.toFloatArray(),
        latAccelGotHistory = latAccelGotHistory.toFloatArray(),
        accelCmdHistory = accelCmdHistory.toFloatArray(),
        accelActualHistory = accelActualHistory.toFloatArray(),
        linkStats = linkStats,
        topologySummary = topologySummary,
        driverCameraAllowed = driverCameraAllowed,
        microphoneAllowed = microphoneAllowed,
        microphoneOn = microphoneOn,
        overspeedTolerance = overspeedTolerance,
        leadDeparting = leadDeparting,
        hudToast = hudToast,
        liveTrip = liveTrip,
        gForceLatHistory = gForceLatHistory.toFloatArray(),
        gForceLongHistory = gForceLongHistory.toFloatArray(),
        rttHistory = rttHistory.toIntArray(),
        sunnypilotDetected = sunnypilotDetected,
        scc = scc,
        icbm = icbm,
        blendful = blendful,
        spModel = spModel,
        greenLightAlert = greenLightAlert,
        spLeadDepartAlert = spLeadDepartAlert,
        standstillDurationSec = standstillDurationSec,
        comfortScore = comfortScore,
        comfortLabel = comfortLabel,
        dashcamBufferSec = dashcamBufferSec,
        laneLineStds = laneLineStds.copyOf(),
    )

    fun addConnectionStatus(line: String) {
        synchronized(lock) {
            if (connectionLog.size >= MAX_LOG_LINES) {
                connectionLog.removeFirst()
            }
            connectionLog.addLast(line)
            cachedSnapshot = null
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
            if (!connected) {
                this.telemetryStale = false
            }
            if (!connected && phase == ConnectionPhase.DISCONNECTED) {
                this.telemetryFps = 0
                this.videoFps = 0
            }
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun setTelemetryStale(stale: Boolean) {
        synchronized(lock) {
            if (this.telemetryStale == stale) return
            this.telemetryStale = stale
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun setRecordingState(recording: Boolean, durationSec: Int = 0) {
        synchronized(lock) {
            if (this.isRecording == recording && this.recordingDurationSec == durationSec) return
            this.isRecording = recording
            this.recordingDurationSec = durationSec
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun setBrowserViewUrl(url: String?) {
        synchronized(lock) {
            if (this.browserViewUrl == url) return
            this.browserViewUrl = url
            cachedSnapshot = null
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
        videoScaleMode: VideoScaleMode? = null,
        speedLimitStyle: SpeedLimitStyle? = null,
        leadIndicatorStyle: LeadIndicatorStyle? = null,
        clockMode: ClockMode? = null,
        hudSections: HudSectionVisibility? = null,
        overspeedTolerance: Int? = null,
        hudSize: HudSize? = null,
        driverSide: DriverSide? = null,
        statsOnly: Boolean? = null,
        phoneHot: Boolean? = null,
        overBluetooth: Boolean? = null,
    ) {
        synchronized(lock) {
            if (hudLayout != null) this.hudLayout = hudLayout
            if (nightMode != null) this.nightMode = nightMode
            if (generation != null) this.generation = generation
            if (isMetric != null) this.isMetric = isMetric
            if (videoScaleMode != null) this.videoScaleMode = videoScaleMode
            if (hudSize != null) this.hudSize = hudSize
            if (driverSide != null) this.driverSide = driverSide
            if (statsOnly != null) this.statsOnly = statsOnly
            if (phoneHot != null) this.phoneHot = phoneHot
            if (overBluetooth != null) this.overBluetooth = overBluetooth
            if (speedLimitStyle != null) this.speedLimitStyle = speedLimitStyle
            if (leadIndicatorStyle != null) this.leadIndicatorStyle = leadIndicatorStyle
            if (clockMode != null) this.clockMode = clockMode
            if (hudSections != null) this.hudSections = hudSections
            if (overspeedTolerance != null) this.overspeedTolerance = overspeedTolerance.coerceIn(0, 30)
            if (cameraMode != null) {
                this.cameraMode = cameraMode
                this.streamType = when (cameraMode) {
                    CameraMode.ROAD -> CameraStreamType.ROAD
                    CameraMode.WIDE_ROAD -> CameraStreamType.WIDE_ROAD
                    CameraMode.DRIVER -> CameraStreamType.DRIVER
                    CameraMode.AUTO -> this.streamType.takeUnless { it == CameraStreamType.DRIVER } ?: CameraStreamType.ROAD
                }
            }
            if (pathTheme != null) this.pathTheme = pathTheme
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun setStreamType(type: CameraStreamType) {
        synchronized(lock) {
            if (this.streamType == type) return
            this.streamType = type
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun updateFps(telemetryFps: Int? = null, videoFps: Int? = null) {
        synchronized(lock) {
            var changed = false
            if (telemetryFps != null && this.telemetryFps != telemetryFps) {
                this.telemetryFps = telemetryFps
                changed = true
            }
            if (videoFps != null && this.videoFps != videoFps) {
                this.videoFps = videoFps
                changed = true
            }
            if (changed) {
                cachedSnapshot = null
            }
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
            hasExperimentalSwitch = null
            alertText1 = ""
            alertText2 = ""
            alertSize = ALERT_SIZE_NONE
            alertStatus = ALERT_STATUS_NORMAL
            openpilotState = ""
            alertType = ""
            openpilotStopReason = null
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

            telemetryStale = false
            speedLimitMs = 0.0
            speedLimitLastMs = 0.0
            speedLimitOffsetMs = 0.0
            speedLimitValid = false
            speedLimitLastValid = false
            speedLimitFinalLastMs = 0.0
            speedLimitSource = "none"
            speedLimitAssistState = "disabled"
            planSpeedLimitSeen = false
            speedLimitMode = SPEED_LIMIT_MODE_OFF
            speedLimitAheadValid = false
            speedLimitAheadMs = 0.0
            speedLimitAheadDistanceM = 0.0
            roadName = ""
            trueVEgoUi = false
            liveSpeedCorrection = false
            cruiseSpeedOffsetKph = 0
            targetSteeringAngleDeg = 0.0
            steeringRateDeg = 0.0
            steeringTorque = 0.0
            gearShifter = ""
            cruiseEnabled = false
            cruiseAvailable = null
            notReadyReason = null
            overrideLongitudinal = false
            curvature = 0.0
            desiredCurvature = 0.0
            lateralControlKind = ""
            lateralSaturated = false
            torqueOutput = 0.0
            maxLateralAccel = 2.5
            roadRollRad = 0.0
            carBrand = ""
            carFlags = 0
            forceTorqueSteer = false
            zeroTorqueCanCount = ZERO_TORQUE_HOLD
            lateralMode = null
            laneGuard = LaneGuardData()
            dmRotationDeg = 90.0
            dmPolicy = ""
            confidenceSeen = false
            brakeDisengageProb = 0.0
            steerOverrideProb = 0.0
            modelConfidence = 1.0
            deviceSeen = false
            cpuTempC = 0.0
            freeSpacePercent = 100.0
            networkStrength = "unknown"
            powerDrawW = 0.0
            gpsSeen = false
            gpsFix = false
            gpsLat = 0.0
            gpsLon = 0.0
            gpsBearingDeg = 0.0
            gpsSpeedMs = 0.0
            navValid = false
            navPrimary = ""
            navSecondary = ""
            navManeuverType = ""
            navManeuverModifier = ""
            navManeuverDistanceM = 0.0
            navDistanceRemainingM = 0.0
            navTimeRemainingS = 0.0
            navLanes = emptyList()
            navRouteCount = 0
            navDestinationError = ""
            latAccelWantHistory.clear()
            latAccelGotHistory.clear()
            accelCmdHistory.clear()
            accelActualHistory.clear()
            gForceLatHistory.clear()
            gForceLongHistory.clear()
            rttHistory.clear()
            leadDeparting = false
            hudToast = HudToast()
            liveTrip = LiveTripMetrics()
            linkStats = WebRtcLinkStats()
            sunnypilotDetected = false
            madsState = "disabled"
            madsAvailable = false
            scc = SunnypilotSccState()
            icbm = SunnypilotIcbmState()
            blendful = SunnypilotBlendfulState()
            spModel = SunnypilotModelInfo()
            greenLightAlert = false
            spLeadDepartAlert = false
            standstillDurationSec = 0
            comfortScore = 100
            comfortLabel = "SMOOTH"
            dashcamBufferSec = 0
            laneLineStds = DoubleArray(4) { 0.2 }
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    private fun updateEngagementStatusLocked() {
        status = when {
            // The comma reports the gas pedal as an override even while nothing is engaged.
            openpilotState == "preEnabled" || openpilotState == "overriding" || (overrideLongitudinal && (enabled || longActive)) ->
                EngagementStatus.OVERRIDE
            enabled -> EngagementStatus.ENGAGED
            longActive && !latActive && !madsActive -> EngagementStatus.LONG_ONLY
            else -> EngagementStatus.DISENGAGED
        }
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
        steeringRateDeg: Double = 0.0,
        steeringTorque: Double = 0.0,
        gearShifter: String = "",
        cruiseEnabled: Boolean = false,
        cruiseAvailable: Boolean? = null,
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
            this.steeringRateDeg = steeringRateDeg
            this.steeringTorque = steeringTorque
            if (gearShifter.isNotEmpty()) this.gearShifter = gearShifter
            this.cruiseEnabled = cruiseEnabled
            this.cruiseAvailable = cruiseAvailable
            if (!this.vEgoClusterSeen && vEgoCluster != 0.0) {
                this.vEgoClusterSeen = true
            }
            cachedSnapshot = null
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
        alertType: String = "",
        hasExperimentalSwitch: Boolean? = null,
    ) {
        synchronized(lock) {
            if (personality != null) this.personality = personality
            if (hasExperimentalSwitch != null) this.hasExperimentalSwitch = hasExperimentalSwitch
            if (enabled) {
                openpilotStopReason = null
            } else if (this.enabled) {
                openpilotStopReason = when {
                    alertType.endsWith("/immediateDisable") -> alertText2.ifBlank { alertText1 }
                    this.openpilotState == "softDisabling" -> this.alertText2.ifBlank { this.alertText1 }
                    else -> null
                }
            }
            this.alertType = alertType
            this.enabled = enabled
            this.experimentalMode = experimentalMode
            this.alertText1 = alertText1
            this.alertText2 = alertText2
            this.alertSize = alertSize
            this.alertStatus = alertStatus
            this.openpilotState = openpilotState
            this.started = true
            updateEngagementStatusLocked()
            cachedSnapshot = null
        }
    }

    fun applySelfdriveStateSP(
        madsEnabled: Boolean,
        madsActive: Boolean,
        madsState: String = this.madsState,
        madsAvailable: Boolean = this.madsAvailable,
        icbm: SunnypilotIcbmState? = null,
    ) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            this.madsEnabled = madsEnabled
            this.madsActive = madsActive
            if (madsState.isNotEmpty()) this.madsState = madsState
            this.madsAvailable = madsAvailable
            if (icbm != null) {
                this.icbm = icbm.copy(available = this.icbm.available || icbm.available)
            }
            updateEngagementStatusLocked()
            cachedSnapshot = null
        }
    }

    fun applyOnroadEvents(overrideLongitudinal: Boolean, notReadyReason: String? = null) {
        synchronized(lock) {
            this.notReadyReason = notReadyReason
            this.overrideLongitudinal = overrideLongitudinal
            updateEngagementStatusLocked()
            cachedSnapshot = null
        }
    }

    fun applyControlsState(
        vCruiseDeprecated: Double,
        curvature: Double? = null,
        desiredCurvature: Double? = null,
        lateralControlKind: String? = null,
        lateralSaturated: Boolean = false,
    ) {
        synchronized(lock) {
            this.vCruiseDeprecated = vCruiseDeprecated
            if (curvature != null) this.curvature = curvature
            if (desiredCurvature != null) this.desiredCurvature = desiredCurvature
            if (!lateralControlKind.isNullOrEmpty()) this.lateralControlKind = lateralControlKind
            this.lateralSaturated = lateralSaturated
            cachedSnapshot = null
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
        brakeDisengageProb: Double? = null,
        steerOverrideProb: Double? = null,
        laneLineStds: DoubleArray? = null,
    ) {
        synchronized(lock) {
            this.pathX = pathX
            this.pathY = pathY
            this.pathZ = pathZ
            this.laneLineX = laneLineX
            this.laneLineY = laneLineY
            this.laneLineZ = laneLineZ
            this.laneLineProbs = laneLineProbs.copyOf()
            if (laneLineStds != null && laneLineStds.isNotEmpty()) {
                this.laneLineStds = laneLineStds.copyOf()
            }
            this.roadEdgeX = roadEdgeX
            this.roadEdgeY = roadEdgeY
            this.roadEdgeZ = roadEdgeZ
            this.roadEdgeStds = roadEdgeStds.copyOf()
            this.accelerationX = accelerationX

            if (brakeDisengageProb != null || steerOverrideProb != null) {
                this.confidenceSeen = true
                if (brakeDisengageProb != null) {
                    this.brakeDisengageProb = brakeDisengageProb.coerceIn(0.0, 1.0)
                }
                if (steerOverrideProb != null) {
                    this.steerOverrideProb = steerOverrideProb.coerceIn(0.0, 1.0)
                }
            }
            val latOnly = (!enabled && (madsActive || (carControlSeen && latActive && !longActive))) ||
                (enabled && carControlSeen && latActive && !longActive)
            val confidenceTarget = when {
                latOnly -> 1.0 - this.steerOverrideProb
                status == EngagementStatus.LONG_ONLY -> 1.0 - this.brakeDisengageProb
                else -> (1.0 - this.brakeDisengageProb) * (1.0 - this.steerOverrideProb)
            }.coerceIn(0.0, 1.0)
            this.modelConfidence = (this.modelConfidence + 0.09 * (confidenceTarget - this.modelConfidence))
                .coerceIn(0.0, 1.0)

            val target = if (allowThrottle) 1.0 else 0.0
            val alpha = 0.05 / (0.25 + 0.05) // 20 Hz model rate, tau = 0.25s
            throttleBlend += alpha * (target - throttleBlend)

            val v2 = vEgo * vEgo
            val latGot = curvature * v2
            val effAccel = when {
                abs(aEgo) > 0.01 -> aEgo
                abs(actuatorsAccel) > 0.01 -> actuatorsAccel
                else -> aTarget
            }
            latAccelWantHistory.push(if (latActive) (desiredCurvature * v2).toFloat() else 0f)
            latAccelGotHistory.push(latGot.toFloat())
            accelCmdHistory.push(if (longActive) actuatorsAccel.toFloat() else 0f)
            accelActualHistory.push(aEgo.toFloat())
            gForceLatHistory.push((latGot / GRAVITY_MS2).toFloat())
            gForceLongHistory.push((effAccel / GRAVITY_MS2).toFloat())
            cachedSnapshot = null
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
            this.rpyCalib = rpyCalib.copyOf()
            this.wideFromDeviceEuler = wideFromDeviceEuler.copyOf()
            this.calStatus = calStatus
            this.calibHeight = calibHeight.copyOf()
            this.calPerc = calPerc.coerceIn(0, 100)
            cachedSnapshot = null
        }
    }

    fun applyRadarState(leadOne: LeadVehicleData?, leadTwo: LeadVehicleData?) {
        synchronized(lock) {
            this.leadOne = leadOne
            this.leadTwo = leadTwo
            cachedSnapshot = null
        }
    }

    fun applyDriverMonitoring(
        faceDetected: Boolean,
        isDistracted: Boolean,
        awareness: Double,
        isActiveMode: Boolean = false,
        sleepWarning: Boolean = false,
        isRhd: Boolean = false,
        headPitchRad: Double = 0.0,
        headYawRad: Double = 0.0,
        dmPolicy: String = "",
    ) {
        synchronized(lock) {
            this.dmSeen = true
            this.dmFaceDetected = faceDetected
            this.dmDistracted = isDistracted
            this.dmAwareness = awareness.coerceIn(0.0, 1.0)
            this.dmIsActiveMode = isActiveMode
            this.dmSleepWarning = sleepWarning
            if (dmPolicy.isNotEmpty()) this.dmPolicy = dmPolicy

            val pitch = headPitchRad + 6.0 * PI / 180.0
            val yaw = headYawRad * if (isRhd) 1.0 else -1.0
            val targetDeg = Math.toDegrees(atan2(pitch * 2.0, yaw))
            val diff = ((targetDeg - dmRotationDeg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
            this.dmRotationDeg += 0.35 * diff
            cachedSnapshot = null
        }
    }

    /** [direction]: 0 none, 1 left, 2 right. [laneChangeState]: 0 off, 1 pre, 2 starting, 3 finishing. */
    fun applyModelMeta(laneChangeState: Int, direction: Int) {
        synchronized(lock) {
            this.laneChangeState = laneChangeState
            this.laneChangeDirection = direction
            cachedSnapshot = null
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
            cachedSnapshot = null
        }
    }

    fun applyLongitudinalPlanSP(
        vTargetKph: Double?,
        source: String,
        speedLimitMs: Double? = null,
        speedLimitLastMs: Double? = null,
        speedLimitOffsetMs: Double? = null,
        speedLimitValid: Boolean? = null,
        speedLimitLastValid: Boolean? = null,
        speedLimitFinalLastMs: Double? = null,
        speedLimitSource: String? = null,
        speedLimitAssistState: String? = null,
        scc: SunnypilotSccState? = null,
        greenLightAlert: Boolean? = null,
        leadDepartAlert: Boolean? = null,
    ) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            this.vTargetKph = vTargetKph
            this.longitudinalPlanSource = source
            if (speedLimitMs != null) {
                this.speedLimitMs = speedLimitMs
                planSpeedLimitSeen = true
            }
            if (speedLimitLastMs != null) this.speedLimitLastMs = speedLimitLastMs
            if (speedLimitOffsetMs != null) this.speedLimitOffsetMs = speedLimitOffsetMs
            if (speedLimitValid != null) this.speedLimitValid = speedLimitValid
            if (speedLimitLastValid != null) this.speedLimitLastValid = speedLimitLastValid
            if (speedLimitFinalLastMs != null) this.speedLimitFinalLastMs = speedLimitFinalLastMs
            if (speedLimitSource != null) this.speedLimitSource = speedLimitSource
            if (speedLimitAssistState != null) this.speedLimitAssistState = speedLimitAssistState
            if (scc != null) this.scc = scc
            if (greenLightAlert != null) this.greenLightAlert = greenLightAlert
            if (leadDepartAlert != null) this.spLeadDepartAlert = leadDepartAlert
            cachedSnapshot = null
        }
    }

    fun applyLiveMapDataSP(
        speedLimitAheadValid: Boolean,
        speedLimitAheadMs: Double,
        speedLimitAheadDistanceM: Double,
        roadName: String,
    ) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            this.speedLimitAheadValid = speedLimitAheadValid
            this.speedLimitAheadMs = speedLimitAheadMs
            this.speedLimitAheadDistanceM = speedLimitAheadDistanceM
            this.roadName = roadName
            cachedSnapshot = null
        }
    }

    fun applyCarControl(
        longActive: Boolean,
        latActive: Boolean = false,
        actuatorsAccel: Double = 0.0,
        targetSteeringAngleDeg: Double = 0.0,
    ) {
        synchronized(lock) {
            this.carControlSeen = true
            this.longActive = longActive
            this.latActive = latActive
            this.actuatorsAccel = actuatorsAccel
            this.targetSteeringAngleDeg = targetSteeringAngleDeg
            updateEngagementStatusLocked()
            cachedSnapshot = null
        }
    }

    fun applyCarControlSP(laneGuard: LaneGuardData) {
        synchronized(lock) {
            this.laneGuard = laneGuard
            cachedSnapshot = null
        }
    }

    fun applyModelDataV2SP(blendful: SunnypilotBlendfulState) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            this.blendful = blendful
            cachedSnapshot = null
        }
    }

    fun applyModelManagerSP(modelInfo: SunnypilotModelInfo) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            this.spModel = modelInfo.copy(
                nnlcModelName = modelInfo.nnlcModelName.ifEmpty { this.spModel.nnlcModelName },
            )
            cachedSnapshot = null
        }
    }

    fun applyCarParamsSP(nnlcModelName: String, icbmAvailable: Boolean) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            if (nnlcModelName.isNotEmpty()) {
                this.spModel = this.spModel.copy(nnlcModelName = nnlcModelName)
            }
            if (icbmAvailable) {
                this.icbm = this.icbm.copy(available = true)
            }
            cachedSnapshot = null
        }
    }

    fun applyCarStateSP(speedLimitMs: Double) {
        synchronized(lock) {
            this.sunnypilotDetected = true
            // The plan already holds the car's sign when sunnypilot's settings allow it.
            if (!planSpeedLimitSeen && speedLimitMs > 0.0 && (!this.speedLimitValid || this.speedLimitSource == "car" || this.speedLimitSource == "none")) {
                this.speedLimitMs = speedLimitMs
                this.speedLimitValid = true
                this.speedLimitSource = "car"
            }
            cachedSnapshot = null
        }
    }

    fun markSunnypilotDetected() {
        synchronized(lock) {
            this.sunnypilotDetected = true
            cachedSnapshot = null
        }
    }

    fun updateStandstillDuration(sec: Int) {
        synchronized(lock) {
            this.standstillDurationSec = sec.coerceAtLeast(0)
            cachedSnapshot = null
        }
    }

    fun updateComfortMetrics(score: Int, label: String) {
        synchronized(lock) {
            this.comfortScore = score.coerceIn(0, 100)
            if (label.isNotEmpty()) this.comfortLabel = label
            cachedSnapshot = null
        }
    }

    fun updateDashcamBufferSec(sec: Int) {
        synchronized(lock) {
            val clamped = sec.coerceAtLeast(0)
            if (this.dashcamBufferSec == clamped) return
            this.dashcamBufferSec = clamped
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun applyCarOutput(torque: Double, torqueOutputCan: Double) {
        synchronized(lock) {
            this.torqueOutput = torque
            cachedSnapshot = null
            val angleCapable = carBrand.equals("rivian", ignoreCase = true) &&
                (carFlags and RIVIAN_ANGLE_HARNESS_FLAG) != 0
            if (!angleCapable || !latActive) {
                this.lateralMode = null
                return
            }
            if (forceTorqueSteer) {
                this.zeroTorqueCanCount = 0
                this.lateralMode = LateralSteeringMode.TORQUE
                return
            }
            if (torqueOutputCan == 0.0) {
                this.zeroTorqueCanCount = minOf(ZERO_TORQUE_HOLD, this.zeroTorqueCanCount + 1)
            } else {
                this.zeroTorqueCanCount = 0
            }
            this.lateralMode = if (this.zeroTorqueCanCount >= ZERO_TORQUE_HOLD) {
                LateralSteeringMode.ANGLE
            } else {
                LateralSteeringMode.TORQUE
            }
        }
    }

    fun applyCarParams(brand: String, flags: Int, maxLateralAccel: Double?) {
        synchronized(lock) {
            if (brand.isNotEmpty()) this.carBrand = brand
            this.carFlags = flags
            if (maxLateralAccel != null && maxLateralAccel.isFinite() && maxLateralAccel > 0.1) {
                this.maxLateralAccel = maxLateralAccel
            }
            cachedSnapshot = null
        }
    }

    fun applyVehicleParameters(rollRad: Double) {
        synchronized(lock) {
            if (rollRad.isFinite()) {
                this.roadRollRad = rollRad
                cachedSnapshot = null
            }
        }
    }

    fun applyOpviewParams(
        isMetric: Boolean?,
        speedLimitMode: Int? = null,
        forceTorqueSteer: Boolean? = null,
        trueVEgoUi: Boolean? = null,
        liveSpeedCorrection: Boolean? = null,
        cruiseSpeedOffsetKph: Int? = null,
        carBrand: String? = null,
        carFlags: Int? = null,
        carMaxLateralAccel: Double? = null,
    ) {
        synchronized(lock) {
            if (isMetric != null) this.isMetric = isMetric
            if (speedLimitMode != null) this.speedLimitMode = speedLimitMode
            if (forceTorqueSteer != null) this.forceTorqueSteer = forceTorqueSteer
            if (trueVEgoUi != null) this.trueVEgoUi = trueVEgoUi
            if (liveSpeedCorrection != null) this.liveSpeedCorrection = liveSpeedCorrection
            if (cruiseSpeedOffsetKph != null) this.cruiseSpeedOffsetKph = cruiseSpeedOffsetKph
            if (!carBrand.isNullOrEmpty()) this.carBrand = carBrand
            if (carFlags != null) this.carFlags = carFlags
            if (carMaxLateralAccel != null && carMaxLateralAccel.isFinite() && carMaxLateralAccel > 0.1) {
                this.maxLateralAccel = carMaxLateralAccel
            }
            cachedSnapshot = null
        }
    }

    fun applyDeviceState(
        deviceType: String,
        maxTempC: Double,
        thermalStatus: String = "",
        networkType: String = "",
        memoryUsagePercent: Int = 0,
        cpuTempC: Double = 0.0,
        freeSpacePercent: Double = -1.0,
        networkStrength: String = "",
        powerDrawW: Double = -1.0,
        started: Boolean? = null,
    ) {
        synchronized(lock) {
            this.deviceSeen = true
            if (deviceType.isNotEmpty()) this.deviceType = deviceType
            val effectiveCpu = if (cpuTempC > 0.0) cpuTempC else maxTempC
            val effectiveMax = if (maxTempC > 0.0) maxTempC else effectiveCpu
            if (effectiveMax > 0.0) this.maxTempC = effectiveMax
            if (effectiveCpu > 0.0) this.cpuTempC = effectiveCpu
            if (thermalStatus.isNotEmpty()) this.thermalStatus = thermalStatus
            if (networkType.isNotEmpty()) this.networkType = networkType
            if (memoryUsagePercent > 0) this.memoryUsagePercent = memoryUsagePercent
            if (freeSpacePercent >= 0.0) this.freeSpacePercent = freeSpacePercent.coerceIn(0.0, 100.0)
            if (networkStrength.isNotEmpty()) this.networkStrength = networkStrength
            if (powerDrawW >= 0.0) this.powerDrawW = powerDrawW
            if (started != null) this.started = started
            cachedSnapshot = null
        }
    }

    fun applyRoadCameraState(sensor: String) {
        if (sensor.isEmpty()) return
        synchronized(lock) {
            this.sensor = sensor
            cachedSnapshot = null
        }
    }

    fun applyGps(
        hasFix: Boolean,
        latitude: Double,
        longitude: Double,
        speedMs: Double,
        bearingDeg: Double?,
    ) {
        synchronized(lock) {
            this.gpsSeen = true
            this.gpsFix = hasFix
            cachedSnapshot = null
            if (!hasFix) return
            this.gpsLat = latitude
            this.gpsLon = longitude
            this.gpsSpeedMs = speedMs
            if (bearingDeg != null && bearingDeg.isFinite() && speedMs > 1.5) {
                this.gpsBearingDeg = bearingDeg
            }
        }
    }

    fun applyNavInstruction(
        valid: Boolean,
        primary: String = "",
        secondary: String = "",
        maneuverType: String = "",
        maneuverModifier: String = "",
        maneuverDistanceM: Double = 0.0,
        distanceRemainingM: Double = 0.0,
        timeRemainingS: Double = 0.0,
        lanes: List<NavLaneData> = emptyList(),
    ) {
        synchronized(lock) {
            this.navValid = valid
            cachedSnapshot = null
            if (!valid) {
                this.navLanes = emptyList()
                this.navPrimary = ""
                this.navSecondary = ""
                this.navManeuverType = ""
                this.navManeuverModifier = ""
                this.navManeuverDistanceM = 0.0
                return
            }
            this.navPrimary = primary
            this.navSecondary = secondary
            this.navManeuverType = maneuverType
            this.navManeuverModifier = maneuverModifier
            this.navManeuverDistanceM = maneuverDistanceM
            this.navDistanceRemainingM = distanceRemainingM
            this.navTimeRemainingS = timeRemainingS
            this.navLanes = lanes.toList()
        }
    }

    fun applyNavRoute(coordinateCount: Int) {
        synchronized(lock) {
            this.navRouteCount = coordinateCount.coerceAtLeast(0)
            cachedSnapshot = null
        }
    }

    fun applyNavDestinationResult(ok: Boolean, error: String) {
        synchronized(lock) {
            this.navDestinationError = if (ok) "" else error.ifEmpty { "Destination rejected by comma" }
            cachedSnapshot = null
        }
    }

    fun applyLinkStats(stats: WebRtcLinkStats) {
        synchronized(lock) {
            this.linkStats = stats
            if (stats.rttMs >= 0) {
                rttHistory.push(stats.rttMs)
            }
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun setLeadDeparting(departing: Boolean) {
        synchronized(lock) {
            if (this.leadDeparting == departing) return
            this.leadDeparting = departing
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun showHudToast(
        text: String,
        accentColor: Int = 0xFF00E5FF.toInt(),
        durationMs: Long = 2_800L,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            this.hudToast = if (text.isEmpty()) {
                HudToast()
            } else {
                HudToast(text = text, accentColor = accentColor, expiresAtMs = nowMs + durationMs.coerceAtLeast(1L))
            }
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun updateLiveTrip(metrics: LiveTripMetrics, notify: Boolean = true) {
        synchronized(lock) {
            if (this.liveTrip == metrics) return
            this.liveTrip = metrics
            cachedSnapshot = null
        }
        if (notify) {
            dispatchListeners()
        }
    }

    fun setCabinAccess(driverCameraAllowed: Boolean, microphoneAllowed: Boolean, microphoneOn: Boolean) {
        synchronized(lock) {
            this.driverCameraAllowed = driverCameraAllowed
            this.microphoneAllowed = microphoneAllowed
            this.microphoneOn = microphoneOn
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    fun setTopologySummary(summary: String) {
        synchronized(lock) {
            if (this.topologySummary == summary) return
            this.topologySummary = summary
            cachedSnapshot = null
        }
        dispatchListeners()
    }

    companion object {
        const val MAX_LOG_LINES = 8
        const val TRACE_HISTORY_LENGTH = 200
        const val GFORCE_HISTORY_LENGTH = 24
        const val RTT_HISTORY_LENGTH = 30
        const val NOT_READY = "NOT READY"
        const val SPEED_LIMIT_MODE_OFF = 0
        const val SPEED_LIMIT_MODE_INFO = 1
        const val SPEED_LIMIT_MODE_WARNING = 2
        const val RIVIAN_ANGLE_HARNESS_FLAG = 2
        const val ZERO_TORQUE_HOLD = 5

        const val ALERT_SIZE_NONE = 0
        const val ALERT_SIZE_SMALL = 1
        const val ALERT_SIZE_MID = 2
        const val ALERT_SIZE_FULL = 3

        const val ALERT_STATUS_NORMAL = 0
        const val ALERT_STATUS_USER_PROMPT = 1
        const val ALERT_STATUS_CRITICAL = 2
    }
}
