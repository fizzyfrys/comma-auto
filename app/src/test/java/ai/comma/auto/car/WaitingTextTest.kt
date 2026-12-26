package ai.comma.auto.car

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.ConnectProblem
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.car.app.testing.TestCarContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowCanvas

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class WaitingTextTest {
    private val context = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
    private val state = OpenpilotUiState().apply { setConnectionState(ConnectionPhase.DISCOVERING, connected = false) }
    private val starting = WaitingText("Waiting for your comma", "After it starts up, this can take about 2 minutes.")

    private fun text(problem: ConnectProblem?, sinceDataMs: Long? = null, searchingMs: Long = 0, lost: Boolean = false) =
        context.waitingText(state.snapshot(), problem, sinceDataMs, searchingMs, lost)

    @Test
    fun aShortGapIsNeverAProblem() {
        for (problem in ConnectProblem.entries + null) {
            assertEquals(WaitingText("Reconnecting…"), text(problem, sinceDataMs = 9_900, searchingMs = 9_900))
        }
        assertEquals(starting, text(ConnectProblem.NOT_FOUND, sinceDataMs = 10_000, searchingMs = 10_000))
    }

    @Test
    fun startingUpGetsItsTimeAndThenTheReasonShows() {
        for (problem in listOf(null, ConnectProblem.NOT_FOUND, ConnectProblem.NO_ANSWER)) assertEquals(starting, text(problem, searchingMs = 149_000))
        assertEquals(
            WaitingText("Can't find your comma", "The car must be on, with both devices on the same network."),
            text(ConnectProblem.NOT_FOUND, searchingMs = 150_000),
        )
        assertEquals("Your comma is not streaming", text(ConnectProblem.NO_ANSWER, searchingMs = 150_000).title)
        assertEquals(WaitingText("Waiting for your comma"), text(null, searchingMs = 150_000))
    }

    @Test
    fun whatWaitingDoesNotSolveShowsAtOnceWithHelp() {
        for (problem in ConnectProblem.entries - ConnectProblem.NOT_FOUND - ConnectProblem.NO_ANSWER) {
            val shown = text(problem)
            assertTrue("$problem", shown.title != starting.title && !shown.text.isNullOrBlank())
        }
        assertEquals("No hotspot or Wi-Fi", text(ConnectProblem.NO_NETWORK).title)
        assertTrue(text(ConnectProblem.HOT).text!!.contains("probably"))
    }

    @Test
    fun afterTheSoundTheSmallLineSaysWhatStopped() {
        val shown = text(ConnectProblem.NOT_FOUND, sinceDataMs = 15_000, searchingMs = 15_000, lost = true)
        assertEquals(WaitingText("Waiting for your comma", "This app lost the connection. Watch the comma's screen."), shown)
    }

    @Test
    fun theCarViewDrawsNoLogAndNoNetworkName() {
        state.setTopologySummary("Phone Hotspot (swlan0)")
        state.addConnectionStatus("[12:00:00] comma device not found on LAN")
        fun drawn(title: String?, text: String?): String {
            val canvas = Canvas(Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888))
            OpenpilotCanvasRenderer().render(canvas, 1280, 720, null, state.snapshot(), null, waitingTitle = title, waitingText = text)
            val shadow = Shadow.extract<ShadowCanvas>(canvas)
            return (0 until shadow.textHistoryCount).joinToString(" ") { shadow.getDrawnTextEvent(it).text }
        }
        assertEquals("Waiting for your comma", drawn(null, null))
        assertEquals("${starting.title} ${starting.text}", drawn(starting.title, starting.text))
    }
}
