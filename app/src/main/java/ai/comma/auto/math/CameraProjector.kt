package ai.comma.auto.math

import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.VideoScaleMode
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class CameraConfig(
    val width: Int,
    val height: Int,
    val focalLength: Double,
) {
    val intrinsics: Array<DoubleArray>
        get() = arrayOf(
            doubleArrayOf(focalLength, 0.0, width / 2.0),
            doubleArrayOf(0.0, focalLength, height / 2.0),
            doubleArrayOf(0.0, 0.0, 1.0),
        )
}

data class DeviceCameraConfig(
    val fcam: CameraConfig,
    val ecam: CameraConfig,
)

data class LeadVehicleProjection(
    val glow: List<PointF>,
    val chevron: List<PointF>,
    val fillAlpha: Int,
    val center: PointF,
    val dRel: Double,
)

object CameraProjector {
    const val HEIGHT_INIT = 1.22
    const val CLIP_MARGIN = 500f
    const val MIN_DRAW_DISTANCE = 10.0
    const val MAX_DRAW_DISTANCE = 100.0

    /** How far down the drawn road starts, as a share of its height. */
    const val DRAWN_HORIZON = 0.3f

    val VIEW_FRAME_FROM_DEVICE_FRAME: Array<DoubleArray> = arrayOf(
        doubleArrayOf(0.0, 1.0, 0.0),
        doubleArrayOf(0.0, 0.0, 1.0),
        doubleArrayOf(1.0, 0.0, 0.0),
    )

    private val AR_OX_FISHEYE = CameraConfig(1928, 1208, 567.0)
    private val OS_FISHEYE = CameraConfig(1344, 760, 425.25)

    private val AR_OX_CONFIG = DeviceCameraConfig(
        fcam = CameraConfig(1928, 1208, 2648.0),
        ecam = AR_OX_FISHEYE,
    )
    private val OS_CONFIG = DeviceCameraConfig(
        fcam = CameraConfig(1344, 760, 1141.5),
        ecam = OS_FISHEYE,
    )

    val DEFAULT_DEVICE_CAMERA: DeviceCameraConfig = AR_OX_CONFIG

    val DEVICE_CAMERAS: Map<Pair<String, String>, DeviceCameraConfig> = mapOf(
        ("tici" to "ar0231") to AR_OX_CONFIG,
        ("tici" to "ox03c10") to AR_OX_CONFIG,
        ("tici" to "os04c10") to OS_CONFIG,
        ("tici" to "unknown") to AR_OX_CONFIG,
        ("tizi" to "ar0231") to AR_OX_CONFIG,
        ("tizi" to "ox03c10") to AR_OX_CONFIG,
        ("tizi" to "os04c10") to OS_CONFIG,
        ("mici" to "ar0231") to AR_OX_CONFIG,
        ("mici" to "ox03c10") to AR_OX_CONFIG,
        ("mici" to "os04c10") to OS_CONFIG,
        ("unknown" to "ar0231") to AR_OX_CONFIG,
        ("unknown" to "ox03c10") to AR_OX_CONFIG,
        ("pc" to "unknown") to AR_OX_CONFIG,
    )

    fun lookupCamera(deviceType: String, sensor: String): DeviceCameraConfig {
        if (deviceType.isEmpty() || sensor.isEmpty()) return DEFAULT_DEVICE_CAMERA
        return when (deviceType) {
            "tici", "tizi", "mici" -> when (sensor) {
                "os04c10" -> OS_CONFIG
                "ar0231", "ox03c10", "unknown" -> AR_OX_CONFIG
                else -> DEFAULT_DEVICE_CAMERA
            }
            "unknown" -> when (sensor) {
                "ar0231", "ox03c10" -> AR_OX_CONFIG
                else -> DEFAULT_DEVICE_CAMERA
            }
            "pc" -> if (sensor == "unknown") AR_OX_CONFIG else DEFAULT_DEVICE_CAMERA
            else -> DEFAULT_DEVICE_CAMERA
        }
    }

    fun matmul3x3(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val c = Array(3) { DoubleArray(3) }
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                c[i][j] = a[i][0] * b[0][j] + a[i][1] * b[1][j] + a[i][2] * b[2][j]
            }
        }
        return c
    }

    fun matvec3(m: Array<DoubleArray>, v: DoubleArray): DoubleArray = doubleArrayOf(
        m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
        m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
        m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2],
    )

    /**
     * Rotation matrix from [roll, pitch, yaw] using Rz(yaw) @ Ry(pitch) @ Rx(roll).
     */
    fun rotFromEuler(rpy: DoubleArray): Array<DoubleArray> {
        val r = rpy[0]
        val p = rpy[1]
        val y = rpy[2]
        val cr = cos(r)
        val sr = sin(r)
        val cp = cos(p)
        val sp = sin(p)
        val cy = cos(y)
        val sy = sin(y)

        return arrayOf(
            doubleArrayOf(cy * cp, cy * sp * sr - sy * cr, cy * sp * cr + sy * sr),
            doubleArrayOf(sy * cp, sy * sp * sr + cy * cr, sy * sp * cr - cy * sr),
            doubleArrayOf(-sp, cp * sr, cp * cr),
        )
    }

    fun computeViewFromCalib(snapshot: OpenpilotUiSnapshot): Array<DoubleArray> {
        if (snapshot.rpyCalib.size != 3 || snapshot.calStatus != "calibrated") {
            return VIEW_FRAME_FROM_DEVICE_FRAME
        }
        val deviceFromCalib = rotFromEuler(snapshot.rpyCalib)
        if (snapshot.streamType == CameraStreamType.WIDE_ROAD && snapshot.wideFromDeviceEuler.size == 3) {
            val wideFromDevice = rotFromEuler(snapshot.wideFromDeviceEuler)
            return matmul3x3(VIEW_FRAME_FROM_DEVICE_FRAME, matmul3x3(wideFromDevice, deviceFromCalib))
        }
        return matmul3x3(VIEW_FRAME_FROM_DEVICE_FRAME, deviceFromCalib)
    }

    fun calcFrameMatrix(screenW: Float, screenH: Float, snapshot: OpenpilotUiSnapshot): Array<DoubleArray> {
        val camConfig = cameraFor(snapshot)
        val sx = screenW.toDouble() / camConfig.width.toDouble()
        val sy = screenH.toDouble() / camConfig.height.toDouble()
        val videoScale = if (snapshot.videoScaleMode == VideoScaleMode.FULL_CAMERA) {
            min(sx, sy)
        } else {
            max(sx, sy)
        }
        val w = (camConfig.width * videoScale).toFloat()
        val h = (camConfig.height * videoScale).toFloat()
        val left = (screenW - w) / 2f
        val top = (screenH - h) / 2f
        return frameMatrix(RectF(left, top, left + w, top + h), snapshot)
    }

    /** For a picture whose whole [frame] is drawn at that place on the screen, even where it is cropped. */
    fun frameMatrix(frame: RectF, snapshot: OpenpilotUiSnapshot): Array<DoubleArray> {
        val camera = cameraFor(snapshot)
        // The video is drawn without extra zoom, so the overlay must not add any either.
        val scale = max(frame.width().toDouble() / camera.width, frame.height().toDouble() / camera.height)
        return matmul3x3(intrinsics(camera.focalLength * scale, frame.centerX(), frame.centerY()), computeViewFromCalib(snapshot))
    }

    /** A made-up camera for the drawn road: straight ahead, wide enough to show the lanes next to the car. */
    fun drawnRoadMatrix(rect: RectF): Array<DoubleArray> = matmul3x3(
        intrinsics(rect.height() * 2.2, rect.centerX(), rect.top + rect.height() * DRAWN_HORIZON),
        VIEW_FRAME_FROM_DEVICE_FRAME,
    )

    private fun intrinsics(focal: Double, cx: Float, cy: Float) = arrayOf(
        doubleArrayOf(focal, 0.0, cx.toDouble()),
        doubleArrayOf(0.0, focal, cy.toDouble()),
        doubleArrayOf(0.0, 0.0, 1.0),
    )

    fun cameraFor(snapshot: OpenpilotUiSnapshot): CameraConfig {
        val device = lookupCamera(snapshot.deviceType, snapshot.sensor)
        return if (snapshot.streamType == CameraStreamType.WIDE_ROAD) device.ecam else device.fcam
    }

    fun isZeroTransform(transform: Array<DoubleArray>): Boolean {
        for (row in transform) {
            for (v in row) {
                if (v != 0.0) return false
            }
        }
        return true
    }

    fun mapToScreen(
        transform: Array<DoubleArray>,
        clipRegion: RectF,
        x: Double,
        y: Double,
        z: Double,
    ): PointF? {
        val w = transform[2][0] * x + transform[2][1] * y + transform[2][2] * z
        if (w <= 1e-6) return null
        val sx = ((transform[0][0] * x + transform[0][1] * y + transform[0][2] * z) / w).toFloat()
        val sy = ((transform[1][0] * x + transform[1][1] * y + transform[1][2] * z) / w).toFloat()
        if (!clipRegion.contains(sx, sy)) return null
        return PointF(sx, sy)
    }

    fun getPathLengthIdx(posX: DoubleArray, distance: Double): Int {
        if (posX.isEmpty()) return 0
        var idx = 0
        for (i in posX.indices) {
            if (posX[i] <= distance) idx = i
        }
        return idx
    }

    fun mapLineToPolygon(
        transform: Array<DoubleArray>,
        clipRegion: RectF,
        xList: DoubleArray,
        yList: DoubleArray,
        zList: DoubleArray,
        yOff: Double,
        zOff: Double,
        maxIdx: Int,
        maxDistance: Double,
        allowInvert: Boolean = true,
    ): List<PointF> {
        val n = min(xList.size, min(yList.size, zList.size))
        if (n == 0) return emptyList()

        val leftScreen = ArrayList<PointF>(n)
        val rightScreen = ArrayList<PointF>(n)

        val end = min(maxIdx + 1, n)
        for (i in 0 until end) {
            if (xList[i] < 0.0) continue
            projectPair(transform, clipRegion, xList[i], yList[i], zList[i], yOff, zOff, leftScreen, rightScreen)
        }

        if (maxIdx > 0 && maxIdx < n - 1) {
            val x0 = xList[maxIdx]
            val x1 = xList[maxIdx + 1]
            if (x1 != x0) {
                val t = (maxDistance - x0) / (x1 - x0)
                projectPair(
                    transform,
                    clipRegion,
                    maxDistance,
                    yList[maxIdx] + t * (yList[maxIdx + 1] - yList[maxIdx]),
                    zList[maxIdx] + t * (zList[maxIdx + 1] - zList[maxIdx]),
                    yOff,
                    zOff,
                    leftScreen,
                    rightScreen,
                )
            }
        }

        if (leftScreen.isEmpty()) return emptyList()

        if (!allowInvert && leftScreen.size > 1) {
            val keptIndices = IntArray(leftScreen.size)
            var keptCount = 1
            keptIndices[0] = 0
            var minY = leftScreen[0].y
            for (i in 1 until leftScreen.size) {
                if (leftScreen[i].y <= minY) {
                    minY = leftScreen[i].y
                    keptIndices[keptCount++] = i
                }
            }
            val filtered = ArrayList<PointF>(keptCount * 2)
            for (k in 0 until keptCount) {
                filtered.add(leftScreen[keptIndices[k]])
            }
            for (k in keptCount - 1 downTo 0) {
                filtered.add(rightScreen[keptIndices[k]])
            }
            return filtered
        }

        val result = ArrayList<PointF>(leftScreen.size + rightScreen.size)
        result.addAll(leftScreen)
        for (i in rightScreen.size - 1 downTo 0) {
            result.add(rightScreen[i])
        }
        return result
    }

    private fun projectPair(
        t: Array<DoubleArray>,
        clipRegion: RectF,
        x: Double,
        y: Double,
        z: Double,
        yOff: Double,
        zOff: Double,
        leftOut: MutableList<PointF>,
        rightOut: MutableList<PointF>,
    ) {
        val ly = y - yOff
        val ry = y + yOff
        val oz = z + zOff

        val lw = t[2][0] * x + t[2][1] * ly + t[2][2] * oz
        if (lw <= 1e-6) return
        val lsx = ((t[0][0] * x + t[0][1] * ly + t[0][2] * oz) / lw).toFloat()
        val lsy = ((t[1][0] * x + t[1][1] * ly + t[1][2] * oz) / lw).toFloat()

        val rw = t[2][0] * x + t[2][1] * ry + t[2][2] * oz
        if (rw <= 1e-6) return
        val rsx = ((t[0][0] * x + t[0][1] * ry + t[0][2] * oz) / rw).toFloat()
        val rsy = ((t[1][0] * x + t[1][1] * ry + t[1][2] * oz) / rw).toFloat()

        if (!clipRegion.contains(lsx, lsy)) return
        if (!clipRegion.contains(rsx, rsy)) return

        leftOut.add(PointF(lsx, lsy))
        rightOut.add(PointF(rsx, rsy))
    }

    fun buildLeadVehicle(
        dRel: Double,
        vRel: Double,
        point: PointF,
        contentHeight: Float,
    ): LeadVehicleProjection {
        val speedBuff = 10.0
        val leadBuff = 40.0
        var fillAlpha = 0.0
        if (dRel < leadBuff) {
            fillAlpha = 255.0 * (1.0 - dRel / leadBuff)
            if (vRel < 0.0) {
                fillAlpha += 255.0 * (-vRel / speedBuff)
            }
            fillAlpha = fillAlpha.coerceIn(0.0, 255.0)
        }

        val scale = contentHeight / 1080f
        val sz = ((25.0 * 30.0) / (dRel / 3.0 + 30.0)).coerceIn(15.0, 30.0).toFloat() * 2.35f * scale

        val glowX = sz * 1.15f
        val glowY = (sz - (sz * 0.25f)) * 1.15f
        val glow = listOf(
            PointF(point.x - glowX, point.y - glowY),
            PointF(point.x + glowX, point.y - glowY),
            PointF(point.x, point.y + glowY),
        )

        val chevY = sz * 0.65f
        val chevron = listOf(
            PointF(point.x - sz, point.y - chevY),
            PointF(point.x + sz, point.y - chevY),
            PointF(point.x, point.y + chevY),
        )

        return LeadVehicleProjection(
            glow = glow,
            chevron = chevron,
            fillAlpha = fillAlpha.toInt(),
            center = point,
            dRel = dRel,
        )
    }

    /** Perspective-scaled bounding box around the lead car for RiView's Box indicator style. */
    fun buildLeadBox(
        dRel: Double,
        point: PointF,
        contentHeight: Float,
    ): RectF {
        val scale = (contentHeight / 1080f).coerceAtLeast(0.25f)
        val clampedDist = dRel.coerceIn(4.0, 140.0).toFloat()
        val boxW = ((4200f / (clampedDist + 10f)).coerceIn(58f, 340f)) * scale
        val boxH = boxW * 0.66f
        return RectF(
            point.x - boxW * 0.5f,
            point.y - boxH * 0.74f,
            point.x + boxW * 0.5f,
            point.y + boxH * 0.26f,
        )
    }
}
