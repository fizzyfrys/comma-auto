package ai.comma.auto.ui

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.LiveTripMetrics
import ai.comma.auto.model.OpenpilotUiState
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks where text lands, because this environment cannot draw it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetailsDashboardLayoutTest {

    private class Drawn(val text: String, val box: RectF)

    /** Remembers text and cards drawn on the dashboard itself, skipping the translated mini camera. */
    private class RecordingCanvas : Canvas() {
        val texts = mutableListOf<Drawn>()
        val boxes = mutableListOf<RectF>()
        private var saves = 0

        override fun save(): Int = ++saves

        override fun restore() {
            saves--
        }

        override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) {
            if (saves == 0) boxes += RectF(rect)
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            if (saves > 0) return
            val width = estimateWidth(text, paint)
            val left = when (paint.textAlign) {
                Paint.Align.CENTER -> x - width / 2f
                Paint.Align.RIGHT -> x - width
                else -> x
            }
            texts += Drawn(text, RectF(left, y - paint.textSize * 0.74f, left + width, y + paint.textSize * 0.2f))
        }
    }

    private val snapshot = OpenpilotUiState().snapshot().copy(
        phase = ConnectionPhase.CONNECTED,
        isConnected = true,
        latActive = true,
        longActive = true,
        targetSteeringAngleDeg = -113.6,
        steeringAngleDeg = -112.4,
        steeringRateDeg = -15.5,
        torqueOutput = -1.0,
        actuatorsAccel = -1.76,
        aEgo = -1.74,
        vEgo = 30.0,
        personality = DrivingPersonality.AGGRESSIVE,
        leadOne = LeadVehicleData(status = true, dRel = 128.0, vRel = -12.0, radar = true),
        leadTwo = LeadVehicleData(status = true, dRel = 145.0),
        laneLineProbs = doubleArrayOf(1.0, 1.0, 1.0, 1.0),
        dmFaceDetected = true,
        dmAwareness = 1.0,
        modelConfidence = 1.0,
        deviceSeen = true,
        cpuTempC = 92.0,
        memoryUsagePercent = 88,
        powerDrawW = 15.2,
        gearShifter = "drive",
        liveTrip = LiveTripMetrics(active = true, distanceMeters = 291_600.0, durationSec = 100, engagedSec = 92, madsLatSec = 4),
    )

    private fun draw(width: Float, height: Float): RecordingCanvas {
        val view = DetailsDashboardView(RuntimeEnvironment.getApplication())
        view.textWidth = ::estimateWidth
        return RecordingCanvas().also { view.renderSnapshot(it, width, height, snapshot, null) }
    }

    @Test
    fun textNeverOverlapsOrLeavesItsCard() {
        for ((w, h) in SIZES) {
            val canvas = draw(w, h)
            assertTrue("only ${canvas.texts.size} texts at ${w}x$h", canvas.texts.size > 50)
            for ((i, a) in canvas.texts.withIndex()) {
                assertTrue(
                    "'${a.text}' ${a.box} is outside every card at ${w}x$h",
                    canvas.boxes.any { it.containsLoosely(a.box) },
                )
                for (b in canvas.texts.drop(i + 1)) {
                    assertTrue("'${a.text}' overlaps '${b.text}' at ${w}x$h", !RectF.intersects(a.box, b.box))
                }
            }
        }
    }

    @Test
    fun textNeverCrossesABar() {
        for ((w, h) in SIZES) {
            val canvas = draw(w, h)
            val bars = canvas.boxes.filter { it.height() < h * 0.025f && it.width() > it.height() }
            assertTrue(bars.size >= 8)
            for (text in canvas.texts) {
                for (bar in bars) {
                    assertTrue(
                        "'${text.text}' crosses a bar at ${w}x$h",
                        bar.containsLoosely(text.box) || !RectF.intersects(text.box, bar), // badges hold their text
                    )
                }
            }
        }
    }

    private fun RectF.containsLoosely(other: RectF): Boolean =
        other.left >= left - 1f && other.top >= top - 1f && other.right <= right + 1f && other.bottom <= bottom + 1f

    private companion object {
        val SIZES = listOf(
            1280f to 720f, 2400f to 1080f, 1080f to 2400f, 800f to 480f, 2560f to 1600f, 1600f to 2560f,
            600f to 400f, 1080f to 930f, 1000f to 1000f, 320f to 200f, 1080f to 1100f,
        )

        fun estimateWidth(text: String, paint: Paint): Float =
            text.length * paint.textSize * (if (paint.typeface?.style == Typeface.BOLD) 0.56f else 0.52f)
    }
}
