package ai.comma.auto.render

import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Drawing needs Android's own graphics, but deciding what to show does not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class HudContentTest {
    private val quiet = OpenpilotUiState().snapshot().copy(isConnected = true, vEgo = 20.0)

    private fun content(snapshot: OpenpilotUiSnapshot) =
        OpenpilotCanvasRenderer().content(snapshot, showBadges = true, hasVideo = true, aspect = HudContent.DEFAULT_ASPECT)

    @Test
    fun speedAndPictureStayPutWhenALeadCarOrNoteComesAndGoes() {
        for (layout in HudLayout.entries) {
            val before = quiet.copy(hudLayout = layout)
            val lead = before.copy(leadOne = LeadVehicleData(status = true, dRel = 30.0, vRel = 0.0, yRel = 0.0, radar = true))
            val changes = listOf(
                lead,
                lead.copy(leadOne = lead.leadOne!!.copy(vRel = -8.0)).also { assertNotNull(it.leadTtcSec) },
                before.copy(isRecording = true, recordingDurationSec = 5),
                lead.copy(isRecording = true, roadName = "I-280 N"),
            )
            for (change in changes) for ((w, h) in listOf(1080 to 1920, 720 to 1280, 768 to 1024, 720 to 688, 1920 to 720, 800 to 480)) {
                fun plan(snapshot: OpenpilotUiSnapshot) = HudLayoutPlan.compute(w, h, null, null, 1f, content(snapshot))
                assertEquals("$layout at $w x $h", plan(before), plan(change))
            }
        }
    }

    @Test
    fun oldDataIsMarkedNextToAFullAlert() {
        val alert = quiet.copy(
            telemetryStale = true, alertText1 = "TAKE CONTROL IMMEDIATELY", alertText2 = "Steering Temporarily Unavailable",
            alertSize = OpenpilotUiState.ALERT_SIZE_FULL,
        )
        val plan = HudLayoutPlan.compute(800, 480, null, null, 1f, content(alert))
        assertTrue(plan.zones.keys.containsAll(listOf(HudZone.ALERT, HudZone.MESSAGE)))
    }
}
