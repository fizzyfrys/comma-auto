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
}
