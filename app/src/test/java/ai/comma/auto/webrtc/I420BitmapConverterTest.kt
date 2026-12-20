package ai.comma.auto.webrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class I420BitmapConverterTest {

    @Test
    fun i420ArraysConvertBlackAndWhitePixels() {
        val w = 4
        val h = 4
        val y = ByteArray(w * h) { idx -> if (idx < 8) 16.toByte() else 235.toByte() }
        val u = ByteArray(4) { 128.toByte() }
        val v = ByteArray(4) { 128.toByte() }
        val out = IntArray(w * h)

        I420BitmapConverter.i420ArraysToArgb(
            yData = y,
            uData = u,
            vData = v,
            yStride = w,
            uStride = 2,
            vStride = 2,
            srcW = w,
            srcH = h,
            step = 1,
            outArgb = out,
        )

        // Top half black
        assertEquals(0xFF000000.toInt(), out[0])
        assertEquals(0xFF000000.toInt(), out[7])

        // Bottom half near-white
        val whitePixel = out[8]
        val r = (whitePixel ushr 16) and 0xFF
        val g = (whitePixel ushr 8) and 0xFF
        val b = whitePixel and 0xFF
        assertTrue(r >= 254 && g >= 254 && b >= 254)
    }

    @Test
    fun i420DownsamplingAndByteBufferMatchArrays() {
        val w = 4
        val h = 4
        val yArr = ByteArray(w * h) { 16.toByte() }
        val uArr = ByteArray(4) { 128.toByte() }
        val vArr = ByteArray(4) { 240.toByte() } // High V produces red shift

        // Bright center/top-left luma
        yArr[0] = 82.toByte()
        yArr[2] = 82.toByte()
        yArr[8] = 82.toByte()
        yArr[10] = 82.toByte()

        val outStep2 = IntArray(4)
        I420BitmapConverter.i420ToArgb(
            yBuf = ByteBuffer.wrap(yArr),
            uBuf = ByteBuffer.wrap(uArr),
            vBuf = ByteBuffer.wrap(vArr),
            yStride = w,
            uStride = 2,
            vStride = 2,
            srcW = w,
            srcH = h,
            step = 2,
            outArgb = outStep2,
        )

        for (px in outStep2) {
            val r = (px ushr 16) and 0xFF
            val b = px and 0xFF
            assertTrue("Expected red channel > blue channel for high V, got r=$r b=$b", r > b + 100)
        }
    }

    @Test
    fun i420ArraysHandleOddDimensionsWithStep1Accuracy() {
        val w = 5
        val h = 3
        val cw = (w + 1) / 2 // 3
        val ch = (h + 1) / 2 // 2
        val y = ByteArray(w * h) { idx ->
            when (idx) {
                0 -> 16.toByte()
                4 -> 235.toByte() // odd trailing column on row 0
                10 -> 235.toByte() // odd trailing row col 0
                14 -> 16.toByte() // bottom-right corner (odd row & odd col)
                else -> 125.toByte()
            }
        }
        val u = ByteArray(cw * ch) { 128.toByte() }
        val v = ByteArray(cw * ch) { 128.toByte() }
        val out = IntArray(w * h)

        I420BitmapConverter.i420ArraysToArgb(
            yData = y,
            uData = u,
            vData = v,
            yStride = w,
            uStride = cw,
            vStride = cw,
            srcW = w,
            srcH = h,
            step = 1,
            outArgb = out,
        )

        assertEquals(0xFF000000.toInt(), out[0])
        val r4 = (out[4] ushr 16) and 0xFF
        val g4 = (out[4] ushr 8) and 0xFF
        val b4 = out[4] and 0xFF
        assertTrue("Expected near-white at trailing col, got ($r4,$g4,$b4)", r4 >= 254 && g4 >= 254 && b4 >= 254)
        val r10 = (out[10] ushr 16) and 0xFF
        assertTrue("Expected near-white at trailing row, got r=$r10", r10 >= 254)
        assertEquals(0xFF000000.toInt(), out[14])
    }
}
