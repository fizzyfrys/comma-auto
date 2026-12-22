package ai.comma.auto.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RollingClipBufferTest {

    @Test
    fun samplesKeepCaptureTimingAndAlwaysIncrease() {
        val captured = List(80) { 5_000L + it * 250L }
        assertEquals(0L, RollingClipBuffer.samplePtsUs(captured, 0))
        assertEquals(19_750_000L, RollingClipBuffer.samplePtsUs(captured, 79))

        // Clock steps back or repeats, and the encoder emits one more sample than expected.
        val odd = listOf(1_000L, 1_000L, 900L, 1_500L)
        val pts = (0..4).map { RollingClipBuffer.samplePtsUs(odd, it) }
        assertTrue(pts.zipWithNext().all { (a, b) -> b > a })
    }

    @Test
    fun framesFromBeforeADisconnectAreDropped() {
        val buffer = RollingClipBuffer()
        repeat(10) { buffer.pushFrame(ByteArray(10), 320, 180, nowMs = 1_000L + it * 250L) }
        buffer.pushFrame(ByteArray(10), 320, 180, nowMs = 7_200_000L)
        assertEquals(1, buffer.frameCount())
    }
}
