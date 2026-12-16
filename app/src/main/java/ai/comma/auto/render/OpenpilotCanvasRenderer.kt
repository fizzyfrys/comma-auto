package ai.comma.auto.render

import ai.comma.auto.math.CameraProjector
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DrivingPersonality
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.EngagementStatus
import ai.comma.auto.model.LeadVehicleData
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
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
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Android Canvas renderer shared by the Android Auto head unit Surface
 * and the companion phone live preview. Optimized for landscape automotive
 * displays (e.g. 800x480 / 1280x720 Android Auto head units) with glanceable typography.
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

    /** Clock used for blinker animation and automatic night dimming; overridable for tests. */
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
    ) {
        if (width <= 0 || height <= 0) return

        val safeRect = computeSafeRect(width, height, visibleArea)
        val insetRect = computeSafeRect(width, height, stableArea ?: visibleArea)
        val scale = (safeRect.height() / 1080f).coerceIn(0.32f, 2.5f)

        // 1. Background road video or synthetic demo twilight highway
        canvas.drawColor(Color.BLACK)
        if (videoBitmap != null && !videoBitmap.isRecycled) {
            drawCoverBitmap(canvas, videoBitmap, width.toFloat(), height.toFloat())
        } else if (snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            drawDemoBackdrop(canvas, width.toFloat(), height.toFloat())
        }

        if (isNightDimActive(snapshot.nightMode, systemNightMode)) {
            fillPaint.shader = null
            fillPaint.color = 0x66000000
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
        }

        // 2. 3D projected road overlays (lanes, road edges, path, lead chevrons).
        // The driver camera has no road geometry, so overlays are skipped there.
        val isDriverCam = snapshot.streamType == CameraStreamType.DRIVER
        if (!isDriverCam && snapshot.pathX.isNotEmpty() && snapshot.rpyCalib.isNotEmpty()) {
            drawModelOverlays(canvas, width.toFloat(), height.toFloat(), scale, snapshot)
        }

        // 2b. Edge glows for blind spots
        drawBlindspotGlow(canvas, safeRect, scale, snapshot)

        // 3. Engagement border inside safe area
        drawEngagementBorder(canvas, safeRect, scale, snapshot)

        // 4. Header gradient, MAX cruise card, centered current speed, wheel & telemetry pills
        drawHeaderHud(canvas, safeRect, scale, snapshot, showTelemetryBadges)

        // 4b. Glanceable status widgets (blinkers, stop / lane-change pill, DM, personality, accel)
        drawStatusWidgets(canvas, safeRect, insetRect, scale, snapshot, isDriverCam)

        // 5. Alert overlays (small, mid, full)
        if (snapshot.effectiveAlertSize != OpenpilotUiState.ALERT_SIZE_NONE &&
            snapshot.effectiveAlertText1.isNotEmpty()
        ) {
            drawAlertBanner(canvas, safeRect, insetRect, scale, snapshot)
        }

        // 6. Connecting / Discovering overlay
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) {
            drawConnectingOverlay(canvas, safeRect, scale, snapshot)
        }
    }

    private fun isNightDimActive(mode: NightMode, systemNightMode: Boolean?): Boolean = when (mode) {
        NightMode.OFF -> false
        NightMode.ALWAYS -> true
        NightMode.AUTO -> systemNightMode ?: run {
            val cal = Calendar.getInstance().apply { timeInMillis = timeProvider() }
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            hour >= 19 || hour < 6
        }
    }

    private fun computeSafeRect(width: Int, height: Int, visibleArea: Rect?): RectF {
        if (visibleArea == null || visibleArea.isEmpty) {
            return RectF(0f, 0f, width.toFloat(), height.toFloat())
        }
        val left = visibleArea.left.coerceIn(0, width - 1).toFloat()
        val top = visibleArea.top.coerceIn(0, height - 1).toFloat()
        val right = visibleArea.right.coerceIn(left.toInt() + 1, width).toFloat()
        val bottom = visibleArea.bottom.coerceIn(top.toInt() + 1, height).toFloat()
        return RectF(left, top, right, bottom)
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

    private fun drawDemoBackdrop(canvas: Canvas, w: Float, h: Float) {
        val horizonY = h * 0.44f
        fillPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            horizonY,
            intArrayOf(0xFF0A1424.toInt(), 0xFF182A44.toInt(), 0xFF283E59.toInt()),
            floatArrayOf(0f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, horizonY, fillPaint)

        fillPaint.shader = LinearGradient(
            0f,
            horizonY,
            0f,
            h,
            intArrayOf(0xFF1E222A.toInt(), 0xFF13161C.toInt(), 0xFF0B0D11.toInt()),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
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
    ) {
        val transform = CameraProjector.calcFrameMatrix(screenW, screenH, snapshot)
        if (CameraProjector.isZeroTransform(transform)) return

        val contentRect = RectF(0f, 0f, screenW, screenH)
        val clipRegion = RectF(contentRect).apply {
            inset(-CameraProjector.CLIP_MARGIN, -CameraProjector.CLIP_MARGIN)
        }
        val pathOffsetZ = if (snapshot.calibHeight.isNotEmpty()) {
            snapshot.calibHeight[0]
        } else {
            CameraProjector.HEIGHT_INIT
        }

        val pathX = snapshot.pathX
        var maxDist = pathX.last().coerceIn(CameraProjector.MIN_DRAW_DISTANCE, CameraProjector.MAX_DRAW_DISTANCE)
        val maxIdx = CameraProjector.getPathLengthIdx(snapshot.laneLineX[0], maxDist)

        // Lane lines (4x)
        for (i in 0 until 4) {
            val prob = snapshot.laneLineProbs.getOrElse(i) { 0.0 }
            val poly = CameraProjector.mapLineToPolygon(
                transform = transform,
                clipRegion = clipRegion,
                xList = snapshot.laneLineX[i],
                yList = snapshot.laneLineY[i],
                zList = snapshot.laneLineZ[i],
                yOff = 0.045 * prob.coerceIn(0.0, 1.0),
                zOff = 0.0,
                maxIdx = maxIdx,
                maxDistance = maxDist,
            )
            if (poly.size >= 3) {
                val alpha = (prob.coerceIn(0.0, 0.75) * 255.0).roundToInt()
                drawPolygon(canvas, poly, Color.argb(alpha, 255, 255, 255))
            }
        }

        // Road edges (2x)
        for (i in 0 until 2) {
            val poly = CameraProjector.mapLineToPolygon(
                transform = transform,
                clipRegion = clipRegion,
                xList = snapshot.roadEdgeX[i],
                yList = snapshot.roadEdgeY[i],
                zList = snapshot.roadEdgeZ[i],
                yOff = 0.045,
                zOff = 0.0,
                maxIdx = maxIdx,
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

        // Lead vehicle triangles + distance label
        val gapLabel = if (snapshot.hudLayout == HudLayout.FULL) snapshot.leadTimeGapSec else null
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadOne, gapLabel)
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadTwo, null)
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
        val colors = ArrayList<Int>(maxLen)
        val stops = ArrayList<Float>(maxLen)
        val hsl = FloatArray(3)

        for (i in 0 until maxLen) {
            val trackY = poly[i].y
            if (trackY < contentRect.top || trackY > contentRect.bottom) continue
            val linGradPoint = (1f - (trackY - contentRect.top) / contentRect.height()).coerceIn(0f, 1f)
            val hue = (60.0 + accelX[i] * 35.0).coerceIn(0.0, 120.0).toFloat()
            val sat = (abs(accelX[i]) * 1.5).coerceIn(0.0, 1.0).toFloat()
            val light = lerpFloat(0.95f, 0.62f, sat)
            val alpha = lerpFloat(0.45f, 0.0f, ((linGradPoint - 0.375f) / 0.375f).coerceIn(0f, 1f))

            // Convert HSL to ARGB via Color.HSVToColor approximation
            val v = light + sat * min(light, 1f - light)
            val sv = if (v == 0f) 0f else 2f * (1f - light / v)
            hsl[0] = hue
            hsl[1] = sv.coerceIn(0f, 1f)
            hsl[2] = v.coerceIn(0f, 1f)
            colors.add(Color.HSVToColor((alpha * 255f).roundToInt().coerceIn(0, 255), hsl))
            stops.add(linGradPoint)
        }

        if (colors.size >= 2) {
            // Ensure monotonic stops for LinearGradient
            val pairs = colors.indices.map { stops[it] to colors[it] }.sortedBy { it.first }
            val sortedStops = FloatArray(pairs.size) { pairs[it].first }
            val sortedColors = IntArray(pairs.size) { pairs[it].second }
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
    ) {
        if (lead == null || !lead.status) return
        val idx = CameraProjector.getPathLengthIdx(pathX, lead.dRel)
        val z = if (idx < pathZ.size) pathZ[idx] else 0.0
        val pt = CameraProjector.mapToScreen(transform, clipRegion, lead.dRel, -lead.yRel, z + pathOffsetZ) ?: return
        val proj = CameraProjector.buildLeadVehicle(lead.dRel, lead.vRel, pt, contentRect.height())

        drawPolygon(canvas, proj.glow, LEAD_GLOW_COLOR)
        val chevronColor = Color.argb(proj.fillAlpha, 201, 34, 49)
        drawPolygon(canvas, proj.chevron, chevronColor)

        strokePaint.color = LEAD_BORDER_COLOR
        strokePaint.strokeWidth = max(2f, 3.5f * scale)
        buildPath(proj.chevron)
        canvas.drawPath(pathObj, strokePaint)

        // Subtle glanceable distance + time-gap pill below chevron
        textPaint.color = Color.WHITE
        textPaint.textSize = max(14f, 34f * scale)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val distLabel = if (timeGapSec != null) {
            "${lead.dRel.roundToInt()}m \u00B7 ${String.format(Locale.US, "%.1f", timeGapSec)}s"
        } else {
            "${lead.dRel.roundToInt()}m"
        }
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
            snapshot.isMadsLatOnly || snapshot.isStockAccLong -> COLOR_LAT_CYAN
            snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
            snapshot.status == EngagementStatus.OVERRIDE -> 0xFFDA6F25.toInt()
            else -> 0x44000000
        }
        val strokeW = max(6f, 24f * scale)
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

    private fun drawHeaderHud(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
        showTelemetryBadges: Boolean,
    ) {
        val headerHeight = 300f * scale
        fillPaint.shader = LinearGradient(
            0f,
            safeRect.top,
            0f,
            safeRect.top + headerHeight,
            0x80000000.toInt(),
            0x00000000,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(safeRect.left, safeRect.top, safeRect.right, safeRect.top + headerHeight, fillPaint)
        fillPaint.shader = null

        // MAX / Set Speed Card + openpilot 1.0 Autospeed planned speed pill on top-left
        if (snapshot.isCruiseAvailable) {
            val boxW = (if (snapshot.isMetric) 200f else 178f) * scale
            val boxH = 204f * scale
            val boxLeft = safeRect.left + 48f * scale
            val boxTop = safeRect.top + 42f * scale
            val boxRect = RectF(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH)
            val corner = 34f * scale

            fillPaint.color = 0xB3000000.toInt()
            canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

            strokePaint.color = if (snapshot.legacyExperimental) 0xCCDA6F25.toInt() else 0x55FFFFFF
            strokePaint.strokeWidth = max(2f, 6f * scale)
            canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

            val labelColor = when {
                !snapshot.isCruiseSet -> 0xFFA6A6A6.toInt()
                snapshot.legacyExperimental -> 0xFFFF9E40.toInt()
                snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
                snapshot.status == EngagementStatus.OVERRIDE -> 0xFFDA6F25.toInt()
                else -> COLOR_DISENGAGED
            }
            val topLabel = when {
                snapshot.hasActiveReducedTarget -> "TGT"
                snapshot.legacyExperimental -> "EXP"
                else -> "MAX"
            }

            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textPaint.color = labelColor
            textPaint.textSize = max(14f, 40f * scale)
            canvas.drawText(topLabel, boxRect.centerX(), boxRect.top + boxH * 0.34f, textPaint)

            textPaint.color = if (snapshot.isCruiseSet) Color.WHITE else 0xFF727272.toInt()
            textPaint.textSize = max(22f, 88f * scale)
            val setText = if (snapshot.isCruiseSet) "${snapshot.setSpeed.roundToInt()}" else "–"
            canvas.drawText(setText, boxRect.centerX(), boxRect.top + boxH * 0.78f, textPaint)

            snapshot.autospeedTargetDisplay?.let { targetVal ->
                val autoText = "AUTO $targetVal"
                val pillTop = boxRect.bottom + 12f * scale
                val pillH = 50f * scale
                val pillAccent = if (!snapshot.allowThrottle) 0xFFFF9E40.toInt() else COLOR_LAT_CYAN
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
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
            }
        }

        // Centered current speed + unit
        val speedText = "${snapshot.displaySpeed.roundToInt()}"
        val unitText = if (snapshot.isMetric) "km/h" else "mph"
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.color = Color.WHITE
        textPaint.textSize = max(36f, 172f * scale)
        canvas.drawText(speedText, safeRect.centerX(), safeRect.top + 178f * scale, textPaint)

        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textPaint.color = 0xCCFFFFFF.toInt()
        textPaint.textSize = max(14f, 58f * scale)
        canvas.drawText(unitText, safeRect.centerX(), safeRect.top + 242f * scale, textPaint)

        // Top-right steering wheel + telemetry & status pills
        if (snapshot.isConnected || snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            if (showTelemetryBadges && snapshot.hudLayout == HudLayout.FULL) {
                drawTelemetryPills(canvas, safeRect, scale, snapshot)
            } else {
                val r = 34f * scale
                drawSteeringWheel(
                    canvas = canvas,
                    cx = safeRect.right - 42f * scale - r,
                    cy = safeRect.top + 40f * scale + r,
                    radius = r,
                    scale = scale,
                    angleDeg = snapshot.steeringAngleDeg.toFloat(),
                    color = steeringWheelColor(snapshot),
                )
            }
        }
    }

    private fun steeringWheelColor(snapshot: OpenpilotUiSnapshot): Int = when {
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

        // Horizontal crossbar & lower vertical spoke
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
    ) {
        val (statusLabel, statusAccent) = when {
            snapshot.phase == ConnectionPhase.DEMO_SIMULATION -> "DEMO" to COLOR_LAT_CYAN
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
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val statusW = textPaint.measureText(statusLabel) + padH * 2f
        val statusRect = RectF(right - statusW, top, right, top + pillH)

        // Live-rotating steering wheel directly to the left of status pill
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

        // Second line detail pill with camera, FPS, comma device name, and thermal status tint
        val camLabel = snapshot.streamType.label
        val fpsStr = if (snapshot.videoFps > 0) "${snapshot.videoFps} FPS" else "${snapshot.telemetryFps} Hz"
        val devicePart = snapshot.friendlyDeviceName.takeIf { it.isNotEmpty() }?.let { " • $it" } ?: ""
        val prefixText = "$camLabel • $fpsStr$devicePart"
        val tempText = if (snapshot.maxTempC > 0.0) " • ${snapshot.maxTempC.roundToInt()}°C" else ""
        val tempColor = when {
            snapshot.maxTempC >= 92.0 || snapshot.thermalStatus == "red" || snapshot.thermalStatus == "danger" ->
                0xFFFF5252.toInt()
            snapshot.maxTempC >= 80.0 || snapshot.thermalStatus == "yellow" ->
                0xFFFFB74D.toInt()
            else -> 0xDDFFFFFF.toInt()
        }

        textPaint.textSize = max(11f, 26f * scale)
        textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        val prefixW = textPaint.measureText(prefixText)
        val tempW = if (tempText.isNotEmpty()) textPaint.measureText(tempText) else 0f
        val detailW = prefixW + tempW + padH * 1.5f
        val detailTop = statusRect.bottom + 14f * scale
        val detailH = 50f * scale
        val detailRect = RectF(right - detailW, detailTop, right, detailTop + detailH)

        fillPaint.color = 0x99000000.toInt()
        canvas.drawRoundRect(detailRect, detailH * 0.45f, detailH * 0.45f, fillPaint)

        val textY = detailRect.centerY() + textPaint.textSize * 0.35f
        val startX = detailRect.centerX() - (prefixW + tempW) * 0.5f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = 0xDDFFFFFF.toInt()
        canvas.drawText(prefixText, startX, textY, textPaint)
        if (tempText.isNotEmpty()) {
            textPaint.color = tempColor
            canvas.drawText(tempText, startX + prefixW, textY, textPaint)
        }
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawAlertBanner(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        scale: Float,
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
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            val fontSize1 = if (alertText1.length > 15) 118f * scale else 156f * scale
            textPaint.textSize = max(24f, fontSize1)
            canvas.drawText(alertText1, safeRect.centerX(), safeRect.centerY() - 24f * scale, textPaint)

            if (alertText2.isNotEmpty()) {
                textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                textPaint.textSize = max(16f, 76f * scale)
                canvas.drawText(alertText2, safeRect.centerX(), safeRect.centerY() + 82f * scale, textPaint)
            }
            return
        }

        val margin = 36f * scale
        val reserveDmLeft = if (snapshot.dmSeen && snapshot.hudLayout == HudLayout.FULL) {
            insetRect.left + (48f + 46f * 2f + 28f) * scale
        } else {
            insetRect.left + margin
        }
        val bannerH = (if (alertSize == OpenpilotUiState.ALERT_SIZE_SMALL) 170f else 230f) * scale
        val rightEdge = max(reserveDmLeft + 240f * scale, insetRect.right - margin)
        val bannerRect = RectF(
            reserveDmLeft,
            insetRect.bottom - margin - bannerH,
            rightEdge,
            insetRect.bottom - margin,
        )
        val radius = 28f * scale

        fillPaint.color = bgColor
        canvas.drawRoundRect(bannerRect, radius, radius, fillPaint)

        val maxTextW = (bannerRect.width() - 40f * scale).coerceAtLeast(100f)
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        if (alertSize == OpenpilotUiState.ALERT_SIZE_SMALL || alertText2.isEmpty()) {
            textPaint.textSize = fitTextSize(alertText1, max(18f, 64f * scale), maxTextW)
            canvas.drawText(alertText1, bannerRect.centerX(), bannerRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        } else {
            textPaint.textSize = fitTextSize(alertText1, max(18f, 72f * scale), maxTextW)
            canvas.drawText(alertText1, bannerRect.centerX(), bannerRect.centerY() - 16f * scale, textPaint)
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textPaint.textSize = fitTextSize(alertText2, max(13f, 48f * scale), maxTextW)
            canvas.drawText(alertText2, bannerRect.centerX(), bannerRect.centerY() + 54f * scale, textPaint)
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
        val w = 150f * scale
        if (snapshot.leftBlindspot) drawEdgeGlow(canvas, safeRect, w, left = true)
        if (snapshot.rightBlindspot) drawEdgeGlow(canvas, safeRect, w, left = false)
    }

    private fun drawEdgeGlow(canvas: Canvas, safeRect: RectF, width: Float, left: Boolean) {
        val x0 = if (left) safeRect.left else safeRect.right
        val x1 = if (left) safeRect.left + width else safeRect.right - width
        fillPaint.shader = LinearGradient(x0, 0f, x1, 0f, 0xCCFFA000.toInt(), 0x00FFA000, Shader.TileMode.CLAMP)
        canvas.drawRect(
            if (left) safeRect.left else safeRect.right - width,
            safeRect.top,
            if (left) safeRect.left + width else safeRect.right,
            safeRect.bottom,
            fillPaint,
        )
        fillPaint.shader = null
    }

    private fun drawStatusWidgets(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
        isDriverCam: Boolean,
    ) {
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) return
        val full = snapshot.hudLayout == HudLayout.FULL

        drawBlinkers(canvas, safeRect, scale, snapshot)

        // Center status pill below speed readout (priority order from safety & motion cues)
        val pill: Pair<String, Int>? = when {
            snapshot.isCalibrating -> "CALIBRATING ${snapshot.calPerc}%" to 0xFFFFA000.toInt()
            snapshot.isLaneChanging -> {
                val msg = when (snapshot.laneChangeDirection) {
                    1 -> if (snapshot.laneChangeState == 1) "\u25C0 PRE-LANE CHANGE" else "\u25C0 LANE CHANGE"
                    else -> if (snapshot.laneChangeState == 1) "PRE-LANE CHANGE \u25B6" else "LANE CHANGE \u25B6"
                }
                msg to 0xFF2EA8FF.toInt()
            }
            snapshot.isStopped -> "STOPPED" to 0xFFE53935.toInt()
            snapshot.isStopping -> "STOPPING" to 0xFFE53935.toInt()
            snapshot.isEngaged && snapshot.gasPressed -> "GAS OVERRIDE" to 0xFFFFA000.toInt()
            snapshot.isEngaged && snapshot.brakePressed -> "BRAKE" to 0xFFFF5252.toInt()
            isDriverCam -> "DRIVER CAMERA" to 0xFF7E8A97.toInt()
            else -> null
        }
        if (pill != null) {
            drawCenterPill(canvas, safeRect.centerX(), safeRect.top + 286f * scale, scale, pill.first, pill.second)
        }

        if (!full) return
        drawDriverMonitor(canvas, safeRect, scale, snapshot)
        if (snapshot.effectiveAlertSize == OpenpilotUiState.ALERT_SIZE_NONE) {
            drawPersonalityChip(canvas, safeRect, scale, snapshot)
        }
        if (snapshot.isEngaged && snapshot.hasOpenpilotLong) {
            drawAccelGauge(canvas, safeRect, insetRect, scale, snapshot)
        }
    }

    private fun drawBlinkers(canvas: Canvas, safeRect: RectF, scale: Float, snapshot: OpenpilotUiSnapshot) {
        if (!snapshot.leftBlinker && !snapshot.rightBlinker) return
        val on = (timeProvider() / 400L) % 2L == 0L
        if (!on) return
        val cy = safeRect.top + 110f * scale
        val off = 330f * scale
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
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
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

    /** Driver-monitoring face icon ringed by awareness level (also visible disengaged for 1.0 sleep alerts). */
    private fun drawDriverMonitor(canvas: Canvas, safeRect: RectF, scale: Float, snapshot: OpenpilotUiSnapshot) {
        if (!snapshot.dmSeen) return
        val r = 46f * scale
        val cx = safeRect.left + 48f * scale + r
        val cy = safeRect.bottom - 52f * scale - r
        val warn = snapshot.dmDistracted || snapshot.dmSleepWarning || snapshot.dmAwareness < 0.5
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
        strokePaint.color = accent
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(arcRect, -90f, (360.0 * snapshot.dmAwareness).toFloat(), false, strokePaint)
        strokePaint.strokeCap = Paint.Cap.BUTT

        // head + shoulders glyph
        fillPaint.color = accent
        canvas.drawCircle(cx, cy - r * 0.18f, r * 0.24f, fillPaint)
        arcRect.set(cx - r * 0.46f, cy + r * 0.12f, cx + r * 0.46f, cy + r * 0.92f)
        canvas.drawArc(arcRect, 180f, 180f, true, fillPaint)
    }

    private fun drawPersonalityChip(canvas: Canvas, safeRect: RectF, scale: Float, snapshot: OpenpilotUiSnapshot) {
        val personality = snapshot.personality ?: return
        val h = 74f * scale
        val left = safeRect.left + (if (snapshot.dmSeen) 48f + 46f * 2f + 22f else 48f) * scale
        val bottom = safeRect.bottom - 52f * scale
        val top = bottom - h
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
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
            canvas.drawRoundRect(RectF(bx, rect.centerY() + 20f * scale - bh, bx + barW, rect.centerY() + 20f * scale), 3f * scale, 3f * scale, fillPaint)
        }
        textPaint.color = 0xFFE8EEF2.toInt()
        canvas.drawText(personality.label, rect.left + barsW + 30f * scale, rect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    /** Slim vertical gauge of longitudinal acceleration: green = throttle, red = braking. */
    private fun drawAccelGauge(
        canvas: Canvas,
        safeRect: RectF,
        insetRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val trackW = 16f * scale
        val x = insetRect.right - 44f * scale - trackW
        val top = safeRect.top + safeRect.height() * 0.30f
        val bottom = safeRect.top + safeRect.height() * 0.62f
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

    private fun drawConnectingOverlay(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        fillPaint.color = 0xCC06090F.toInt()
        canvas.drawRect(safeRect, fillPaint)

        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        textPaint.color = 0xDDFFFFFF.toInt()
        textPaint.textSize = max(20f, 56f * scale)
        val title = when (snapshot.phase) {
            ConnectionPhase.DISCOVERING -> "Searching for comma on Wi-Fi…"
            ConnectionPhase.CONNECTING -> "Connecting to ${snapshot.activeHost ?: "comma"}:${snapshot.activePort}…"
            else -> "Waiting for openpilot stream…"
        }
        val titleY = safeRect.centerY() - 80f * scale
        canvas.drawText(title, safeRect.centerX(), titleY, textPaint)

        val logs = snapshot.connectionLog.takeLast(6)
        textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        textPaint.color = 0x88FFFFFF.toInt()
        textPaint.textSize = max(11f, 26f * scale)
        var y = titleY + 54f * scale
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
