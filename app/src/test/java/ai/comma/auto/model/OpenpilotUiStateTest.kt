package ai.comma.auto.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class OpenpilotUiStateTest {

    @Test
    fun snapshotReturnsCachedInstanceUntilMutated() {
        val state = OpenpilotUiState()
        val snap1 = state.snapshot()
        val snap2 = state.snapshot()
        assertSame(snap1, snap2)

        state.applyDeviceState("mici", 51.0)
        val snap3 = state.snapshot()
        assertNotSame(snap1, snap3)
        assertSame(snap3, state.snapshot())

        // Unchanged FPS keeps cache; changed FPS invalidates it
        state.updateFps(telemetryFps = snap3.telemetryFps, videoFps = snap3.videoFps)
        assertSame(snap3, state.snapshot())

        state.updateFps(telemetryFps = 20, videoFps = 30)
        val snap4 = state.snapshot()
        assertNotSame(snap3, snap4)
        assertEquals(20, snap4.telemetryFps)
        assertEquals(30, snap4.videoFps)

        state.setPreferences(
            isMetric = true,
            cameraMode = CameraMode.WIDE_ROAD,
            pathTheme = PathColorTheme.SUNNY_CYAN,
            hudLayout = HudLayout.DETAILED,
            nightMode = NightMode.ALWAYS,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
            videoScaleMode = VideoScaleMode.FULL_CAMERA,
        )
        val snap5 = state.snapshot()
        assertNotSame(snap4, snap5)
        assertEquals(CameraMode.WIDE_ROAD, snap5.cameraMode)
        assertEquals(HudLayout.DETAILED, snap5.hudLayout)
    }

    @Test
    fun nullableOverridesPreserveUnspecifiedFieldsInControlsAndLongPlan() {
        val state = OpenpilotUiState()
        state.applyControlsState(
            vCruiseDeprecated = 80.0,
            curvature = 0.015,
            desiredCurvature = 0.018,
            lateralControlKind = "torque",
            lateralSaturated = true,
        )
        state.applyControlsState(vCruiseDeprecated = 85.0)
        val snapAfterControls = state.snapshot()
        assertEquals(0.015, snapAfterControls.curvature, 1e-6)
        assertEquals(0.018, snapAfterControls.desiredCurvature, 1e-6)
        assertEquals("torque", snapAfterControls.lateralControlKind)
        assertEquals(false, snapAfterControls.lateralSaturated)

        state.applyLongitudinalPlanSP(
            vTargetKph = 105.0,
            source = "cruise",
            speedLimitMs = 29.0,
            speedLimitLastMs = 28.0,
            speedLimitOffsetMs = 2.0,
            speedLimitValid = true,
            speedLimitLastValid = true,
            speedLimitFinalLastMs = 31.0,
            speedLimitSource = "mapd",
            speedLimitAssistState = "active",
        )
        state.applyLongitudinalPlanSP(vTargetKph = 108.0, source = "lead")
        val snapAfterPlan = state.snapshot()
        assertEquals(29.0, snapAfterPlan.speedLimitMs, 1e-6)
        assertEquals(28.0, snapAfterPlan.speedLimitLastMs, 1e-6)
        assertEquals(2.0, snapAfterPlan.speedLimitOffsetMs, 1e-6)
        assertEquals(true, snapAfterPlan.speedLimitValid)
        assertEquals("mapd", snapAfterPlan.speedLimitSource)
        assertEquals("active", snapAfterPlan.speedLimitAssistState)
    }

    @Test
    fun namesTheButtonThatConfirmsANewLimit() {
        val waiting = OpenpilotUiState().snapshot().copy(
            speedLimitAssistState = "preActive", speedLimitFinalLastMs = 20.1168, vCruiseCluster = 64.4, // 45 and 40 mph
        )
        assertEquals('+', waiting.speedLimitConfirmButton)
        assertEquals('-', waiting.copy(vCruiseCluster = 80.5).speedLimitConfirmButton)
        assertEquals(null, waiting.copy(vCruiseCluster = 72.4).speedLimitConfirmButton)
        assertEquals(null, waiting.copy(vCruiseCluster = 0.0).speedLimitConfirmButton)
        assertEquals(null, waiting.copy(speedLimitAssistState = "active").speedLimitConfirmButton)
        assertEquals(null, waiting.copy(alertText1 = "Set to 80 mph", alertSize = OpenpilotUiState.ALERT_SIZE_SMALL).speedLimitConfirmButton)
    }

    @Test
    fun distanceToTheCarAheadFollowsTheUnit() {
        val snap = OpenpilotUiState().snapshot()
        assertEquals("115 ft", snap.copy(isMetric = false).leadDistanceText(35.0))
        assertEquals("35 m", snap.copy(isMetric = true).leadDistanceText(35.0))
    }

    @Test
    fun normalWorkingTemperatureIsNotHot() {
        val snap = OpenpilotUiState().snapshot().copy(maxTempC = 95.0)
        assertEquals(false, snap.copy(thermalStatus = "green").isDeviceHot)
        assertEquals(false, snap.isDeviceHot)
        assertEquals(true, snap.copy(maxTempC = 96.0).isDeviceHot)
        assertEquals(true, snap.copy(thermalStatus = "red").isDeviceHot)
    }
}
