package ai.comma.auto.service

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator

enum class SafetyCue {
    ENGAGED,
    DISENGAGED,
    BLINDSPOT_DANGER,
    LEAD_DEPARTED,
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
    private var stoppedSinceMs: Long = 0L
    private var baseLeadDistM: Double = -1.0
    private var firedThisStop: Boolean = false
    private var lastFireMs: Long = 0L
    private var activeUntilMs: Long = 0L

    fun update(snap: OpenpilotUiSnapshot, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (snap.vEgo > 1.2) {
            stoppedSinceMs = 0L
            baseLeadDistM = -1.0
            firedThisStop = false
            activeUntilMs = 0L
            return false
        }

        val lead = snap.leadOne
        val hasCloseLead = lead != null && lead.status && lead.dRel in 2.0..20.0
        val isStopped = snap.standstill || snap.vEgo < 0.4

        if (isStopped && hasCloseLead) {
            if (stoppedSinceMs == 0L) {
                stoppedSinceMs = nowMs
                baseLeadDistM = lead!!.dRel
                firedThisStop = false
            } else if (lead!!.dRel < baseLeadDistM) {
                baseLeadDistM = lead.dRel
            }
        }

        if (stoppedSinceMs > 0L &&
            !firedThisStop &&
            nowMs - stoppedSinceMs >= MIN_STOP_DURATION_MS &&
            nowMs - lastFireMs >= COOLDOWN_MS &&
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
        return activeUntilMs > 0L && nowMs < activeUntilMs
    }

    fun reset() {
        stoppedSinceMs = 0L
        baseLeadDistM = -1.0
        firedThisStop = false
        lastFireMs = 0L
        activeUntilMs = 0L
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
 * Pure state-transition detector for engagement chimes, blind-spot danger,
 * lead departure, critical alerts, overspeed warnings, and thermal alerts.
 */
class SafetyCueDetector {
    private val leadDeparture = LeadDepartureDetector()

    private var seenTelemetry: Boolean = false
    private var prevEngaged: Boolean = false
    private var prevCritical: Boolean = false
    private var prevOverspeed: Boolean = false

    private var lastBlindspotMs: Long = 0L
    private var lastCriticalMs: Long = 0L
    private var lastOverspeedMs: Long = 0L
    private var lastThermalMs: Long = 0L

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
        } else {
            if (!prevEngaged && snap.isEngaged) {
                cues.add(SafetyCue.ENGAGED)
            } else if (prevEngaged && !snap.isEngaged && snap.vEgo >= 1.5) {
                cues.add(SafetyCue.DISENGAGED)
            }
            prevEngaged = snap.isEngaged
        }

        if ((snap.isBlindspotDangerLeft || snap.isBlindspotDangerRight) && snap.vEgo >= 2.0) {
            if (nowMs - lastBlindspotMs >= COOLDOWN_BLINDSPOT_MS) {
                lastBlindspotMs = nowMs
                cues.add(SafetyCue.BLINDSPOT_DANGER)
            }
        }

        if (leadDeparture.update(snap, nowMs)) {
            cues.add(SafetyCue.LEAD_DEPARTED)
        }

        val criticalNow = snap.fcw || snap.effectiveAlertStatus == OpenpilotUiState.ALERT_STATUS_CRITICAL
        if (criticalNow && !prevCritical && nowMs - lastCriticalMs >= COOLDOWN_CRITICAL_MS) {
            lastCriticalMs = nowMs
            cues.add(SafetyCue.CRITICAL_ALERT)
        }
        prevCritical = criticalNow

        val overspeedNow = snap.isOverspeed
        if (overspeedNow && !prevOverspeed && nowMs - lastOverspeedMs >= COOLDOWN_OVERSPEED_MS) {
            lastOverspeedMs = nowMs
            cues.add(SafetyCue.OVERSPEED)
        }
        prevOverspeed = overspeedNow

        val hot = snap.maxTempC >= 85.0 ||
            snap.thermalStatus.equals("red", ignoreCase = true) ||
            snap.thermalStatus.equals("danger", ignoreCase = true)
        if (hot && nowMs - lastThermalMs >= COOLDOWN_THERMAL_MS) {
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
        lastBlindspotMs = 0L
        lastCriticalMs = 0L
        lastOverspeedMs = 0L
        lastThermalMs = 0L
    }

    companion object {
        private const val COOLDOWN_BLINDSPOT_MS = 3_500L
        private const val COOLDOWN_CRITICAL_MS = 5_000L
        private const val COOLDOWN_OVERSPEED_MS = 20_000L
        private const val COOLDOWN_THERMAL_MS = 60_000L
    }
}

class SafetyAudioEngine(
    @Suppress("UNUSED_PARAMETER") context: Context,
) {
    private val detector = SafetyCueDetector()
    private var toneGenerator: ToneGenerator? = null

    fun evaluate(
        snap: OpenpilotUiSnapshot,
        chimesEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): List<SafetyCue> {
        val cues = detector.evaluate(snap, nowMs)
        if (chimesEnabled && cues.isNotEmpty()) {
            playCue(cues.first())
        }
        return cues
    }

    fun isLeadDeparting(nowMs: Long = System.currentTimeMillis()): Boolean = detector.isLeadDeparting(nowMs)

    fun reset() {
        detector.reset()
    }

    fun release() {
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
                SafetyCue.LEAD_DEPARTED -> tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 160)
                SafetyCue.CRITICAL_ALERT -> tg.startTone(ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK, 240)
                SafetyCue.OVERSPEED -> tg.startTone(ToneGenerator.TONE_PROP_BEEP, 100)
                SafetyCue.THERMAL_WARN -> tg.startTone(ToneGenerator.TONE_SUP_PIP, 180)
            }
        }
    }
}
