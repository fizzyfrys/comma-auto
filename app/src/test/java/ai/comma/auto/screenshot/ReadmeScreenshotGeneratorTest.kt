package ai.comma.auto.screenshot

import ai.comma.auto.math.CameraProjector
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.render.OpenpilotCanvasRenderer
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Generates high-resolution README UI screenshots using Robolectric Native Graphics
 * and the production [OpenpilotCanvasRenderer] + [CameraProjector].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadmeScreenshotGeneratorTest {

    @Test
    fun generateReadmeScreenshots() {
        val outDir = resolveScreenshotsDir()
        val renderer = OpenpilotCanvasRenderer().apply {
            timeProvider = { 12 * 3600_000L }
        }

        val liveSnap = buildHighwaySnapshot(
            speedMs = 29.05, // ~65 mph
            cruiseKph = 112.654, // 70 mph
            leadDist = 32.0,
            curve = 0.0007,
            steeringAngleDeg = -6.0,
            experimental = false,
            streamType = CameraStreamType.ROAD,
            theme = PathColorTheme.AUTOSPEED,
            plannedSpeedKph = null,
            vTargetKph = null,
            planSource = "e2e",
            personality = DrivingPersonality.STANDARD,
            aEgo = 0.65,
            actuatorsAccel = 0.65,
            dmAwareness = 0.92,
            dmDistracted = false,
            leftBlinker = false,
            rightBlindspot = false,
            laneChangeState = 0,
            laneChangeDir = 0,
            alertText1 = "",
            alertText2 = "",
            alertSize = OpenpilotUiState.ALERT_SIZE_NONE,
            alertStatus = OpenpilotUiState.ALERT_STATUS_NORMAL,
            tempC = 54.0,
        )

        val autospeedSnap = buildHighwaySnapshot(
            speedMs = 27.27, // ~61 mph
            cruiseKph = 112.654, // MAX 70 mph
            leadDist = 24.0,
            curve = -0.0021,
            steeringAngleDeg = -14.0,
            experimental = false,
            streamType = CameraStreamType.WIDE_ROAD,
            theme = PathColorTheme.AUTOSPEED,
            plannedSpeedKph = 86.904, // AUTO 54 mph
            vTargetKph = null,
            planSource = "e2e",
            personality = DrivingPersonality.STANDARD,
            aEgo = -1.35,
            actuatorsAccel = -1.35,
            dmAwareness = 0.42,
            dmDistracted = true,
            leftBlinker = true,
            rightBlindspot = true,
            laneChangeState = 1,
            laneChangeDir = 1,
            alertText1 = "Autospeed: Slowing for Curve",
            alertText2 = "Set speed is a maximum — target 54 mph",
            alertSize = OpenpilotUiState.ALERT_SIZE_MID,
            alertStatus = OpenpilotUiState.ALERT_STATUS_USER_PROMPT,
            tempC = 56.0,
        )

        val liveFile = File(outDir, "head-unit-live-hud.png")
        val liveRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, liveSnap)
        val liveHeadUnit = renderHeadUnitScreenshot(renderer, liveSnap, liveRoadFrame, "Cam: Auto")
        savePng(liveHeadUnit, liveFile)

        val autospeedFile = File(outDir, "head-unit-autospeed-alert.png")
        val autospeedRoadFrame = createSyntheticRoadCameraBitmap(1280, 720, autospeedSnap)
        val autospeedHeadUnit = renderHeadUnitScreenshot(renderer, autospeedSnap, autospeedRoadFrame, "Cam: Wide")
        savePng(autospeedHeadUnit, autospeedFile)

        val phoneFile = File(outDir, "phone-companion-app.png")
        val phoneBmp = renderPhoneCompanionScreenshot(renderer, liveSnap, liveRoadFrame)
        savePng(phoneBmp, phoneFile)

        liveRoadFrame.recycle()
        autospeedRoadFrame.recycle()
        liveHeadUnit.recycle()
        autospeedHeadUnit.recycle()
        phoneBmp.recycle()

        assertTrue(liveFile.exists() && liveFile.length() > 10_000L)
        assertTrue(autospeedFile.exists() && autospeedFile.length() > 10_000L)
        assertTrue(phoneFile.exists() && phoneFile.length() > 10_000L)
    }

    private fun resolveScreenshotsDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val repoRoot = if (cwd.name == "app") cwd.parentFile else cwd
        return File(repoRoot, "docs/screenshots").apply { mkdirs() }
    }

    private fun savePng(bitmap: Bitmap, file: File) {
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private fun buildHighwaySnapshot(
        speedMs: Double,
        cruiseKph: Double,
        leadDist: Double,
        curve: Double,
        steeringAngleDeg: Double,
        experimental: Boolean,
        streamType: CameraStreamType,
        theme: PathColorTheme,
        plannedSpeedKph: Double?,
        vTargetKph: Double?,
        planSource: String,
        personality: DrivingPersonality,
        aEgo: Double,
        actuatorsAccel: Double,
        dmAwareness: Double,
        dmDistracted: Boolean,
        leftBlinker: Boolean,
        rightBlindspot: Boolean,
        laneChangeState: Int,
        laneChangeDir: Int,
        alertText1: String,
        alertText2: String,
        alertSize: Int,
        alertStatus: Int,
        tempC: Double,
    ): OpenpilotUiSnapshot {
        val state = OpenpilotUiState()
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.setPreferences(
            isMetric = false,
            cameraMode = CameraMode.AUTO,
            pathTheme = theme,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.OFF,
            generation = OpenpilotGeneration.V1_AUTOSPEED,
        )
        state.setStreamType(streamType)
        state.applyDeviceState(
            deviceType = "mici",
            maxTempC = tempC,
            thermalStatus = "green",
            networkType = "wifi",
            memoryUsagePercent = 44,
        )
        state.applyRoadCameraState("ox03c10")
        state.applyLiveCalibration(
            rpyCalib = doubleArrayOf(0.0, 0.015, 0.0),
            wideFromDeviceEuler = doubleArrayOf(0.0, 0.0, 0.0),
            calStatus = "calibrated",
            calibHeight = doubleArrayOf(1.22),
            calPerc = 100,
        )
        state.applyCarState(
            vEgo = speedMs,
            vEgoCluster = speedMs,
            vCruiseCluster = cruiseKph,
            steeringAngleDeg = steeringAngleDeg,
            leftBlinker = leftBlinker,
            rightBlinker = false,
            leftBlindspot = false,
            rightBlindspot = rightBlindspot,
            aEgo = aEgo,
        )
        state.applyCarControl(longActive = true, latActive = true, actuatorsAccel = actuatorsAccel)
        state.applyLongitudinalPlanSP(vTargetKph = vTargetKph, source = planSource)
        state.applyLongitudinalPlan(
            allowThrottle = aEgo >= -0.2,
            shouldStop = false,
            aTarget = aEgo,
            fcw = false,
            plannedSpeedKph = plannedSpeedKph,
            source = planSource,
            personality = personality,
        )
        state.applyDriverMonitoring(
            faceDetected = true,
            isDistracted = dmDistracted,
            awareness = dmAwareness,
            isActiveMode = true,
            sleepWarning = false,
        )
        state.applyModelMeta(laneChangeState = laneChangeState, direction = laneChangeDir)
        state.applySelfdriveState(
            enabled = true,
            experimentalMode = experimental,
            alertText1 = alertText1,
            alertText2 = alertText2,
            alertSize = alertSize,
            alertStatus = alertStatus,
            openpilotState = "enabled",
            personality = personality,
        )

        val n = 33
        val pathX = DoubleArray(n)
        val pathY = DoubleArray(n)
        val pathZ = DoubleArray(n)
        val accelX = DoubleArray(n)
        val laneX = Array(4) { DoubleArray(n) }
        val laneY = Array(4) { DoubleArray(n) }
        val laneZ = Array(4) { DoubleArray(n) }
        val edgeX = Array(2) { DoubleArray(n) }
        val edgeY = Array(2) { DoubleArray(n) }
        val edgeZ = Array(2) { DoubleArray(n) }

        val lateralOffsets = doubleArrayOf(-5.2, -1.85, 1.85, 5.2)
        val edgeOffsets = doubleArrayOf(-6.4, 6.4)

        for (i in 0 until n) {
            val frac = i / (n - 1.0)
            val x = 100.0 * frac * frac
            val latCurve = curve * x * x
            pathX[i] = x
            pathY[i] = latCurve
            pathZ[i] = 0.0
            accelX[i] = if (aEgo < 0.0) aEgo * sin(frac * PI) else aEgo
            val laneSway = latCurve * 0.94
            for (l in 0 until 4) {
                laneX[l][i] = x
                laneY[l][i] = laneSway + lateralOffsets[l]
                laneZ[l][i] = ai.comma.auto.math.CameraProjector.HEIGHT_INIT
            }
            for (e in 0 until 2) {
                edgeX[e][i] = x
                edgeY[e][i] = laneSway + edgeOffsets[e]
                edgeZ[e][i] = ai.comma.auto.math.CameraProjector.HEIGHT_INIT
            }
        }

        val leadIdx = CameraProjector.getPathLengthIdx(pathX, leadDist)
        val leadY = -pathY[leadIdx]
        state.applyRadarState(
            leadOne = LeadVehicleData(status = true, dRel = leadDist, vRel = -0.8, yRel = leadY),
            leadTwo = null,
        )
        state.updateFps(telemetryFps = 20, videoFps = 30)
        state.applyModelV2(
            pathX = pathX,
            pathY = pathY,
            pathZ = pathZ,
            laneLineX = laneX,
            laneLineY = laneY,
            laneLineZ = laneZ,
            laneLineProbs = doubleArrayOf(0.45, 0.95, 0.96, 0.42),
            roadEdgeX = edgeX,
            roadEdgeY = edgeY,
            roadEdgeZ = edgeZ,
            roadEdgeStds = doubleArrayOf(0.14, 0.16),
            accelerationX = accelX,
        )
        state.addConnectionStatus("[08:15:02] Found comma 4 (192.168.43.1) via mDNS")
        state.addConnectionStatus("[08:15:03] Signaling http://192.168.43.1:5001/stream...")
        state.addConnectionStatus("[08:15:03] PeerConnection: CONNECTED (H.264 + DataChannel)")
        return state.snapshot()
    }

    private fun createSyntheticRoadCameraBitmap(w: Int, h: Int, snapshot: OpenpilotUiSnapshot): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val horizonY = h * 0.44f

        // Dusk highway sky gradient
        paint.shader = LinearGradient(
            0f, 0f, 0f, horizonY,
            intArrayOf(0xFF0A1424.toInt(), 0xFF1D3554.toInt(), 0xFF395678.toInt()),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w.toFloat(), horizonY + 1f, paint)
        paint.shader = null

        // Distant mountain ridge
        val ridge = Path().apply {
            moveTo(0f, horizonY)
            lineTo(w * 0.16f, horizonY - 34f)
            lineTo(w * 0.34f, horizonY - 12f)
            lineTo(w * 0.56f, horizonY - 42f)
            lineTo(w * 0.78f, horizonY - 18f)
            lineTo(w.toFloat(), horizonY - 28f)
            lineTo(w.toFloat(), horizonY)
            close()
        }
        paint.color = 0xFF132033.toInt()
        canvas.drawPath(ridge, paint)

        // Asphalt surface
        paint.shader = LinearGradient(
            0f, horizonY, 0f, h.toFloat(),
            intArrayOf(0xFF282E38.toInt(), 0xFF1A1E26.toInt(), 0xFF111318.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, horizonY, w.toFloat(), h.toFloat(), paint)
        paint.shader = null

        // Subtle asphalt lane surface & lead vehicle silhouette projected in road frame
        val transform = CameraProjector.calcFrameMatrix(w.toFloat(), h.toFloat(), snapshot)
        val clip = RectF(-500f, -500f, w + 500f, h + 500f)
        val pathX = snapshot.pathX
        val lead = snapshot.leadOne
        if (lead != null && lead.status) {
            val idx = CameraProjector.getPathLengthIdx(pathX, lead.dRel)
            val pt = CameraProjector.mapToScreen(
                transform,
                clip,
                lead.dRel,
                -lead.yRel,
                snapshot.pathZ[idx] + CameraProjector.HEIGHT_INIT,
            )
            if (pt != null) {
                val carW = (3600f / lead.dRel.toFloat()).coerceIn(60f, 240f)
                val carH = carW * 0.62f
                val body = RectF(pt.x - carW / 2f, pt.y - carH * 0.78f, pt.x + carW / 2f, pt.y + carH * 0.22f)
                paint.color = 0xFF2E3848.toInt()
                canvas.drawRoundRect(body, 14f, 14f, paint)

                // Rear windshield
                val glass = RectF(
                    body.left + carW * 0.14f,
                    body.top + carH * 0.10f,
                    body.right - carW * 0.14f,
                    body.top + carH * 0.44f,
                )
                paint.color = 0xFF141B26.toInt()
                canvas.drawRoundRect(glass, 8f, 8f, paint)

                // Tail lights
                paint.color = 0xDDFF3B30.toInt()
                canvas.drawRoundRect(
                    RectF(body.left + carW * 0.08f, body.top + carH * 0.54f, body.left + carW * 0.24f, body.top + carH * 0.68f),
                    4f,
                    4f,
                    paint,
                )
                canvas.drawRoundRect(
                    RectF(body.right - carW * 0.24f, body.top + carH * 0.54f, body.right - carW * 0.08f, body.top + carH * 0.68f),
                    4f,
                    4f,
                    paint,
                )
            }
        }
        return bmp
    }

    private fun renderHeadUnitScreenshot(
        renderer: OpenpilotCanvasRenderer,
        snapshot: OpenpilotUiSnapshot,
        roadFrame: Bitmap,
        cameraActionLabel: String,
    ): Bitmap {
        val w = 1280
        val h = 720
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val railW = 92
        val visibleArea = Rect(railW, 74, w, h)

        // Render production OpenpilotCanvasRenderer onto the head unit surface
        canvas.save()
        canvas.translate(railW.toFloat(), 0f)
        val surfaceVisible = Rect(0, 74, w - railW, h)
        val surfaceStable = Rect(0, 74, w - railW - 88, h)
        renderer.render(
            canvas = canvas,
            width = w - railW,
            height = h,
            visibleArea = surfaceVisible,
            snapshot = snapshot,
            videoBitmap = roadFrame,
            showTelemetryBadges = true,
            stableArea = surfaceStable,
            systemNightMode = false,
        )
        canvas.restore()

        // Draw Android Auto left navigation rail
        paint.color = 0xFF10141D.toInt()
        canvas.drawRect(0f, 0f, railW.toFloat(), h.toFloat(), paint)
        paint.color = 0xFF283142.toInt()
        paint.strokeWidth = 2f
        canvas.drawLine(railW.toFloat(), 0f, railW.toFloat(), h.toFloat(), paint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            color = 0xFFE8EEF7.toInt()
            textSize = 19f
        }
        canvas.drawText("9:41", railW / 2f, 44f, textPaint)
        textPaint.color = 0xFF80D8A6.toInt()
        textPaint.textSize = 12f
        canvas.drawText("5G • WI-FI", railW / 2f, 68f, textPaint)

        // App badge in rail
        paint.color = 0xFF1E293B.toInt()
        canvas.drawRoundRect(RectF(16f, 120f, 76f, 180f), 16f, 16f, paint)
        paint.color = 0xFF0DF87A.toInt()
        val logoPath = Path().apply {
            moveTo(46f, 132f)
            lineTo(64f, 166f)
            lineTo(54f, 166f)
            lineTo(46f, 148f)
            lineTo(38f, 166f)
            lineTo(28f, 166f)
            close()
        }
        canvas.drawPath(logoPath, paint)

        // Launcher grid dots
        paint.color = 0xFF9BA6B8.toInt()
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                canvas.drawCircle(31f + c * 15f, h - 72f + r * 15f, 3.5f, paint)
            }
        }

        // Top NavigationTemplate ActionStrip
        val pills = listOf(cameraActionLabel, if (snapshot.legacyExperimental) "Live" else "Demo", "Setup")
        var px = visibleArea.left + 20f
        val py = 16f
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
            color = 0x44FFFFFF
        }
        textPaint.textSize = 18f
        for (label in pills) {
            val pw = textPaint.measureText(label) + 40f
            val rect = RectF(px, py, px + pw, py + 44f)
            paint.color = 0xDC141923.toInt()
            canvas.drawRoundRect(rect, 22f, 22f, paint)
            canvas.drawRoundRect(rect, 22f, 22f, strokePaint)
            textPaint.color = Color.WHITE
            canvas.drawText(label, rect.centerX(), rect.centerY() + 6f, textPaint)
            px += pw + 12f
        }

        // MapActionStrip floating icon buttons (bottom-right: Theme, HUD Layout, Reconnect)
        val bx = w - 72f
        val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0xFFFFD54F.toInt()
        }
        for ((idx, by) in listOf(h - 196f, h - 134f, h - 72f).withIndex()) {
            val rect = RectF(bx, by, bx + 48f, by + 48f)
            paint.color = 0xDC141923.toInt()
            canvas.drawRoundRect(rect, 24f, 24f, paint)
            canvas.drawRoundRect(rect, 24f, 24f, strokePaint)
            when (idx) {
                0 -> {
                    textPaint.color = 0xFF00E5FF.toInt()
                    textPaint.textSize = 20f
                    canvas.drawText("◈", rect.centerX(), rect.centerY() + 7f, textPaint)
                }
                1 -> {
                    val cx = rect.centerX()
                    val cy = rect.centerY()
                    val gap = 2.5f
                    val cell = 6.5f
                    canvas.drawRoundRect(RectF(cx - gap - cell, cy - gap - cell, cx - gap, cy - gap), 1.5f, 1.5f, iconFill)
                    canvas.drawRoundRect(RectF(cx + gap, cy - gap - cell, cx + gap + cell, cy - gap), 1.5f, 1.5f, iconFill)
                    canvas.drawRoundRect(RectF(cx - gap - cell, cy + gap, cx - gap, cy + gap + cell), 1.5f, 1.5f, iconFill)
                    canvas.drawRoundRect(RectF(cx + gap, cy + gap, cx + gap + cell, cy + gap + cell), 1.5f, 1.5f, iconFill)
                }
                else -> {
                    textPaint.color = 0xFF80D8A6.toInt()
                    textPaint.textSize = 20f
                    canvas.drawText("↻", rect.centerX(), rect.centerY() + 7f, textPaint)
                }
            }
        }

        return out
    }

    private fun renderPhoneCompanionScreenshot(
        renderer: OpenpilotCanvasRenderer,
        snapshot: OpenpilotUiSnapshot,
        roadFrame: Bitmap,
    ): Bitmap {
        val w = 720
        val h = 1380
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG)

        // Background
        canvas.drawColor(0xFF0B0E14.toInt())

        // Status bar
        text.color = 0xFFCBD5E1.toInt()
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.textSize = 18f
        canvas.drawText("9:41", 32f, 36f, text)
        text.textAlign = Paint.Align.RIGHT
        canvas.drawText("5G  Wi-Fi  94%", w - 32f, 36f, text)
        text.textAlign = Paint.Align.LEFT

        // Header
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 34f
        canvas.drawText("CommaAuto", 32f, 92f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 18f
        canvas.drawText("openpilot Live View for Android Auto", 32f, 120f, text)

        // LIVE pill
        fill.color = 0xFF1D2432.toInt()
        val livePill = RectF(w - 134f, 70f, w - 32f, 108f)
        canvas.drawRoundRect(livePill, 19f, 19f, fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        text.color = 0xFF80D8A6.toInt()
        text.textAlign = Paint.Align.CENTER
        text.textSize = 17f
        canvas.drawText("LIVE", livePill.centerX(), livePill.centerY() + 6f, text)
        text.textAlign = Paint.Align.LEFT

        // Card 1: Mirror Preview
        drawCard(canvas, fill, stroke, 28f, 146f, w - 28f, 558f)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 17f
        canvas.drawText("Head Unit Mirror Preview (800x480 Standard)", 48f, 182f, text)
        text.color = 0xFF00E5FF.toInt()
        text.textAlign = Paint.Align.RIGHT
        text.textSize = 15f
        canvas.drawText("800x480 Standard", w - 48f, 182f, text)
        text.textAlign = Paint.Align.LEFT

        // Render live HUD inside preview rect using real OpenpilotCanvasRenderer
        val previewW = w - 96
        val previewH = 336
        canvas.save()
        canvas.translate(48f, 200f)
        canvas.clipRect(0, 0, previewW, previewH)
        renderer.render(
            canvas = canvas,
            width = previewW,
            height = previewH,
            visibleArea = null,
            snapshot = snapshot,
            videoBitmap = roadFrame,
            showTelemetryBadges = true,
            systemNightMode = false,
        )
        canvas.restore()

        // Card 2: Connection
        drawCard(canvas, fill, stroke, 28f, 578f, w - 28f, 894f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 21f
        canvas.drawText("comma Connection (webrtcd)", 48f, 616f, text)
        drawTextField(canvas, fill, stroke, text, 48f, 636f, 458f, 698f, "comma IP (blank = auto)", "192.168.43.1")
        drawTextField(canvas, fill, stroke, text, 474f, 636f, 672f, 698f, "Port", "5001")
        drawSwitchRow(canvas, fill, text, 48f, 722f, w - 48f, "Auto-discover comma on hotspot / LAN", true)
        drawSwitchRow(canvas, fill, text, 48f, 772f, w - 48f, "Demo Simulation Mode (no comma required)", false)

        val saveBtn = RectF(48f, 822f, 352f, 874f)
        fill.color = 0xFF80D8A6.toInt()
        canvas.drawRoundRect(saveBtn, 26f, 26f, fill)
        text.color = 0xFF0B0E14.toInt()
        text.textAlign = Paint.Align.CENTER
        text.textSize = 18f
        canvas.drawText("Save & Connect", saveBtn.centerX(), saveBtn.centerY() + 6f, text)

        val scanBtn = RectF(368f, 822f, 672f, 874f)
        stroke.color = 0xFF2B3548.toInt()
        canvas.drawRoundRect(scanBtn, 26f, 26f, stroke)
        text.color = 0xFF80D8A6.toInt()
        canvas.drawText("Auto-Scan LAN", scanBtn.centerX(), scanBtn.centerY() + 6f, text)
        text.textAlign = Paint.Align.LEFT

        // Card 3: HUD & Projection Options
        drawCard(canvas, fill, stroke, 28f, 914f, w - 28f, 1206f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 21f
        canvas.drawText("HUD & Projection Options", 48f, 952f, text)

        val camBtn = RectF(48f, 972f, 352f, 1016f)
        val themeBtn = RectF(368f, 972f, 672f, 1016f)
        val hudBtn = RectF(48f, 1030f, 352f, 1074f)
        val nightBtn = RectF(368f, 1030f, 672f, 1074f)
        val genBtn = RectF(48f, 1088f, 672f, 1132f)
        fill.color = 0xFF1D2432.toInt()
        canvas.drawRoundRect(camBtn, 22f, 22f, fill)
        canvas.drawRoundRect(themeBtn, 22f, 22f, fill)
        canvas.drawRoundRect(hudBtn, 22f, 22f, fill)
        canvas.drawRoundRect(nightBtn, 22f, 22f, fill)
        canvas.drawRoundRect(genBtn, 22f, 22f, fill)
        text.color = 0xFFF4F7FB.toInt()
        text.textAlign = Paint.Align.CENTER
        text.textSize = 17f
        canvas.drawText("Cam: Auto", camBtn.centerX(), camBtn.centerY() + 6f, text)
        canvas.drawText("Theme: 1.0 Autospeed", themeBtn.centerX(), themeBtn.centerY() + 6f, text)
        canvas.drawText("HUD: Full", hudBtn.centerX(), hudBtn.centerY() + 6f, text)
        canvas.drawText("Night: Auto", nightBtn.centerX(), nightBtn.centerY() + 6f, text)
        canvas.drawText("openpilot: 1.0+ Autospeed", genBtn.centerX(), genBtn.centerY() + 6f, text)
        text.textAlign = Paint.Align.LEFT

        drawSwitchRow(canvas, fill, text, 48f, 1148f, w - 48f, "Use Metric Units (km/h)", false)

        // Card 4: Diagnostics
        drawCard(canvas, fill, stroke, 28f, 1226f, w - 28f, 1360f)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 20f
        canvas.drawText("Diagnostics & Connection Log", 48f, 1260f, text)
        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        text.color = 0xFF00E5FF.toInt()
        text.textSize = 13.5f
        canvas.drawText("Host: 192.168.43.1:5001 (comma 4/ox03c10) | 30 fps | 20 Hz | 1.0 Autospeed", 48f, 1288f, text)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 14f
        canvas.drawText("[08:15:02] Found comma 4 (192.168.43.1) via mDNS", 48f, 1314f, text)
        canvas.drawText("[08:15:03] PeerConnection: CONNECTED (H.264 + DataChannel)", 48f, 1336f, text)

        return out
    }

    private fun drawCard(canvas: Canvas, fill: Paint, stroke: Paint, l: Float, t: Float, r: Float, b: Float) {
        val rect = RectF(l, t, r, b)
        fill.color = 0xFF141923.toInt()
        canvas.drawRoundRect(rect, 24f, 24f, fill)
        stroke.color = 0xFF2B3548.toInt()
        canvas.drawRoundRect(rect, 24f, 24f, stroke)
    }

    private fun drawTextField(
        canvas: Canvas,
        fill: Paint,
        stroke: Paint,
        text: Paint,
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        hint: String,
        value: String,
    ) {
        val rect = RectF(l, t, r, b)
        fill.color = 0xFF0E131C.toInt()
        canvas.drawRoundRect(rect, 14f, 14f, fill)
        stroke.color = 0xFF3B4861.toInt()
        canvas.drawRoundRect(rect, 14f, 14f, stroke)

        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.color = 0xFF9BA6B8.toInt()
        text.textSize = 12f
        canvas.drawText(hint, l + 14f, t + 20f, text)

        text.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 18f
        canvas.drawText(value, l + 14f, t + 48f, text)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun drawSwitchRow(
        canvas: Canvas,
        fill: Paint,
        text: Paint,
        x: Float,
        y: Float,
        right: Float,
        label: String,
        checked: Boolean,
    ) {
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        text.color = 0xFFF4F7FB.toInt()
        text.textSize = 17f
        canvas.drawText(label, x, y + 22f, text)

        val sw = 54f
        val sh = 30f
        val sx = right - sw
        val rect = RectF(sx, y, right, y + sh)
        fill.color = if (checked) 0xFF80D8A6.toInt() else 0xFF323D52.toInt()
        canvas.drawRoundRect(rect, sh / 2f, sh / 2f, fill)

        fill.color = if (checked) 0xFF0B0E14.toInt() else 0xFF9BA6B8.toInt()
        val knobCx = if (checked) right - 15f else sx + 15f
        canvas.drawCircle(knobCx, y + sh / 2f, 11f, fill)
        text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
}
