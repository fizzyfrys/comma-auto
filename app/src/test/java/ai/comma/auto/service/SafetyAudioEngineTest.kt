package ai.comma.auto.service

import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.OpenpilotUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyAudioEngineTest {

    @Test
    fun criticalAlertThatBeganDuringAReconnectIsHeardOnce() {
        val state = OpenpilotUiState()
        val detector = SafetyCueDetector()
        state.applySelfdriveState(true, false, "TAKE CONTROL", "", OpenpilotUiState.ALERT_SIZE_FULL, OpenpilotUiState.ALERT_STATUS_CRITICAL, "softDisabling")
        assertEquals(listOf(SafetyCue.CRITICAL_ALERT), detector.evaluate(state.snapshot(), 1_000L))
        assertTrue(detector.evaluate(state.snapshot(), 9_000L).isEmpty())
    }

    @Test
    fun leadDepartureDetectorTriggersOnceWhenStoppedLeadPullsAhead() {
        val state = OpenpilotUiState()
        val detector = LeadDepartureDetector()
        val t0 = 1_700_000_000_000L

        // Stopped close behind lead
        state.applyCarState(vEgo = 0.0, vEgoCluster = 0.0, vCruiseCluster = 70.0, standstill = true)
        state.applyRadarState(
            leadOne = LeadVehicleData(status = true, dRel = 4.5, vRel = 0.0, yRel = 0.0, radar = true),
            leadTwo = null,
        )
        assertFalse(detector.update(state.snapshot(), t0))
        assertFalse(detector.update(state.snapshot(), t0 + 2_100L))

        // Lead pulls away by >= 3.5m while ego stays stopped
        state.applyRadarState(
            leadOne = LeadVehicleData(status = true, dRel = 9.0, vRel = 2.4, yRel = 0.0, radar = true),
            leadTwo = null,
        )
        assertTrue(detector.update(state.snapshot(), t0 + 3_000L))
        assertTrue(detector.isLeadDeparting(t0 + 4_000L))
        // Should not re-fire repeatedly on same stop
        assertFalse(detector.update(state.snapshot(), t0 + 3_500L))

        // Resets once ego starts moving again
        state.applyCarState(vEgo = 4.0, vEgoCluster = 4.0, vCruiseCluster = 70.0, standstill = false)
        assertFalse(detector.update(state.snapshot(), t0 + 5_000L))
        assertFalse(detector.isLeadDeparting(t0 + 5_000L))
    }

    @Test
    fun safetyCueDetectorEmitsEngageBlindspotOverspeedAndCriticalCuesWithTolerance() {
        val state = OpenpilotUiState()
        val detector = SafetyCueDetector()
        val t0 = 1_700_000_000_000L

        state.setPreferences(isMetric = false, overspeedTolerance = 5)
        state.applyCarState(vEgo = 29.0, vEgoCluster = 29.0, vCruiseCluster = 110.0, cruiseEnabled = false)
        state.applySelfdriveState(false, false, "", "", 0, 0, "disabled")
        // Initial frame baselines transitions
        assertTrue(detector.evaluate(state.snapshot(), t0).isEmpty())

        // 1. Engagement chime
        state.applyCarState(vEgo = 29.0, vEgoCluster = 29.0, vCruiseCluster = 110.0, cruiseEnabled = true)
        state.applySelfdriveState(true, false, "", "", 0, 0, "enabled")
        assertTrue(detector.evaluate(state.snapshot(), t0 + 1_000L).contains(SafetyCue.ENGAGED))

        // 2. Overspeed respects +5 mph tolerance: 65 mph limit => 69 mph OK, 72 mph triggers
        state.applyOpviewParams(isMetric = false, speedLimitMode = OpenpilotUiState.SPEED_LIMIT_MODE_WARNING)
        state.applyLongitudinalPlanSP(
            vTargetKph = 112.0,
            source = "lead",
            speedLimitMs = 29.0576, // 65 mph
            speedLimitLastMs = 29.0576,
            speedLimitValid = true,
            speedLimitLastValid = true,
            speedLimitFinalLastMs = 29.0576,
            speedLimitSource = "mapd",
            speedLimitAssistState = "active",
        )
        state.applyCarState(vEgo = 30.8, vEgoCluster = 30.8, vCruiseCluster = 110.0, cruiseEnabled = true) // ~69 mph
        assertFalse(detector.evaluate(state.snapshot(), t0 + 2_000L).contains(SafetyCue.OVERSPEED))

        state.applyCarState(vEgo = 32.3, vEgoCluster = 32.3, vCruiseCluster = 110.0, cruiseEnabled = true) // ~72 mph
        assertTrue(detector.evaluate(state.snapshot(), t0 + 3_000L).contains(SafetyCue.OVERSPEED))

        // 3. Blindspot danger + critical alert + disengagement
        state.applyCarState(
            vEgo = 30.0,
            vEgoCluster = 30.0,
            vCruiseCluster = 110.0,
            cruiseEnabled = true,
            rightBlinker = true,
            rightBlindspot = true,
        )
        state.applySelfdriveState(
            enabled = true,
            experimentalMode = false,
            alertText1 = "TAKE CONTROL",
            alertText2 = "Sharp Curve",
            alertSize = OpenpilotUiState.ALERT_SIZE_MID,
            alertStatus = OpenpilotUiState.ALERT_STATUS_CRITICAL,
            openpilotState = "enabled",
        )
        val cues = detector.evaluate(state.snapshot(), t0 + 4_000L)
        assertTrue(cues.contains(SafetyCue.BLINDSPOT_DANGER))
        assertTrue(cues.contains(SafetyCue.CRITICAL_ALERT))

        state.applyCarState(vEgo = 25.0, vEgoCluster = 25.0, vCruiseCluster = 110.0, cruiseEnabled = false)
        state.applySelfdriveState(false, false, "", "", 0, 0, "disabled")
        assertEquals(listOf(SafetyCue.DISENGAGED), detector.evaluate(state.snapshot(), t0 + 8_000L))
    }

    @Test
    fun selectPrimaryCuePrioritizesHighestSeverityCue() {
        assertEquals(
            SafetyCue.CRITICAL_ALERT,
            selectPrimaryCue(listOf(SafetyCue.ENGAGED, SafetyCue.DISENGAGED, SafetyCue.CRITICAL_ALERT)),
        )
        assertEquals(
            SafetyCue.BLINDSPOT_DANGER,
            selectPrimaryCue(listOf(SafetyCue.OVERSPEED, SafetyCue.THERMAL_WARN, SafetyCue.BLINDSPOT_DANGER)),
        )
        org.junit.Assert.assertNull(selectPrimaryCue(emptyList()))
    }

    @Test
    fun warningsOnlyAndCallsKeepEveryWarningAndNothingElse() {
        val warnings = setOf(
            SafetyCue.CRITICAL_ALERT, SafetyCue.CLOSING_FAST, SafetyCue.BLINDSPOT_DANGER, SafetyCue.ROAD_EDGE_BLOCK, SafetyCue.MADS_PAUSED,
        )
        val all = SafetyCue.entries.toSet()
        for (directions in listOf(false, true)) {
            assertEquals(emptySet<SafetyCue>(), audibleCues(AudioCopilotMode.OFF, inCall = false, spokenDirections = directions))
            for (inCall in listOf(false, true)) assertEquals(warnings, audibleCues(AudioCopilotMode.WARNINGS, inCall, directions))
            for (mode in listOf(AudioCopilotMode.CHIMES, AudioCopilotMode.VOICE_COPILOT)) {
                assertEquals(all, audibleCues(mode, inCall = false, spokenDirections = directions))
                assertEquals(warnings, audibleCues(mode, inCall = true, spokenDirections = directions))
            }
        }
        assertEquals(emptySet<SafetyCue>(), audibleCues(AudioCopilotMode.OFF, inCall = true, spokenDirections = false))
        assertEquals(
            "it is spoken without a call, so a call must not silence it",
            setOf(SafetyCue.CRITICAL_ALERT), audibleCues(AudioCopilotMode.OFF, inCall = true, spokenDirections = true),
        )
    }

    @Test
    fun callsAreNeverTalkedOverAndSpeechFollowsTheChime() {
        val snap = OpenpilotUiState().apply { applySelfdriveState(true, false, "TAKE CONTROL", "", 2, OpenpilotUiState.ALERT_STATUS_CRITICAL, "enabled") }.snapshot()
        val cues = listOf(SafetyCue.CRITICAL_ALERT, SafetyCue.GREEN_LIGHT)
        fun said(mode: AudioCopilotMode, inCall: Boolean, directions: Boolean) =
            spokenPhrase(cues, audibleCues(mode, inCall, directions), mode, inCall, directions, snap)
        for (mode in AudioCopilotMode.entries) for (directions in listOf(false, true)) {
            assertEquals(null, said(mode, inCall = true, directions))
            val speaks = directions || mode == AudioCopilotMode.VOICE_COPILOT
            assertEquals("$mode $directions", if (speaks) "TAKE CONTROL" else null, said(mode, inCall = false, directions))
        }
    }

    @Test
    fun soundModesCycleWithWarningsAfterOff() {
        assertEquals(
            listOf(AudioCopilotMode.WARNINGS, AudioCopilotMode.CHIMES, AudioCopilotMode.VOICE_COPILOT, AudioCopilotMode.OFF),
            generateSequence(AudioCopilotMode.OFF.next()) { it.next() }.take(4).toList(),
        )
    }
}
