package ai.comma.auto.webrtc

import android.graphics.Bitmap
import android.graphics.Matrix
import org.webrtc.VideoFrame
import java.nio.ByteBuffer

/**
 * Converts WebRTC [VideoFrame] buffers into reusable triple-buffered ARGB_8888 [Bitmap]s
 * suitable for direct rendering onto Android Auto's hardware Surface Canvas.
 *
 * Triple buffering guarantees the bitmap currently being written is never the one most
 * recently published nor the one published before it, so a consumer (Android Auto surface
 * renderer, recorder, browser view) that grabbed a frame slightly late still draws a
 * complete, untorn image.
 */
class I420BitmapConverter {
    private val bitmaps = arrayOfNulls<Bitmap>(BUFFER_COUNT)
    private var pixelBuffer: IntArray = IntArray(0)
    private var bufferIndex = 0

    fun convert(frame: VideoFrame): Bitmap? {
        var i420: VideoFrame.I420Buffer? = null
        return try {
            i420 = frame.buffer.toI420() ?: return null
            val srcW = i420.width
            val srcH = i420.height
            if (srcW <= 0 || srcH <= 0) return null

            val step = if (srcW > 1280) 2 else 1
            val outW = srcW / step
            val outH = srcH / step
            if (outW <= 0 || outH <= 0) return null

            val neededPixels = outW * outH
            if (pixelBuffer.size < neededPixels) {
                pixelBuffer = IntArray(neededPixels)
            }

            i420ToArgb(
                yBuf = i420.dataY,
                uBuf = i420.dataU,
                vBuf = i420.dataV,
                yStride = i420.strideY,
                uStride = i420.strideU,
                vStride = i420.strideV,
                srcW = srcW,
                srcH = srcH,
                step = step,
                outArgb = pixelBuffer,
            )

            val idx = bufferIndex
            bufferIndex = (bufferIndex + 1) % BUFFER_COUNT

            var target = bitmaps[idx]
            if (target == null || target.isRecycled || target.width != outW || target.height != outH) {
                target = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                bitmaps[idx] = target
            }
            target.setPixels(pixelBuffer, 0, outW, 0, 0, outW, outH)

            val rotation = frame.rotation
            if (rotation == 0) {
                target
            } else {
                // A fresh bitmap per rotated frame; never recycled explicitly because a
                // consumer thread may still be drawing it. The GC reclaims it safely.
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(target, 0, 0, outW, outH, matrix, false)
            }
        } catch (_: Throwable) {
            null
        } finally {
            i420?.release()
        }
    }

    /**
     * Drops buffer references. Bitmaps are intentionally NOT recycled: the Android Auto
     * surface renderer, recorder, or browser server may still hold the last published
     * frame on another thread, and drawing a recycled bitmap throws and kills the process.
     */
    fun release() {
        for (i in bitmaps.indices) bitmaps[i] = null
        pixelBuffer = IntArray(0)
    }

    companion object {
        private const val BUFFER_COUNT = 3
        internal fun i420ToArgb(
            yBuf: ByteBuffer,
            uBuf: ByteBuffer,
            vBuf: ByteBuffer,
            yStride: Int,
            uStride: Int,
            vStride: Int,
            srcW: Int,
            srcH: Int,
            step: Int,
            outArgb: IntArray,
        ) {
            val outW = srcW / step
            val outH = srcH / step
            for (yOut in 0 until outH) {
                val srcY = yOut * step
                val yRow = srcY * yStride
                val uvRow = (srcY ushr 1) * uStride
                val vvRow = (srcY ushr 1) * vStride
                val outRow = yOut * outW

                for (xOut in 0 until outW) {
                    val srcX = xOut * step
                    val yVal = (yBuf.get(yRow + srcX).toInt() and 0xFF) - 16
                    val uvCol = srcX ushr 1
                    val uVal = (uBuf.get(uvRow + uvCol).toInt() and 0xFF) - 128
                    val vVal = (vBuf.get(vvRow + uvCol).toInt() and 0xFF) - 128

                    val y1192 = if (yVal > 0) 1192 * yVal else 0
                    var r = (y1192 + 1634 * vVal) shr 10
                    var g = (y1192 - 833 * vVal - 400 * uVal) shr 10
                    var b = (y1192 + 2066 * uVal) shr 10

                    if (r < 0) r = 0 else if (r > 255) r = 255
                    if (g < 0) g = 0 else if (g > 255) g = 255
                    if (b < 0) b = 0 else if (b > 255) b = 255

                    outArgb[outRow + xOut] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }
}
