package ai.comma.auto.render

import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudSectionVisibility
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.model.WebRtcLinkStats
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OpenpilotCanvasRendererTest {

    @Test
    fun rendersAllLayoutsCompactCoolwalkPipAndOverlaysWithoutCrashing() {
        val renderer = OpenpilotCanvasRenderer().apply {
            timeProvider = { 12 * 3600_000L }
        }
        val state = OpenpilotUiState()
        state.setTopologySummary("Wireless AA + Hotspot (swlan0)")
        state.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, port = 5001)

        val roadBmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        val outBmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBmp)

        // 1. Connecting overlay with topology hint
        renderer.render(
            canvas = canvas,
            width = 1280,
            height = 720,
            visibleArea = null,
            snapshot = state.snapshot(),
            videoBitmap = null,
            showTelemetryBadges = true,
            systemNightMode = false,
        )
        assertTrue(countNonBlackPixels(outBmp) > 50)

        // 2. Full connected state across all layouts & modes
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.applyLinkStats(WebRtcLinkStats(rttMs = 14, videoBitrateKbps = 4500, packetsLost = 0L, jitterMs = 2))
        state.applyDeviceState("mici", 54.0)
        state.applyCarState(
            vEgo = 29.0,
            vEgoCluster = 29.0,
            vCruiseCluster = 112.0,
            steeringAngleDeg = -5.0,
            cruiseEnabled = true,
        )
        state.applySelfdriveState(
            enabled = true,
            experimentalMode = false,
            alertText1 = "Curve ahead",
            alertText2 = "Slowing gently",
            alertSize = OpenpilotUiState.ALERT_SIZE_MID,
            alertStatus = OpenpilotUiState.ALERT_STATUS_USER_PROMPT,
            openpilotState = "enabled",
            personality = DrivingPersonality.STANDARD,
        )
        state.applyRadarState(
            leadOne = LeadVehicleData(status = true, dRel = 28.0, vRel = -1.2, yRel = 0.0, radar = true),
            leadTwo = null,
        )
        state.applyModelV2(
            pathX = DoubleArray(10) { it * 6.0 },
            pathY = DoubleArray(10) { 0.0 },
            pathZ = DoubleArray(10) { 0.0 },
            laneLineX = Array(4) { DoubleArray(10) { it * 6.0 } },
            laneLineY = Array(4) { lane -> DoubleArray(10) { -4.5 + lane * 3.0 } },
            laneLineZ = Array(4) { DoubleArray(10) { 0.0 } },
            laneLineProbs = doubleArrayOf(0.8, 0.95, 0.95, 0.8),
            roadEdgeX = Array(2) { DoubleArray(10) { it * 6.0 } },
            roadEdgeY = Array(2) { edge -> DoubleArray(10) { if (edge == 0) -6.0 else 6.0 } },
            roadEdgeZ = Array(2) { DoubleArray(10) { 0.0 } },
            roadEdgeStds = doubleArrayOf(0.15, 0.15),
            accelerationX = DoubleArray(10) { 0.2 },
        )

        state.applyGps(hasFix = true, latitude = 37.44, longitude = -122.14, speedMs = 29.0, bearingDeg = 315.0)
        state.applyLiveMapDataSP(false, 0.0, 0.0, roadName = "I-280 N")
        state.updateLiveTrip(
            ai.comma.auto.model.LiveTripMetrics(
                active = true,
                distanceMeters = 12874.7,
                durationSec = 900,
                engagedSec = 810,
                maxSpeedMs = 31.0,
                peakLatG = 0.24,
                peakLongG = 0.19,
                bookmarks = 2,
            ),
        )
        state.showHudToast("★ BOOKMARKED · 65 mph", accentColor = 0xFFFFD54F.toInt())
        state.setLeadDeparting(true)
        state.applyCarState(
            vEgo = 29.0,
            vEgoCluster = 29.0,
            vCruiseCluster = 112.0,
            steeringAngleDeg = -5.0,
            leftBlinker = true,
            leftBlindspot = true,
            aEgo = 1.2,
            cruiseEnabled = true,
        )

        for (layout in HudLayout.entries) {
            for (night in listOf(NightMode.OFF, NightMode.ALWAYS)) {
                state.setPreferences(
                    isMetric = false,
                    cameraMode = ai.comma.auto.model.CameraMode.AUTO,
                    pathTheme = PathColorTheme.AUTOSPEED,
                    hudLayout = layout,
                    nightMode = night,
                    generation = OpenpilotGeneration.V1_AUTOSPEED,
                    videoScaleMode = VideoScaleMode.FULL_CAMERA,
                    speedLimitStyle = SpeedLimitStyle.MUTCD_US,
                    leadIndicatorStyle = LeadIndicatorStyle.BOX,
                    clockMode = ClockMode.HOUR_12,
                    hudSections = HudSectionVisibility(),
                    overspeedTolerance = 5,
                )
                renderer.render(
                    canvas = canvas,
                    width = 1280,
                    height = 720,
                    visibleArea = if (layout == HudLayout.MINIMAL) Rect(0, 0, 500, 720) else null,
                    snapshot = state.snapshot(),
                    videoBitmap = roadBmp,
                    showTelemetryBadges = true,
                    systemNightMode = night == NightMode.ALWAYS,
                    isPipMode = layout == HudLayout.MINIMAL,
                )
                assertTrue("Expected drawn pixels for layout=$layout night=$night", countNonBlackPixels(outBmp) > 50)
            }
        }

        // 3. Every screen shape, with and without video, for both driver sides, with and without a critical alert
        for ((w, h) in listOf(800 to 480, 1920 to 720, 1080 to 1920, 720 to 688, 320 to 240)) {
            val screen = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            for (statsOnly in listOf(false, true)) for (side in DriverSide.entries) for (size in HudSize.entries) {
                state.setPreferences(statsOnly = statsOnly, driverSide = side, hudSize = size)
                for (alert in listOf(OpenpilotUiState.ALERT_SIZE_MID, OpenpilotUiState.ALERT_SIZE_FULL)) {
                    val snapshot = state.snapshot().copy(alertSize = alert, alertStatus = OpenpilotUiState.ALERT_STATUS_CRITICAL)
                    renderer.render(Canvas(screen), w, h, null, snapshot, roadBmp, density = 1f)
                    assertTrue("Nothing drawn at $w x $h", countNonBlackPixels(screen) > 50)
                }
            }
            screen.recycle()
        }

        roadBmp.recycle()
        outBmp.recycle()
    }

    private fun countNonBlackPixels(bmp: Bitmap): Int {
        var count = 0
        val stepX = (bmp.width / 32).coerceAtLeast(1)
        val stepY = (bmp.height / 18).coerceAtLeast(1)
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                if ((bmp.getPixel(x, y) and 0x00FFFFFF) != 0) {
                    count++
                }
                x += stepX
            }
            y += stepY
        }
        return count
    }
}
