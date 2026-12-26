package ai.comma.auto.service

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Pure deterministic detector that inspects live [OpenpilotUiSnapshot] transitions
 * and emits debounced [DriveEvent] entries for disengagements, alerts, blind-spot conflicts,
 * hard braking, steering saturation, thermal warnings, and manual bookmarks.
 */
class DriveEventDetector {

    private val lock = Any()
    private var wasEngaged: Boolean = false
    private var wasCritical: Boolean = false
    private var wasCommaBookmark: Boolean = false
    private var lastBookmarkMs: Long = Long.MIN_VALUE
    private var steerSaturatedSinceMs: Long = Long.MIN_VALUE

    private var lastDisengageMs: Long = Long.MIN_VALUE
    private var lastCriticalMs: Long = Long.MIN_VALUE
    private var lastBlindspotMs: Long = Long.MIN_VALUE
    private var lastEdgeBlockMs: Long = Long.MIN_VALUE
    private var lastClosingFastMs: Long = Long.MIN_VALUE
    private var lastHardBrakeMs: Long = Long.MIN_VALUE
    private var lastSteerSatMs: Long = Long.MIN_VALUE
    private var lastThermalMs: Long = Long.MIN_VALUE

    private val seq = AtomicInteger(0)

    fun evaluate(
        snap: OpenpilotUiSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        locationOptIn: Boolean = false,
        activeClipId: String? = null,
        clipOffsetSec: Int = 0,
    ): List<DriveEvent> = synchronized(lock) {
        val events = ArrayList<DriveEvent>()
        val unit = if (snap.isMetric) "km/h" else "mph"
        val speedVal = snap.displaySpeed.roundToInt()
        val lat = if (locationOptIn && snap.gpsFix) snap.gpsLat else null
        val lon = if (locationOptIn && snap.gpsFix) snap.gpsLon else null

        // 1. Disengagement while moving
        if (wasEngaged && !snap.isEngaged && snap.vEgo >= 2.2) {
            if (lastDisengageMs == Long.MIN_VALUE || nowMs - lastDisengageMs >= COOLDOWN_DISENGAGE_MS) {
                lastDisengageMs = nowMs
                val stopReason = snap.openpilotStopReason
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.DISENGAGEMENT,
                        title = if (stopReason != null) TITLE_STOPPED_ITSELF else "openpilot Disengaged",
                        detail = "$speedVal $unit" + (stopReason ?: if (snap.brakePressed) "Brake" else "").let { if (it.isEmpty()) it else " · $it" },
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        }
        wasEngaged = snap.isEngaged

        // 2. Critical alert / FCW rising edge
        val isCritical = snap.fcw || snap.effectiveAlertStatus == OpenpilotUiState.ALERT_STATUS_CRITICAL
        if (isCritical && !wasCritical) {
            if (lastCriticalMs == Long.MIN_VALUE || nowMs - lastCriticalMs >= COOLDOWN_CRITICAL_MS) {
                lastCriticalMs = nowMs
                val title = snap.effectiveAlertText1.ifBlank { "Critical Alert" }
                val detail = snap.effectiveAlertText2.ifBlank { "$speedVal $unit" }
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.CRITICAL_ALERT,
                        title = title,
                        detail = detail,
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        }
        wasCritical = isCritical

        // 3. Blind-spot conflict (blinker active toward occupied blind spot)
        if ((snap.isBlindspotDangerLeft || snap.isBlindspotDangerRight) && snap.vEgo >= 2.0) {
            if (lastBlindspotMs == Long.MIN_VALUE || nowMs - lastBlindspotMs >= COOLDOWN_BLINDSPOT_MS) {
                lastBlindspotMs = nowMs
                val side = if (snap.isBlindspotDangerLeft) "Left" else "Right"
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.BLINDSPOT_CONFLICT,
                        title = "$side Blind-Spot Conflict",
                        detail = "Blinker active at $speedVal $unit",
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        }

        // 3b. sunnypilot Road-Edge lane change block
        if ((snap.isRoadEdgeBlockedLeft || snap.isRoadEdgeBlockedRight) && snap.vEgo >= 2.0) {
            if (lastEdgeBlockMs == Long.MIN_VALUE || nowMs - lastEdgeBlockMs >= COOLDOWN_EDGE_BLOCK_MS) {
                lastEdgeBlockMs = nowMs
                val side = if (snap.isRoadEdgeBlockedLeft) "Left" else "Right"
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.ROAD_EDGE_BLOCK,
                        title = "$side Road-Edge LC Block",
                        detail = "Lane change blocked at $speedVal $unit",
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        }

        // 3c. Rapid closing rate (low TTC)
        if (snap.isClosingFast) {
            if (lastClosingFastMs == Long.MIN_VALUE || nowMs - lastClosingFastMs >= COOLDOWN_CLOSING_FAST_MS) {
                lastClosingFastMs = nowMs
                val ttc = snap.leadTtcSec ?: 0.0
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.CLOSING_FAST,
                        title = "Closing Fast",
                        detail = String.format(Locale.US, "TTC %.1fs at %d %s", ttc, speedVal, unit),
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        }

        // 4. Hard brake event
        if (snap.effectiveAccelMs2 <= -3.5 && snap.vEgo >= 3.0) {
            if (lastHardBrakeMs == Long.MIN_VALUE || nowMs - lastHardBrakeMs >= COOLDOWN_HARD_BRAKE_MS) {
                lastHardBrakeMs = nowMs
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.HARD_BRAKE,
                        title = "Hard Braking",
                        detail = String.format(Locale.US, "%.1f m/s² at %d %s", snap.effectiveAccelMs2, speedVal, unit),
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        }

        // 5. Sustained steering saturation while engaged
        if (snap.lateralSaturated && snap.isEngaged) {
            if (steerSaturatedSinceMs == Long.MIN_VALUE) {
                steerSaturatedSinceMs = nowMs
            } else if (nowMs - steerSaturatedSinceMs >= STEER_SAT_SUSTAIN_MS &&
                (lastSteerSatMs == Long.MIN_VALUE || nowMs - lastSteerSatMs >= COOLDOWN_STEER_SAT_MS)
            ) {
                lastSteerSatMs = nowMs
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.STEER_SATURATED,
                        title = "Steering Saturated",
                        detail = String.format(Locale.US, "%.1f° at %d %s", snap.steeringAngleDeg, speedVal, unit),
                        speedMs = snap.vEgo,
                        roadName = snap.roadName,
                        latitude = lat,
                        longitude = lon,
                        clipId = activeClipId,
                        clipOffsetSec = clipOffsetSec,
                    ),
                )
            }
        } else {
            steerSaturatedSinceMs = Long.MIN_VALUE
        }

        // 6. Thermal warning
        if (snap.isDeviceHot && (lastThermalMs == Long.MIN_VALUE || nowMs - lastThermalMs >= COOLDOWN_THERMAL_MS)) {
            lastThermalMs = nowMs
            events.add(
                DriveEvent(
                    id = nextId(nowMs),
                    timestampMs = nowMs,
                    type = DriveEventType.THERMAL_WARNING,
                    title = "High Device Temp",
                    detail = "${snap.maxTempC.roundToInt()}°C (${snap.thermalStatus.ifBlank { "hot" }})",
                    speedMs = snap.vEgo,
                    roadName = snap.roadName,
                    latitude = lat,
                    longitude = lon,
                    clipId = activeClipId,
                    clipOffsetSec = clipOffsetSec,
                ),
            )
        }

        return events
    }

    /** True once when the comma confirms a bookmark made there, unless the app made one just before. */
    fun commaBookmarked(snap: OpenpilotUiSnapshot, nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val shown = snap.alertType.startsWith("userBookmark")
        val isNew = shown && !wasCommaBookmark
        wasCommaBookmark = shown
        isNew && (lastBookmarkMs == Long.MIN_VALUE || nowMs - lastBookmarkMs >= BOOKMARK_REPEAT_MS)
    }

    fun createManualBookmark(
        snap: OpenpilotUiSnapshot,
        note: String = "",
        nowMs: Long = System.currentTimeMillis(),
        locationOptIn: Boolean = false,
        activeClipId: String? = null,
        clipOffsetSec: Int = 0,
    ): DriveEvent = synchronized(lock) {
        lastBookmarkMs = nowMs
        val unit = if (snap.isMetric) "km/h" else "mph"
        val speedVal = snap.displaySpeed.roundToInt()
        val roadPart = snap.roadName.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
        val detail = note.ifBlank {
            "$speedVal $unit$roadPart · ${snap.status.name}"
        }
        return DriveEvent(
            id = nextId(nowMs),
            timestampMs = nowMs,
            type = DriveEventType.MANUAL_BOOKMARK,
            title = "Drive Bookmark",
            detail = detail,
            speedMs = snap.vEgo,
            roadName = snap.roadName,
            latitude = if (locationOptIn && snap.gpsFix) snap.gpsLat else null,
            longitude = if (locationOptIn && snap.gpsFix) snap.gpsLon else null,
            clipId = activeClipId,
            clipOffsetSec = clipOffsetSec,
        )
    }

    fun reset() = synchronized(lock) {
        wasEngaged = false
        wasCritical = false
        wasCommaBookmark = false
        steerSaturatedSinceMs = Long.MIN_VALUE
        lastDisengageMs = Long.MIN_VALUE
        lastCriticalMs = Long.MIN_VALUE
        lastBlindspotMs = Long.MIN_VALUE
        lastEdgeBlockMs = Long.MIN_VALUE
        lastClosingFastMs = Long.MIN_VALUE
        lastHardBrakeMs = Long.MIN_VALUE
        lastSteerSatMs = Long.MIN_VALUE
        lastThermalMs = Long.MIN_VALUE
    }

    private fun nextId(nowMs: Long): String = "ev_${nowMs}_${seq.incrementAndGet()}"

    companion object {
        /** Saved with every such event, so changing it would hide the older ones from [openpilotStoppedItself]. */
        internal const val TITLE_STOPPED_ITSELF = "openpilot Stopped Itself"

        private const val BOOKMARK_REPEAT_MS = 2_000L
        private const val COOLDOWN_DISENGAGE_MS = 6_000L
        private const val COOLDOWN_CRITICAL_MS = 8_000L
        private const val COOLDOWN_BLINDSPOT_MS = 6_000L
        private const val COOLDOWN_EDGE_BLOCK_MS = 6_000L
        private const val COOLDOWN_CLOSING_FAST_MS = 10_000L
        private const val COOLDOWN_HARD_BRAKE_MS = 10_000L
        private const val STEER_SAT_SUSTAIN_MS = 1_500L
        private const val COOLDOWN_STEER_SAT_MS = 15_000L
        private const val COOLDOWN_THERMAL_MS = 60_000L
    }
}

/** True when openpilot ended the engagement, false when the driver did. Only for disengagements. */
internal val DriveEvent.openpilotStoppedItself: Boolean
    get() = title == DriveEventDetector.TITLE_STOPPED_ITSELF
