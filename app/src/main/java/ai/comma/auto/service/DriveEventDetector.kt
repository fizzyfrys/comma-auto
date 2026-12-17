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

    private var wasEngaged: Boolean = false
    private var wasCritical: Boolean = false
    private var steerSaturatedSinceMs: Long = 0L

    private var lastDisengageMs: Long = 0L
    private var lastCriticalMs: Long = 0L
    private var lastBlindspotMs: Long = 0L
    private var lastHardBrakeMs: Long = 0L
    private var lastSteerSatMs: Long = 0L
    private var lastThermalMs: Long = 0L

    private val seq = AtomicInteger(0)

    fun evaluate(
        snap: OpenpilotUiSnapshot,
        nowMs: Long = System.currentTimeMillis(),
        locationOptIn: Boolean = false,
        activeClipId: String? = null,
        clipOffsetSec: Int = 0,
    ): List<DriveEvent> {
        val events = ArrayList<DriveEvent>()
        val unit = if (snap.isMetric) "km/h" else "mph"
        val speedVal = snap.displaySpeed.roundToInt()
        val lat = if (locationOptIn && snap.gpsFix) snap.gpsLat else null
        val lon = if (locationOptIn && snap.gpsFix) snap.gpsLon else null

        // 1. Disengagement while moving
        if (wasEngaged && !snap.isEngaged && snap.vEgo >= 2.2) {
            if (nowMs - lastDisengageMs >= COOLDOWN_DISENGAGE_MS) {
                lastDisengageMs = nowMs
                events.add(
                    DriveEvent(
                        id = nextId(nowMs),
                        timestampMs = nowMs,
                        type = DriveEventType.DISENGAGEMENT,
                        title = "openpilot Disengaged",
                        detail = "$speedVal $unit${if (snap.brakePressed) " · Brake" else ""}",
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
            if (nowMs - lastCriticalMs >= COOLDOWN_CRITICAL_MS) {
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
            if (nowMs - lastBlindspotMs >= COOLDOWN_BLINDSPOT_MS) {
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

        // 4. Hard brake event
        if (snap.effectiveAccelMs2 <= -3.5 && snap.vEgo >= 3.0) {
            if (nowMs - lastHardBrakeMs >= COOLDOWN_HARD_BRAKE_MS) {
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
            if (steerSaturatedSinceMs == 0L) {
                steerSaturatedSinceMs = nowMs
            } else if (nowMs - steerSaturatedSinceMs >= STEER_SAT_SUSTAIN_MS &&
                nowMs - lastSteerSatMs >= COOLDOWN_STEER_SAT_MS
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
            steerSaturatedSinceMs = 0L
        }

        // 6. Thermal warning
        val thermalHot = snap.maxTempC >= 85.0 ||
            snap.thermalStatus.equals("red", ignoreCase = true) ||
            snap.thermalStatus.equals("danger", ignoreCase = true)
        if (thermalHot && nowMs - lastThermalMs >= COOLDOWN_THERMAL_MS) {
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

    fun createManualBookmark(
        snap: OpenpilotUiSnapshot,
        note: String = "",
        nowMs: Long = System.currentTimeMillis(),
        locationOptIn: Boolean = false,
        activeClipId: String? = null,
        clipOffsetSec: Int = 0,
    ): DriveEvent {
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

    fun reset() {
        wasEngaged = false
        wasCritical = false
        steerSaturatedSinceMs = 0L
        lastDisengageMs = 0L
        lastCriticalMs = 0L
        lastBlindspotMs = 0L
        lastHardBrakeMs = 0L
        lastSteerSatMs = 0L
        lastThermalMs = 0L
    }

    private fun nextId(nowMs: Long): String = "ev_${nowMs}_${seq.incrementAndGet()}"

    companion object {
        private const val COOLDOWN_DISENGAGE_MS = 6_000L
        private const val COOLDOWN_CRITICAL_MS = 8_000L
        private const val COOLDOWN_BLINDSPOT_MS = 6_000L
        private const val COOLDOWN_HARD_BRAKE_MS = 10_000L
        private const val STEER_SAT_SUSTAIN_MS = 1_500L
        private const val COOLDOWN_STEER_SAT_MS = 15_000L
        private const val COOLDOWN_THERMAL_MS = 60_000L
    }
}
