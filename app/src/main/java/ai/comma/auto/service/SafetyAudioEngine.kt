package ai.comma.auto.service

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import java.util.Locale

enum class SafetyCue {
    ENGAGED,
    DISENGAGED,
    BLINDSPOT_DANGER,
    ROAD_EDGE_BLOCK,
    LEAD_DEPARTED,
    GREEN_LIGHT,
    CLOSING_FAST,
    MADS_PAUSED,
    CRITICAL_ALERT,
    OVERSPEED,
    THERMAL_WARN,
}

/**
 * Pure detector for lead-vehicle departure while stopped (e.g. traffic light green / stop-and-go).
 * Arms after ego is stopped for at least 2 seconds with a close lead vehicle, then fires once
 * if the lead pulls away by >= 3.5m or accelerates >= 1.8 m/s while ego remains stationary.
 */
class LeadDepartureDetector {
    private var stoppedSinceMs: Long = Long.MIN_VALUE
    private var baseLeadDistM: Double = -1.0
    private var firedThisStop: Boolean = false
    private var lastFireMs: Long = Long.MIN_VALUE
    private var activeUntilMs: Long = Long.MIN_VALUE

    fun update(snap: OpenpilotUiSnapshot, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (snap.vEgo > 1.2) {
            stoppedSinceMs = Long.MIN_VALUE
            baseLeadDistM = -1.0
            firedThisStop = false
            activeUntilMs = Long.MIN_VALUE
            return false
        }

        val lead = snap.leadOne
        val hasCloseLead = lead != null && lead.status && lead.dRel in 2.0..20.0
        val isStopped = snap.standstill || snap.vEgo < 0.4

        if (isStopped && hasCloseLead) {
            if (stoppedSinceMs == Long.MIN_VALUE) {
                stoppedSinceMs = nowMs
                baseLeadDistM = lead!!.dRel
                firedThisStop = false
            } else if (lead!!.dRel < baseLeadDistM) {
                baseLeadDistM = lead.dRel
            }
        }

        if (stoppedSinceMs != Long.MIN_VALUE &&
            !firedThisStop &&
            nowMs - stoppedSinceMs >= MIN_STOP_DURATION_MS &&
            (lastFireMs == Long.MIN_VALUE || nowMs - lastFireMs >= COOLDOWN_MS) &&
            lead != null &&
            lead.status &&
            snap.vEgo < 0.8 &&
            (lead.dRel - baseLeadDistM >= DEPARTURE_DELTA_M || lead.vRel >= DEPARTURE_REL_V_MS)
        ) {
            firedThisStop = true
            lastFireMs = nowMs
            activeUntilMs = nowMs + ACTIVE_WINDOW_MS
            return true
        }

        return false
    }

    fun isLeadDeparting(nowMs: Long = System.currentTimeMillis()): Boolean {
        return activeUntilMs != Long.MIN_VALUE && nowMs < activeUntilMs
    }

    fun reset() {
        stoppedSinceMs = Long.MIN_VALUE
        baseLeadDistM = -1.0
        firedThisStop = false
        lastFireMs = Long.MIN_VALUE
        activeUntilMs = Long.MIN_VALUE
    }

    companion object {
        private const val MIN_STOP_DURATION_MS = 2_000L
        private const val DEPARTURE_DELTA_M = 3.5
        private const val DEPARTURE_REL_V_MS = 1.8
        private const val COOLDOWN_MS = 8_000L
        private const val ACTIVE_WINDOW_MS = 3_500L
    }
}

/**
 * Pure state-transition detector for engagement chimes, blind-spot danger, road-edge LC blocks,
 * lead departure, green-light alerts, rapid closing TTC, MADS pause, critical alerts, overspeed warnings, and thermal alerts.
 */
class SafetyCueDetector {
    private val leadDeparture = LeadDepartureDetector()

    private var seenTelemetry: Boolean = false
    private var prevEngaged: Boolean = false
    private var prevCritical: Boolean = false
    private var prevOverspeed: Boolean = false
    private var prevGreenLight: Boolean = false
    private var prevSpLeadDepart: Boolean = false
    private var prevMadsActive: Boolean = false

    private var lastBlindspotMs: Long = Long.MIN_VALUE
    private var lastEdgeBlockMs: Long = Long.MIN_VALUE
    private var lastGreenLightMs: Long = Long.MIN_VALUE
    private var lastSpLeadDepartMs: Long = Long.MIN_VALUE
    private var lastClosingFastMs: Long = Long.MIN_VALUE
    private var lastMadsPausedMs: Long = Long.MIN_VALUE
    private var lastCriticalMs: Long = Long.MIN_VALUE
    private var lastOverspeedMs: Long = Long.MIN_VALUE
    private var lastThermalMs: Long = Long.MIN_VALUE

    fun evaluate(
        snap: OpenpilotUiSnapshot,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SafetyCue> {
        val cues = ArrayList<SafetyCue>()

        if (!seenTelemetry) {
            seenTelemetry = true
            prevEngaged = snap.isEngaged
            prevCritical = snap.fcw || snap.effectiveAlertStatus == OpenpilotUiState.ALERT_STATUS_CRITICAL
            prevOverspeed = snap.isOverspeed
            prevGreenLight = snap.greenLightAlert
            prevSpLeadDepart = snap.spLeadDepartAlert
            prevMadsActive = snap.madsActive
        } else {
            if (!prevEngaged && snap.isEngaged) {
                cues.add(SafetyCue.ENGAGED)
            } else if (prevEngaged && !snap.isEngaged && snap.vEgo >= 1.5) {
                cues.add(SafetyCue.DISENGAGED)
            }
            prevEngaged = snap.isEngaged

            if (prevMadsActive && snap.isMadsPaused && snap.vEgo >= 1.5) {
                if ((lastMadsPausedMs == Long.MIN_VALUE || nowMs - lastMadsPausedMs >= COOLDOWN_MADS_PAUSED_MS)) {
                    lastMadsPausedMs = nowMs
                    cues.add(SafetyCue.MADS_PAUSED)
                }
            }
            prevMadsActive = snap.madsActive
        }

        if ((snap.isBlindspotDangerLeft || snap.isBlindspotDangerRight) && snap.vEgo >= 2.0) {
            if (lastBlindspotMs == Long.MIN_VALUE || nowMs - lastBlindspotMs >= COOLDOWN_BLINDSPOT_MS) {
                lastBlindspotMs = nowMs
                cues.add(SafetyCue.BLINDSPOT_DANGER)
            }
        }

        if ((snap.isRoadEdgeBlockedLeft || snap.isRoadEdgeBlockedRight) && snap.vEgo >= 2.0) {
            if ((lastEdgeBlockMs == Long.MIN_VALUE || nowMs - lastEdgeBlockMs >= COOLDOWN_EDGE_BLOCK_MS)) {
                lastEdgeBlockMs = nowMs
                cues.add(SafetyCue.ROAD_EDGE_BLOCK)
            }
        }

        var emittedLeadDepart = false
        if (leadDeparture.update(snap, nowMs)) {
            cues.add(SafetyCue.LEAD_DEPARTED)
            emittedLeadDepart = true
        }
        val spLeadDepartNow = snap.spLeadDepartAlert && snap.vEgo < 0.8
        if (spLeadDepartNow && !prevSpLeadDepart && !emittedLeadDepart) {
            if ((lastSpLeadDepartMs == Long.MIN_VALUE || nowMs - lastSpLeadDepartMs >= COOLDOWN_GREEN_LIGHT_MS)) {
                lastSpLeadDepartMs = nowMs
                cues.add(SafetyCue.LEAD_DEPARTED)
            }
        }
        prevSpLeadDepart = spLeadDepartNow

        val greenNow = snap.greenLightAlert
        if (greenNow && !prevGreenLight && (lastGreenLightMs == Long.MIN_VALUE || nowMs - lastGreenLightMs >= COOLDOWN_GREEN_LIGHT_MS)) {
            lastGreenLightMs = nowMs
            cues.add(SafetyCue.GREEN_LIGHT)
        }
        prevGreenLight = greenNow

        if (snap.isClosingFast && (lastClosingFastMs == Long.MIN_VALUE || nowMs - lastClosingFastMs >= COOLDOWN_CLOSING_FAST_MS)) {
            lastClosingFastMs = nowMs
            cues.add(SafetyCue.CLOSING_FAST)
        }

        val criticalNow = snap.fcw || snap.effectiveAlertStatus == OpenpilotUiState.ALERT_STATUS_CRITICAL
        if (criticalNow && !prevCritical && (lastCriticalMs == Long.MIN_VALUE || nowMs - lastCriticalMs >= COOLDOWN_CRITICAL_MS)) {
            lastCriticalMs = nowMs
            cues.add(SafetyCue.CRITICAL_ALERT)
        }
        prevCritical = criticalNow

        val overspeedNow = snap.isOverspeed
        if (overspeedNow && !prevOverspeed && (lastOverspeedMs == Long.MIN_VALUE || nowMs - lastOverspeedMs >= COOLDOWN_OVERSPEED_MS)) {
            lastOverspeedMs = nowMs
            cues.add(SafetyCue.OVERSPEED)
        }
        prevOverspeed = overspeedNow

        val hot = snap.maxTempC >= 85.0 ||
            snap.thermalStatus.equals("red", ignoreCase = true) ||
            snap.thermalStatus.equals("danger", ignoreCase = true)
        if (hot && (lastThermalMs == Long.MIN_VALUE || nowMs - lastThermalMs >= COOLDOWN_THERMAL_MS)) {
            lastThermalMs = nowMs
            cues.add(SafetyCue.THERMAL_WARN)
        }

        return cues
    }

    fun isLeadDeparting(nowMs: Long = System.currentTimeMillis()): Boolean = leadDeparture.isLeadDeparting(nowMs)

    fun reset() {
        leadDeparture.reset()
        seenTelemetry = false
        prevEngaged = false
        prevCritical = false
        prevOverspeed = false
        prevGreenLight = false
        prevSpLeadDepart = false
        prevMadsActive = false
        lastBlindspotMs = Long.MIN_VALUE
        lastEdgeBlockMs = Long.MIN_VALUE
        lastGreenLightMs = Long.MIN_VALUE
        lastSpLeadDepartMs = Long.MIN_VALUE
        lastClosingFastMs = Long.MIN_VALUE
        lastMadsPausedMs = Long.MIN_VALUE
        lastCriticalMs = Long.MIN_VALUE
        lastOverspeedMs = Long.MIN_VALUE
        lastThermalMs = Long.MIN_VALUE
    }

    companion object {
        private const val COOLDOWN_BLINDSPOT_MS = 3_500L
        private const val COOLDOWN_EDGE_BLOCK_MS = 4_000L
        private const val COOLDOWN_GREEN_LIGHT_MS = 8_000L
        private const val COOLDOWN_CLOSING_FAST_MS = 6_000L
        private const val COOLDOWN_MADS_PAUSED_MS = 6_000L
        private const val COOLDOWN_CRITICAL_MS = 5_000L
        private const val COOLDOWN_OVERSPEED_MS = 20_000L
        private const val COOLDOWN_THERMAL_MS = 60_000L

        fun spokenPhraseFor(cue: SafetyCue, snap: OpenpilotUiSnapshot): String? = when (cue) {
            SafetyCue.ENGAGED -> "Engaged"
            SafetyCue.DISENGAGED -> "Disengaged"
            SafetyCue.BLINDSPOT_DANGER -> if (snap.isBlindspotDangerLeft) {
                "Vehicle in left blind spot"
            } else {
                "Vehicle in right blind spot"
            }
            SafetyCue.ROAD_EDGE_BLOCK -> "Road edge blocking lane change"
            SafetyCue.LEAD_DEPARTED -> "Lead vehicle moving"
            SafetyCue.GREEN_LIGHT -> "Green light"
            SafetyCue.CLOSING_FAST -> {
                val ttc = snap.leadTtcSec
                if (ttc != null) {
                    String.format(Locale.US, "Closing fast, %.1f seconds", ttc)
                } else {
                    "Closing fast"
                }
            }
            SafetyCue.MADS_PAUSED -> "Steering paused"
            SafetyCue.CRITICAL_ALERT -> snap.effectiveAlertText1.ifBlank { "Take control" }
            SafetyCue.OVERSPEED -> "Above speed limit"
            SafetyCue.THERMAL_WARN -> "Device temperature high"
        }
    }
}

internal fun selectPrimaryCue(cues: List<SafetyCue>): SafetyCue? {
    if (cues.isEmpty()) return null
    return cues.minByOrNull { cue ->
        when (cue) {
            SafetyCue.CRITICAL_ALERT -> 0
            SafetyCue.CLOSING_FAST -> 1
            SafetyCue.BLINDSPOT_DANGER -> 2
            SafetyCue.ROAD_EDGE_BLOCK -> 3
            SafetyCue.DISENGAGED -> 4
            SafetyCue.MADS_PAUSED -> 5
            SafetyCue.GREEN_LIGHT -> 6
            SafetyCue.LEAD_DEPARTED -> 7
            SafetyCue.OVERSPEED -> 8
            SafetyCue.THERMAL_WARN -> 9
            SafetyCue.ENGAGED -> 10
        }
    }
}

class SafetyAudioEngine(
    @Suppress("UNUSED_PARAMETER") context: Context,
) {
    private val lock = Any()
    private val detector = SafetyCueDetector()
    private var toneGenerator: ToneGenerator? = null

    fun evaluate(
        snap: OpenpilotUiSnapshot,
        chimesEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SafetyCue> = synchronized(lock) {
        val cues = detector.evaluate(snap, nowMs)
        if (chimesEnabled && cues.isNotEmpty()) {
            selectPrimaryCue(cues)?.let { playCue(it) }
        }
        return cues
    }

    fun isLeadDeparting(nowMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        detector.isLeadDeparting(nowMs)
    }

    fun reset() = synchronized(lock) {
        detector.reset()
    }

    fun release() = synchronized(lock) {
        detector.reset()
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }

    private fun playCue(cue: SafetyCue) {
        runCatching {
            val tg = toneGenerator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75).also {
                toneGenerator = it
            }
            when (cue) {
                SafetyCue.ENGAGED -> tg.startTone(ToneGenerator.TONE_PROP_ACK, 110)
                SafetyCue.DISENGAGED -> tg.startTone(ToneGenerator.TONE_PROP_NACK, 140)
                SafetyCue.BLINDSPOT_DANGER -> tg.startTone(ToneGenerator.TONE_SUP_ERROR, 180)
                SafetyCue.ROAD_EDGE_BLOCK -> tg.startTone(ToneGenerator.TONE_SUP_ERROR, 160)
                SafetyCue.LEAD_DEPARTED -> tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 160)
                SafetyCue.GREEN_LIGHT -> tg.startTone(ToneGenerator.TONE_PROP_ACK, 150)
                SafetyCue.CLOSING_FAST -> tg.startTone(ToneGenerator.TONE_CDMA_ABBR_ALERT, 180)
                SafetyCue.MADS_PAUSED -> tg.startTone(ToneGenerator.TONE_PROP_NACK, 100)
                SafetyCue.CRITICAL_ALERT -> tg.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 240)
                SafetyCue.OVERSPEED -> tg.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
                SafetyCue.THERMAL_WARN -> tg.startTone(ToneGenerator.TONE_SUP_PIP, 180)
            }
        }
    }
}
