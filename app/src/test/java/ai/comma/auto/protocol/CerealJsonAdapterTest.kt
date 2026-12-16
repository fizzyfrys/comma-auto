package ai.comma.auto.protocol

import ai.comma.auto.model.EngagementStatus
import ai.comma.auto.model.OpenpilotUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CerealJsonAdapterTest {

    @Test
    fun parsesConcatenatedPayloadsAndSanitizesNaN() {
        var disconnectReason: String? = null
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter { reason -> disconnectReason = reason }

        val msg1 = """{"type":"carState","data":{"vEgo":26.82,"vEgoCluster":27.0,"vCruiseCluster":112.654}}"""
        val msg2 = """{"type":"selfdriveState","data":{"enabled":true,"experimentalMode":false,"alertText1":"Check Road","alertText2":"Sensor Notice","alertSize":"mid","alertStatus":"userPrompt","state":"enabled"}}"""
        val msg3 = """{"type":"modelV2","data":{"position":{"x":[0.0,10.0,NaN,30.0],"y":[0.0,0.1,0.2,0.3],"z":[0.0,0.0,0.0,0.0]},"laneLines":[{"x":[0.0,30.0],"y":[-1.8,-1.8],"z":[0.0,0.0]}],"laneLineProbs":[0.9,0.95,0.92,0.4],"roadEdges":[{"x":[0.0,30.0],"y":[-4.0,-4.0],"z":[0.0,0.0]}],"roadEdgeStds":[0.2,0.3],"acceleration":{"x":[0.2,0.3]}}}"""

        val updated = adapter.apply(state, msg1 + msg2 + msg3)
        assertTrue(updated)

        val snap = state.snapshot()
        assertEquals(EngagementStatus.ENGAGED, snap.status)
        assertEquals("Check Road", snap.alertText1)
        assertEquals(OpenpilotUiState.ALERT_SIZE_MID, snap.alertSize)
        assertEquals(OpenpilotUiState.ALERT_STATUS_USER_PROMPT, snap.alertStatus)
        assertEquals(4, snap.pathX.size)
        assertEquals(0.0, snap.pathX[2], 1e-6)
        assertEquals(30.0, snap.pathX[3], 1e-6)
        assertEquals(70.0, snap.setSpeed, 0.2)

        adapter.apply(state, """{"type":"disconnect","data":"Another client connected"}""")
        assertEquals("Another client connected", disconnectReason)
    }

    @Test
    fun handlesFragmentedMessagesAndRiViewTargetSpeed() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()

        adapter.apply(state, """{"type":"carState","data":{"vEgo":20.0,"vEgoCluster":20.0,"vCruiseCluster":112.654}}""")
        adapter.apply(state, """{"type":"carControl","data":{"longActive":true}}""")
        adapter.apply(state, """{"type":"longitudinalPlanSP","data":{"vTarget":22.352,"longitudinalPlanSource":"turn"}}""")
        adapter.apply(state, """{"type":"radarState","data":{"leadOne":{"status":true,"dRel":32.5,"vRel":-1.2,"yRel":0.1}}}""")

        // Send partial fragment first
        assertFalse(adapter.apply(state, """{"type":"deviceState","data":{"deviceType":"tizi","""))
        assertFalse(adapter.apply(state, """"maxTempC":58.4}}"""))

        val snap = state.snapshot()
        assertTrue(snap.hasActiveReducedTarget)
        assertEquals(50.0, snap.setSpeed, 0.3)
        assertNotNull(snap.leadOne)
        assertEquals(32.5, snap.leadOne!!.dRel, 1e-6)
        assertEquals("tizi", snap.deviceType)
        assertEquals(58.4, snap.maxTempC, 1e-6)
    }

    @Test
    fun parsesOpenpilotV1AutospeedPresentLeadAndDriverMonitoring() {
        val state = OpenpilotUiState()
        state.setPreferences(isMetric = true)
        val adapter = CerealJsonAdapter()

        adapter.apply(
            state,
            """{"type":"deviceState","data":{"deviceType":"mici","maxTempC":54.2,"thermalStatus":"green","networkType":"wifi","memoryUsagePercent":47}}""",
        )
        adapter.apply(
            state,
            """{"type":"liveCalibration","data":{"calStatus":"calibrated","calPerc":100}}""",
        )
        adapter.apply(
            state,
            """{"type":"radarState","data":{"leadOne":{"present":true,"dRel":28.5,"vRel":-1.8,"yRel":0.0}}}""",
        )
        adapter.apply(
            state,
            """{"type":"carState","data":{"vEgo":25.0,"vEgoCluster":25.0,"vCruiseCluster":112.0,"leftBlinker":true,"rightBlindspot":true,"aEgo":-1.2,"standstill":false,"gasPressed":false,"brakePressed":false}}""",
        )
        adapter.apply(
            state,
            """{"type":"carControl","data":{"latActive":true,"longActive":true,"actuators":{"accel":-1.35}}}""",
        )
        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":true,"experimentalMode":false,"personality":"standard","state":"enabled","alertSize":"none","alertStatus":"normal","alertText1":"","alertText2":""}}""",
        )
        adapter.apply(
            state,
            """{"type":"longitudinalPlan","data":{"allowThrottle":true,"shouldStop":false,"aTarget":-1.1,"fcw":false,"longitudinalPlanSource":"e2e","personality":"relaxed","speeds":[25.0,21.0,15.0]}}""",
        )
        adapter.apply(
            state,
            """{"type":"driverMonitoringState","data":{"faceDetected":true,"isDistracted":false,"awarenessStatus":0.85,"isActiveMode":true,"sleepDetected":true}}""",
        )

        val snap = state.snapshot()
        assertEquals("comma 4", snap.friendlyDeviceName)
        assertEquals(100, snap.calPerc)
        assertEquals("wifi", snap.networkType)
        assertEquals(47, snap.memoryUsagePercent)
        assertNotNull(snap.leadOne)
        assertEquals(28.5, snap.leadOne!!.dRel, 1e-6)
        assertTrue(snap.leftBlinker)
        assertFalse(snap.rightBlinker)
        assertTrue(snap.rightBlindspot)
        assertFalse(snap.leftBlindspot)
        assertEquals(-1.2, snap.aEgo, 1e-6)
        assertTrue(snap.hasOpenpilotLong)
        assertTrue(snap.autospeedActive)
        assertFalse(snap.hasActiveReducedTarget)
        assertEquals(112.0, snap.setSpeed, 0.5)
        assertEquals(54, snap.autospeedTargetDisplay)
        assertEquals(-1.2, snap.effectiveAccelMs2, 1e-6)
        assertEquals(-1.35, snap.actuatorsAccel, 1e-6)
        assertEquals(ai.comma.auto.model.DrivingPersonality.RELAXED, snap.personality)
        assertTrue(snap.dmSeen)
        assertTrue(snap.dmFaceDetected)
        assertTrue(snap.dmSleepWarning)
        assertEquals("Sleep Detected", snap.effectiveAlertText1)
        assertEquals(OpenpilotUiState.ALERT_SIZE_MID, snap.effectiveAlertSize)
    }

    @Test
    fun parsesMadsLatOnlyModelMetaCalibrationAndPedalOverrides() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()

        adapter.apply(
            state,
            """{"type":"liveCalibration","data":{"calStatus":"calibrating","calPerc":42}}""",
        )
        adapter.apply(
            state,
            """{"type":"carState","data":{"vEgo":0.0,"vEgoCluster":0.0,"vCruiseCluster":96.5,"standstill":true,"gasPressed":true,"brakePressed":true}}""",
        )
        adapter.apply(
            state,
            """{"type":"carControl","data":{"latActive":true,"longActive":false,"actuators":{"accel":0.0}}}""",
        )
        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":false,"experimentalMode":false,"state":"disabled"}}""",
        )
        adapter.apply(
            state,
            """{"type":"selfdriveStateSP","data":{"mads":{"enabled":true,"active":true}}}""",
        )
        adapter.apply(
            state,
            """{"type":"modelV2","data":{"meta":{"laneChangeState":1,"laneChangeDirection":2}}}""",
        )

        val snap = state.snapshot()
        assertTrue(snap.isCalibrating)
        assertEquals(42, snap.calPerc)
        assertTrue(snap.standstill)
        assertFalse(snap.isStopped)
        assertTrue(snap.gasPressed)
        assertTrue(snap.brakePressed)
        assertTrue(snap.isMadsLatOnly)
        assertFalse(snap.isStockAccLong)
        assertFalse(snap.hasOpenpilotLong)
        assertTrue(snap.isLaneChanging)
        assertEquals(2, snap.laneChangeDirection)

        adapter.apply(
            state,
            """{"type":"selfdriveState","data":{"enabled":true,"experimentalMode":false,"state":"enabled"}}""",
        )
        val snap2 = state.snapshot()
        assertTrue(snap2.isStockAccLong)
        assertFalse(snap2.isMadsLatOnly)
        assertFalse(snap2.hasOpenpilotLong)
        assertTrue(snap2.isStopped)
    }
}
