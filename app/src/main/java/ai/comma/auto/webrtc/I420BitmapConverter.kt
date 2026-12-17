package ai.comma.auto.webrtc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import org.webrtc.VideoFrame
import java.nio.ByteBuffer

/**
 * Converts WebRTC [VideoFrame] buffers into reusable triple-buffered ARGB_8888 [Bitmap]s
 * suitable for direct rendering onto Android Auto's hardware Surface Canvas.
 *
 * Uses reusable byte scratch arrays (avoiding per-pixel JNI ByteBuffer overhead) and
 * triple buffering so the buffer being written is never the one currently drawn by
 * another thread. Published bitmaps are never explicitly recycled.
 */
class I420BitmapConverter {
    private val bitmaps = arrayOfNulls<Bitmap>(BUFFER_COUNT)
    private val rotatedBitmaps = arrayOfNulls<Bitmap>(BUFFER_COUNT)
    private val rotationMatrix = Matrix()
    private val rotationPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private var yScratch: ByteArray = ByteArray(0)
    private var uScratch: ByteArray = ByteArray(0)
    private var vScratch: ByteArray = ByteArray(0)
    private var pixelBuffer: IntArray = IntArray(0)
    private var bufferIndex = 0
    private var rotBufferIndex = 0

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

            val yNeeded = (srcH - 1) * i420.strideY + srcW
            val uvH = (srcH + 1) ushr 1
            val uvW = (srcW + 1) ushr 1
            val uNeeded = (uvH - 1).coerceAtLeast(0) * i420.strideU + uvW
            val vNeeded = (uvH - 1).coerceAtLeast(0) * i420.strideV + uvW

            yScratch = copyPlane(i420.dataY, yNeeded, yScratch)
            uScratch = copyPlane(i420.dataU, uNeeded, uScratch)
            vScratch = copyPlane(i420.dataV, vNeeded, vScratch)

            i420ArraysToArgb(
                yData = yScratch,
                uData = uScratch,
                vData = vScratch,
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

            val rotation = ((frame.rotation % 360) + 360) % 360
            if (rotation == 0) {
                target
            } else {
                val rotW = if (rotation == 90 || rotation == 270) outH else outW
                val rotH = if (rotation == 90 || rotation == 270) outW else outH
                val rIdx = rotBufferIndex
                rotBufferIndex = (rotBufferIndex + 1) % BUFFER_COUNT

                var rotTarget = rotatedBitmaps[rIdx]
                if (rotTarget == null || rotTarget.isRecycled || rotTarget.width != rotW || rotTarget.height != rotH) {
                    rotTarget = Bitmap.createBitmap(rotW, rotH, Bitmap.Config.ARGB_8888)
                    rotatedBitmaps[rIdx] = rotTarget
                }
                rotationMatrix.reset()
                rotationMatrix.postTranslate(-outW * 0.5f, -outH * 0.5f)
                rotationMatrix.postRotate(rotation.toFloat())
                rotationMatrix.postTranslate(rotW * 0.5f, rotH * 0.5f)
                Canvas(rotTarget).drawBitmap(target, rotationMatrix, rotationPaint)
                rotTarget
            }
        } catch (_: Throwable) {
            null
        } finally {
            i420?.release()
        }
    }

    /**
     * Drops buffer references. Published bitmaps are never recycled explicitly because another
     * thread (Android Auto surface renderer, recorder, or Browser View) may still hold a frame.
     */
    fun release() {
        for (i in bitmaps.indices) bitmaps[i] = null
        for (i in rotatedBitmaps.indices) rotatedBitmaps[i] = null
        yScratch = ByteArray(0)
        uScratch = ByteArray(0)
        vScratch = ByteArray(0)
        pixelBuffer = IntArray(0)
    }

    companion object {
        private const val BUFFER_COUNT = 3

        private fun copyPlane(buf: ByteBuffer, minBytes: Int, reuse: ByteArray): ByteArray {
            val dup = buf.duplicate()
            dup.position(0)
            val available = if (minBytes > 0) minOf(dup.remaining(), minBytes) else dup.remaining()
            val out = if (reuse.size < available) ByteArray(available) else reuse
            dup.get(out, 0, available)
            return out
        }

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
            val yArr = copyPlane(yBuf, (srcH - 1).coerceAtLeast(0) * yStride + srcW, ByteArray(0))
            val uvH = (srcH + 1) ushr 1
            val uvW = (srcW + 1) ushr 1
            val uArr = copyPlane(uBuf, (uvH - 1).coerceAtLeast(0) * uStride + uvW, ByteArray(0))
            val vArr = copyPlane(vBuf, (uvH - 1).coerceAtLeast(0) * vStride + uvW, ByteArray(0))
            i420ArraysToArgb(yArr, uArr, vArr, yStride, uStride, vStride, srcW, srcH, step, outArgb)
        }

        internal fun i420ArraysToArgb(
            yData: ByteArray,
            uData: ByteArray,
            vData: ByteArray,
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
                    val yVal = (yData[yRow + srcX].toInt() and 0xFF) - 16
                    val uvCol = srcX ushr 1
                    val uVal = (uData[uvRow + uvCol].toInt() and 0xFF) - 128
                    val vVal = (vData[vvRow + uvCol].toInt() and 0xFF) - 128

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
