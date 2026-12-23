package ai.comma.auto.render

import ai.comma.auto.math.CameraProjector
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.EngagementStatus
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.KM_TO_MILE
import ai.comma.auto.model.LateralSteeringMode
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.LinkQualityGrade
import ai.comma.auto.model.NavLaneData
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure Android Canvas renderer shared by the Android Auto head unit Surface,
 * companion phone live preview, PiP window, MP4 recorder, and Browser View MJPEG streamer.
 */
class OpenpilotCanvasRenderer {
    private val bitmapMatrix = Matrix()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isSubpixelText = true
    }
    private val pathObj = Path()
    private val arcRect = RectF()
    private val safeRectScratch = RectF()
    private val insetRectScratch = RectF()
    private val modelContentRect = RectF()
    private val modelClipRect = RectF()
    private val bannerRectScratch = RectF()

    private val typefaceBold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val typefaceNormal = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    private val typefaceMonoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val typefaceMonoNormal = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private var cachedDemoW: Float = -1f
    private var cachedDemoH: Float = -1f
    private var cachedSkyShader: LinearGradient? = null
    private var cachedRoadShader: LinearGradient? = null

    private var cachedHeaderTop: Float = Float.NaN
    private var cachedHeaderHeight: Float = Float.NaN
    private var cachedHeaderShader: LinearGradient? = null

    private val clockCalendar = Calendar.getInstance()
    private val clockDate = Date()
    private val clockFmt24 = SimpleDateFormat("HH:mm", Locale.US)
    private val clockFmt12 = SimpleDateFormat("h:mm a", Locale.US)
    private var cachedNightMinute: Long = Long.MIN_VALUE
    private var cachedAutoNight: Boolean = false
    private var cachedClockMinute: Long = Long.MIN_VALUE
    private var cachedClockMode: ClockMode? = null
    private var cachedClockStr: String = ""

    private val expHsl = FloatArray(3)
    private var expStops = FloatArray(64)
    private var expColors = IntArray(64)

    /** Clock used for animations and automatic night dimming; overridable for tests. */
    var timeProvider: () -> Long = { System.currentTimeMillis() }

    fun render(
        canvas: Canvas,
        width: Int,
        height: Int,
        visibleArea: Rect?,
        snapshot: OpenpilotUiSnapshot,
        videoBitmap: Bitmap?,
        showTelemetryBadges: Boolean = true,
        stableArea: Rect? = null,
        systemNightMode: Boolean? = null,
        isPipMode: Boolean = false,
    ) {
        if (width <= 0 || height <= 0) return

        val safeRect = computeSafeRect(width, height, visibleArea, safeRectScratch)
        val insetRect = computeSafeRect(width, height, stableArea ?: visibleArea, insetRectScratch)
        val hudScale = min(safeRect.height() / 1080f, safeRect.width() / 1440f).coerceIn(0.28f, 2.5f)
        val isCompactTile = (safeRect.width() / safeRect.height().coerceAtLeast(1f)) < 1.35f || safeRect.width() < 560f
        val detailedActive = !isPipMode && snapshot.hudLayout == HudLayout.DETAILED
        val bottomBarReserve = if (detailedActive && snapshot.hudSections.showStatusBar &&
            (snapshot.isConnected || snapshot.phase == ConnectionPhase.DEMO_SIMULATION)
        ) {
            66f * hudScale
        } else {
            0f
        }

        // 1. Background road video or synthetic demo twilight highway
        canvas.drawColor(Color.BLACK)
        if (videoBitmap != null && !videoBitmap.isRecycled) {
            if (snapshot.videoScaleMode == VideoScaleMode.FULL_CAMERA) {
                drawFitBitmap(canvas, videoBitmap, width.toFloat(), height.toFloat())
            } else {
                drawCoverBitmap(canvas, videoBitmap, width.toFloat(), height.toFloat())
            }
        } else if (snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            drawDemoBackdrop(canvas, width.toFloat(), height.toFloat())
        }

        if (isNightDimActive(snapshot.nightMode, systemNightMode)) {
            fillPaint.shader = null
            fillPaint.color = 0x66000000
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
        }

        // 2. 3D projected road overlays (lanes, road edges, path, 3D nav chevrons, lead vehicle)
        val isDriverCam = snapshot.streamType == CameraStreamType.DRIVER
        if (!isDriverCam && snapshot.pathX.isNotEmpty() && snapshot.rpyCalib.isNotEmpty()) {
            drawModelOverlays(canvas, width.toFloat(), height.toFloat(), hudScale, snapshot, isPipMode)
        }

        // 2b. Edge glows & inward ripples for blind spots
        if (!isPipMode) {
            drawBlindspotGlow(canvas, safeRect, hudScale, snapshot)
        }

        // 3. Engagement border inside safe area
        drawEngagementBorder(canvas, safeRect, hudScale, snapshot)

        if (isPipMode) {
            drawPipOverlay(canvas, safeRect, hudScale, snapshot)
            drawDemoLabel(canvas, safeRect, hudScale, snapshot)
            if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) {
                drawConnectingOverlay(canvas, safeRect, hudScale, snapshot)
            }
            return
        }

        // 4. Header gradient, road name tab, MAX cruise card, speed limit sign, centered speed, wheel & telemetry pills
        drawHeaderHud(canvas, safeRect, hudScale, isCompactTile, snapshot, showTelemetryBadges)

        // 4b. Nav turn-by-turn banner below left cruise/limit cards
        val showNavBanner = snapshot.hudSections.showNavGuidance &&
            snapshot.navValid &&
            snapshot.hudLayout != HudLayout.MINIMAL &&
            snapshot.effectiveAlertSize != OpenpilotUiState.ALERT_SIZE_FULL
        if (showNavBanner) {
            drawNavTurnBanner(canvas, safeRect, hudScale, isCompactTile, snapshot)
        }

        // 4c. Glanceable status widgets (blinkers, center pill, DM + confidence ball, personality, accel, torque arc, detailed pills & status bar)
        drawStatusWidgets(canvas, safeRect, insetRect, bottomBarReserve, hudScale, isCompactTile, snapshot, isDriverCam)

        // 5. Alert overlays (small, mid, full)
        if (snapshot.effectiveAlertSize != OpenpilotUiState.ALERT_SIZE_NONE &&
            snapshot.effectiveAlertText1.isNotEmpty()
        ) {
            drawAlertBanner(canvas, safeRect, insetRect, bottomBarReserve, hudScale, isCompactTile, snapshot)
        }

        // 6. Connecting / Discovering overlay
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) {
            drawConnectingOverlay(canvas, safeRect, hudScale, snapshot)
        }
        drawDemoLabel(canvas, safeRect, hudScale, snapshot)
    }

    /** Simulated speeds must never be mistaken for real ones, whatever the layout hides. */
    private fun drawDemoLabel(canvas: Canvas, safeRect: RectF, scale: Float, snapshot: OpenpilotUiSnapshot) {
        if (snapshot.phase != ConnectionPhase.DEMO_SIMULATION) return
        textPaint.typeface = typefaceBold
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = 0xB3FFFFFF.toInt()
        textPaint.textSize = max(14f, 40f * scale)
        canvas.drawText("DEMO \u00B7 NOT LIVE", safeRect.centerX(), safeRect.centerY() - 120f * scale, textPaint)
    }

    private fun isNightDimActive(mode: NightMode, systemNightMode: Boolean?): Boolean = when (mode) {
        NightMode.OFF -> false
        NightMode.ALWAYS -> true
        NightMode.AUTO -> systemNightMode ?: run {
            val nowMs = timeProvider()
            val minute = nowMs / 60_000L
            if (minute != cachedNightMinute) {
                clockCalendar.timeInMillis = nowMs
                val hour = clockCalendar.get(Calendar.HOUR_OF_DAY)
                cachedAutoNight = hour >= 19 || hour < 6
                cachedNightMinute = minute
            }
            cachedAutoNight
        }
    }

    private fun computeSafeRect(width: Int, height: Int, visibleArea: Rect?, out: RectF): RectF {
        if (visibleArea == null || visibleArea.isEmpty) {
            out.set(0f, 0f, width.toFloat(), height.toFloat())
            return out
        }
        val left = visibleArea.left.coerceIn(0, width - 1).toFloat()
        val top = visibleArea.top.coerceIn(0, height - 1).toFloat()
        val right = visibleArea.right.coerceIn(left.toInt() + 1, width).toFloat()
        val bottom = visibleArea.bottom.coerceIn(top.toInt() + 1, height).toFloat()
        out.set(left, top, right, bottom)
        return out
    }

    private fun drawCoverBitmap(canvas: Canvas, bitmap: Bitmap, dstW: Float, dstH: Float) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return

        val scale = max(dstW / bw, dstH / bh)
        val dx = (dstW - bw * scale) * 0.5f
        val dy = (dstH - bh * scale) * 0.5f

        bitmapMatrix.reset()
        bitmapMatrix.setScale(scale, scale)
        bitmapMatrix.postTranslate(dx, dy)
        canvas.drawBitmap(bitmap, bitmapMatrix, bitmapPaint)
    }

    private fun drawFitBitmap(canvas: Canvas, bitmap: Bitmap, dstW: Float, dstH: Float) {
        val bw = bitmap.width.toFloat()
        val bh = bitmap.height.toFloat()
        if (bw <= 0f || bh <= 0f) return

        val scale = min(dstW / bw, dstH / bh)
        val dx = (dstW - bw * scale) * 0.5f
        val dy = (dstH - bh * scale) * 0.5f

        bitmapMatrix.reset()
        bitmapMatrix.setScale(scale, scale)
        bitmapMatrix.postTranslate(dx, dy)
        canvas.drawBitmap(bitmap, bitmapMatrix, bitmapPaint)
    }

    private fun drawDemoBackdrop(canvas: Canvas, w: Float, h: Float) {
        val horizonY = h * 0.44f
        if (w != cachedDemoW || h != cachedDemoH || cachedSkyShader == null || cachedRoadShader == null) {
            cachedDemoW = w
            cachedDemoH = h
            cachedSkyShader = LinearGradient(
                0f,
                0f,
                0f,
                horizonY,
                intArrayOf(0xFF0A1424.toInt(), 0xFF182A44.toInt(), 0xFF283E59.toInt()),
                floatArrayOf(0f, 0.7f, 1f),
                Shader.TileMode.CLAMP,
            )
            cachedRoadShader = LinearGradient(
                0f,
                horizonY,
                0f,
                h,
                intArrayOf(0xFF1E222A.toInt(), 0xFF13161C.toInt(), 0xFF0B0D11.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        fillPaint.shader = cachedSkyShader
        canvas.drawRect(0f, 0f, w, horizonY, fillPaint)

        fillPaint.shader = cachedRoadShader
        canvas.drawRect(0f, horizonY, w, h, fillPaint)
        fillPaint.shader = null

        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = 2f
        canvas.drawLine(0f, horizonY, w, horizonY, strokePaint)
    }

    private fun drawModelOverlays(
        canvas: Canvas,
        screenW: Float,
        screenH: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
        isPipMode: Boolean,
    ) {
        val transform = CameraProjector.calcFrameMatrix(screenW, screenH, snapshot)
        if (CameraProjector.isZeroTransform(transform)) return

        modelContentRect.set(0f, 0f, screenW, screenH)
        val contentRect = modelContentRect
        modelClipRect.set(contentRect)
        modelClipRect.inset(-CameraProjector.CLIP_MARGIN, -CameraProjector.CLIP_MARGIN)
        val clipRegion = modelClipRect
        val pathOffsetZ = if (snapshot.calibHeight.isNotEmpty()) {
            snapshot.calibHeight[0]
        } else {
            CameraProjector.HEIGHT_INIT
        }

        val pathX = snapshot.pathX
        var maxDist = if (pathX.isNotEmpty()) {
            pathX.last().coerceIn(CameraProjector.MIN_DRAW_DISTANCE, CameraProjector.MAX_DRAW_DISTANCE)
        } else {
            CameraProjector.MIN_DRAW_DISTANCE
        }

        // Lane lines (4x)
        for (i in 0 until 4) {
            val prob = snapshot.laneLineProbs.getOrElse(i) { 0.0 }
            val laneX = snapshot.laneLineX[i]
            val laneMaxIdx = CameraProjector.getPathLengthIdx(laneX, maxDist)
            val poly = CameraProjector.mapLineToPolygon(
                transform = transform,
                clipRegion = clipRegion,
                xList = laneX,
                yList = snapshot.laneLineY[i],
                zList = snapshot.laneLineZ[i],
                yOff = 0.045 * prob.coerceIn(0.0, 1.0),
                zOff = 0.0,
                maxIdx = laneMaxIdx,
                maxDistance = maxDist,
            )
            if (poly.size >= 3) {
                val alpha = (prob.coerceIn(0.0, 0.75) * 255.0).roundToInt()
                drawPolygon(canvas, poly, Color.argb(alpha, 255, 255, 255))
            }
        }

        // Road edges (2x)
        for (i in 0 until 2) {
            val edgeX = snapshot.roadEdgeX[i]
            val edgeMaxIdx = CameraProjector.getPathLengthIdx(edgeX, maxDist)
            val poly = CameraProjector.mapLineToPolygon(
                transform = transform,
                clipRegion = clipRegion,
                xList = edgeX,
                yList = snapshot.roadEdgeY[i],
                zList = snapshot.roadEdgeZ[i],
                yOff = 0.045,
                zOff = 0.0,
                maxIdx = edgeMaxIdx,
                maxDistance = maxDist,
            )
            if (poly.size >= 3) {
                val std = snapshot.roadEdgeStds.getOrElse(i) { 1.0 }
                val alpha = ((1.0 - std).coerceIn(0.0, 1.0) * 255.0).roundToInt()
                drawPolygon(canvas, poly, Color.argb(alpha, 255, 55, 55))
            }
        }

        // Shorten path behind lead vehicle
        val leadOne = snapshot.leadOne
        if (leadOne != null && leadOne.status) {
            val leadD = leadOne.dRel * 2.0
            maxDist = (leadD - min(leadD * 0.35, 10.0)).coerceIn(0.0, maxDist)
        }

        val pathMaxIdx = CameraProjector.getPathLengthIdx(pathX, maxDist)
        val pathPoly = CameraProjector.mapLineToPolygon(
            transform = transform,
            clipRegion = clipRegion,
            xList = pathX,
            yList = snapshot.pathY,
            zList = snapshot.pathZ,
            yOff = 0.9,
            zOff = pathOffsetZ,
            maxIdx = pathMaxIdx,
            maxDistance = maxDist,
            allowInvert = false,
        )
        if (pathPoly.size >= 3) {
            drawDrivingPath(canvas, contentRect, pathPoly, snapshot)
        }

        // sunnypilot Blendful variance-weighted lane centerline ribbon
        if (snapshot.hudSections.showBlendfulRibbon && snapshot.blendful.seen && snapshot.blendful.trust > 0.15) {
            drawBlendfulRibbon(canvas, transform, clipRegion, maxDist, snapshot)
        }

        // 3D Navigation Chevrons along planned path before turns/exits
        if (!isPipMode && snapshot.hudSections.showNavGuidance && snapshot.navValid) {
            draw3dNavChevrons(canvas, transform, clipRegion, pathOffsetZ, scale, snapshot)
        }

        // Lead vehicle indicators (Chevron or Box) + distance/gap/TTC label
        val gapLabel = if (!isPipMode && snapshot.hudLayout != HudLayout.MINIMAL) snapshot.leadTimeGapSec else null
        val ttcLabel = if (!isPipMode && snapshot.hudLayout != HudLayout.MINIMAL && snapshot.hudSections.showClosingTtc) {
            snapshot.leadTtcSec
        } else {
            null
        }
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadOne, gapLabel, snapshot.leadIndicatorStyle, ttcLabel)
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadTwo, null, snapshot.leadIndicatorStyle, null)
    }

    private fun drawBlendfulRibbon(
        canvas: Canvas,
        transform: Array<DoubleArray>,
        clipRegion: RectF,
        maxDist: Double,
        snapshot: OpenpilotUiSnapshot,
    ) {
        if (snapshot.laneLineX.size < 3 || snapshot.laneLineY.size < 3 || snapshot.laneLineZ.size < 3) return
        val lx = snapshot.laneLineX[1]
        val ly = snapshot.laneLineY[1]
        val lz = snapshot.laneLineZ[1]
        val rx = snapshot.laneLineX[2]
        val ry = snapshot.laneLineY[2]
        val rz = snapshot.laneLineZ[2]
        val n = minOf(lx.size, ly.size, lz.size, rx.size, ry.size, rz.size)
        if (n < 4) return

        val lProb = snapshot.blendful.leftProb.coerceIn(0.0, 1.0)
        val rProb = snapshot.blendful.rightProb.coerceIn(0.0, 1.0)
        val lStd = snapshot.laneLineStds.getOrElse(1) { 0.2 }.coerceIn(0.05, 2.0)
        val rStd = snapshot.laneLineStds.getOrElse(2) { 0.2 }.coerceIn(0.05, 2.0)
        val lVar = lStd * lStd
        val rVar = rStd * rStd
        val denom = (lVar + rVar).coerceAtLeast(1e-4)
        val fallbackHw = snapshot.blendful.laneWidth.coerceIn(2.5, 4.5) * 0.5
        val useDynamicWidth = lProb * rProb > 0.5

        val maxIdx = CameraProjector.getPathLengthIdx(lx, maxDist).coerceAtMost(n - 1)
        if (maxIdx < 1) return
        val cxArr = DoubleArray(maxIdx + 1)
        val cyArr = DoubleArray(maxIdx + 1)
        val czArr = DoubleArray(maxIdx + 1)
        for (i in 0..maxIdx) {
            val lY = ly[i]
            val rY = ry[i]
            val hw = if (useDynamicWidth) ((rY - lY).coerceIn(2.5, 4.5) * 0.5) else fallbackHw
            cxArr[i] = (lx[i] + rx[i]) * 0.5
            cyArr[i] = (rVar * (lY + hw) + lVar * (rY - hw)) / denom
            czArr[i] = (lz[i] + rz[i]) * 0.5
        }
        val poly = CameraProjector.mapLineToPolygon(
            transform = transform,
            clipRegion = clipRegion,
            xList = cxArr,
            yList = cyArr,
            zList = czArr,
            yOff = 0.085,
            zOff = 0.0,
            maxIdx = maxIdx,
            maxDistance = maxDist,
            allowInvert = false,
        )
        if (poly.size < 3) return
        val trustAlpha = (snapshot.blendful.trust.coerceIn(0.15, 1.0) * 145.0).roundToInt()
        val color = if (snapshot.blendful.goingAround) {
            Color.argb(trustAlpha, 255, 176, 32)
        } else {
            Color.argb(trustAlpha, 0, 200, 255)
        }
        drawPolygon(canvas, poly, color)

        val corePoly = CameraProjector.mapLineToPolygon(
            transform = transform,
            clipRegion = clipRegion,
            xList = cxArr,
            yList = cyArr,
            zList = czArr,
            yOff = 0.025,
            zOff = 0.0,
            maxIdx = maxIdx,
            maxDistance = maxDist,
            allowInvert = false,
        )
        if (corePoly.size >= 3) {
            val coreColor = if (snapshot.blendful.goingAround) {
                Color.argb(minOf(240, trustAlpha + 70), 255, 224, 130)
            } else {
                Color.argb(minOf(240, trustAlpha + 70), 140, 240, 255)
            }
            drawPolygon(canvas, corePoly, coreColor)
        }
    }

    private fun draw3dNavChevrons(
        canvas: Canvas,
        transform: Array<DoubleArray>,
        clipRegion: RectF,
        pathOffsetZ: Double,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val dir = turnDirectionSign(snapshot.navManeuverType, snapshot.navManeuverModifier)
        if (dir == 0 || snapshot.navManeuverDistanceM !in 5.0..260.0) return
        val pathX = snapshot.pathX
        val pathY = snapshot.pathY
        val pathZ = snapshot.pathZ
        if (pathX.size < 2 || pathY.size < 2) return

        val pulse = ((timeProvider() % 1200L) / 1200.0).toFloat()
        val distances = doubleArrayOf(18.0, 26.0, 34.0)
        for ((idx, dist) in distances.withIndex()) {
            if (dist > pathX.last()) continue
            val pIdx = CameraProjector.getPathLengthIdx(pathX, dist)
            val x = pathX[pIdx]
            val y = pathY.getOrElse(pIdx) { 0.0 }
            val z = pathZ.getOrElse(pIdx) { 0.0 } + pathOffsetZ - 0.15

            // Offset laterally slightly toward turn direction
            val latBias = dir * 0.28 * (idx + 1)
            val tip = CameraProjector.mapToScreen(transform, clipRegion, x + 2.2, y + latBias + dir * 0.45, z) ?: continue
            val backLeft = CameraProjector.mapToScreen(transform, clipRegion, x, y + latBias - 0.55, z) ?: continue
            val backRight = CameraProjector.mapToScreen(transform, clipRegion, x, y + latBias + 0.55, z) ?: continue
            val notch = CameraProjector.mapToScreen(transform, clipRegion, x + 0.85, y + latBias, z) ?: continue

            val wave = ((pulse + idx * 0.28f) % 1.0f)
            val alpha = (110 + (135 * sin(wave * PI)).toInt()).coerceIn(90, 245)

            pathObj.reset()
            pathObj.moveTo(tip.x, tip.y)
            pathObj.lineTo(backLeft.x, backLeft.y)
            pathObj.lineTo(notch.x, notch.y)
            pathObj.lineTo(backRight.x, backRight.y)
            pathObj.close()

            fillPaint.shader = null
            fillPaint.color = Color.argb(alpha, 0, 229, 255)
            canvas.drawPath(pathObj, fillPaint)

            strokePaint.color = Color.argb((alpha + 10).coerceAtMost(255), 255, 255, 255)
            strokePaint.strokeWidth = max(1.5f, 3f * scale)
            canvas.drawPath(pathObj, strokePaint)
        }
    }

    private fun turnDirectionSign(type: String, modifier: String): Int {
        val m = modifier.lowercase()
        val t = type.lowercase()
        if (m.contains("left")) return -1
        if (m.contains("right")) return 1
        if (t == "off ramp" || t == "fork" || t == "rotary" || t == "roundabout") return 1
        return 0
    }

    private fun drawDrivingPath(
        canvas: Canvas,
        contentRect: RectF,
        poly: List<PointF>,
        snapshot: OpenpilotUiSnapshot,
    ) {
        if (snapshot.pathTheme == PathColorTheme.AUTOSPEED || snapshot.legacyExperimental) {
            drawExperimentalPath(canvas, contentRect, poly, snapshot.accelerationX)
            return
        }

        val blend = snapshot.throttleBlend.coerceIn(0.0, 1.0).toFloat()
        val colors: IntArray
        val stops: FloatArray
        when (snapshot.pathTheme) {
            PathColorTheme.AUTOSPEED,
            PathColorTheme.STOCK_GREEN -> {
                colors = intArrayOf(
                    lerpColor(NO_THROTTLE_COLORS[0], STOCK_THROTTLE_COLORS[0], blend),
                    lerpColor(NO_THROTTLE_COLORS[1], STOCK_THROTTLE_COLORS[1], blend),
                    lerpColor(NO_THROTTLE_COLORS[2], STOCK_THROTTLE_COLORS[2], blend),
                )
                stops = floatArrayOf(0f, 0.5f, 1f)
            }
            PathColorTheme.SUNNY_CYAN -> {
                colors = intArrayOf(
                    lerpColor(NO_THROTTLE_COLORS[0], CYAN_THROTTLE_COLORS[0], blend),
                    lerpColor(NO_THROTTLE_COLORS[1], CYAN_THROTTLE_COLORS[1], blend),
                    lerpColor(NO_THROTTLE_COLORS[2], CYAN_THROTTLE_COLORS[2], blend),
                )
                stops = floatArrayOf(0f, 0.5f, 1f)
            }
            PathColorTheme.DRAGON_RAINBOW -> {
                colors = intArrayOf(
                    0x70FF2A6D,
                    0x66FFCC00,
                    0x600DF87A,
                    0x5000E5FF,
                    0x008E2DE2,
                )
                stops = floatArrayOf(0f, 0.25f, 0.55f, 0.8f, 1f)
            }
        }
        drawGradientPolygon(canvas, poly, colors, stops)
    }

    private fun drawExperimentalPath(
        canvas: Canvas,
        contentRect: RectF,
        poly: List<PointF>,
        accelX: DoubleArray,
    ) {
        val maxLen = min(poly.size / 2, accelX.size)
        if (maxLen < 2) {
            drawPolygon(canvas, poly, 0x33FFFFFF)
            return
        }
        if (maxLen > expStops.size) {
            expStops = FloatArray(maxLen)
            expColors = IntArray(maxLen)
        }
        val hsl = expHsl
        var count = 0

        for (i in 0 until maxLen) {
            val trackY = poly[i].y
            if (trackY < contentRect.top || trackY > contentRect.bottom) continue
            val linGradPoint = (1f - (trackY - contentRect.top) / contentRect.height()).coerceIn(0f, 1f)
            val hue = (60.0 + accelX[i] * 35.0).coerceIn(0.0, 120.0).toFloat()
            val sat = (abs(accelX[i]) * 1.5).coerceIn(0.0, 1.0).toFloat()
            val light = lerpFloat(0.95f, 0.62f, sat)
            val alpha = lerpFloat(0.45f, 0.0f, ((linGradPoint - 0.375f) / 0.375f).coerceIn(0f, 1f))

            val v = light + sat * min(light, 1f - light)
            val sv = if (v == 0f) 0f else 2f * (1f - light / v)
            hsl[0] = hue
            hsl[1] = sv.coerceIn(0f, 1f)
            hsl[2] = v.coerceIn(0f, 1f)
            expColors[count] = Color.HSVToColor((alpha * 255f).roundToInt().coerceIn(0, 255), hsl)
            expStops[count] = linGradPoint
            count++
        }

        if (count >= 2) {
            for (i in 1 until count) {
                val stop = expStops[i]
                val color = expColors[i]
                var j = i - 1
                while (j >= 0 && expStops[j] > stop) {
                    expStops[j + 1] = expStops[j]
                    expColors[j + 1] = expColors[j]
                    j--
                }
                expStops[j + 1] = stop
                expColors[j + 1] = color
            }
            val sortedStops = if (count == expStops.size) expStops else expStops.copyOf(count)
            val sortedColors = if (count == expColors.size) expColors else expColors.copyOf(count)
            drawGradientPolygon(canvas, poly, sortedColors, sortedStops)
        } else {
            drawPolygon(canvas, poly, 0x33FFFFFF)
        }
    }

    private fun drawLeadVehicle(
        canvas: Canvas,
        transform: Array<DoubleArray>,
        clipRegion: RectF,
        contentRect: RectF,
        scale: Float,
        pathX: DoubleArray,
        pathOffsetZ: Double,
        pathZ: DoubleArray,
        lead: LeadVehicleData?,
        timeGapSec: Double?,
        style: LeadIndicatorStyle,
        closingTtcSec: Double? = null,
    ) {
        if (lead == null || !lead.status) return
        val idx = CameraProjector.getPathLengthIdx(pathX, lead.dRel)
        val z = if (idx < pathZ.size) pathZ[idx] else 0.0
        val pt = CameraProjector.mapToScreen(transform, clipRegion, lead.dRel, -lead.yRel, z + pathOffsetZ) ?: return

        val showTtc = closingTtcSec != null && closingTtcSec <= 6.0
        val ttcUrgent = closingTtcSec != null && closingTtcSec <= 2.5
        val distLabel = buildString {
            append("${lead.dRel.roundToInt()}m")
            if (timeGapSec != null) {
                append(" \u00B7 ${String.format(Locale.US, "%.1f", timeGapSec)}s")
            }
            if (showTtc) {
                append(" \u00B7 TTC ${String.format(Locale.US, "%.1f", closingTtcSec)}s")
            } else if (lead.radar) {
                append(" \u00B7 R")
            }
        }

        if (style == LeadIndicatorStyle.BOX) {
            val box = CameraProjector.buildLeadBox(lead.dRel, pt, contentRect.height())
            val accent = when {
                ttcUrgent || lead.dRel < 15.0 || lead.vRel < -3.0 -> 0xFFFF5252.toInt()
                showTtc || lead.dRel < 26.0 || lead.vRel < -1.0 -> 0xFFFFB020.toInt()
                else -> 0xFF3ADB6D.toInt()
            }
            fillPaint.shader = null
            fillPaint.color = Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent))
            val corner = 14f * scale
            canvas.drawRoundRect(box, corner, corner, fillPaint)

            strokePaint.color = accent
            strokePaint.strokeWidth = max(2.2f, 4.5f * scale)
            canvas.drawRoundRect(box, corner, corner, strokePaint)

            textPaint.textSize = max(12f, 28f * scale)
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = typefaceBold
            val pillW = textPaint.measureText(distLabel) + 24f * scale
            val pillH = 38f * scale
            val pillRect = RectF(
                box.centerX() - pillW / 2f,
                box.top - pillH - 6f * scale,
                box.centerX() + pillW / 2f,
                box.top - 6f * scale,
            )
            fillPaint.color = 0xCC0D1118.toInt()
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, fillPaint)
            strokePaint.color = accent
            strokePaint.strokeWidth = max(1.5f, 2.5f * scale)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, strokePaint)
            textPaint.color = if (ttcUrgent) 0xFFFF8A80.toInt() else if (showTtc) 0xFFFFD180.toInt() else Color.WHITE
            canvas.drawText(distLabel, pillRect.centerX(), pillRect.centerY() + textPaint.textSize * 0.35f, textPaint)
            return
        }

        val proj = CameraProjector.buildLeadVehicle(lead.dRel, lead.vRel, pt, contentRect.height())
        drawPolygon(canvas, proj.glow, LEAD_GLOW_COLOR)
        val chevronColor = Color.argb(proj.fillAlpha, 201, 34, 49)
        drawPolygon(canvas, proj.chevron, chevronColor)

        strokePaint.color = if (ttcUrgent) 0xFFFF5252.toInt() else LEAD_BORDER_COLOR
        strokePaint.strokeWidth = max(2f, 3.5f * scale)
        buildPath(proj.chevron)
        canvas.drawPath(pathObj, strokePaint)

        textPaint.color = if (ttcUrgent) 0xFFFF8A80.toInt() else if (showTtc) 0xFFFFD180.toInt() else Color.WHITE
        textPaint.textSize = max(14f, 34f * scale)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = typefaceBold
        val yOffset = (proj.chevron.maxOf { it.y }) + textPaint.textSize * 1.15f
        canvas.drawText(distLabel, pt.x, yOffset, textPaint)
    }

    private fun drawEngagementBorder(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) return
        val borderColor = when {
            snapshot.isLongOnly -> COLOR_LONG_PURPLE
            snapshot.isMadsLatOnly || snapshot.isStockAccLong -> COLOR_LAT_CYAN
            snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
            snapshot.status == EngagementStatus.OVERRIDE -> 0xFFDA6F25.toInt()
            else -> 0x44000000
        }
        val strokeW = max(6f, 22f * scale)
        strokePaint.color = borderColor
        strokePaint.strokeWidth = strokeW
        val half = strokeW * 0.5f
        canvas.drawRect(
            safeRect.left + half,
            safeRect.top + half,
            safeRect.right - half,
            safeRect.bottom - half,
            strokePaint,
        )
    }

    private fun drawPipOverlay(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val speedStr = "${snapshot.displaySpeed.roundToInt()} ${if (snapshot.isMetric) "km/h" else "mph"}"
        val maxStr = if (snapshot.isCruiseSet) "  MAX ${snapshot.setSpeed.roundToInt()}" else ""
        val text = if (snapshot.telemetryStale) "DATA PAUSED" else speedStr + maxStr
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(14f, 44f * scale)
        textPaint.textAlign = Paint.Align.CENTER
        val w = textPaint.measureText(text) + 42f * scale
        val h = 70f * scale
        val rect = RectF(
            safeRect.centerX() - w / 2f,
            safeRect.top + 22f * scale,
            safeRect.centerX() + w / 2f,
            safeRect.top + 22f * scale + h,
        )
        fillPaint.shader = null
        fillPaint.color = 0xCC0D1118.toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fillPaint)
        textPaint.color = Color.WHITE
        canvas.drawText(text, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    private fun drawHeaderHud(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
        showTelemetryBadges: Boolean,
    ) {
        val headerHeight = 300f * scale
        val headerTop = safeRect.top
        if (headerTop != cachedHeaderTop || headerHeight != cachedHeaderHeight || cachedHeaderShader == null) {
            cachedHeaderTop = headerTop
            cachedHeaderHeight = headerHeight
            cachedHeaderShader = LinearGradient(
                0f,
                headerTop,
                0f,
                headerTop + headerHeight,
                0x80000000.toInt(),
                0x00000000,
                Shader.TileMode.CLAMP,
            )
        }
        fillPaint.shader = cachedHeaderShader
        canvas.drawRect(safeRect.left, headerTop, safeRect.right, headerTop + headerHeight, fillPaint)
        fillPaint.shader = null

        val hasRoad = snapshot.hudSections.showRoadName && snapshot.roadName.isNotEmpty()
        val cardinal = if (snapshot.hudSections.showCompass) snapshot.compassCardinal else ""
        val showRoadTab = snapshot.hudLayout != HudLayout.MINIMAL && (hasRoad || cardinal.isNotEmpty())
        if (showRoadTab) {
            drawRoadNameTab(
                canvas = canvas,
                safeRect = safeRect,
                scale = scale,
                roadName = if (hasRoad) snapshot.roadName else "",
                compassCardinal = cardinal,
                bearingDeg = snapshot.gpsBearingDeg,
            )
        }

        val boxTop = safeRect.top + 42f * scale
        val boxLeft = safeRect.left + (if (isCompactTile) 28f else 48f) * scale
        val boxW = (if (snapshot.isMetric) 200f else 178f) * scale
        val boxH = 204f * scale
        var leftEdgeAfterMax = boxLeft

        // MAX / Set Speed Card + openpilot 1.0 Autospeed planned speed pill on top-left
        if (snapshot.isCruiseAvailable) {
            val boxRect = RectF(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH)
            val corner = 34f * scale

            fillPaint.color = 0xB3000000.toInt()
            canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

            strokePaint.color = if (snapshot.legacyExperimental) 0xCCDA6F25.toInt() else 0x55FFFFFF
            strokePaint.strokeWidth = max(2f, 6f * scale)
            canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

            val labelColor = when {
                !snapshot.isCruiseSet -> if (snapshot.isMadsLatOnly) COLOR_LAT_CYAN else if (snapshot.isMadsPaused) 0xFFFFB020.toInt() else 0xFFA6A6A6.toInt()
                snapshot.legacyExperimental -> 0xFFFF9E40.toInt()
                snapshot.isMadsLatOnly -> COLOR_LAT_CYAN
                snapshot.isMadsPaused -> 0xFFFFB020.toInt()
                snapshot.status == EngagementStatus.LONG_ONLY -> COLOR_LONG_PURPLE
                snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
                snapshot.status == EngagementStatus.OVERRIDE -> 0xFFDA6F25.toInt()
                else -> COLOR_DISENGAGED
            }
            val topLabel = when {
                snapshot.isMadsLatOnly && snapshot.hudSections.showSunnypilotHud -> "MADS"
                snapshot.hasActiveReducedTarget -> "TGT"
                snapshot.legacyExperimental -> "EXP"
                else -> "MAX"
            }

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = typefaceBold
            textPaint.color = labelColor
            textPaint.textSize = max(14f, 40f * scale)
            canvas.drawText(topLabel, boxRect.centerX(), boxRect.top + boxH * 0.34f, textPaint)

            textPaint.color = if (snapshot.isCruiseSet) Color.WHITE else 0xFF727272.toInt()
            textPaint.textSize = max(22f, 88f * scale)
            val setText = if (snapshot.isCruiseSet) "${snapshot.setSpeed.roundToInt()}" else "–"
            canvas.drawText(setText, boxRect.centerX(), boxRect.top + boxH * 0.78f, textPaint)

            var headerPillBottom = boxRect.bottom
            snapshot.autospeedTargetDisplay?.let { targetVal ->
                val autoText = "AUTO $targetVal"
                val pillTop = headerPillBottom + 12f * scale
                val pillH = 50f * scale
                val pillAccent = if (!snapshot.allowThrottle) 0xFFFF9E40.toInt() else COLOR_LAT_CYAN
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.typeface = typefaceBold
                textPaint.textSize = max(11f, 30f * scale)
                val pillW = max(boxW, textPaint.measureText(autoText) + 32f * scale)
                val pillRect = RectF(
                    boxRect.centerX() - pillW / 2f,
                    pillTop,
                    boxRect.centerX() + pillW / 2f,
                    pillTop + pillH,
                )
                fillPaint.shader = null
                fillPaint.color = 0xCC000000.toInt()
                canvas.drawRoundRect(pillRect, pillH * 0.45f, pillH * 0.45f, fillPaint)
                strokePaint.color = pillAccent
                strokePaint.strokeWidth = max(1.5f, 3f * scale)
                canvas.drawRoundRect(pillRect, pillH * 0.45f, pillH * 0.45f, strokePaint)
                textPaint.color = pillAccent
                canvas.drawText(
                    autoText,
                    pillRect.centerX(),
                    pillRect.centerY() + textPaint.textSize * 0.35f,
                    textPaint,
                )
                headerPillBottom = pillRect.bottom
            }
            if (snapshot.hudSections.showSunnypilotHud && snapshot.sunnypilotDetected && snapshot.hudLayout != HudLayout.MINIMAL) {
                drawSunnypilotHeaderPills(canvas, boxRect.centerX(), boxW, headerPillBottom + 10f * scale, scale, snapshot)
            }
            leftEdgeAfterMax = boxRect.right + 18f * scale
        }

        // Regional Speed Limit Sign + ahead chip (stacked below MAX on compact Coolwalk tiles)
        if (snapshot.hudSections.showSpeedLimit &&
            snapshot.speedLimitStyle != SpeedLimitStyle.OFF &&
            snapshot.activeSpeedLimitMs != null
        ) {
            if (isCompactTile && snapshot.isCruiseAvailable) {
                val stackedTop = boxTop + boxH + (if (snapshot.autospeedTargetDisplay != null) 74f else 14f) * scale
                drawSpeedLimitSign(canvas, boxLeft, stackedTop, 148f * scale, scale, snapshot)
            } else {
                drawSpeedLimitSign(canvas, leftEdgeAfterMax, boxTop, boxH, scale, snapshot)
            }
        }

        // Centered current speed + unit (shifted slightly down when Road Name Tab hangs from top)
        val speedOffsetY = if (showRoadTab) 18f * scale else 0f
        val speedText = "${snapshot.displaySpeed.roundToInt()}"
        val unitText = if (snapshot.isMetric) "km/h" else "mph"
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = typefaceBold
        textPaint.color = Color.WHITE
        textPaint.textSize = max(36f, 172f * scale)
        canvas.drawText(speedText, safeRect.centerX(), safeRect.top + 178f * scale + speedOffsetY, textPaint)

        textPaint.typeface = typefaceNormal
        textPaint.color = 0xCCFFFFFF.toInt()
        textPaint.textSize = max(14f, 58f * scale)
        canvas.drawText(unitText, safeRect.centerX(), safeRect.top + 242f * scale + speedOffsetY, textPaint)

        // Top-right steering wheel + telemetry & status pills + recording badge
        if (snapshot.isConnected || snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            val topRightBottom = if (showTelemetryBadges && snapshot.hudLayout != HudLayout.MINIMAL) {
                drawTelemetryPills(canvas, safeRect, scale, snapshot)
            } else {
                val r = 34f * scale
                drawSteeringWheel(
                    canvas = canvas,
                    cx = safeRect.right - (if (isCompactTile) 26f else 42f) * scale - r,
                    cy = safeRect.top + 40f * scale + r,
                    radius = r,
                    scale = scale,
                    angleDeg = snapshot.steeringAngleDeg.toFloat(),
                    color = steeringWheelColor(snapshot),
                )
                safeRect.top + 40f * scale + r * 2f
            }
            if (snapshot.isRecording) {
                drawRecordingBadge(canvas, safeRect.right - (if (isCompactTile) 26f else 42f) * scale, topRightBottom + 12f * scale, scale, snapshot.recordingDurationSec)
            }
        }
    }

    private fun drawRoadNameTab(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        roadName: String,
        compassCardinal: String,
        bearingDeg: Double,
    ) {
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(11f, 30f * scale)
        val maxW = safeRect.width() * 0.44f
        val padH = 26f * scale
        val tabH = 48f * scale

        val prefix = when {
            compassCardinal.isNotEmpty() && roadName.isNotEmpty() -> "$compassCardinal \u00B7 "
            compassCardinal.isNotEmpty() -> compassCardinal
            else -> ""
        }
        val suffix = when {
            roadName.isNotEmpty() -> roadName
            compassCardinal.isNotEmpty() -> " ${(((bearingDeg % 360.0) + 360.0) % 360.0).roundToInt()}\u00B0"
            else -> ""
        }

        val prefixW = if (prefix.isNotEmpty()) textPaint.measureText(prefix) else 0f
        val maxSuffixW = (maxW - padH * 1.6f - prefixW).coerceAtLeast(40f * scale)
        val clippedSuffix = if (suffix.isNotEmpty()) ellipsizeText(suffix, maxSuffixW) else ""
        val suffixW = if (clippedSuffix.isNotEmpty()) textPaint.measureText(clippedSuffix) else 0f
        val contentW = prefixW + suffixW
        val tabW = (contentW + padH * 2f).coerceIn(180f * scale, maxW)

        val rect = RectF(
            safeRect.centerX() - tabW / 2f,
            safeRect.top + 10f * scale,
            safeRect.centerX() + tabW / 2f,
            safeRect.top + 10f * scale + tabH,
        )
        fillPaint.shader = null
        fillPaint.color = 0xAA0D1118.toInt()
        canvas.drawRoundRect(rect, 14f * scale, 14f * scale, fillPaint)
        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = max(1f, 2f * scale)
        canvas.drawRoundRect(rect, 14f * scale, 14f * scale, strokePaint)

        val textY = rect.centerY() + textPaint.textSize * 0.35f
        val startX = rect.centerX() - contentW * 0.5f
        textPaint.textAlign = Paint.Align.LEFT
        if (prefix.isNotEmpty()) {
            textPaint.color = COLOR_LAT_CYAN
            canvas.drawText(prefix, startX, textY, textPaint)
        }
        if (clippedSuffix.isNotEmpty()) {
            textPaint.color = 0xEAFFFFFF.toInt()
            canvas.drawText(clippedSuffix, startX + prefixW, textY, textPaint)
        }
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawSpeedLimitSign(
        canvas: Canvas,
        left: Float,
        top: Float,
        height: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val limitMs = snapshot.activeSpeedLimitMs ?: return
        val conv = snapshot.speedConv
        val valNum = (limitMs * conv).roundToInt()
        val valText = "$valNum"

        val resolvedStyle = if (snapshot.speedLimitStyle == SpeedLimitStyle.AUTO) {
            if (snapshot.isMetric) SpeedLimitStyle.VIENNA_EU else SpeedLimitStyle.MUTCD_US
        } else {
            snapshot.speedLimitStyle
        }

        val preActive = snapshot.speedLimitAssistState == "preActive"
        val pulseAlpha = if (preActive) {
            val phase = (timeProvider() % 1000L) / 1000.0
            if (phase < 0.75) 255 else (255.0 * exp(-(phase - 0.75) / 0.05)).roundToInt().coerceIn(80, 255)
        } else {
            255
        }

        val signColor = when {
            snapshot.isOverspeed -> 0xFFD92B2B.toInt()
            !snapshot.speedLimitValid -> 0xFF7B8580.toInt()
            else -> 0xFF14161A.toInt()
        }

        val signW = if (resolvedStyle == SpeedLimitStyle.VIENNA_EU) height else 166f * scale
        val signRect = RectF(left, top, left + signW, top + height)

        if (resolvedStyle == SpeedLimitStyle.VIENNA_EU) {
            val cx = signRect.centerX()
            val cy = signRect.centerY()
            val r = height * 0.48f
            fillPaint.shader = null
            fillPaint.color = Color.argb(pulseAlpha, 255, 255, 255)
            canvas.drawCircle(cx, cy, r, fillPaint)
            strokePaint.color = Color.argb(pulseAlpha, 217, 43, 43)
            strokePaint.strokeWidth = max(4f, 18f * scale)
            canvas.drawCircle(cx, cy, r - strokePaint.strokeWidth * 0.5f, strokePaint)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = typefaceBold
            textPaint.color = Color.argb(pulseAlpha, Color.red(signColor), Color.green(signColor), Color.blue(signColor))
            textPaint.textSize = max(20f, 78f * scale)
            canvas.drawText(valText, cx, cy + textPaint.textSize * 0.35f, textPaint)
        } else {
            val corner = 24f * scale
            fillPaint.shader = null
            fillPaint.color = Color.argb(pulseAlpha, 246, 248, 250)
            canvas.drawRoundRect(signRect, corner, corner, fillPaint)

            val innerRect = RectF(signRect).apply { inset(8f * scale, 8f * scale) }
            strokePaint.color = Color.argb(pulseAlpha, 20, 22, 26)
            strokePaint.strokeWidth = max(1.5f, 4f * scale)
            canvas.drawRoundRect(innerRect, corner * 0.72f, corner * 0.72f, strokePaint)

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = typefaceBold
            textPaint.color = Color.argb(pulseAlpha, 20, 22, 26)
            if (resolvedStyle == SpeedLimitStyle.CANADA_MAX) {
                textPaint.textSize = max(10f, 24f * scale)
                canvas.drawText("MAXIMUM", signRect.centerX(), signRect.top + height * 0.27f, textPaint)
            } else {
                textPaint.textSize = max(9f, 22f * scale)
                canvas.drawText("SPEED", signRect.centerX(), signRect.top + height * 0.21f, textPaint)
                canvas.drawText("LIMIT", signRect.centerX(), signRect.top + height * 0.34f, textPaint)
            }

            textPaint.color = Color.argb(pulseAlpha, Color.red(signColor), Color.green(signColor), Color.blue(signColor))
            textPaint.textSize = max(22f, 84f * scale)
            canvas.drawText(valText, signRect.centerX(), signRect.top + height * 0.80f, textPaint)
        }

        // Offset micro-badge
        val offsetConverted = (snapshot.speedLimitOffsetMs * conv).roundToInt()
        if (offsetConverted != 0) {
            val badgeText = if (offsetConverted > 0) "+$offsetConverted" else "$offsetConverted"
            textPaint.textSize = max(9f, 22f * scale)
            textPaint.typeface = typefaceBold
            val bw = max(46f * scale, textPaint.measureText(badgeText) + 16f * scale)
            val bh = 34f * scale
            val badgeRect = RectF(signRect.right - bw * 0.75f, signRect.bottom - bh * 0.75f, signRect.right + bw * 0.25f, signRect.bottom + bh * 0.25f)
            fillPaint.color = 0xEE182230.toInt()
            canvas.drawRoundRect(badgeRect, bh / 2f, bh / 2f, fillPaint)
            strokePaint.color = COLOR_LAT_CYAN
            strokePaint.strokeWidth = max(1.2f, 2f * scale)
            canvas.drawRoundRect(badgeRect, bh / 2f, bh / 2f, strokePaint)
            textPaint.color = COLOR_LAT_CYAN
            textPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(badgeText, badgeRect.centerX(), badgeRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        }

        // Upcoming limit chip underneath
        if (snapshot.speedLimitAheadValid && snapshot.speedLimitAheadMs > 0.0 && snapshot.speedLimitAheadDistanceM > 0.0) {
            val nextLimit = (snapshot.speedLimitAheadMs * conv).roundToInt()
            val nextDist = formatDistanceShort(snapshot.speedLimitAheadDistanceM, snapshot.isMetric)
            val chipText = "$nextLimit \u00B7 $nextDist"
            textPaint.textSize = max(9f, 24f * scale)
            textPaint.typeface = typefaceBold
            val chipW = max(signW, textPaint.measureText(chipText) + 22f * scale)
            val chipH = 42f * scale
            val chipRect = RectF(
                signRect.centerX() - chipW / 2f,
                signRect.bottom + 12f * scale,
                signRect.centerX() + chipW / 2f,
                signRect.bottom + 12f * scale + chipH,
            )
            fillPaint.color = 0xCC12161E.toInt()
            canvas.drawRoundRect(chipRect, chipH * 0.45f, chipH * 0.45f, fillPaint)
            strokePaint.color = 0x66FFFFFF
            strokePaint.strokeWidth = max(1f, 2f * scale)
            canvas.drawRoundRect(chipRect, chipH * 0.45f, chipH * 0.45f, strokePaint)
            textPaint.color = 0xFFE8EEF2.toInt()
            canvas.drawText(chipText, chipRect.centerX(), chipRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        }
    }

    private fun sunnypilotHeaderPillReserve(snapshot: OpenpilotUiSnapshot): Float {
        if (!snapshot.hudSections.showSunnypilotHud || !snapshot.sunnypilotDetected || snapshot.hudLayout == HudLayout.MINIMAL) {
            return 0f
        }
        val hasPill = snapshot.madsEnabled || snapshot.scc.visionActive || snapshot.scc.mapActive ||
            (snapshot.icbm.available && snapshot.icbm.state != "inactive")
        return if (hasPill) 54f else 0f
    }

    private fun drawSunnypilotHeaderPills(
        canvas: Canvas,
        centerX: Float,
        boxW: Float,
        topY: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val pills = ArrayList<Pair<String, Int>>(2)
        when {
            snapshot.isMadsLatOnly -> pills.add("MADS" to COLOR_LAT_CYAN)
            snapshot.isMadsPaused -> pills.add("MADS \u00B7 PAUSED" to 0xFFFFB020.toInt())
            snapshot.madsEnabled && snapshot.isEngaged -> pills.add("MADS \u00B7 READY" to 0xFF4DD0E1.toInt())
            snapshot.madsEnabled -> pills.add("MADS \u00B7 STBY" to 0xFF8A949E.toInt())
        }
        when {
            snapshot.scc.visionActive -> {
                val tgt = snapshot.scc.visionTargetKph?.let {
                    val v = if (snapshot.isMetric) it else it * KM_TO_MILE
                    " ${v.roundToInt()}"
                }.orEmpty()
                pills.add("SCC-V$tgt" to COLOR_LAT_CYAN)
            }
            snapshot.scc.mapActive -> {
                val tgt = snapshot.scc.mapTargetKph?.let {
                    val v = if (snapshot.isMetric) it else it * KM_TO_MILE
                    " ${v.roundToInt()}"
                }.orEmpty()
                pills.add("SCC-M$tgt" to 0xFFB388FF.toInt())
            }
            snapshot.icbm.available && snapshot.icbm.state != "inactive" -> {
                pills.add("ICBM \u00B7 ${snapshot.icbm.state.uppercase(Locale.US)}" to COLOR_ENGAGED)
            }
        }
        if (pills.isEmpty()) return

        val pillH = 40f * scale
        val gap = 8f * scale
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.textSize = max(9.5f, 22f * scale)
        val widths = pills.map { max(boxW * 0.48f, textPaint.measureText(it.first) + 22f * scale) }
        val totalW = widths.sum() + gap * (pills.size - 1)
        var x = max(centerX - boxW * 0.5f, centerX - totalW * 0.5f)
        for ((idx, item) in pills.withIndex()) {
            val w = widths[idx]
            val rect = RectF(x, topY, x + w, topY + pillH)
            fillPaint.shader = null
            fillPaint.color = 0xCC0B1018.toInt()
            canvas.drawRoundRect(rect, pillH * 0.45f, pillH * 0.45f, fillPaint)
            strokePaint.color = item.second
            strokePaint.strokeWidth = max(1.2f, 2.4f * scale)
            canvas.drawRoundRect(rect, pillH * 0.45f, pillH * 0.45f, strokePaint)
            textPaint.color = item.second
            canvas.drawText(item.first, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
            x += w + gap
        }
    }

    private fun drawNavTurnBanner(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val left = safeRect.left + (if (isCompactTile) 28f else 48f) * scale
        val speedLimitShown = snapshot.hudSections.showSpeedLimit &&
            snapshot.speedLimitStyle != SpeedLimitStyle.OFF &&
            snapshot.activeSpeedLimitMs != null
        val stackedLimitHeight = if (isCompactTile && snapshot.isCruiseAvailable && speedLimitShown) {
            162f + (if (snapshot.speedLimitAheadValid && snapshot.speedLimitAheadMs > 0.0) 56f else 0f)
        } else {
            0f
        }
        val baseOffset = if (snapshot.autospeedTargetDisplay != null || (!isCompactTile && snapshot.speedLimitAheadValid)) 318f else 264f
        val top = safeRect.top + (baseOffset + stackedLimitHeight + sunnypilotHeaderPillReserve(snapshot)) * scale
        val bannerW = min(360f * scale, safeRect.width() * 0.46f)
        val bannerH = if (snapshot.navLanes.isNotEmpty()) 134f * scale else 104f * scale
        val rect = RectF(left, top, left + bannerW, top + bannerH)
        val corner = 22f * scale

        fillPaint.shader = null
        fillPaint.color = 0xD80D141F.toInt()
        canvas.drawRoundRect(rect, corner, corner, fillPaint)
        strokePaint.color = 0x9900E5FF.toInt()
        strokePaint.strokeWidth = max(1.5f, 3f * scale)
        canvas.drawRoundRect(rect, corner, corner, strokePaint)

        // Maneuver glyph on left
        val glyphCx = rect.left + 46f * scale
        val glyphCy = rect.top + 48f * scale
        drawManeuverGlyph(canvas, glyphCx, glyphCy, 24f * scale, snapshot.navManeuverType, snapshot.navManeuverModifier)

        // Distance & street text
        val textLeft = rect.left + 86f * scale
        val maxTextW = rect.right - textLeft - 16f * scale
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.typeface = typefaceBold
        textPaint.color = COLOR_LAT_CYAN
        textPaint.textSize = max(12f, 32f * scale)
        val distText = formatDistanceShort(snapshot.navManeuverDistanceM, snapshot.isMetric)
        val etaText = if (snapshot.navTimeRemainingS > 30.0) {
            " \u00B7 ${(snapshot.navTimeRemainingS / 60.0).roundToInt()} min"
        } else {
            ""
        }
        canvas.drawText("$distText$etaText", textLeft, rect.top + 38f * scale, textPaint)

        val primary = snapshot.navPrimary.ifEmpty { snapshot.navSecondary }
        if (primary.isNotEmpty()) {
            textPaint.color = Color.WHITE
            textPaint.textSize = max(11f, 27f * scale)
            canvas.drawText(ellipsizeText(primary, maxTextW), textLeft, rect.top + 72f * scale, textPaint)
        }

        if (snapshot.navLanes.isNotEmpty()) {
            drawNavLaneRow(canvas, textLeft, rect.top + 88f * scale, scale, snapshot.navLanes)
        }
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawManeuverGlyph(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        r: Float,
        type: String,
        modifier: String,
    ) {
        val dir = turnDirectionSign(type, modifier)
        strokePaint.color = Color.WHITE
        strokePaint.strokeWidth = max(2.5f, r * 0.24f)
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND

        pathObj.reset()
        when {
            type.equals("arrive", ignoreCase = true) -> {
                fillPaint.color = COLOR_ENGAGED
                canvas.drawCircle(cx, cy, r * 0.55f, fillPaint)
                return
            }
            dir < 0 -> {
                pathObj.moveTo(cx + r * 0.2f, cy + r * 0.7f)
                pathObj.lineTo(cx + r * 0.2f, cy - r * 0.1f)
                pathObj.lineTo(cx - r * 0.55f, cy - r * 0.1f)
                canvas.drawPath(pathObj, strokePaint)
                // Arrowhead left
                pathObj.reset()
                pathObj.moveTo(cx - r * 0.2f, cy - r * 0.45f)
                pathObj.lineTo(cx - r * 0.65f, cy - r * 0.1f)
                pathObj.lineTo(cx - r * 0.2f, cy + r * 0.25f)
                canvas.drawPath(pathObj, strokePaint)
            }
            dir > 0 -> {
                pathObj.moveTo(cx - r * 0.2f, cy + r * 0.7f)
                pathObj.lineTo(cx - r * 0.2f, cy - r * 0.1f)
                pathObj.lineTo(cx + r * 0.55f, cy - r * 0.1f)
                canvas.drawPath(pathObj, strokePaint)
                // Arrowhead right
                pathObj.reset()
                pathObj.moveTo(cx + r * 0.2f, cy - r * 0.45f)
                pathObj.lineTo(cx + r * 0.65f, cy - r * 0.1f)
                pathObj.lineTo(cx + r * 0.2f, cy + r * 0.25f)
                canvas.drawPath(pathObj, strokePaint)
            }
            else -> {
                pathObj.moveTo(cx, cy + r * 0.7f)
                pathObj.lineTo(cx, cy - r * 0.6f)
                pathObj.moveTo(cx - r * 0.35f, cy - r * 0.25f)
                pathObj.lineTo(cx, cy - r * 0.65f)
                pathObj.lineTo(cx + r * 0.35f, cy - r * 0.25f)
                canvas.drawPath(pathObj, strokePaint)
            }
        }
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.MITER
    }

    private fun drawNavLaneRow(
        canvas: Canvas,
        startX: Float,
        top: Float,
        scale: Float,
        lanes: List<NavLaneData>,
    ) {
        val boxW = 24f * scale
        val boxH = 28f * scale
        val gap = 6f * scale
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = max(9f, 20f * scale)
        textPaint.typeface = typefaceBold
        lanes.take(6).forEachIndexed { idx, lane ->
            val x = startX + idx * (boxW + gap)
            val r = RectF(x, top, x + boxW, top + boxH)
            fillPaint.color = if (lane.active) 0x4400E5FF else 0x22FFFFFF
            canvas.drawRoundRect(r, 5f * scale, 5f * scale, fillPaint)
            val sym = when {
                lane.directions.any { it.contains("left", ignoreCase = true) } -> "\u21B0"
                lane.directions.any { it.contains("right", ignoreCase = true) } -> "\u21B1"
                else -> "\u2191"
            }
            textPaint.color = if (lane.active) COLOR_LAT_CYAN else 0x77FFFFFF
            canvas.drawText(sym, r.centerX(), r.centerY() + textPaint.textSize * 0.35f, textPaint)
        }
    }

    private fun drawRecordingBadge(canvas: Canvas, right: Float, top: Float, scale: Float, durationSec: Int) {
        val mins = durationSec / 60
        val secs = durationSec % 60
        val label = String.format(Locale.US, "\u25CF REC %02d:%02d", mins, secs)
        textPaint.textSize = max(10f, 24f * scale)
        textPaint.typeface = typefaceMonoBold
        textPaint.textAlign = Paint.Align.CENTER
        val w = textPaint.measureText(label) + 28f * scale
        val h = 42f * scale
        val rect = RectF(right - w, top, right, top + h)
        fillPaint.shader = null
        fillPaint.color = 0xCC1A0C0E.toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fillPaint)
        strokePaint.color = 0xFFFF4D4D.toInt()
        strokePaint.strokeWidth = max(1.5f, 2.5f * scale)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, strokePaint)
        val dotOn = (timeProvider() / 500L) % 2L == 0L
        textPaint.color = if (dotOn) 0xFFFF5252.toInt() else 0xCCFF8A80.toInt()
        canvas.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    private fun steeringWheelColor(snapshot: OpenpilotUiSnapshot): Int = when {
        snapshot.isLongOnly -> COLOR_LONG_PURPLE
        snapshot.effectiveSteeringMode == LateralSteeringMode.ANGLE && snapshot.carBrand.equals("rivian", ignoreCase = true) ->
            COLOR_ENGAGED
        snapshot.effectiveSteeringMode == LateralSteeringMode.TORQUE && snapshot.carBrand.equals("rivian", ignoreCase = true) ->
            COLOR_TORQUE_BLUE
        snapshot.isMadsLatOnly || snapshot.isStockAccLong -> COLOR_LAT_CYAN
        snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
        snapshot.status == EngagementStatus.OVERRIDE -> 0xFFDA6F25.toInt()
        else -> COLOR_DISENGAGED
    }

    private fun drawSteeringWheel(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        scale: Float,
        angleDeg: Float,
        color: Int,
    ) {
        fillPaint.shader = null
        fillPaint.color = 0xB3000000.toInt()
        canvas.drawCircle(cx, cy, radius, fillPaint)

        strokePaint.color = color
        strokePaint.strokeWidth = max(1.5f, 3f * scale)
        canvas.drawCircle(cx, cy, radius, strokePaint)

        canvas.save()
        canvas.rotate(-angleDeg, cx, cy)

        val rimR = radius * 0.64f
        val rimStroke = max(2.2f, 5.5f * scale)
        strokePaint.color = color
        strokePaint.strokeWidth = rimStroke
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawCircle(cx, cy, rimR, strokePaint)

        canvas.drawLine(cx - rimR, cy - rimR * 0.06f, cx + rimR, cy - rimR * 0.06f, strokePaint)
        canvas.drawLine(cx, cy, cx, cy + rimR, strokePaint)

        fillPaint.color = color
        canvas.drawCircle(cx, cy, rimStroke * 0.85f, fillPaint)
        strokePaint.strokeCap = Paint.Cap.BUTT
        canvas.restore()
    }

    private fun drawTelemetryPills(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ): Float {
        val (statusLabel, statusAccent) = when {
            snapshot.phase == ConnectionPhase.DEMO_SIMULATION -> "DEMO" to COLOR_LAT_CYAN
            snapshot.isLongOnly -> "LONG ONLY" to COLOR_LONG_PURPLE
            snapshot.isMadsLatOnly -> "MADS" to COLOR_LAT_CYAN
            snapshot.isStockAccLong -> "STEER" to COLOR_LAT_CYAN
            snapshot.status == EngagementStatus.ENGAGED && snapshot.autospeedActive -> "AUTO 1.0" to COLOR_ENGAGED
            snapshot.status == EngagementStatus.ENGAGED -> "ENGAGED" to COLOR_ENGAGED
            snapshot.status == EngagementStatus.OVERRIDE -> when {
                snapshot.gasPressed -> "OVERRIDE • GAS" to 0xFFDA6F25.toInt()
                snapshot.brakePressed -> "OVERRIDE • BRK" to 0xFFFF5252.toInt()
                else -> "OVERRIDE" to 0xFFDA6F25.toInt()
            }
            else -> "STANDBY" to COLOR_DISENGAGED
        }

        val padH = 24f * scale
        val top = safeRect.top + 40f * scale
        val right = safeRect.right - 42f * scale
        val pillH = 66f * scale

        textPaint.textSize = max(12f, 34f * scale)
        textPaint.typeface = typefaceBold
        val statusW = textPaint.measureText(statusLabel) + padH * 2f
        val statusRect = RectF(right - statusW, top, right, top + pillH)

        val wheelR = pillH * 0.5f
        val wheelCx = statusRect.left - 16f * scale - wheelR
        drawSteeringWheel(
            canvas = canvas,
            cx = wheelCx,
            cy = statusRect.centerY(),
            radius = wheelR,
            scale = scale,
            angleDeg = snapshot.steeringAngleDeg.toFloat(),
            color = steeringWheelColor(snapshot),
        )

        fillPaint.shader = null
        fillPaint.color = 0xB3000000.toInt()
        canvas.drawRoundRect(statusRect, pillH * 0.45f, pillH * 0.45f, fillPaint)
        strokePaint.color = statusAccent
        strokePaint.strokeWidth = max(1.5f, 3f * scale)
        canvas.drawRoundRect(statusRect, pillH * 0.45f, pillH * 0.45f, strokePaint)

        textPaint.color = statusAccent
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(statusLabel, statusRect.centerX(), statusRect.centerY() + textPaint.textSize * 0.35f, textPaint)

        val camLabel = snapshot.streamType.label
        val fpsStr = if (snapshot.videoFps > 0) "${snapshot.videoFps} FPS" else "${snapshot.telemetryFps} Hz"
        val devicePart = if (safeRect.width() >= 760f) {
            snapshot.friendlyDeviceName.takeIf { it.isNotEmpty() }?.let { " • $it" } ?: ""
        } else {
            ""
        }
        val prefixText = "$camLabel • $fpsStr$devicePart"
        val rttText = if (snapshot.linkStats.rttMs >= 0) " • ${snapshot.linkStats.rttMs}ms" else ""
        val rttColor = linkQualityColor(snapshot.linkQuality)
        val tempText = if (snapshot.maxTempC > 0.0) " • ${snapshot.maxTempC.roundToInt()}°C" else ""
        val tempColor = when {
            snapshot.maxTempC >= 92.0 || snapshot.thermalStatus == "red" || snapshot.thermalStatus == "danger" ->
                0xFFFF5252.toInt()
            snapshot.maxTempC >= 80.0 || snapshot.thermalStatus == "yellow" ->
                0xFFFFB74D.toInt()
            else -> 0xDDFFFFFF.toInt()
        }

        textPaint.textSize = max(9f, 25f * scale)
        textPaint.typeface = typefaceMonoNormal
        var prefixW = textPaint.measureText(prefixText)
        var rttW = if (rttText.isNotEmpty()) textPaint.measureText(rttText) else 0f
        var tempW = if (tempText.isNotEmpty()) textPaint.measureText(tempText) else 0f
        var detailW = prefixW + rttW + tempW + padH * 1.4f
        val maxPillW = safeRect.width() * 0.36f
        if (detailW > maxPillW && detailW > 1f) {
            textPaint.textSize = (textPaint.textSize * (maxPillW / detailW)).coerceAtLeast(8f)
            prefixW = textPaint.measureText(prefixText)
            rttW = if (rttText.isNotEmpty()) textPaint.measureText(rttText) else 0f
            tempW = if (tempText.isNotEmpty()) textPaint.measureText(tempText) else 0f
            detailW = prefixW + rttW + tempW + padH * 1.2f
        }
        val detailTop = statusRect.bottom + 14f * scale
        val detailH = 50f * scale
        val detailRect = RectF(right - detailW, detailTop, right, detailTop + detailH)

        fillPaint.color = 0x99000000.toInt()
        canvas.drawRoundRect(detailRect, detailH * 0.45f, detailH * 0.45f, fillPaint)

        val textY = detailRect.centerY() + textPaint.textSize * 0.35f
        val startX = detailRect.centerX() - (prefixW + rttW + tempW) * 0.5f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = 0xDDFFFFFF.toInt()
        canvas.drawText(prefixText, startX, textY, textPaint)
        if (rttText.isNotEmpty()) {
            textPaint.color = rttColor
            canvas.drawText(rttText, startX + prefixW, textY, textPaint)
        }
        if (tempText.isNotEmpty()) {
            textPaint.color = tempColor
            canvas.drawText(tempText, startX + prefixW + rttW, textY, textPaint)
        }
        textPaint.textAlign = Paint.Align.CENTER
        return detailRect.bottom
    }

    private fun linkQualityColor(grade: LinkQualityGrade): Int = when (grade) {
        LinkQualityGrade.EXCELLENT -> 0xFF80D8A6.toInt()
        LinkQualityGrade.GOOD -> 0xFF00E5FF.toInt()
        LinkQualityGrade.FAIR -> 0xFFFFB74D.toInt()
        LinkQualityGrade.POOR -> 0xFFFF5252.toInt()
        LinkQualityGrade.UNKNOWN -> 0xDDFFFFFF.toInt()
    }

    private fun drawAlertBanner(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        bottomBarReserve: Float,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val alertText1 = snapshot.effectiveAlertText1
        val alertText2 = snapshot.effectiveAlertText2
        val alertSize = snapshot.effectiveAlertSize
        val bgColor = when (snapshot.effectiveAlertStatus) {
            OpenpilotUiState.ALERT_STATUS_USER_PROMPT -> 0xF1DA6F25.toInt()
            OpenpilotUiState.ALERT_STATUS_CRITICAL -> 0xF1C92231.toInt()
            else -> 0xF1151515.toInt()
        }

        fillPaint.shader = null
        if (alertSize == OpenpilotUiState.ALERT_SIZE_FULL) {
            fillPaint.color = bgColor
            canvas.drawRect(safeRect, fillPaint)

            textPaint.color = Color.WHITE
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = typefaceBold
            val fontSize1 = if (alertText1.length > 15) 118f * scale else 156f * scale
            val maxTextW = safeRect.width() * 0.92f
            val line1 = alertText1.replace('\n', ' ')
            textPaint.textSize = fitTextSize(line1, max(24f, fontSize1), maxTextW)
            canvas.drawText(line1, safeRect.centerX(), safeRect.centerY() - 24f * scale, textPaint)

            if (alertText2.isNotEmpty()) {
                textPaint.typeface = typefaceNormal
                val line2 = alertText2.replace('\n', ' ')
                textPaint.textSize = fitTextSize(line2, max(16f, 76f * scale), maxTextW)
                canvas.drawText(line2, safeRect.centerX(), safeRect.centerY() + 82f * scale, textPaint)
            }
            return
        }

        val margin = (if (isCompactTile) 24f else 36f) * scale
        val detailedReserve = if (isCompactTile) 196f else 290f
        val reserveLeft = when {
            snapshot.hudLayout == HudLayout.MINIMAL -> insetRect.left + margin
            snapshot.hudLayout == HudLayout.DETAILED -> insetRect.left + detailedReserve * scale
            snapshot.dmSeen && snapshot.hudSections.showConfidenceBall -> insetRect.left + (48f + 46f * 4f + 42f) * scale
            snapshot.dmSeen -> insetRect.left + (48f + 46f * 2f + 28f) * scale
            else -> insetRect.left + margin
        }
        val reserveRight = when {
            snapshot.hudLayout == HudLayout.DETAILED -> insetRect.right - detailedReserve * scale
            else -> insetRect.right - margin
        }
        val torqueRaise = if (snapshot.hudLayout != HudLayout.MINIMAL && snapshot.hudSections.showTorqueBar) 74f * scale else 0f
        val bottomEdge = insetRect.bottom - bottomBarReserve - margin - torqueRaise
        val bannerH = (if (alertSize == OpenpilotUiState.ALERT_SIZE_SMALL) 156f else 212f) * scale
        val minRight = min(insetRect.right - margin, reserveLeft + 260f * scale)
        val rightEdge = max(minRight, reserveRight).coerceAtMost(insetRect.right - margin)
        val leftEdge = min(reserveLeft, (rightEdge - 160f * scale).coerceAtLeast(insetRect.left + margin))
        bannerRectScratch.set(
            leftEdge,
            bottomEdge - bannerH,
            rightEdge,
            bottomEdge,
        )
        val bannerRect = bannerRectScratch
        val radius = 28f * scale

        fillPaint.color = bgColor
        canvas.drawRoundRect(bannerRect, radius, radius, fillPaint)

        val maxTextW = (bannerRect.width() - 40f * scale).coerceAtLeast(100f)
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = typefaceBold
        if (alertSize == OpenpilotUiState.ALERT_SIZE_SMALL || alertText2.isEmpty()) {
            textPaint.textSize = fitTextSize(alertText1, max(18f, 62f * scale), maxTextW)
            canvas.drawText(alertText1, bannerRect.centerX(), bannerRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        } else {
            textPaint.textSize = fitTextSize(alertText1, max(18f, 68f * scale), maxTextW)
            canvas.drawText(alertText1, bannerRect.centerX(), bannerRect.centerY() - 16f * scale, textPaint)
            textPaint.typeface = typefaceNormal
            textPaint.textSize = fitTextSize(alertText2, max(13f, 44f * scale), maxTextW)
            canvas.drawText(alertText2, bannerRect.centerX(), bannerRect.centerY() + 50f * scale, textPaint)
        }
    }

    private fun fitTextSize(text: String, desiredPx: Float, maxWidthPx: Float): Float {
        if (text.isEmpty()) return desiredPx
        textPaint.textSize = desiredPx
        val measured = textPaint.measureText(text)
        return if (measured > maxWidthPx && measured > 0f) {
            (desiredPx * (maxWidthPx / measured)).coerceAtLeast(12f)
        } else {
            desiredPx
        }
    }

    private fun drawBlindspotGlow(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val w = 165f * scale
        if (snapshot.leftBlindspot) {
            drawEdgeGlow(canvas, safeRect, w, left = true, danger = snapshot.isBlindspotDangerLeft)
        }
        if (snapshot.rightBlindspot) {
            drawEdgeGlow(canvas, safeRect, w, left = false, danger = snapshot.isBlindspotDangerRight)
        }
    }

    private fun drawEdgeGlow(
        canvas: Canvas,
        safeRect: RectF,
        width: Float,
        left: Boolean,
        danger: Boolean,
    ) {
        val period = if (danger) 700L else 1400L
        val t = ((timeProvider() % period) / period.toDouble()).toFloat()
        val glowAlpha = ((0.55 + 0.2 * sin(2.0 * PI * t)) * 255.0).roundToInt()
            .coerceIn(if (danger) 110 else 80, if (danger) 220 else 190)
        val r = 255
        val g = if (danger) 48 else 150
        val b = if (danger) 48 else 40
        val transparentRgb = if (danger) 0x00FF3030 else 0x00FF9628
        val glowColor = Color.argb(glowAlpha, r, g, b)

        val rectLeft = if (left) safeRect.left else safeRect.right - width
        val rectRight = if (left) safeRect.left + width else safeRect.right
        val x0 = if (left) rectLeft else rectRight
        val x1 = if (left) rectRight else rectLeft

        fillPaint.shader = LinearGradient(x0, 0f, x1, 0f, glowColor, transparentRgb, Shader.TileMode.CLAMP)
        canvas.drawRect(rectLeft, safeRect.top, rectRight, safeRect.bottom, fillPaint)

        // 3 traveling inward ripple waves
        val band = width * 0.24f
        for (i in 0 until 3) {
            val phase = ((t + i / 3.0f) % 1.0f)
            val center = if (left) rectLeft + phase * width else rectRight - phase * width
            val rAlpha = (((1f - phase) * (if (danger) 0.80f else 0.65f)) * 255f).roundToInt().coerceIn(0, 210)
            val bandColor = Color.argb(rAlpha, r, if (danger) 64 else 168, if (danger) 64 else 56)
            val bx0 = (center - band * 0.5f).coerceAtLeast(rectLeft)
            val bx1 = (center + band * 0.5f).coerceAtMost(rectRight)
            if (bx1 > bx0) {
                fillPaint.shader = LinearGradient(
                    bx0,
                    0f,
                    bx1,
                    0f,
                    intArrayOf(transparentRgb, bandColor, transparentRgb),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(bx0, safeRect.top, bx1, safeRect.bottom, fillPaint)
            }
        }
        fillPaint.shader = null
    }

    private fun drawStatusWidgets(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        bottomBarReserve: Float,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
        isDriverCam: Boolean,
    ) {
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) return
        val notMinimal = snapshot.hudLayout != HudLayout.MINIMAL

        drawBlinkers(canvas, safeRect, scale, isCompactTile, snapshot)

        // Center status pill below speed readout (priority order from safety & motion cues)
        val hasRoad = snapshot.hudSections.showRoadName && snapshot.roadName.isNotEmpty()
        val hasCompass = snapshot.hudSections.showCompass && snapshot.compassCardinal.isNotEmpty()
        val showRoadTab = notMinimal && (hasRoad || hasCompass)
        val pillOffsetY = if (showRoadTab) 18f * scale else 0f
        val pill: Pair<String, Int>? = when {
            snapshot.telemetryStale -> "TELEMETRY PAUSED" to 0xFFFFA000.toInt()
            snapshot.isCalibrating -> "CALIBRATING ${snapshot.calPerc}%" to 0xFFFFA000.toInt()
            snapshot.isBlindspotDangerLeft -> "\u25C0 BLIND SPOT" to 0xFFFF4040.toInt()
            snapshot.isBlindspotDangerRight -> "BLIND SPOT \u25B6" to 0xFFFF4040.toInt()
            snapshot.isRoadEdgeBlockedLeft -> "\u25C0 EDGE BLOCK" to 0xFFFF6D00.toInt()
            snapshot.isRoadEdgeBlockedRight -> "EDGE BLOCK \u25B6" to 0xFFFF6D00.toInt()
            snapshot.greenLightAlert -> "GREEN LIGHT \u25B2" to 0xFF0DF87A.toInt()
            snapshot.hudSections.showClosingTtc && snapshot.leadTtcSec != null && snapshot.leadTtcSec!! <= 2.5 ->
                "CLOSING \u00B7 TTC ${String.format(Locale.US, "%.1f", snapshot.leadTtcSec)}s" to 0xFFFF5252.toInt()
            snapshot.lateralSaturated -> "STEER SATURATED" to 0xFFFFA000.toInt()
            snapshot.isLaneChanging -> {
                val msg = when (snapshot.laneChangeDirection) {
                    1 -> if (snapshot.laneChangeState == 1) "\u25C0 PRE-LANE CHANGE" else "\u25C0 LANE CHANGE"
                    else -> if (snapshot.laneChangeState == 1) "PRE-LANE CHANGE \u25B6" else "LANE CHANGE \u25B6"
                }
                msg to 0xFF2EA8FF.toInt()
            }
            snapshot.leadDeparting || snapshot.spLeadDepartAlert -> "LEAD MOVING \u25B2" to 0xFF3ADB6D.toInt()
            snapshot.standstillDurationSec >= 3 -> {
                val mins = snapshot.standstillDurationSec / 60
                val secs = snapshot.standstillDurationSec % 60
                "STOPPED ${String.format(Locale.US, "%d:%02d", mins, secs)}" to 0xFF90A4AE.toInt()
            }
            snapshot.isStopped -> "STOPPED" to 0xFFE53935.toInt()
            snapshot.isStopping -> "STOPPING" to 0xFFE53935.toInt()
            snapshot.activeSlowdownReason != null -> snapshot.activeSlowdownReason!! to 0xFF00E5FF.toInt()
            snapshot.isEngaged && snapshot.gasPressed -> "GAS OVERRIDE" to 0xFFFFA000.toInt()
            snapshot.isEngaged && snapshot.brakePressed -> "BRAKE" to 0xFFFF5252.toInt()
            isDriverCam -> "DRIVER CAMERA" to 0xFF7E8A97.toInt()
            snapshot.microphoneOn -> "MICROPHONE ON" to 0xFF7E8A97.toInt()
            else -> null
        }
        val basePillTop = safeRect.top + 286f * scale + pillOffsetY
        if (pill != null) {
            drawCenterPill(canvas, safeRect.centerX(), basePillTop, scale, pill.first, pill.second)
        }

        val toast = snapshot.hudToast
        if (toast.text.isNotEmpty() && timeProvider() < toast.expiresAtMs && toast.text != pill?.first) {
            val toastTop = if (pill != null) basePillTop + 70f * scale else basePillTop
            drawCenterPill(canvas, safeRect.centerX(), toastTop, scale * 0.90f, toast.text, toast.accentColor)
        }

        if (!notMinimal) return

        val bottomBase = insetRect.bottom - bottomBarReserve - 52f * scale
        val dmEnd = drawDriverMonitorAndConfidence(canvas, safeRect, bottomBase, scale, snapshot)

        if (snapshot.effectiveAlertSize == OpenpilotUiState.ALERT_SIZE_NONE &&
            snapshot.hudLayout == HudLayout.FULL
        ) {
            drawPersonalityChip(canvas, dmEnd, bottomBase, scale, snapshot)
        }

        if (snapshot.isEngaged && snapshot.hasOpenpilotLong) {
            drawAccelGauge(canvas, safeRect, insetRect, bottomBarReserve, scale, snapshot)
        }

        if (snapshot.hudSections.showTorqueBar) {
            drawCurvedTorqueArc(canvas, safeRect, insetRect.bottom - bottomBarReserve, scale, snapshot)
        }

        if (snapshot.hudLayout == HudLayout.DETAILED) {
            if (snapshot.hudSections.showTripStrip &&
                snapshot.liveTrip.active &&
                !isCompactTile &&
                snapshot.effectiveAlertSize == OpenpilotUiState.ALERT_SIZE_NONE
            ) {
                val maxTripRight = safeRect.centerX() - 165f * scale
                drawLiveTripPill(canvas, dmEnd, bottomBase, maxTripRight, scale, snapshot)
            }
            if (snapshot.hudSections.showGForceMeter && !isCompactTile && !isDriverCam) {
                drawGForceMeter(canvas, safeRect, insetRect, scale, snapshot)
            }
            drawDetailedSteeringPills(canvas, safeRect, bottomBase - 116f * scale, scale, isCompactTile, snapshot)
            drawDetailedLeadPills(canvas, insetRect, bottomBase, scale, isCompactTile, snapshot)
            if (snapshot.hudSections.showStatusBar) {
                drawBottomStatusBar(canvas, insetRect, scale, isCompactTile, snapshot)
            }
        }
    }

    private fun drawGForceMeter(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val radius = 64f * scale
        val cx = insetRect.right - 156f * scale
        val cy = safeRect.top + safeRect.height() * 0.42f
        val maxG = 0.6f

        fillPaint.shader = null
        fillPaint.color = 0xAA0C1018.toInt()
        canvas.drawCircle(cx, cy, radius, fillPaint)

        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = max(1.2f, 2f * scale)
        canvas.drawCircle(cx, cy, radius, strokePaint)

        // 0.25G and 0.50G concentric reticle rings
        strokePaint.color = 0x24FFFFFF
        strokePaint.strokeWidth = max(1f, 1.5f * scale)
        canvas.drawCircle(cx, cy, radius * (0.25f / maxG), strokePaint)
        canvas.drawCircle(cx, cy, radius * (0.50f / maxG), strokePaint)

        // Crosshairs
        canvas.drawLine(cx - radius * 0.88f, cy, cx + radius * 0.88f, cy, strokePaint)
        canvas.drawLine(cx, cy - radius * 0.88f, cx, cy + radius * 0.88f, strokePaint)

        // Trail dots
        val latHist = snapshot.gForceLatHistory
        val longHist = snapshot.gForceLongHistory
        val histCount = min(latHist.size, longHist.size)
        if (histCount > 1) {
            for (i in 0 until histCount) {
                val frac = (i + 1f) / histCount.toFloat()
                var px = (latHist[i] / maxG).coerceIn(-0.92f, 0.92f)
                var py = (-longHist[i] / maxG).coerceIn(-0.92f, 0.92f)
                val mag = hypot(px, py)
                if (mag > 0.92f) {
                    px *= 0.92f / mag
                    py *= 0.92f / mag
                }
                fillPaint.color = Color.argb((frac * 90f).roundToInt(), 0, 229, 255)
                canvas.drawCircle(cx + px * radius, cy + py * radius, max(1.5f, 3.2f * scale), fillPaint)
            }
        }

        // Current live G vector dot
        var gx = (snapshot.lateralG.toFloat() / maxG)
        var gy = (-snapshot.longitudinalG.toFloat() / maxG)
        val gMag = hypot(gx, gy)
        if (gMag > 0.90f) {
            gx *= 0.90f / gMag
            gy *= 0.90f / gMag
        }
        val dotX = cx + gx * radius
        val dotY = cy + gy * radius
        val totalG = snapshot.totalG
        val dotColor = when {
            totalG > 0.45 -> 0xFFFF5252.toInt()
            totalG > 0.25 -> 0xFFFFB74D.toInt()
            else -> COLOR_ENGAGED
        }
        fillPaint.color = Color.argb(72, Color.red(dotColor), Color.green(dotColor), Color.blue(dotColor))
        canvas.drawCircle(dotX, dotY, max(5f, 12f * scale), fillPaint)
        fillPaint.color = dotColor
        canvas.drawCircle(dotX, dotY, max(3f, 7f * scale), fillPaint)

        // Readout badge directly beneath circle
        val label = String.format(Locale.US, "%.2fG", totalG)
        textPaint.typeface = typefaceMonoBold
        textPaint.textSize = max(9f, 22f * scale)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = 0xEAFFFFFF.toInt()
        canvas.drawText(label, cx, cy + radius + 24f * scale, textPaint)
    }

    private fun drawLiveTripPill(
        canvas: Canvas,
        left: Float,
        bottom: Float,
        maxRight: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val availW = maxRight - left
        if (availW < 110f * scale) return
        val trip = snapshot.liveTrip
        val dist = if (snapshot.isMetric) trip.distanceKm else trip.distanceMiles
        val unit = if (snapshot.isMetric) "km" else "mi"
        val label = buildString {
            append(String.format(Locale.US, "%.1f %s \u00B7 %d%% ENG", dist, unit, trip.engagementPercent))
            if (trip.madsLatSec > 0L) {
                append(" \u00B7 ${trip.assistedPercent}% AST")
            }
            append(" \u00B7 C${snapshot.comfortScore}")
        }

        val h = 56f * scale
        val top = bottom - h
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(9f, 23f * scale)
        val padH = 20f * scale
        val dotSpace = 20f * scale
        var w = textPaint.measureText(label) + padH * 2f + dotSpace
        if (w > availW) {
            textPaint.textSize = (textPaint.textSize * ((availW - dotSpace - padH) / textPaint.measureText(label).coerceAtLeast(1f)))
                .coerceAtLeast(8.5f)
            w = min(availW, textPaint.measureText(label) + padH * 2f + dotSpace)
        }
        val rect = RectF(left, top, left + w, bottom)
        fillPaint.shader = null
        fillPaint.color = 0xB3000000.toInt()
        canvas.drawRoundRect(rect, h * 0.48f, h * 0.48f, fillPaint)
        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = max(1f, 2f * scale)
        canvas.drawRoundRect(rect, h * 0.48f, h * 0.48f, strokePaint)

        fillPaint.color = COLOR_ENGAGED
        canvas.drawCircle(rect.left + padH + 4f * scale, rect.centerY(), max(3f, 5.5f * scale), fillPaint)

        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = 0xEAFFFFFF.toInt()
        canvas.drawText(label, rect.left + padH + dotSpace, rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawBlinkers(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
    ) {
        if (!snapshot.leftBlinker && !snapshot.rightBlinker) return
        val on = (timeProvider() / 400L) % 2L == 0L
        if (!on) return
        val cy = safeRect.top + 110f * scale
        val off = if (isCompactTile) min(310f * scale, safeRect.width() * 0.24f) else 330f * scale
        val sz = 54f * scale
        fillPaint.color = 0xFF7CFF6B.toInt()
        if (snapshot.leftBlinker) drawArrow(canvas, safeRect.centerX() - off, cy, sz, pointLeft = true)
        if (snapshot.rightBlinker) drawArrow(canvas, safeRect.centerX() + off, cy, sz, pointLeft = false)
    }

    private fun drawArrow(canvas: Canvas, cx: Float, cy: Float, size: Float, pointLeft: Boolean) {
        val dir = if (pointLeft) -1f else 1f
        pathObj.reset()
        pathObj.moveTo(cx + dir * size, cy)
        pathObj.lineTo(cx - dir * size * 0.2f, cy - size)
        pathObj.lineTo(cx - dir * size * 0.2f, cy - size * 0.4f)
        pathObj.lineTo(cx - dir * size, cy - size * 0.4f)
        pathObj.lineTo(cx - dir * size, cy + size * 0.4f)
        pathObj.lineTo(cx - dir * size * 0.2f, cy + size * 0.4f)
        pathObj.lineTo(cx - dir * size * 0.2f, cy + size)
        pathObj.close()
        fillPaint.shader = null
        canvas.drawPath(pathObj, fillPaint)
    }

    private fun drawCenterPill(canvas: Canvas, cx: Float, top: Float, scale: Float, label: String, accent: Int) {
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(12f, 36f * scale)
        textPaint.textAlign = Paint.Align.CENTER
        val padH = 30f * scale
        val h = 58f * scale
        val w = textPaint.measureText(label) + padH * 2f
        val rect = RectF(cx - w / 2f, top, cx + w / 2f, top + h)
        fillPaint.shader = null
        fillPaint.color = 0xCC000000.toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fillPaint)
        strokePaint.color = accent
        strokePaint.strokeWidth = max(1.5f, 4f * scale)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, strokePaint)
        textPaint.color = accent
        canvas.drawText(label, rect.centerX(), rect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    /**
     * Draws the driver-monitoring icon (awareness ring + 100° rotating attention cone)
     * and the adjacent Model Confidence Ball. Returns the X coordinate after the widgets.
     */
    private fun drawDriverMonitorAndConfidence(
        canvas: Canvas,
        safeRect: RectF,
        bottomY: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ): Float {
        val r = 46f * scale
        var nextLeft = safeRect.left + 48f * scale
        val cy = bottomY - r

        if (snapshot.dmSeen) {
            val cx = nextLeft + r
            val warn = snapshot.dmDistracted || snapshot.dmSleepWarning || snapshot.dmAwareness < 0.95
            val critical = snapshot.dmAwareness < 0.2
            val accent = when {
                !snapshot.dmFaceDetected -> 0xFF8A949E.toInt()
                critical -> 0xFFE53935.toInt()
                warn -> 0xFFFFA000.toInt()
                else -> 0xFFE8EEF2.toInt()
            }
            fillPaint.shader = null
            fillPaint.color = 0xB3000000.toInt()
            canvas.drawCircle(cx, cy, r, fillPaint)

            val stroke = max(3f, 7f * scale)
            arcRect.set(cx - r + stroke / 2, cy - r + stroke / 2, cx + r - stroke / 2, cy + r - stroke / 2)
            strokePaint.strokeWidth = stroke
            strokePaint.color = 0x33FFFFFF
            canvas.drawArc(arcRect, 0f, 360f, false, strokePaint)

            // Awareness ring
            strokePaint.color = accent
            strokePaint.strokeCap = Paint.Cap.ROUND
            canvas.drawArc(arcRect, -90f, (360.0 * snapshot.dmAwareness).toFloat(), false, strokePaint)

            // 100-degree rotating head-pose cone when actively monitoring
            val coneLive = snapshot.isEngaged || snapshot.dmIsActiveMode
            if (coneLive && snapshot.dmFaceDetected) {
                val coneColor = if (snapshot.dmAwareness >= 0.95 && !snapshot.dmDistracted) {
                    0xFF00FF40.toInt()
                } else {
                    0xFFFF7300.toInt()
                }
                val middleDeg = (snapshot.dmRotationDeg - 180.0).toFloat()
                strokePaint.color = coneColor
                strokePaint.strokeWidth = max(3.5f, 8f * scale)
                arcRect.set(cx - r * 0.80f, cy - r * 0.80f, cx + r * 0.80f, cy + r * 0.80f)
                canvas.drawArc(arcRect, middleDeg - 50f, 100f, false, strokePaint)
            }
            strokePaint.strokeCap = Paint.Cap.BUTT

            fillPaint.color = accent
            canvas.drawCircle(cx, cy - r * 0.18f, r * 0.23f, fillPaint)
            arcRect.set(cx - r * 0.44f, cy + r * 0.12f, cx + r * 0.44f, cy + r * 0.88f)
            canvas.drawArc(arcRect, 180f, 180f, true, fillPaint)

            nextLeft = cx + r + 18f * scale
        }

        if (snapshot.hudSections.showConfidenceBall) {
            val confCx = nextLeft + r
            val confLive = snapshot.isEngaged || snapshot.confidenceSeen
            fillPaint.shader = null
            fillPaint.color = if (confLive) 0xE6101010.toInt() else 0x66101010
            canvas.drawCircle(confCx, cy, r, fillPaint)

            strokePaint.color = if (confLive) 0x2EFFFFFF else 0x1AFFFFFF
            strokePaint.strokeWidth = max(2f, 4.5f * scale)
            canvas.drawCircle(confCx, cy, r * 0.80f, strokePaint)

            if (confLive) {
                val conf = snapshot.modelConfidence.coerceIn(0.0, 1.0).toFloat()
                val dotR = r * (0.16f + 0.52f * conf)
                val (topColor, bottomColor) = when {
                    conf > 0.5f -> 0xFF00FFCC.toInt() to 0xFF00FF26.toInt()
                    conf > 0.2f -> 0xFFFFC800.toInt() to 0xFFFF7300.toInt()
                    else -> 0xFFFF0015.toInt() to 0xFFFF0059.toInt()
                }
                fillPaint.shader = LinearGradient(
                    confCx,
                    cy - dotR,
                    confCx,
                    cy + dotR,
                    topColor,
                    bottomColor,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawCircle(confCx, cy, dotR, fillPaint)
                fillPaint.shader = null
            }
            nextLeft = confCx + r + 18f * scale
        }

        return nextLeft
    }

    private fun drawPersonalityChip(
        canvas: Canvas,
        left: Float,
        bottom: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val personality = snapshot.personality ?: return
        val h = 74f * scale
        val top = bottom - h
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(11f, 30f * scale)
        textPaint.textAlign = Paint.Align.LEFT
        val barsW = 54f * scale
        val w = barsW + textPaint.measureText(personality.label) + 54f * scale
        val rect = RectF(left, top, left + w, bottom)
        fillPaint.shader = null
        fillPaint.color = 0xB3000000.toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, fillPaint)

        val barW = 10f * scale
        val gap = 6f * scale
        for (i in 0 until 3) {
            val bh = (18f + i * 11f) * scale
            fillPaint.color = if (i < personality.bars) 0xFFE8EEF2.toInt() else 0x44FFFFFF
            val bx = rect.left + 26f * scale + i * (barW + gap)
            canvas.drawRoundRect(
                RectF(bx, rect.centerY() + 20f * scale - bh, bx + barW, rect.centerY() + 20f * scale),
                3f * scale,
                3f * scale,
                fillPaint,
            )
        }
        textPaint.color = 0xFFE8EEF2.toInt()
        canvas.drawText(personality.label, rect.left + barsW + 30f * scale, rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    /** Slim vertical gauge of longitudinal acceleration: green = throttle, red = braking. */
    private fun drawAccelGauge(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        bottomBarReserve: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val trackW = 16f * scale
        val x = insetRect.right - 44f * scale - trackW
        val top = safeRect.top + safeRect.height() * 0.28f
        val bottom = min(
            safeRect.top + safeRect.height() * 0.60f,
            insetRect.bottom - bottomBarReserve - 190f * scale,
        ).coerceAtLeast(top + 60f * scale)
        val mid = (top + bottom) / 2f
        val track = RectF(x, top, x + trackW, bottom)
        fillPaint.shader = null
        fillPaint.color = 0x80000000.toInt()
        canvas.drawRoundRect(track, trackW / 2f, trackW / 2f, fillPaint)

        val a = snapshot.effectiveAccelMs2.coerceIn(-3.5, 2.0)
        if (abs(a) > 0.03) {
            val half = (bottom - top) / 2f
            val len = if (a >= 0) (a / 2.0).toFloat() * half else (-a / 3.5).toFloat() * half
            fillPaint.color = if (a >= 0) 0xFF5EE08B.toInt() else 0xFFFF5252.toInt()
            val bar = if (a >= 0) RectF(x, mid - len, x + trackW, mid) else RectF(x, mid, x + trackW, mid + len)
            canvas.drawRoundRect(bar, trackW / 2f, trackW / 2f, fillPaint)
        }
        fillPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawRect(x - 5f * scale, mid - 1.5f * scale, x + trackW + 5f * scale, mid + 1.5f * scale, fillPaint)
    }

    /** Curved steering torque arc at bottom-center with optional EVPilot Lane Guard ticks & push band. */
    private fun drawCurvedTorqueArc(
        canvas: Canvas,
        safeRect: RectF,
        bottomFloor: Float,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val chordHalf = min(150f * scale, safeRect.width() * 0.17f)
        val radius = 720f * scale
        val halfSpanDeg = Math.toDegrees(asin((chordHalf / radius).toDouble().coerceAtMost(0.95))).toFloat()
        val sagitta = radius * (1f - cos(Math.toRadians(halfSpanDeg.toDouble())).toFloat())
        val baseArcY = bottomFloor - 38f * scale - sagitta
        val cx = safeRect.centerX()
        val cy = baseArcY + radius
        val thick = max(8f, 22f * scale)
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = thick
        strokePaint.color = 0x661E242E
        canvas.drawArc(arcRect, -90f - halfSpanDeg, halfSpanDeg * 2f, false, strokePaint)

        // Graduation ticks if Lane Guard is active
        val showLg = snapshot.showsLaneGuard
        if (showLg) {
            strokePaint.color = 0x99FFFFFF.toInt()
            strokePaint.strokeWidth = max(1.5f, thick * 0.14f)
            for (frac in floatArrayOf(-0.5f, 0.5f)) {
                drawArcTick(canvas, cx, cy, radius, -90f + halfSpanDeg * frac, thick * 0.65f)
            }
        }

        // Steering torque fill arc
        val tVal = snapshot.torqueBarValue.toFloat().coerceIn(-1f, 1f)
        if (abs(tVal) > 0.02f) {
            val sweep = tVal * halfSpanDeg
            val torqueColor = when {
                snapshot.lateralSaturated -> 0xFFFFB020.toInt()
                snapshot.effectiveSteeringMode == LateralSteeringMode.ANGLE -> 0xFF3ADB6D.toInt()
                snapshot.effectiveSteeringMode == LateralSteeringMode.TORQUE -> COLOR_TORQUE_BLUE
                snapshot.isMadsLatOnly || snapshot.isStockAccLong -> COLOR_LAT_CYAN
                else -> COLOR_ENGAGED
            }
            strokePaint.color = torqueColor
            strokePaint.strokeWidth = thick
            canvas.drawArc(arcRect, -90f, sweep, false, strokePaint)
        }

        // Lane guard band & end marks
        if (showLg) {
            val push = snapshot.laneGuardPush.toFloat()
            val edgeSource = snapshot.laneGuard.source == "roadEdge"
            val lgColor = if (edgeSource) 0xFFFF5A4B.toInt() else 0xFFFFB020.toInt()
            if (abs(push) >= 0.02f) {
                strokePaint.color = 0x8C000000.toInt()
                strokePaint.strokeWidth = thick * 0.58f
                canvas.drawArc(arcRect, -90f, halfSpanDeg * push, false, strokePaint)

                strokePaint.color = lgColor
                strokePaint.strokeWidth = thick * 0.42f
                canvas.drawArc(arcRect, -90f, halfSpanDeg * push, false, strokePaint)
            }

            // Center white detent
            strokePaint.color = Color.WHITE
            strokePaint.strokeWidth = max(2f, thick * 0.16f)
            drawArcTick(canvas, cx, cy, radius, -90f, thick * 1.75f)

            // Left & right guard boundary marks
            val beyondDeg = Math.toDegrees(((thick * 0.95f) / radius).toDouble()).toFloat()
            val leftActive = push > 0.02f
            val rightActive = push < -0.02f
            val paused = snapshot.laneGuard.pausedReason != "none"
            drawLaneGuardMark(
                canvas, cx, cy, radius, -90f - halfSpanDeg - beyondDeg, thick,
                active = leftActive, paused = paused,
                armed = snapshot.laneGuard.leftLineGuarded || snapshot.laneGuard.leftEdgeGuarded,
                color = lgColor,
            )
            drawLaneGuardMark(
                canvas, cx, cy, radius, -90f + halfSpanDeg + beyondDeg, thick,
                active = rightActive, paused = paused,
                armed = snapshot.laneGuard.rightLineGuarded || snapshot.laneGuard.rightEdgeGuarded,
                color = lgColor,
            )
        } else {
            // Standard center detent
            strokePaint.color = 0xCCFFFFFF.toInt()
            strokePaint.strokeWidth = max(2f, thick * 0.15f)
            drawArcTick(canvas, cx, cy, radius, -90f, thick * 1.25f)
        }
        strokePaint.strokeCap = Paint.Cap.BUTT
    }

    private fun drawArcTick(canvas: Canvas, cx: Float, cy: Float, radius: Float, angleDeg: Float, length: Float) {
        val rad = Math.toRadians(angleDeg.toDouble())
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        val r0 = radius - length * 0.5f
        val r1 = radius + length * 0.5f
        canvas.drawLine(cx + r0 * cosA, cy + r0 * sinA, cx + r1 * cosA, cy + r1 * sinA, strokePaint)
    }

    private fun drawLaneGuardMark(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        angleDeg: Float,
        thick: Float,
        active: Boolean,
        paused: Boolean,
        armed: Boolean,
        color: Int,
    ) {
        val len = thick * 1.55f
        if (paused && !active) {
            fillPaint.shader = null
            fillPaint.color = 0x4DFFFFFF
            val rad = Math.toRadians(angleDeg.toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            for (f in floatArrayOf(-0.45f, 0f, 0.45f)) {
                val r = radius + len * f
                canvas.drawCircle(cx + r * cosA, cy + r * sinA, thick * 0.18f, fillPaint)
            }
            return
        }
        if (active) {
            strokePaint.color = Color.argb(90, Color.red(color), Color.green(color), Color.blue(color))
            strokePaint.strokeWidth = thick * 0.72f
            drawArcTick(canvas, cx, cy, radius, angleDeg, len)
            strokePaint.color = color
            strokePaint.strokeWidth = thick * 0.38f
            drawArcTick(canvas, cx, cy, radius, angleDeg, len)
        } else {
            strokePaint.color = if (armed) 0x77FFFFFF else 0x26FFFFFF
            strokePaint.strokeWidth = thick * 0.34f
            drawArcTick(canvas, cx, cy, radius, angleDeg, len)
        }
    }

    private fun drawDetailedSteeringPills(
        canvas: Canvas,
        safeRect: RectF,
        bottomY: Float,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val left = safeRect.left + (if (isCompactTile) 28f else 48f) * scale
        val pillW = (if (isCompactTile) 180f else 224f) * scale
        val pillH = 44f * scale
        val gap = 10f * scale

        val (modeLabel, modeColor) = when (snapshot.effectiveSteeringMode) {
            LateralSteeringMode.ANGLE -> "ANGLE" to 0xFF3ADB6D.toInt()
            LateralSteeringMode.TORQUE -> "TORQUE" to COLOR_TORQUE_BLUE
            null -> "OFF" to 0xFF8A949E.toInt()
        }
        val targetStr = if (snapshot.latActive) formatAngle(snapshot.targetSteeringAngleDeg) else "–"
        val actualStr = formatAngle(snapshot.steeringAngleDeg)

        val rows = listOf(
            Triple("STEER", modeLabel, modeColor),
            Triple("TARGET", targetStr, Color.WHITE),
            Triple("ACTUAL", actualStr, Color.WHITE),
        )
        var y = bottomY - rows.size * pillH - (rows.size - 1) * gap
        for ((k, v, c) in rows) {
            drawKvPill(canvas, left, y, pillW, pillH, scale, k, v, c)
            y += pillH + gap
        }
    }

    private fun drawDetailedLeadPills(
        canvas: Canvas,
        insetRect: RectF,
        bottomY: Float,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val pillW = (if (isCompactTile) 180f else 224f) * scale
        val pillH = 44f * scale
        val gap = 10f * scale
        val left = insetRect.right - (if (isCompactTile) 26f else 42f) * scale - pillW

        val lead = if (snapshot.isEngaged) snapshot.leadOne?.takeIf { it.status } else null
        val rows = if (lead == null) {
            val dim = 0xFF8A949E.toInt()
            listOf(
                Triple("GAP", "– –", dim),
                Triple("REL", "– –", dim),
                Triple("LEAD", "– –", dim),
            )
        } else {
            val gapSec = snapshot.leadTimeGapSec
            val gapColor = when {
                gapSec != null && gapSec < 0.8 -> 0xFFFF5A5A.toInt()
                gapSec != null && gapSec < 1.4 -> 0xFFFF9A3C.toInt()
                else -> 0xFF3ADB6D.toInt()
            }
            val gapStr = if (gapSec != null) "${String.format(Locale.US, "%.1f", gapSec)} s" else "–"
            val unitStr = if (snapshot.isMetric) "km/h" else "mph"
            val relSpeed = (lead.vRel * snapshot.speedConv).roundToInt()
            val relStr = "${if (relSpeed > 0) "+" else ""}$relSpeed $unitStr"
            val leadSpeed = max(0.0, (snapshot.vEgo + lead.vRel) * snapshot.speedConv).roundToInt()
            val list = ArrayList<Triple<String, String, Int>>(4)
            val ttc = if (snapshot.hudSections.showClosingTtc) snapshot.leadTtcSec else null
            if (ttc != null) {
                val ttcColor = when {
                    ttc <= 2.5 -> 0xFFFF5A5A.toInt()
                    ttc <= 4.5 -> 0xFFFF9A3C.toInt()
                    else -> COLOR_LAT_CYAN
                }
                list.add(Triple("TTC", "${String.format(Locale.US, "%.1f", ttc)} s", ttcColor))
            }
            list.add(Triple("GAP", gapStr, gapColor))
            list.add(Triple("REL", relStr, Color.WHITE))
            list.add(Triple("LEAD", "$leadSpeed $unitStr", Color.WHITE))
            list
        }
        var y = bottomY - rows.size * pillH - (rows.size - 1) * gap
        for ((k, v, c) in rows) {
            drawKvPill(canvas, left, y, pillW, pillH, scale, k, v, c)
            y += pillH + gap
        }
    }

    private fun drawKvPill(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        scale: Float,
        key: String,
        value: String,
        valueColor: Int,
    ) {
        val rect = RectF(left, top, left + width, top + height)
        fillPaint.shader = null
        fillPaint.color = 0xBD101318.toInt()
        canvas.drawRoundRect(rect, 14f * scale, 14f * scale, fillPaint)

        textPaint.typeface = typefaceBold
        textPaint.textSize = max(9f, 21f * scale)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = 0xFF9BA6B8.toInt()
        canvas.drawText(key, rect.left + 16f * scale, rect.centerY() + textPaint.textSize * 0.35f, textPaint)

        textPaint.textSize = max(10f, 26f * scale)
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.color = valueColor
        canvas.drawText(value, rect.right - 16f * scale, rect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawBottomStatusBar(
        canvas: Canvas,
        insetRect: RectF,
        scale: Float,
        isCompactTile: Boolean,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val barH = 60f * scale
        val barTop = insetRect.bottom - barH
        fillPaint.shader = null
        fillPaint.color = 0xE60B0D12.toInt()
        canvas.drawRect(insetRect.left, barTop, insetRect.right, insetRect.bottom, fillPaint)

        strokePaint.color = 0x22FFFFFF
        strokePaint.strokeWidth = max(1f, 1.5f * scale)
        canvas.drawLine(insetRect.left, barTop, insetRect.right, barTop, strokePaint)

        val cells = ArrayList<Triple<String, String, Int>>(9)
        if (snapshot.clockMode != ClockMode.OFF) {
            val nowMs = timeProvider()
            val minute = nowMs / 60_000L
            if (minute != cachedClockMinute || snapshot.clockMode != cachedClockMode) {
                val fmt = if (snapshot.clockMode == ClockMode.HOUR_24) clockFmt24 else clockFmt12
                clockDate.time = nowMs
                cachedClockStr = fmt.format(clockDate)
                cachedClockMinute = minute
                cachedClockMode = snapshot.clockMode
            }
            cells.add(Triple("", cachedClockStr, Color.WHITE))
        }
        val cpuTemp = if (snapshot.cpuTempC > 0.0) "${snapshot.cpuTempC.roundToInt()}°C" else "–"
        val memStr = if (snapshot.deviceSeen && snapshot.memoryUsagePercent > 0) "${snapshot.memoryUsagePercent}%" else "–"
        val diskUsed = if (snapshot.deviceSeen) "${(100.0 - snapshot.freeSpacePercent).roundToInt()}%" else "–"
        val pwrStr = if (snapshot.deviceSeen && snapshot.powerDrawW > 0.0) {
            "${String.format(Locale.US, "%.1f", snapshot.powerDrawW)}W"
        } else {
            "–"
        }
        val calStr = if (snapshot.calStatus == "calibrated") "100%" else "${snapshot.calPerc}%"
        val calColor = if (snapshot.calStatus == "calibrated") 0xFF3ADB6D.toInt() else 0xFFFF9A3C.toInt()
        val gearStr = formatGear(snapshot.gearShifter)

        cells.add(Triple("CPU", cpuTemp, Color.WHITE))
        if (!isCompactTile) {
            cells.add(Triple("MEM", memStr, Color.WHITE))
            cells.add(Triple("DISK", diskUsed, Color.WHITE))
            cells.add(Triple("PWR", pwrStr, Color.WHITE))
            if (snapshot.sunnypilotDetected && snapshot.spModel.activeName.isNotEmpty()) {
                val shortMdl = snapshot.spModel.activeName.let { if (it.length > 10) it.take(9) + "…" else it }
                cells.add(Triple("MDL", shortMdl, COLOR_LAT_CYAN))
            }
        }
        if (snapshot.liveTrip.active || snapshot.isAnyAssisted) {
            val cmftColor = when {
                snapshot.comfortScore >= 85 -> 0xFF3ADB6D.toInt()
                snapshot.comfortScore >= 70 -> COLOR_LAT_CYAN
                snapshot.comfortScore >= 50 -> 0xFFFF9A3C.toInt()
                else -> 0xFFFF5252.toInt()
            }
            cells.add(Triple("CMFT", "${snapshot.comfortScore}", cmftColor))
        }
        cells.add(Triple("WI-FI", "__WIFI__", Color.WHITE))
        cells.add(Triple("CAL", calStr, calColor))
        cells.add(Triple("GEAR", gearStr, Color.WHITE))

        val densityScale = if (cells.size > 8) (8.5f / cells.size.toFloat()).coerceIn(0.74f, 1f) else 1f
        val cellW = insetRect.width() / cells.size.toFloat()
        val cy = barTop + barH * 0.5f
        for ((idx, cell) in cells.withIndex()) {
            val cx = insetRect.left + cellW * (idx + 0.5f)
            if (idx > 0) {
                strokePaint.color = 0x22FFFFFF
                canvas.drawLine(insetRect.left + cellW * idx, barTop + 14f * scale, insetRect.left + cellW * idx, insetRect.bottom - 14f * scale, strokePaint)
            }
            if (cell.second == "__WIFI__") {
                drawWifiBars(canvas, cx, cy, scale * densityScale, snapshot.networkStrengthBars)
            } else if (cell.first.isEmpty()) {
                textPaint.typeface = typefaceBold
                textPaint.textSize = max(9f, 25f * scale * densityScale)
                textPaint.color = cell.third
                textPaint.textAlign = Paint.Align.CENTER
                canvas.drawText(cell.second, cx, cy + textPaint.textSize * 0.35f, textPaint)
            } else {
                val label = "${cell.first} "
                textPaint.textSize = max(7.5f, 18f * scale * densityScale)
                textPaint.typeface = typefaceBold
                val lw = textPaint.measureText(label)
                textPaint.textSize = max(9.5f, 22f * scale * densityScale)
                val vw = textPaint.measureText(cell.second)
                val startX = cx - (lw + vw) * 0.5f

                textPaint.textAlign = Paint.Align.LEFT
                textPaint.textSize = max(7.5f, 18f * scale * densityScale)
                textPaint.color = 0xFF8C8C8C.toInt()
                canvas.drawText(label, startX, cy + textPaint.textSize * 0.35f, textPaint)

                textPaint.textSize = max(9.5f, 22f * scale * densityScale)
                textPaint.color = cell.third
                canvas.drawText(cell.second, startX + lw, cy + textPaint.textSize * 0.35f, textPaint)
                textPaint.textAlign = Paint.Align.CENTER
            }
        }
    }

    private fun drawWifiBars(canvas: Canvas, cx: Float, cy: Float, scale: Float, activeBars: Int) {
        val barW = 7f * scale
        val gap = 3f * scale
        val totalW = 4 * barW + 3 * gap
        val startX = cx - totalW * 0.5f
        val bottomY = cy + 12f * scale
        fillPaint.shader = null
        for (i in 0 until 4) {
            val h = (7f + i * 5f) * scale
            fillPaint.color = if (i < activeBars) 0xFF3ADB6D.toInt() else 0x44FFFFFF
            val bx = startX + i * (barW + gap)
            canvas.drawRoundRect(RectF(bx, bottomY - h, bx + barW, bottomY), 2f * scale, 2f * scale, fillPaint)
        }
    }

    private fun drawConnectingOverlay(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        fillPaint.color = 0xCC06090F.toInt()
        canvas.drawRect(safeRect, fillPaint)

        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = typefaceNormal
        textPaint.color = 0xDDFFFFFF.toInt()
        textPaint.textSize = max(20f, 56f * scale)
        val title = when (snapshot.phase) {
            ConnectionPhase.DISCOVERING -> "Searching for comma on Wi-Fi…"
            ConnectionPhase.CONNECTING -> "Connecting to ${snapshot.activeHost ?: "comma"}:${snapshot.activePort}…"
            else -> "Waiting for openpilot stream…"
        }
        val titleY = safeRect.centerY() - 96f * scale
        canvas.drawText(title, safeRect.centerX(), titleY, textPaint)

        var y = titleY + 46f * scale
        if (snapshot.topologySummary.isNotEmpty()) {
            val isWarn = snapshot.topologySummary.contains("P2P only", ignoreCase = true) ||
                snapshot.topologySummary.contains("No local Wi-Fi", ignoreCase = true)
            textPaint.typeface = typefaceBold
            textPaint.color = if (isWarn) 0xFFFFCA28.toInt() else 0xFF80D8A6.toInt()
            textPaint.textSize = max(11f, 25f * scale)
            canvas.drawText(snapshot.topologySummary, safeRect.centerX(), y, textPaint)
            y += 40f * scale
        }

        val logs = snapshot.connectionLog.takeLast(6)
        textPaint.typeface = typefaceMonoNormal
        textPaint.color = 0x88FFFFFF.toInt()
        textPaint.textSize = max(11f, 26f * scale)
        for (line in logs) {
            canvas.drawText(line, safeRect.centerX(), y, textPaint)
            y += 34f * scale
        }
    }

    private fun drawPolygon(canvas: Canvas, points: List<PointF>, color: Int) {
        if (points.size < 3) return
        buildPath(points)
        fillPaint.shader = null
        fillPaint.color = color
        canvas.drawPath(pathObj, fillPaint)
    }

    private fun drawGradientPolygon(
        canvas: Canvas,
        points: List<PointF>,
        colors: IntArray,
        stops: FloatArray,
    ) {
        if (points.size < 3) return
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in points) {
            if (p.y < minY) minY = p.y
            if (p.y > maxY) maxY = p.y
        }
        if (maxY <= minY) {
            drawPolygon(canvas, points, colors[0])
            return
        }
        buildPath(points)
        fillPaint.shader = LinearGradient(0f, maxY, 0f, minY, colors, stops, Shader.TileMode.CLAMP)
        canvas.drawPath(pathObj, fillPaint)
        fillPaint.shader = null
    }

    private fun buildPath(points: List<PointF>) {
        pathObj.reset()
        pathObj.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) {
            pathObj.lineTo(points[i].x, points[i].y)
        }
        pathObj.close()
    }

    private fun ellipsizeText(text: String, maxWidth: Float): String {
        if (text.isEmpty() || textPaint.measureText(text) <= maxWidth) return text
        val ellipsisW = textPaint.measureText("…")
        val avail = (maxWidth - ellipsisW).coerceAtLeast(0f)
        val count = textPaint.breakText(text, true, avail, null).coerceIn(1, text.length)
        return "${text.substring(0, count)}…"
    }

    private fun formatAngle(deg: Double): String {
        val s = String.format(Locale.US, "%.1f", deg)
        return "${if (s == "-0.0") "0.0" else s}°"
    }

    private fun formatGear(gear: String): String = when (gear.lowercase()) {
        "park" -> "P"
        "reverse" -> "R"
        "neutral" -> "N"
        "drive", "sport", "low" -> "D"
        else -> "–"
    }

    private fun formatDistanceShort(meters: Double, isMetric: Boolean): String {
        if (isMetric) {
            return if (meters >= 1000.0) {
                "${String.format(Locale.US, "%.1f", meters / 1000.0)} km"
            } else {
                "${((meters / 50.0).roundToInt() * 50).coerceAtLeast(50)} m"
            }
        }
        val miles = meters / 1609.344
        return if (miles >= 0.1) {
            "${String.format(Locale.US, "%.1f", miles)} mi"
        } else {
            val ft = ((meters * 3.28084 / 50.0).roundToInt() * 50).coerceAtLeast(50)
            "$ft ft"
        }
    }

    private fun lerpFloat(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun lerpColor(c1: Int, c2: Int, t: Float): Int {
        val clamped = t.coerceIn(0f, 1f)
        val a = (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * clamped).roundToInt()
        val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * clamped).roundToInt()
        val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * clamped).roundToInt()
        val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * clamped).roundToInt()
        return Color.argb(a, r, g, b)
    }

    companion object {
        private const val COLOR_ENGAGED = 0xFF80D8A6.toInt()
        private const val COLOR_LAT_CYAN = 0xFF00E5FF.toInt()
        private const val COLOR_LONG_PURPLE = 0xFF961CA8.toInt()
        private const val COLOR_TORQUE_BLUE = 0xFF4D9DFF.toInt()
        private const val COLOR_DISENGAGED = 0xFF919B95.toInt()
        private const val LEAD_GLOW_COLOR = 0xFFDACA25.toInt()
        private const val LEAD_BORDER_COLOR = 0x88FFFFFF.toInt()

        private val STOCK_THROTTLE_COLORS = intArrayOf(
            Color.argb(115, 13, 248, 122),
            Color.argb(95, 114, 255, 92),
            Color.argb(0, 114, 255, 92),
        )
        private val CYAN_THROTTLE_COLORS = intArrayOf(
            Color.argb(120, 0, 229, 255),
            Color.argb(95, 41, 121, 255),
            Color.argb(0, 41, 121, 255),
        )
        private val NO_THROTTLE_COLORS = intArrayOf(
            Color.argb(102, 242, 242, 242),
            Color.argb(89, 242, 242, 242),
            Color.argb(0, 242, 242, 242),
        )
    }
}
