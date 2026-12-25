package ai.comma.auto.math

import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.VideoScaleMode
import android.graphics.PointF
import android.graphics.RectF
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
class CameraProjectorTest {

    @Test
    fun rotationMatrixIdentityForZeroEuler() {
        val rot = CameraProjector.rotFromEuler(doubleArrayOf(0.0, 0.0, 0.0))
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                val expected = if (i == j) 1.0 else 0.0
                assertEquals(expected, rot[i][j], 1e-9)
            }
        }
    }

    @Test
    fun calcFrameMatrixProjectsForwardRoadPointsNearScreenCenter() {
        val state = OpenpilotUiState()
        state.applyDeviceState("tizi", 50.0)
        state.applyRoadCameraState("ox03c10")
        state.applyLiveCalibration(
            rpyCalib = doubleArrayOf(0.0, 0.0, 0.0),
            wideFromDeviceEuler = doubleArrayOf(0.0, 0.0, 0.0),
            calStatus = "calibrated",
            calibHeight = doubleArrayOf(1.22),
        )

        val snap = state.snapshot()
        val matrix = CameraProjector.calcFrameMatrix(800f, 480f, snap)
        assertFalse(CameraProjector.isZeroTransform(matrix))

        val clip = RectF(-500f, -500f, 1300f, 980f)
        val centerPt = CameraProjector.mapToScreen(matrix, clip, 30.0, 0.0, 0.0)
        assertNotNull(centerPt)
        assertEquals(400f, centerPt!!.x, 1f)
        assertEquals(240f, centerPt.y, 1f)

        // Wide road uses a lower focal length
        state.setStreamType(CameraStreamType.WIDE_ROAD)
        val wideSnap = state.snapshot()
        val wideMatrix = CameraProjector.calcFrameMatrix(800f, 480f, wideSnap)
        assertTrue(wideMatrix[0][1] < matrix[0][1])
        assertTrue(wideMatrix[1][2] < matrix[1][2])
    }

    @Test
    fun mapLineToPolygonPreventsHillInversionAndBuildsLeadChevron() {
        val state = OpenpilotUiState()
        state.applyLiveCalibration(doubleArrayOf(0.0, 0.0, 0.0), DoubleArray(0), "calibrated", doubleArrayOf(1.22))
        val matrix = CameraProjector.calcFrameMatrix(800f, 480f, state.snapshot())
        val clip = RectF(-500f, -500f, 1300f, 980f)

        val x = doubleArrayOf(5.0, 15.0, 30.0, 60.0)
        val y = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
        val z = doubleArrayOf(0.0, 0.0, 0.0, 0.0)

        val poly = CameraProjector.mapLineToPolygon(
            transform = matrix,
            clipRegion = clip,
            xList = x,
            yList = y,
            zList = z,
            yOff = 0.9,
            zOff = 1.22,
            maxIdx = 3,
            maxDistance = 60.0,
            allowInvert = false,
        )
        assertEquals(8, poly.size)

        val lead = CameraProjector.buildLeadVehicle(dRel = 20.0, vRel = -2.0, point = PointF(400f, 250f), contentHeight = 480f)
        assertEquals(3, lead.glow.size)
        assertEquals(3, lead.chevron.size)
        assertTrue(lead.fillAlpha > 100)
    }

    @Test
    fun videoScaleModesAdjustFocalScaleAndBuildLeadBoxScalesWithDistance() {
        val state = OpenpilotUiState()
        state.applyDeviceState("mici", 50.0)
        state.applyRoadCameraState("ox03c10")
        state.applyLiveCalibration(
            rpyCalib = doubleArrayOf(0.0, 0.0, 0.0),
            wideFromDeviceEuler = doubleArrayOf(0.0, 0.0, 0.0),
            calStatus = "calibrated",
            calibHeight = doubleArrayOf(1.22),
        )

        state.setPreferences(
            isMetric = false,
            cameraMode = CameraMode.ROAD,
            pathTheme = PathColorTheme.AUTOSPEED,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.OFF,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
            videoScaleMode = VideoScaleMode.FILL_SCREEN,
        )
        val fillMatrix = CameraProjector.calcFrameMatrix(1280f, 500f, state.snapshot())

        state.setPreferences(
            isMetric = false,
            cameraMode = CameraMode.ROAD,
            pathTheme = PathColorTheme.AUTOSPEED,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.OFF,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
            videoScaleMode = VideoScaleMode.FULL_CAMERA,
        )
        val fullCamMatrix = CameraProjector.calcFrameMatrix(1280f, 500f, state.snapshot())

        assertTrue(fillMatrix[0][1] > fullCamMatrix[0][1])
        val clip = RectF(0f, 0f, 1280f, 500f)
        val center = CameraProjector.mapToScreen(fullCamMatrix, clip, 30.0, 0.0, 0.0)
        assertNotNull(center)
        assertEquals(640f, center!!.x, 1f)
        assertEquals(250f, center.y, 1f)

        val anchor = PointF(640f, 260f)
        val nearBox = CameraProjector.buildLeadBox(dRel = 12.0, point = anchor, contentHeight = 720f)
        val farBox = CameraProjector.buildLeadBox(dRel = 60.0, point = anchor, contentHeight = 720f)
        assertTrue(nearBox.width() > farBox.width())
        assertTrue(nearBox.height() > farBox.height())
        assertEquals(anchor.x, nearBox.centerX(), 0.5f)
    }

    @Test
    fun mapToScreenRejectsPointsBehindCamera() {
        val state = OpenpilotUiState()
        state.applyDeviceState("mici", 50.0)
        state.applyRoadCameraState("ox03c10")
        state.applyLiveCalibration(
            rpyCalib = doubleArrayOf(0.0, 0.0, 0.0),
            wideFromDeviceEuler = doubleArrayOf(0.0, 0.0, 0.0),
            calStatus = "calibrated",
            calibHeight = doubleArrayOf(1.22),
        )
        val matrix = CameraProjector.calcFrameMatrix(1280f, 720f, state.snapshot())
        val clip = RectF(-10000f, -10000f, 10000f, 10000f)
        org.junit.Assert.assertNull(CameraProjector.mapToScreen(matrix, clip, -10.0, 0.0, 0.0))
        org.junit.Assert.assertNull(CameraProjector.mapToScreen(matrix, clip, 0.0, 0.0, 0.0))
        assertNotNull(CameraProjector.mapToScreen(matrix, clip, 10.0, 0.0, 0.0))
    }

    /** Beside other information the video is neither centred nor full size, and the overlay has to follow it. */
    @Test
    fun overlayFollowsTheVideoWhereverItIs() {
        val state = OpenpilotUiState()
        state.applyLiveCalibration(doubleArrayOf(0.0, 0.0, 0.0), DoubleArray(0), "calibrated", doubleArrayOf(1.22))
        val camera = CameraProjector.DEFAULT_DEVICE_CAMERA.fcam
        val frame = RectF(300f, -20f, 300f + camera.width / 2f, -20f + camera.height / 2f)
        val everywhere = RectF(-9999f, -9999f, 9999f, 9999f)
        val matrix = CameraProjector.frameMatrix(frame, state.snapshot())
        val ahead = CameraProjector.mapToScreen(matrix, everywhere, 20.0, 0.0, 0.0)!!
        assertEquals(frame.centerX(), ahead.x, 0.5f)
        assertEquals(frame.centerY(), ahead.y, 0.5f)
        val right = CameraProjector.mapToScreen(matrix, everywhere, 20.0, 1.0, 0.0)!!
        assertEquals((camera.focalLength / 20.0 / 2.0).toFloat(), right.x - ahead.x, 0.5f)
    }

    /** A point must land where the same pixel lands when the renderer scales the frame to fill the screen. */
    @Test
    fun overlayUsesTheSameScaleAsTheVideo() {
        val state = OpenpilotUiState()
        state.applyLiveCalibration(doubleArrayOf(0.0, 0.0, 0.0), DoubleArray(0), "calibrated", doubleArrayOf(1.22))
        for ((stream, camera) in listOf(
            CameraStreamType.ROAD to CameraProjector.DEFAULT_DEVICE_CAMERA.fcam,
            CameraStreamType.WIDE_ROAD to CameraProjector.DEFAULT_DEVICE_CAMERA.ecam,
        )) {
            state.setStreamType(stream)
            val (w, h) = 1280f to 720f
            val scale = maxOf(w / camera.width.toFloat(), h / camera.height.toFloat())
            val expected = w / 2f + (camera.focalLength * 1.0 / 20.0).toFloat() * scale // 1 m right, 20 m ahead
            val point = CameraProjector.mapToScreen(
                CameraProjector.calcFrameMatrix(w, h, state.snapshot()), RectF(-9999f, -9999f, 9999f, 9999f), 20.0, 1.0, 0.0,
            )
            assertEquals(expected, point!!.x, 0.5f)
        }
    }
}
