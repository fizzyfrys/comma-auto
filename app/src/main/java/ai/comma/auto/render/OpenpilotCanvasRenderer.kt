package ai.comma.auto.render

import ai.comma.auto.math.CameraProjector
import ai.comma.auto.model.ConnectionPhase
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

    fun render(
        canvas: Canvas,
        width: Int,
        height: Int,
        visibleArea: Rect?,
        snapshot: OpenpilotUiSnapshot,
        videoBitmap: Bitmap?,
        showTelemetryBadges: Boolean = true,
    ) {
        if (width <= 0 || height <= 0) return

        val safeRect = computeSafeRect(width, height, visibleArea)
        val scale = (safeRect.height() / 1080f).coerceIn(0.32f, 2.5f)

        // 1. Background road video or synthetic demo twilight highway
        canvas.drawColor(Color.BLACK)
        if (videoBitmap != null && !videoBitmap.isRecycled) {
            drawCoverBitmap(canvas, videoBitmap, width.toFloat(), height.toFloat())
        } else if (snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            drawDemoBackdrop(canvas, width.toFloat(), height.toFloat())
        }

        // 2. 3D projected road overlays (lanes, road edges, path, lead chevrons)
        if (snapshot.pathX.isNotEmpty() && snapshot.rpyCalib.isNotEmpty()) {
            drawModelOverlays(canvas, width.toFloat(), height.toFloat(), scale, snapshot)
        }

        // 3. Engagement border inside safe area
        drawEngagementBorder(canvas, safeRect, scale, snapshot.status, snapshot.isConnected)

        // 4. Header gradient, MAX cruise card, centered current speed, telemetry pills
        drawHeaderHud(canvas, safeRect, scale, snapshot, showTelemetryBadges)

        // 5. Alert overlays (small, mid, full)
        if (snapshot.alertSize != OpenpilotUiState.ALERT_SIZE_NONE && snapshot.alertText1.isNotEmpty()) {
            drawAlertBanner(canvas, safeRect, scale, snapshot)
        }

        // 6. Connecting / Discovering overlay
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) {
            drawConnectingOverlay(canvas, safeRect, scale, snapshot)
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
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadOne)
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadTwo)
    }

    private fun drawDrivingPath(
        canvas: Canvas,
        contentRect: RectF,
        poly: List<PointF>,
        snapshot: OpenpilotUiSnapshot,
    ) {
        if (snapshot.experimentalMode) {
            drawExperimentalPath(canvas, contentRect, poly, snapshot.accelerationX)
            return
        }

        val blend = snapshot.throttleBlend.coerceIn(0.0, 1.0).toFloat()
        val colors: IntArray
        val stops: FloatArray
        when (snapshot.pathTheme) {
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

        // Subtle glanceable distance pill below chevron
        textPaint.color = Color.WHITE
        textPaint.textSize = max(14f, 34f * scale)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val distLabel = "${lead.dRel.roundToInt()}m"
        val yOffset = (proj.chevron.maxOf { it.y }) + textPaint.textSize * 1.15f
        canvas.drawText(distLabel, pt.x, yOffset, textPaint)
    }

    private fun drawEngagementBorder(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        status: EngagementStatus,
        isConnected: Boolean,
    ) {
        if (!isConnected) return
        val borderColor = when (status) {
            EngagementStatus.ENGAGED -> COLOR_ENGAGED
            EngagementStatus.OVERRIDE -> COLOR_DISENGAGED
            EngagementStatus.DISENGAGED -> 0x44000000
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

        // MAX / Set Speed Card on top-left
        if (snapshot.isCruiseAvailable) {
            val boxW = (if (snapshot.isMetric) 200f else 178f) * scale
            val boxH = 204f * scale
            val boxLeft = safeRect.left + 48f * scale
            val boxTop = safeRect.top + 42f * scale
            val boxRect = RectF(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH)
            val corner = 34f * scale

            fillPaint.color = 0xB3000000.toInt()
            canvas.drawRoundRect(boxRect, corner, corner, fillPaint)

            strokePaint.color = if (snapshot.experimentalMode) 0xCCDA6F25.toInt() else 0x55FFFFFF
            strokePaint.strokeWidth = max(2f, 6f * scale)
            canvas.drawRoundRect(boxRect, corner, corner, strokePaint)

            val labelColor = when {
                !snapshot.isCruiseSet -> 0xFFA6A6A6.toInt()
                snapshot.experimentalMode -> 0xFFFF9E40.toInt()
                snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
                snapshot.status == EngagementStatus.OVERRIDE -> COLOR_DISENGAGED
                else -> COLOR_DISENGAGED
            }
            val topLabel = when {
                snapshot.hasActiveReducedTarget -> "TGT"
                snapshot.experimentalMode -> "EXP"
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

        // Top-right telemetry & status pills
        if (showTelemetryBadges) {
            drawTelemetryPills(canvas, safeRect, scale, snapshot)
        }
    }

    private fun drawTelemetryPills(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val statusLabel = when {
            snapshot.phase == ConnectionPhase.DEMO_SIMULATION -> "DEMO"
            snapshot.status == EngagementStatus.ENGAGED -> "ENGAGED"
            snapshot.status == EngagementStatus.OVERRIDE -> "OVERRIDE"
            else -> "STANDBY"
        }
        val statusAccent = when {
            snapshot.phase == ConnectionPhase.DEMO_SIMULATION -> 0xFF00E5FF.toInt()
            snapshot.status == EngagementStatus.ENGAGED -> COLOR_ENGAGED
            snapshot.status == EngagementStatus.OVERRIDE -> 0xFFDA6F25.toInt()
            else -> 0xFF919B95.toInt()
        }
        val camLabel = snapshot.streamType.label
        val tempStr = if (snapshot.maxTempC > 0.0) " • ${snapshot.maxTempC.roundToInt()}°C" else ""
        val fpsStr = if (snapshot.videoFps > 0) "${snapshot.videoFps} FPS" else "${snapshot.telemetryFps} Hz"
        val detailText = "$camLabel • $fpsStr$tempStr"

        val padH = 24f * scale
        val top = safeRect.top + 40f * scale
        val right = safeRect.right - 42f * scale
        val pillH = 66f * scale

        textPaint.textSize = max(12f, 34f * scale)
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val statusW = textPaint.measureText(statusLabel) + padH * 2f
        val statusRect = RectF(right - statusW, top, right, top + pillH)

        fillPaint.color = 0xB3000000.toInt()
        canvas.drawRoundRect(statusRect, pillH * 0.45f, pillH * 0.45f, fillPaint)
        strokePaint.color = statusAccent
        strokePaint.strokeWidth = max(1.5f, 3f * scale)
        canvas.drawRoundRect(statusRect, pillH * 0.45f, pillH * 0.45f, strokePaint)

        textPaint.color = statusAccent
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(statusLabel, statusRect.centerX(), statusRect.centerY() + textPaint.textSize * 0.35f, textPaint)

        // Second line detail pill
        textPaint.textSize = max(11f, 28f * scale)
        textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        val detailW = textPaint.measureText(detailText) + padH * 1.6f
        val detailTop = statusRect.bottom + 14f * scale
        val detailH = 52f * scale
        val detailRect = RectF(right - detailW, detailTop, right, detailTop + detailH)

        fillPaint.color = 0x99000000.toInt()
        canvas.drawRoundRect(detailRect, detailH * 0.45f, detailH * 0.45f, fillPaint)
        textPaint.color = 0xDDFFFFFF.toInt()
        canvas.drawText(detailText, detailRect.centerX(), detailRect.centerY() + textPaint.textSize * 0.35f, textPaint)
    }

    private fun drawAlertBanner(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val bgColor = when (snapshot.alertStatus) {
            OpenpilotUiState.ALERT_STATUS_USER_PROMPT -> 0xF1DA6F25.toInt()
            OpenpilotUiState.ALERT_STATUS_CRITICAL -> 0xF1C92231.toInt()
            else -> 0xF1151515.toInt()
        }

        if (snapshot.alertSize == OpenpilotUiState.ALERT_SIZE_FULL) {
            fillPaint.color = bgColor
            canvas.drawRect(safeRect, fillPaint)

            textPaint.color = Color.WHITE
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            val fontSize1 = if (snapshot.alertText1.length > 15) 118f * scale else 156f * scale
            textPaint.textSize = max(24f, fontSize1)
            canvas.drawText(snapshot.alertText1, safeRect.centerX(), safeRect.centerY() - 24f * scale, textPaint)

            if (snapshot.alertText2.isNotEmpty()) {
                textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                textPaint.textSize = max(16f, 76f * scale)
                canvas.drawText(snapshot.alertText2, safeRect.centerX(), safeRect.centerY() + 82f * scale, textPaint)
            }
            return
        }

        val margin = 36f * scale
        val bannerH = (if (snapshot.alertSize == OpenpilotUiState.ALERT_SIZE_SMALL) 180f else 280f) * scale
        val bannerRect = RectF(
            safeRect.left + margin,
            safeRect.bottom - margin - bannerH,
            safeRect.right - margin,
            safeRect.bottom - margin,
        )
        val radius = 28f * scale

        fillPaint.color = bgColor
        canvas.drawRoundRect(bannerRect, radius, radius, fillPaint)

        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        if (snapshot.alertSize == OpenpilotUiState.ALERT_SIZE_SMALL || snapshot.alertText2.isEmpty()) {
            textPaint.textSize = max(18f, 68f * scale)
            canvas.drawText(snapshot.alertText1, bannerRect.centerX(), bannerRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        } else {
            textPaint.textSize = max(20f, 78f * scale)
            canvas.drawText(snapshot.alertText1, bannerRect.centerX(), bannerRect.centerY() - 14f * scale, textPaint)
            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
            textPaint.textSize = max(14f, 54f * scale)
            canvas.drawText(snapshot.alertText2, bannerRect.centerX(), bannerRect.centerY() + 62f * scale, textPaint)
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
