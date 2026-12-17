package ai.comma.auto.service

import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NavPromptTrackerTest {

    @Test
    fun deduplicatesPromptsAcrossApproachImminentAndArrivalStages() {
        val state = OpenpilotUiState()
        state.setPreferences(
            isMetric = true,
            cameraMode = CameraMode.AUTO,
            pathTheme = PathColorTheme.AUTOSPEED,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.OFF,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
        )
        val tracker = NavPromptTracker()

        // Far away (> 250m) stays quiet
        state.applyNavInstruction(
            valid = true,
            primary = "Market St",
            maneuverType = "turn",
            maneuverModifier = "right",
            maneuverDistanceM = 450.0,
        )
        assertNull(tracker.nextPrompt(state.snapshot()))

        // Approach (61..250m) fires once
        state.applyNavInstruction(
            valid = true,
            primary = "Market St",
            maneuverType = "turn",
            maneuverModifier = "right",
            maneuverDistanceM = 200.0,
        )
        val approach = tracker.nextPrompt(state.snapshot())
        assertNotNull(approach)
        assertTrue(approach!!.contains("200 meters"))
        assertTrue(approach.contains("turn right onto Market St"))
        assertNull(tracker.nextPrompt(state.snapshot()))

        // Imminent (<= 60m) fires once
        state.applyNavInstruction(
            valid = true,
            primary = "Market St",
            maneuverType = "turn",
            maneuverModifier = "right",
            maneuverDistanceM = 40.0,
        )
        assertEquals("turn right onto Market St now", tracker.nextPrompt(state.snapshot()))
        assertNull(tracker.nextPrompt(state.snapshot()))

        // Imperial formatting + arrival
        state.setPreferences(
            isMetric = false,
            cameraMode = CameraMode.AUTO,
            pathTheme = PathColorTheme.AUTOSPEED,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.OFF,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
        )
        state.applyNavInstruction(
            valid = true,
            primary = "Home",
            maneuverType = "arrive",
            maneuverModifier = "",
            maneuverDistanceM = 150.0,
        )
        val impApproach = tracker.nextPrompt(state.snapshot())
        assertTrue(impApproach!!.contains("feet"))

        state.applyNavInstruction(
            valid = true,
            primary = "Home",
            maneuverType = "arrive",
            maneuverModifier = "",
            maneuverDistanceM = 20.0,
        )
        assertEquals("You have arrived at Home", tracker.nextPrompt(state.snapshot()))

        // navValid = false resets tracker
        state.applyNavInstruction(valid = false)
        assertNull(tracker.nextPrompt(state.snapshot()))
    }
}
