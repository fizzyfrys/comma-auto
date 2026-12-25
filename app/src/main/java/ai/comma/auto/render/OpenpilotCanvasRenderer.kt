package ai.comma.auto.render

import ai.comma.auto.math.CameraProjector
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.DrivingPersonality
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
import java.util.EnumSet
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
    private val modelClipRect = RectF()
    private val videoRect = RectF()
    private val frameRect = RectF()
    private val pictureRect = RectF()
    private val borderRect = RectF()
    private val zoneRect = RectF()
    private val cardRect = RectF()
    private val pillRect = RectF()
    private val noteRect = RectF()

    private val typefaceBold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val typefaceNormal = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    private val typefaceMonoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    private val typefaceMonoNormal = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)

    private val cachedRoadRect = RectF()
    private var cachedHorizon = 0f
    private var cachedSkyShader: LinearGradient? = null
    private var cachedRoadShader: LinearGradient? = null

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
    private var planKey: PlanKey? = null
    private var plan: HudLayoutPlan? = null

    private data class PlanKey(
        val width: Int,
        val height: Int,
        val visible: HudRect?,
        val stable: HudRect?,
        val density: Float?,
        val content: HudContent,
    )

    /** Clock used for animations and automatic night dimming; overridable for tests. */
    var timeProvider: () -> Long = { System.currentTimeMillis() }

    private var lastFrame: Bitmap? = null
    private var lastFrameGeneration = 0
    private var lastFrameMs = 0L

    /** [density] is pixels per dp of the real screen, or null when there is none, as in a recording. */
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
        density: Float? = null,
        connectionNote: String? = null,
    ) {
        if (width <= 0 || height <= 0) return
        canvas.drawColor(BACKGROUND)

        val picture = videoBitmap?.takeUnless { it.isRecycled || snapshot.statsOnly || isFrozen(it, snapshot) }
        val isDemo = snapshot.phase == ConnectionPhase.DEMO_SIMULATION
        val hasVideo = picture != null || (isDemo && !snapshot.statsOnly)
        val camera = CameraProjector.cameraFor(snapshot)
        val aspect = if (picture != null) picture.width.toFloat() / picture.height else camera.width.toFloat() / camera.height
        val night = isNightDimActive(snapshot.nightMode, systemNightMode)

        if (isPipMode) {
            renderSmallWindow(canvas, width, height, snapshot, picture, hasVideo, aspect, night)
            return
        }

        val notes = if (snapshot.hudLayout == HudLayout.MINIMAL) emptyList() else notes(snapshot)
        val key = PlanKey(
            width, height, visibleArea?.toHudRect(), stableArea?.toHudRect(), density,
            content(snapshot, showTelemetryBadges, hasVideo, aspect),
        )
        val plan = plan?.takeIf { planKey == key }
            ?: HudLayoutPlan.compute(key.width, key.height, key.visible, key.stable, key.density, key.content).also {
                planKey = key
                plan = it
            }

        if (!snapshot.isConnected && !isDemo) {
            drawConnectingOverlay(canvas, plan, snapshot, connectionNote)
            return
        }

        val u = plan.unit
        val alertOnly = plan[HudZone.ALERT] != null && plan[HudZone.SPEED] == null
        if (!alertOnly) {
            drawRoad(canvas, plan.video, plan.frame, plan.clearView, plan.labelBelowRoad, u, snapshot, picture, hasVideo, night, isPipMode = false)
            val edge = plan.video.intersect(plan.area).toRectF(borderRect)
            drawBlindspotGlow(canvas, edge, u, snapshot)
            drawEngagementBorder(canvas, edge, u, snapshot)
        }
        for ((zone, bounds) in plan.zones) {
            val rect = bounds.toRectF(zoneRect)
            when (zone) {
                HudZone.ALERT -> drawAlert(canvas, rect, plan, snapshot)
                HudZone.SPEED -> drawSpeed(canvas, rect, plan, snapshot)
                HudZone.LIMITS -> drawLimits(canvas, rect, plan, snapshot)
                HudZone.NOTICE -> drawNotice(canvas, rect, plan, snapshot)
                HudZone.MESSAGE -> drawMessage(canvas, rect, plan, snapshot)
                HudZone.BLINKER_LEFT -> if (snapshot.leftBlinker) drawBlinker(canvas, rect, pointLeft = true)
                HudZone.BLINKER_RIGHT -> if (snapshot.rightBlinker) drawBlinker(canvas, rect, pointLeft = false)
                HudZone.STATUS -> drawStatus(canvas, rect, plan, snapshot)
                HudZone.MONITOR -> drawMonitor(canvas, rect, plan, snapshot)
                HudZone.NAVIGATION -> drawNavigation(canvas, rect, plan, snapshot)
                HudZone.LEAD -> if (snapshot.hudLayout == HudLayout.DETAILED || snapshot.leadOne?.status == true) {
                    drawRows(canvas, rect, plan, leadRows(snapshot))
                }
                HudZone.NOTES -> drawNotes(canvas, rect, plan, snapshot, notes)
                HudZone.ROAD -> drawRoadName(canvas, rect, plan, snapshot)
                HudZone.TORQUE -> drawCurvedTorqueArc(canvas, rect, u, snapshot)
                HudZone.ACCEL -> drawAccelGauge(canvas, rect, u, snapshot)
                HudZone.BOTTOM_BAR -> drawBottomBar(canvas, rect, plan, snapshot)
                HudZone.STEERING -> drawRows(canvas, rect, plan, steeringRows(snapshot))
                HudZone.G_METER -> drawGForceMeter(canvas, rect, plan, snapshot)
                HudZone.TRIP -> drawTrip(canvas, rect, plan, snapshot)
                HudZone.LINK -> drawLink(canvas, rect, plan, snapshot)
            }
        }
    }

    /** A picture that stopped changing shows a road that is no longer there. */
    private fun isFrozen(bitmap: Bitmap, snapshot: OpenpilotUiSnapshot): Boolean {
        val now = timeProvider()
        if (bitmap !== lastFrame || bitmap.generationId != lastFrameGeneration || now < lastFrameMs) {
            lastFrame = bitmap
            lastFrameGeneration = bitmap.generationId
            lastFrameMs = now
        }
        return snapshot.isConnected && now - lastFrameMs > FROZEN_AFTER_MS
    }

    internal fun content(
        snapshot: OpenpilotUiSnapshot,
        showBadges: Boolean,
        hasVideo: Boolean,
        aspect: Float,
    ): HudContent {
        val sections = snapshot.hudSections
        val minimal = snapshot.hudLayout == HudLayout.MINIMAL
        val detailed = snapshot.hudLayout == HudLayout.DETAILED
        val isDriverCam = hasVideo && snapshot.streamType == CameraStreamType.DRIVER
        val showLimit = showsLimit(snapshot)
        val limitCards = (if (snapshot.isCruiseAvailable) 1 else 0) + (if (showLimit) 1 else 0)
        val hasAlert = snapshot.effectiveAlertSize != OpenpilotUiState.ALERT_SIZE_NONE && snapshot.effectiveAlertText1.isNotEmpty()
        val zones = EnumSet.of(
            HudZone.SPEED, HudZone.STATUS, HudZone.MESSAGE, HudZone.BLINKER_LEFT, HudZone.BLINKER_RIGHT,
        )
        fun show(zone: HudZone, condition: Boolean) {
            if (condition) zones += zone
        }
        show(HudZone.ALERT, hasAlert)
        show(HudZone.LIMITS, limitCards > 0)
        show(HudZone.NOTICE, noticeText(snapshot, hasVideo) != null)
        if (!minimal) {
            // These keep their place while there is nothing to say, so the picture does not jump when that changes.
            show(HudZone.LEAD, true)
            show(HudZone.NOTES, true)
            show(HudZone.ROAD, sections.showRoadName || sections.showCompass)
            show(HudZone.MONITOR, snapshot.dmSeen || sections.showConfidenceBall)
            show(HudZone.NAVIGATION, sections.showNavGuidance && snapshot.navValid)
            show(HudZone.TORQUE, sections.showTorqueBar)
            show(HudZone.ACCEL, snapshot.isEngaged && snapshot.hasOpenpilotLong)
            show(HudZone.LINK, showBadges)
        }
        if (detailed) {
            show(HudZone.STEERING, true)
            show(HudZone.BOTTOM_BAR, sections.showStatusBar)
            show(HudZone.G_METER, sections.showGForceMeter && !isDriverCam)
            show(HudZone.TRIP, sections.showTripStrip && snapshot.liveTrip.active)
        }
        return HudContent(
            zones = zones,
            hasVideo = hasVideo,
            videoAspect = aspect,
            framing = snapshot.videoScaleMode,
            size = snapshot.hudSize,
            driverSide = snapshot.driverSide,
            twoColumns = !minimal,
            limitCards = limitCards,
            leadOverVideo = detailed,
            navLanes = snapshot.navLanes.isNotEmpty(),
            stale = snapshot.telemetryStale,
            alertSize = if (hasAlert) snapshot.effectiveAlertSize else OpenpilotUiState.ALERT_SIZE_NONE,
            alertTitleLength = if (hasAlert) snapshot.effectiveAlertText1.length else 0,
            alertTextLength = if (hasAlert) snapshot.effectiveAlertText2.length else 0,
        )
    }

    private fun Rect.toHudRect() = HudRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

    private fun HudRect.toRectF(out: RectF): RectF = out.apply { set(this@toRectF.left, this@toRectF.top, this@toRectF.right, this@toRectF.bottom) }

    /** Picture-in-picture and the small card in Details: the road, with only the speed on top. */
    private fun renderSmallWindow(
        canvas: Canvas,
        width: Int,
        height: Int,
        snapshot: OpenpilotUiSnapshot,
        picture: Bitmap?,
        hasVideo: Boolean,
        aspect: Float,
        night: Boolean,
    ) {
        val whole = HudRect(0f, 0f, width.toFloat(), height.toFloat())
        val (video, frame) = if (hasVideo) HudLayoutPlan.fitVideo(whole, aspect, snapshot.videoScaleMode) else whole to whole
        val u = min(width / 480f, height / 270f)
        drawRoad(canvas, video, frame, video, false, u, snapshot, picture, hasVideo, night, isPipMode = true)
        drawEngagementBorder(canvas, video.toRectF(borderRect), u, snapshot)
        if (!snapshot.isConnected && snapshot.phase != ConnectionPhase.DEMO_SIMULATION) {
            fillPaint.shader = null
            fillPaint.color = 0xCC06090F.toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fillPaint)
            textPaint.typeface = typefaceBold
            drawText(canvas, connectionTitle(snapshot), whole.centerX, whole.centerY, 30f * u, 14f * u, width * 0.9f, Color.WHITE)
            return
        }
        val speed = "${snapshot.displaySpeed.roundToInt()} ${if (snapshot.isMetric) "km/h" else "mph"}"
        val text = when {
            snapshot.telemetryStale -> listOf("DATA PAUSED")
            snapshot.isCruiseSet -> listOf("$speed  MAX ${snapshot.setSpeed.roundToInt()}", speed)
            else -> listOf(speed)
        }
        zoneRect.set(width * 0.5f - 150f * u, 12f * u, width * 0.5f + 150f * u, 56f * u)
        drawPill(canvas, zoneRect, text, 32f * u, 18f * u, Color.WHITE, outline = 0)
        if (snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            textPaint.typeface = typefaceBold
            drawText(canvas, "DEMO \u00B7 NOT LIVE", whole.centerX, 76f * u, 22f * u, 14f * u, width * 0.9f, 0xB3FFFFFF.toInt())
        }
    }

    /** The picture or the drawn road, with lanes, path and lead car placed by the same transform and kept inside it. */
    private fun drawRoad(
        canvas: Canvas,
        video: HudRect,
        frame: HudRect,
        clearView: HudRect,
        labelBelow: Boolean,
        u: Float,
        snapshot: OpenpilotUiSnapshot,
        picture: Bitmap?,
        hasVideo: Boolean,
        night: Boolean,
        isPipMode: Boolean,
    ) {
        val target = video.toRectF(videoRect)
        val whole = frame.toRectF(frameRect)
        canvas.save()
        canvas.clipRect(target)
        if (picture != null) {
            bitmapMatrix.setRectToRect(
                pictureRect.apply { set(0f, 0f, picture.width.toFloat(), picture.height.toFloat()) }, whole, Matrix.ScaleToFit.CENTER,
            )
            canvas.drawBitmap(picture, bitmapMatrix, bitmapPaint)
        } else {
            drawRoadBackdrop(canvas, target, if (hasVideo) whole.centerY() else target.top + target.height() * CameraProjector.DRAWN_HORIZON)
        }
        if (night && hasVideo) {
            fillPaint.shader = null
            fillPaint.color = 0x66000000
            canvas.drawRect(target, fillPaint)
        }
        val isDriverCam = hasVideo && snapshot.streamType == CameraStreamType.DRIVER
        if (!isDriverCam && snapshot.pathX.isNotEmpty() && (snapshot.rpyCalib.isNotEmpty() || !hasVideo)) {
            val transform = if (hasVideo) CameraProjector.frameMatrix(whole, snapshot) else CameraProjector.drawnRoadMatrix(target)
            drawModelOverlays(canvas, transform, target, clearView, labelBelow, u, snapshot, isPipMode)
        }
        canvas.restore()
    }

    private fun showsLimit(snapshot: OpenpilotUiSnapshot): Boolean = snapshot.hudSections.showSpeedLimit &&
        snapshot.speedLimitStyle != SpeedLimitStyle.OFF && snapshot.activeSpeedLimitMs != null

    /** Simulated speeds must never be mistaken for real ones, whatever the layout hides. */
    private fun noticeText(snapshot: OpenpilotUiSnapshot, hasVideo: Boolean): String? = when {
        snapshot.phase == ConnectionPhase.DEMO_SIMULATION -> "DEMO \u00B7 NOT LIVE"
        !hasVideo && !snapshot.statsOnly && snapshot.isConnected -> "NO VIDEO"
        else -> null
    }

    private fun drawNotice(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val texts = if (snapshot.phase == ConnectionPhase.DEMO_SIMULATION) listOf("DEMO \u00B7 NOT LIVE", "DEMO") else listOf("NO VIDEO")
        drawPill(canvas, rect, texts, 20f * plan.unit, plan.minDetail, 0xE6FFFFFF.toInt(), outline = 0)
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

    private fun drawRoadBackdrop(canvas: Canvas, rect: RectF, horizonY: Float) {
        if (rect != cachedRoadRect || horizonY != cachedHorizon || cachedSkyShader == null || cachedRoadShader == null) {
            cachedRoadRect.set(rect)
            cachedHorizon = horizonY
            cachedSkyShader = LinearGradient(
                0f,
                rect.top,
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
                rect.bottom,
                intArrayOf(0xFF1E222A.toInt(), 0xFF13161C.toInt(), 0xFF0B0D11.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        fillPaint.shader = cachedSkyShader
        canvas.drawRect(rect.left, rect.top, rect.right, horizonY, fillPaint)

        fillPaint.shader = cachedRoadShader
        canvas.drawRect(rect.left, horizonY, rect.right, rect.bottom, fillPaint)
        fillPaint.shader = null

        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = 2f
        canvas.drawLine(rect.left, horizonY, rect.right, horizonY, strokePaint)
    }

    private fun drawModelOverlays(
        canvas: Canvas,
        transform: Array<DoubleArray>,
        contentRect: RectF,
        clearView: HudRect,
        labelBelow: Boolean,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
        isPipMode: Boolean,
    ) {
        if (CameraProjector.isZeroTransform(transform)) return

        modelClipRect.set(contentRect)
        // Points just outside still shape the lines; the canvas clip cuts them off at the edge.
        modelClipRect.inset(-max(CameraProjector.CLIP_MARGIN, contentRect.width()), -max(CameraProjector.CLIP_MARGIN, contentRect.height()))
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
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, clearView, labelBelow, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadOne, snapshot::leadDistanceText, gapLabel, snapshot.leadIndicatorStyle, ttcLabel)
        drawLeadVehicle(canvas, transform, clipRegion, contentRect, clearView, labelBelow, scale, pathX, pathOffsetZ, snapshot.pathZ, snapshot.leadTwo, snapshot::leadDistanceText, null, snapshot.leadIndicatorStyle, null)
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
        clearView: HudRect,
        labelBelow: Boolean,
        scale: Float,
        pathX: DoubleArray,
        pathOffsetZ: Double,
        pathZ: DoubleArray,
        lead: LeadVehicleData?,
        distanceText: (Double) -> String,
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
        val fullLabel = buildString {
            append(distanceText(lead.dRel))
            if (timeGapSec != null) {
                append(" \u00B7 ${String.format(Locale.US, "%.1f", timeGapSec)}s")
            }
            if (showTtc) {
                append(" \u00B7 TTC ${String.format(Locale.US, "%.1f", closingTtcSec)}s")
            } else if (lead.radar) {
                append(" \u00B7 R")
            }
        }
        val labels = listOf(fullLabel, if (showTtc) "TTC ${String.format(Locale.US, "%.1f", closingTtcSec)}s" else distanceText(lead.dRel))

        if (style == LeadIndicatorStyle.BOX) {
            val box = CameraProjector.buildLeadBox(lead.dRel, pt, contentRect.height())
            val accent = when {
                ttcUrgent || lead.dRel < 15.0 || lead.vRel < -3.0 -> 0xFFFF5252.toInt()
                showTtc || lead.dRel < 26.0 || lead.vRel < -1.0 -> 0xFFFFB020.toInt()
                else -> 0xFF3ADB6D.toInt()
            }
            fillPaint.shader = null
            fillPaint.color = Color.argb(38, Color.red(accent), Color.green(accent), Color.blue(accent))
            val corner = 7f * scale
            canvas.drawRoundRect(box, corner, corner, fillPaint)

            strokePaint.color = accent
            strokePaint.strokeWidth = 2.2f * scale
            canvas.drawRoundRect(box, corner, corner, strokePaint)

            textPaint.textSize = 22f * scale
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.typeface = typefaceBold
            val distLabel = pickText(labels, textPaint.textSize, clearView.width - 16f * scale)
            val pillW = textPaint.measureText(distLabel) + 16f * scale
            val pillH = 30f * scale
            val labelX = labelCenter(box.centerX(), pillW, clearView) ?: return
            val labelTop = HudText.beside(box.top, box.bottom, pillH, 4f * scale, clearView.top, clearView.bottom, below = false)
                // A close car fills the picture, and then its distance matters most.
                ?: clearView.top.takeIf { it + pillH <= clearView.bottom } ?: return
            pillRect.set(labelX - pillW / 2f, labelTop, labelX + pillW / 2f, labelTop + pillH)
            fillPaint.color = 0xCC0D1118.toInt()
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, fillPaint)
            strokePaint.color = accent
            strokePaint.strokeWidth = 1.5f * scale
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, strokePaint)
            textPaint.color = if (ttcUrgent) 0xFFFF8A80.toInt() else if (showTtc) 0xFFFFD180.toInt() else Color.WHITE
            canvas.drawText(distLabel, pillRect.centerX(), pillRect.centerY() + textPaint.textSize * 0.35f, textPaint)
            return
        }

        val tip = CameraProjector.buildLeadVehicle(lead.dRel, lead.vRel, pt, contentRect.height()).chevron.maxOf { it.y } - pt.y
        // Holds the arrow above a label at the bottom of the road. Without one, or with an alert there, it keeps its true place.
        if (labelBelow) pt.y = min(pt.y, clearView.bottom - tip)
        val proj = CameraProjector.buildLeadVehicle(lead.dRel, lead.vRel, pt, contentRect.height())
        drawPolygon(canvas, proj.glow, LEAD_GLOW_COLOR)
        val chevronColor = Color.argb(proj.fillAlpha, 201, 34, 49)
        drawPolygon(canvas, proj.chevron, chevronColor)

        strokePaint.color = if (ttcUrgent) 0xFFFF5252.toInt() else LEAD_BORDER_COLOR
        strokePaint.strokeWidth = 2f * scale
        buildPath(proj.chevron)
        canvas.drawPath(pathObj, strokePaint)

        textPaint.color = if (ttcUrgent) 0xFFFF8A80.toInt() else if (showTtc) 0xFFFFD180.toInt() else Color.WHITE
        textPaint.textSize = 22f * scale
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.typeface = typefaceBold
        val distLabel = pickText(labels, textPaint.textSize, clearView.width)
        val x = labelCenter(pt.x, textPaint.measureText(distLabel), clearView) ?: return
        val top = HudText.beside(
            proj.chevron.minOf { it.y }, proj.chevron.maxOf { it.y }, textPaint.textSize, 3f * scale, clearView.top, clearView.bottom, below = true,
        ) ?: return
        canvas.drawText(distLabel, x, top + textPaint.textSize * 0.87f, textPaint)
    }

    /** Keeps a label of the lead car clear of the information next to it, or returns null if there is no room. */
    private fun labelCenter(x: Float, width: Float, clearView: HudRect): Float? =
        if (width > clearView.width) null else x.coerceIn(clearView.left + width / 2f, clearView.right - width / 2f)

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
        val strokeW = 6f * scale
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

    private val HudLayoutPlan.labelBelowRoad: Boolean get() = HudZone.NOTICE in zones && HudZone.ALERT !in zones
    private val HudLayoutPlan.minSupport: Float get() = HudLayoutPlan.MIN_SUPPORT_DP * density
    private val HudLayoutPlan.minDetail: Float get() = HudLayoutPlan.MIN_DETAIL_DP * density

    /** Draws [text] around a middle line, smaller if needed, and cut off with "…" once it would become unreadable. */
    private fun drawText(
        canvas: Canvas,
        text: String,
        x: Float,
        centerY: Float,
        size: Float,
        minSize: Float,
        maxWidth: Float,
        color: Int,
        align: Paint.Align = Paint.Align.CENTER,
    ) {
        textPaint.textSize = fitTextSize(text, size, minSize, maxWidth)
        textPaint.textAlign = align
        textPaint.color = color
        // Rounding may leave a fitted text a hair too wide, which must not cost it its last digit.
        canvas.drawText(ellipsizeText(text, maxWidth * 1.02f), x, centerY + textPaint.textSize * 0.35f, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    /** The first of [options] that fits without going below [minSize]; the last one if none does. */
    private fun pickText(options: List<String>, minSize: Float, maxWidth: Float): String {
        textPaint.textSize = minSize
        return options.firstOrNull { textPaint.measureText(it) <= maxWidth } ?: options.last()
    }

    private fun fitTextSize(text: String, desiredPx: Float, minPx: Float, maxWidthPx: Float): Float {
        textPaint.textSize = desiredPx
        val measured = textPaint.measureText(text)
        return if (measured > maxWidthPx) (desiredPx * maxWidthPx / measured).coerceAtLeast(min(minPx, desiredPx)) else desiredPx
    }

    /** Dark enough to read on top of the video, and a quiet panel next to it. */
    private fun drawCard(canvas: Canvas, rect: RectF, u: Float, outline: Int = 0, radius: Float = 14f * u) {
        fillPaint.shader = null
        fillPaint.color = if (RectF.intersects(rect, videoRect)) 0xB80B0E14.toInt() else 0xFF171C25.toInt()
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        if (outline == 0) return
        strokePaint.color = outline
        strokePaint.strokeWidth = 2f * u
        val half = strokePaint.strokeWidth / 2f
        cardRect.set(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
        canvas.drawRoundRect(cardRect, radius, radius, strokePaint)
    }

    /** A pill around the widest of [options] that fits, centred in [bounds]. */
    private fun drawPill(
        canvas: Canvas,
        bounds: RectF,
        options: List<String>,
        size: Float,
        minSize: Float,
        color: Int,
        outline: Int = color,
    ) {
        val pad = bounds.height() * 0.42f
        textPaint.typeface = typefaceBold
        val text = pickText(options, minSize, bounds.width() - 2 * pad)
        textPaint.textSize = fitTextSize(text, size, minSize, bounds.width() - 2 * pad)
        val w = min(bounds.width(), textPaint.measureText(text) + 2 * pad)
        pillRect.set(bounds.centerX() - w / 2f, bounds.top, bounds.centerX() + w / 2f, bounds.bottom)
        drawCard(canvas, pillRect, size / 22f, outline, radius = bounds.height() / 2f)
        drawText(canvas, text, pillRect.centerX(), pillRect.centerY(), size, minSize, bounds.width() - 2 * pad, color)
    }

    private fun drawSpeed(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        if (RectF.intersects(rect, videoRect)) drawCard(canvas, rect, u)
        val unitSize = max(HudLayoutPlan.SUPPORT_TEXT * u, rect.height() * 0.24f)
        val numberH = rect.height() - unitSize * 1.05f - 8f * u
        textPaint.typeface = typefaceBold
        textPaint.textSize = 100f
        // Sized for three digits, so the number does not jump at 100.
        val size = min(numberH / 0.72f, (rect.width() - 16f * u) / textPaint.measureText("000") * 100f)
        val top = rect.top + (rect.height() - size * 0.72f - unitSize * 1.05f) / 2f
        textPaint.textSize = size
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("${snapshot.displaySpeed.roundToInt()}", rect.centerX(), top + size * 0.72f, textPaint)
        textPaint.typeface = typefaceNormal
        val unitText = if (snapshot.isMetric) "km/h" else "mph"
        drawText(
            canvas, unitText, rect.centerX(), top + size * 0.72f + unitSize * 0.62f, unitSize, plan.minSupport, rect.width(), 0xCCFFFFFF.toInt(),
        )
    }

    /** Set speed and speed limit next to each other, or below each other in a narrow place. */
    private fun drawLimits(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val gap = 8f * plan.unit
        val showSet = snapshot.isCruiseAvailable
        val showLimit = showsLimit(snapshot)
        val bounds = RectF(rect)
        if (!showSet || !showLimit) {
            val w = min(bounds.width(), bounds.height() * 1.1f)
            val one = RectF(bounds.centerX() - w / 2f, bounds.top, bounds.centerX() + w / 2f, bounds.bottom)
            if (showSet) drawSetSpeed(canvas, one, plan, snapshot) else drawSpeedLimitSign(canvas, one, plan, snapshot)
            return
        }
        if (bounds.width() >= bounds.height()) {
            val w = min((bounds.width() - gap) / 2f, bounds.height() * 1.1f)
            val left = bounds.centerX() - w - gap / 2f
            drawSetSpeed(canvas, RectF(left, bounds.top, left + w, bounds.bottom), plan, snapshot)
            drawSpeedLimitSign(canvas, RectF(left + w + gap, bounds.top, left + 2 * w + gap, bounds.bottom), plan, snapshot)
        } else {
            val h = (bounds.height() - gap) / 2f
            val w = min(bounds.width(), h * 1.1f)
            val left = bounds.centerX() - w / 2f
            drawSetSpeed(canvas, RectF(left, bounds.top, left + w, bounds.top + h), plan, snapshot)
            drawSpeedLimitSign(canvas, RectF(left, bounds.bottom - h, left + w, bounds.bottom), plan, snapshot)
        }
    }

    private fun drawSetSpeed(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        drawCard(canvas, rect, u, outline = if (snapshot.legacyExperimental) 0xCCDA6F25.toInt() else 0x55FFFFFF)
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
        val label = when {
            snapshot.isMadsLatOnly && snapshot.hudSections.showSunnypilotHud -> "MADS"
            snapshot.hasActiveReducedTarget -> "TGT"
            snapshot.legacyExperimental -> "EXP"
            else -> "MAX"
        }
        val number = if (snapshot.isCruiseSet) "${snapshot.setSpeed.roundToInt()}" else "–"
        drawLabelledNumber(canvas, rect, plan, listOf(label), number, labelColor, if (snapshot.isCruiseSet) Color.WHITE else 0xFF727272.toInt())
    }

    /** Label lines above a number, which gets the rest of the height. */
    private fun drawLabelledNumber(
        canvas: Canvas,
        rect: RectF,
        plan: HudLayoutPlan,
        label: List<String>,
        number: String,
        labelColor: Int,
        numberColor: Int,
    ) {
        val u = plan.unit
        val inside = rect.width() - 12f * u
        val labelSize = max(HudLayoutPlan.SUPPORT_TEXT * u, rect.height() * 0.26f / label.size)
        textPaint.typeface = typefaceBold
        var y = rect.top + 6f * u + labelSize * 0.45f
        for (line in label) {
            drawText(canvas, line, rect.centerX(), y, labelSize, plan.minSupport, inside, labelColor)
            y += labelSize * 0.88f
        }
        val top = y - labelSize * 0.40f
        val numberH = rect.bottom - 8f * u - top
        drawText(canvas, number, rect.centerX(), top + numberH / 2f, numberH / 0.74f, plan.minSupport, inside, numberColor)
    }

    private fun drawSpeedLimitSign(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val limitMs = snapshot.activeSpeedLimitMs ?: return
        val u = plan.unit
        val value = "${(limitMs * snapshot.speedConv).roundToInt()}"
        val style = if (snapshot.speedLimitStyle == SpeedLimitStyle.AUTO) {
            if (snapshot.isMetric) SpeedLimitStyle.VIENNA_EU else SpeedLimitStyle.MUTCD_US
        } else {
            snapshot.speedLimitStyle
        }
        val alpha = if (snapshot.speedLimitAssistState == "preActive") {
            val phase = (timeProvider() % 1000L) / 1000.0
            if (phase < 0.75) 255 else (255.0 * exp(-(phase - 0.75) / 0.05)).roundToInt().coerceIn(80, 255)
        } else {
            255
        }
        fun faded(color: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
        val numberColor = when {
            snapshot.isOverspeed -> 0xFFD92B2B.toInt()
            !snapshot.speedLimitValid -> 0xFF5F6864.toInt()
            else -> 0xFF14161A.toInt()
        }
        fillPaint.shader = null
        textPaint.typeface = typefaceBold
        if (style == SpeedLimitStyle.VIENNA_EU) {
            val r = min(rect.width(), rect.height()) / 2f
            fillPaint.color = faded(Color.WHITE)
            canvas.drawCircle(rect.centerX(), rect.centerY(), r, fillPaint)
            strokePaint.color = faded(0xFFD92B2B.toInt())
            strokePaint.strokeWidth = r * 0.18f
            canvas.drawCircle(rect.centerX(), rect.centerY(), r * 0.91f, strokePaint)
            drawText(canvas, value, rect.centerX(), rect.centerY(), r * 0.95f, plan.minSupport, r * 1.5f, faded(numberColor))
            return
        }
        val corner = 12f * u
        fillPaint.color = faded(0xFFF6F8FA.toInt())
        canvas.drawRoundRect(rect, corner, corner, fillPaint)
        strokePaint.color = faded(0xFF14161A.toInt())
        strokePaint.strokeWidth = 2f * u
        cardRect.set(rect.left + 3f * u, rect.top + 3f * u, rect.right - 3f * u, rect.bottom - 3f * u)
        canvas.drawRoundRect(cardRect, corner * 0.75f, corner * 0.75f, strokePaint)
        val label = if (style == SpeedLimitStyle.CANADA_MAX) {
            listOf(pickText(listOf("MAXIMUM", "MAX"), plan.minSupport, rect.width() - 12f * u))
        } else {
            // The full wording only where it stays readable.
            val roomy = rect.height() >= 112f * u && pickText(listOf("SPEED", ""), plan.minSupport, rect.width() - 12f * u).isNotEmpty()
            if (roomy) listOf("SPEED", "LIMIT") else listOf("LIMIT")
        }
        drawLabelledNumber(canvas, rect, plan, label, value, faded(0xFF14161A.toInt()), faded(numberColor))
    }

    /** Short facts next to the limits, most important first. What does not fit is left out. */
    private fun notes(snapshot: OpenpilotUiSnapshot): List<Pair<String, Int>> {
        val notes = ArrayList<Pair<String, Int>>(5)
        if (snapshot.isRecording) {
            val dot = if ((timeProvider() / 500L) % 2L == 0L) 0xFFFF5252.toInt() else 0xCCFF8A80.toInt()
            notes += String.format(Locale.US, "\u25CF REC %02d:%02d", snapshot.recordingDurationSec / 60, snapshot.recordingDurationSec % 60) to dot
        }
        snapshot.autospeedTargetDisplay?.let {
            notes += "AUTO $it" to if (!snapshot.allowThrottle) 0xFFFF9E40.toInt() else COLOR_LAT_CYAN
        }
        if (showsLimit(snapshot)) {
            if (snapshot.speedLimitAheadValid && snapshot.speedLimitAheadMs > 0.0 && snapshot.speedLimitAheadDistanceM > 0.0) {
                val next = (snapshot.speedLimitAheadMs * snapshot.speedConv).roundToInt()
                notes += "$next in ${formatDistanceShort(snapshot.speedLimitAheadDistanceM, snapshot.isMetric)}" to 0xFFE8EEF2.toInt()
            }
            val offset = (snapshot.speedLimitOffsetMs * snapshot.speedConv).roundToInt()
            if (offset != 0) notes += "LIMIT ${if (offset > 0) "+" else ""}$offset" to COLOR_LAT_CYAN
        }
        if (snapshot.hudSections.showSunnypilotHud && snapshot.sunnypilotDetected) addSunnypilotNotes(notes, snapshot)
        return notes
    }

    private fun addSunnypilotNotes(notes: MutableList<Pair<String, Int>>, snapshot: OpenpilotUiSnapshot) {
        fun speed(kph: Double?) = kph?.let { " ${(if (snapshot.isMetric) it else it * KM_TO_MILE).roundToInt()}" }.orEmpty()
        when {
            snapshot.scc.visionActive -> notes += "SCC-V${speed(snapshot.scc.visionTargetKph)}" to COLOR_LAT_CYAN
            snapshot.scc.mapActive -> notes += "SCC-M${speed(snapshot.scc.mapTargetKph)}" to 0xFFB388FF.toInt()
            snapshot.icbm.available && snapshot.icbm.state != "inactive" ->
                notes += "ICBM \u00B7 ${snapshot.icbm.state.uppercase(Locale.US)}" to COLOR_ENGAGED
        }
        when {
            snapshot.isMadsLatOnly -> notes += "MADS" to COLOR_LAT_CYAN
            snapshot.isMadsPaused -> notes += "MADS \u00B7 PAUSED" to 0xFFFFB020.toInt()
            snapshot.madsEnabled && snapshot.isEngaged -> notes += "MADS \u00B7 READY" to 0xFF4DD0E1.toInt()
            snapshot.madsEnabled -> notes += "MADS \u00B7 STBY" to 0xFF8A949E.toInt()
        }
    }

    private fun drawNotes(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot, notes: List<Pair<String, Int>>) {
        val bounds = RectF(rect)
        val h = 32f * plan.unit
        val gap = 8f * plan.unit
        val size = HudLayoutPlan.DETAIL_TEXT * plan.unit
        textPaint.typeface = typefaceBold
        textPaint.textSize = size
        val widths = notes.map { min(textPaint.measureText(it.first) + 2 * h * 0.42f + 1f, bounds.width()) }
        val overVideo = RectF.intersects(bounds, videoRect)
        var first = 0
        var y = bounds.top
        while (first < notes.size && y + h <= bounds.bottom + 0.5f) {
            var end = first + 1
            var rowW = widths[first]
            while (end < notes.size && rowW + gap + widths[end] <= bounds.width()) rowW += gap + widths[end++]
            var x = when {
                !overVideo -> bounds.centerX() - rowW / 2f
                snapshot.driverSide == DriverSide.RIGHT -> bounds.right - rowW
                else -> bounds.left
            }
            for (i in first until end) {
                noteRect.set(x, y, x + widths[i], y + h)
                drawPill(canvas, noteRect, listOf(notes[i].first), size, plan.minDetail, notes[i].second)
                x += widths[i] + gap
            }
            first = end
            y += h + gap
        }
    }

    private fun drawStatus(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val (labels, accent) = when {
            snapshot.isLongOnly -> listOf("LONG ONLY") to COLOR_LONG_PURPLE
            snapshot.isMadsLatOnly -> listOf("MADS") to COLOR_LAT_CYAN
            snapshot.isStockAccLong -> listOf("STEER") to COLOR_LAT_CYAN
            snapshot.status == EngagementStatus.ENGAGED && snapshot.legacyExperimental -> listOf("EXPERIMENTAL", "EXP") to 0xFFFF9E40.toInt()
            snapshot.status == EngagementStatus.ENGAGED && snapshot.autospeedActive -> listOf("AUTO 1.0", "AUTO") to COLOR_ENGAGED
            snapshot.status == EngagementStatus.ENGAGED -> listOf("ENGAGED", "ON") to COLOR_ENGAGED
            snapshot.status == EngagementStatus.OVERRIDE -> when {
                snapshot.gasPressed -> listOf("OVERRIDE \u2022 GAS", "OVERRIDE", "GAS") to 0xFFDA6F25.toInt()
                snapshot.brakePressed -> listOf("OVERRIDE \u2022 BRK", "OVERRIDE", "BRAKE") to 0xFFFF5252.toInt()
                else -> listOf("OVERRIDE") to 0xFFDA6F25.toInt()
            }
            else -> listOfNotNull(snapshot.notReadyReason, "STANDBY", "OFF") to COLOR_DISENGAGED
        }
        val u = plan.unit
        val bounds = RectF(rect)
        val h = bounds.height()
        // Wheel and label sit together in the middle of a wide place.
        textPaint.typeface = typefaceBold
        textPaint.textSize = 26f * u
        val gap = 8f * u
        val labelW = min(textPaint.measureText(labels.first()) + h * 0.84f, bounds.width() - h - gap)
        val left = bounds.centerX() - (h + gap + labelW) / 2f
        drawSteeringWheel(canvas, left + h / 2f, bounds.centerY(), h / 2f - 1.5f * u, u, snapshot.steeringAngleDeg.toFloat(), steeringWheelColor(snapshot))
        noteRect.set(left + h + gap, bounds.top, left + h + gap + labelW, bounds.bottom)
        drawPill(canvas, noteRect, labels, 26f * u, plan.minSupport, accent)
    }

    /** Heading and road name, as far as there are any. */
    private fun roadText(snapshot: OpenpilotUiSnapshot): Pair<String, String> {
        val road = if (snapshot.hudSections.showRoadName) snapshot.roadName else ""
        val compass = if (snapshot.hudSections.showCompass) snapshot.compassCardinal else ""
        val degrees = (((snapshot.gpsBearingDeg % 360.0) + 360.0) % 360.0)
        return when {
            compass.isEmpty() -> "" to road
            road.isEmpty() -> compass to "${degrees.roundToInt()}\u00B0"
            else -> compass to road
        }
    }

    private fun drawRoadName(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        val (compass, road) = roadText(snapshot)
        textPaint.typeface = typefaceBold
        textPaint.textSize = 20f * u
        val prefix = if (compass.isEmpty()) "" else "$compass \u00B7 "
        val prefixW = textPaint.measureText(prefix)
        val pad = 14f * u
        val name = ellipsizeText(road, rect.width() - 2 * pad - prefixW)
        val w = prefixW + textPaint.measureText(name) + 2 * pad
        noteRect.set(rect.centerX() - w / 2f, rect.top, rect.centerX() + w / 2f, rect.bottom)
        drawCard(canvas, noteRect, u, outline = 0x33FFFFFF)
        val y = noteRect.centerY() + textPaint.textSize * 0.35f
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = COLOR_LAT_CYAN
        canvas.drawText(prefix, noteRect.left + pad, y, textPaint)
        textPaint.color = 0xEAFFFFFF.toInt()
        canvas.drawText(name, noteRect.left + pad + prefixW, y, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawNavigation(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        drawCard(canvas, rect, u, outline = 0x9900E5FF.toInt())
        val lanesH = if (snapshot.navLanes.isNotEmpty() && rect.height() >= HudLayoutPlan.NAV_LANES_H * u - 0.5f) 36f * u else 0f
        val mainH = rect.height() - lanesH
        val r = min(mainH * 0.34f, 30f * u)
        val glyphX = rect.left + 14f * u + r
        fillPaint.shader = null
        drawManeuverGlyph(canvas, glyphX, rect.top + mainH / 2f, r, snapshot.navManeuverType, snapshot.navManeuverModifier)

        val left = glyphX + r + 14f * u
        val maxW = rect.right - left - 12f * u
        val distance = formatDistanceShort(snapshot.navManeuverDistanceM, snapshot.isMetric)
        val minutes = (snapshot.navTimeRemainingS / 60.0).roundToInt()
        val street = snapshot.navPrimary.ifEmpty { snapshot.navSecondary }
        textPaint.typeface = typefaceBold
        val options = if (snapshot.navTimeRemainingS > 30.0) listOf("$distance \u00B7 $minutes min", distance) else listOf(distance)
        val line = pickText(options, plan.minSupport, maxW)
        val lineY = rect.top + mainH * if (street.isEmpty()) 0.5f else 0.34f
        drawText(canvas, line, left, lineY, HudLayoutPlan.SUPPORT_TEXT * u, plan.minSupport, maxW, COLOR_LAT_CYAN, Paint.Align.LEFT)
        if (street.isNotEmpty()) {
            drawText(canvas, street, left, rect.top + mainH * 0.70f, 21f * u, plan.minDetail, maxW, Color.WHITE, Paint.Align.LEFT)
        }
        if (lanesH > 0f) drawNavLaneRow(canvas, rect.left + 14f * u, rect.right - 12f * u, rect.bottom - lanesH, u, snapshot.navLanes)
    }

    private fun drawNavLaneRow(canvas: Canvas, startX: Float, endX: Float, top: Float, u: Float, lanes: List<NavLaneData>) {
        val boxW = 26f * u
        val boxH = 28f * u
        val gap = 6f * u
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = 20f * u
        textPaint.typeface = typefaceBold
        lanes.take(((endX - startX + gap) / (boxW + gap)).toInt()).forEachIndexed { idx, lane ->
            val x = startX + idx * (boxW + gap)
            noteRect.set(x, top, x + boxW, top + boxH)
            fillPaint.color = if (lane.active) 0x4400E5FF else 0x22FFFFFF
            canvas.drawRoundRect(noteRect, 5f * u, 5f * u, fillPaint)
            val sym = when {
                lane.directions.any { it.contains("left", ignoreCase = true) } -> "\u21B0"
                lane.directions.any { it.contains("right", ignoreCase = true) } -> "\u21B1"
                else -> "\u2191"
            }
            textPaint.color = if (lane.active) COLOR_LAT_CYAN else 0x77FFFFFF
            canvas.drawText(sym, noteRect.centerX(), noteRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        }
    }

    /** How the comma and the connection are doing. Drops the least useful parts in a narrow place. */
    private fun drawLink(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val white = 0xDDFFFFFF.toInt()
        val parts = ArrayList<Pair<String, Int>>(5)
        if (snapshot.maxTempC > 0.0) {
            val tempColor = when {
                snapshot.maxTempC >= 92.0 || snapshot.thermalStatus == "red" || snapshot.thermalStatus == "danger" -> 0xFFFF5252.toInt()
                snapshot.maxTempC >= 80.0 || snapshot.thermalStatus == "yellow" -> 0xFFFFB74D.toInt()
                else -> white
            }
            parts += "${snapshot.maxTempC.roundToInt()}°C" to tempColor
        }
        if (snapshot.linkStats.rttMs >= 0) parts += "${snapshot.linkStats.rttMs}ms" to linkQualityColor(snapshot.linkQuality)
        parts += (if (snapshot.videoFps > 0) "${snapshot.videoFps} FPS" else "${snapshot.telemetryFps} Hz") to white
        if (!snapshot.statsOnly) parts += snapshot.streamType.label to white
        if (snapshot.friendlyDeviceName.isNotEmpty()) parts += snapshot.friendlyDeviceName to white
        drawParts(canvas, rect, plan, parts, typefaceMonoNormal)
    }

    /** One line of [parts], as many from the start as fit. */
    private fun drawParts(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, parts: List<Pair<String, Int>>, typeface: Typeface) {
        val u = plan.unit
        textPaint.typeface = typeface
        textPaint.textSize = max(16f * u, plan.minDetail)
        val dot = " \u00B7 "
        val dotW = textPaint.measureText(dot)
        val pad = 10f * u
        val shown = ArrayList<Pair<String, Int>>(parts.size)
        var used = 0f
        for (part in parts) {
            val w = textPaint.measureText(part.first) + if (shown.isEmpty()) 0f else dotW
            if (used + w > rect.width() - 2 * pad) break
            shown += part
            used += w
        }
        if (shown.isEmpty()) return
        noteRect.set(rect.centerX() - used / 2f - pad, rect.top, rect.centerX() + used / 2f + pad, rect.bottom)
        if (RectF.intersects(rect, videoRect)) drawCard(canvas, noteRect, u)
        val y = rect.centerY() + textPaint.textSize * 0.35f
        var x = rect.centerX() - used / 2f
        textPaint.textAlign = Paint.Align.LEFT
        for ((i, part) in shown.withIndex()) {
            if (i > 0) {
                textPaint.color = 0x88FFFFFF.toInt()
                canvas.drawText(dot, x, y, textPaint)
                x += dotW
            }
            textPaint.color = part.second
            canvas.drawText(part.first, x, y, textPaint)
            x += textPaint.measureText(part.first)
        }
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawTrip(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val trip = snapshot.liveTrip
        val white = 0xEAFFFFFF.toInt()
        val distance = if (snapshot.isMetric) trip.distanceKm else trip.distanceMiles
        val parts = arrayListOf(
            String.format(Locale.US, "%.1f %s", distance, if (snapshot.isMetric) "km" else "mi") to white,
            "${trip.engagementPercent}% ENG" to COLOR_ENGAGED,
        )
        if (trip.madsLatSec > 0L) parts += "${trip.assistedPercent}% AST" to COLOR_LAT_CYAN
        parts += "C${snapshot.comfortScore}" to white
        drawParts(canvas, rect, plan, parts, typefaceBold)
    }

    private fun drawAlert(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        val full = snapshot.effectiveAlertSize == OpenpilotUiState.ALERT_SIZE_FULL
        val bounds = RectF(rect)
        fillPaint.shader = null
        fillPaint.color = when (snapshot.effectiveAlertStatus) {
            OpenpilotUiState.ALERT_STATUS_USER_PROMPT -> 0xF1DA6F25.toInt()
            OpenpilotUiState.ALERT_STATUS_CRITICAL -> 0xF1C92231.toInt()
            else -> 0xF1151515.toInt()
        }
        val radius = if (bounds.contains(plan.area.left + 1f, plan.area.bottom - 1f)) 0f else 14f * u
        canvas.drawRoundRect(bounds, radius, radius, fillPaint)

        fun measure(typeface: Typeface) = { text: String, size: Float ->
            textPaint.typeface = typeface
            textPaint.textSize = size
            textPaint.measureText(text)
        }
        val roomy = full || bounds.height() > 200f * u
        val (title, text) = HudText.fitAlert(
            title = snapshot.effectiveAlertText1,
            text = snapshot.effectiveAlertText2,
            titleSize = (if (roomy) 84f else 40f) * u,
            textSize = (if (roomy) 46f else 30f) * u,
            maxWidth = bounds.width() - 24f * u,
            maxHeight = bounds.height() - 16f * u,
            titleWidth = measure(typefaceBold),
            textWidth = measure(typefaceNormal),
        )
        val total = (title.lines.size * title.size + text.lines.size * text.size) * HudText.LINE_HEIGHT
        var y = bounds.centerY() - total / 2f
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        for ((part, face) in listOf(title to typefaceBold, text to typefaceNormal)) {
            textPaint.typeface = face
            textPaint.textSize = part.size
            for (line in part.lines) {
                y += part.size * HudText.LINE_HEIGHT
                canvas.drawText(line, bounds.centerX(), y - part.size * 0.25f, textPaint)
            }
        }
    }

    private fun drawBlinker(canvas: Canvas, rect: RectF, pointLeft: Boolean) {
        if ((timeProvider() / 400L) % 2L != 0L) return
        fillPaint.color = 0xFF7CFF6B.toInt()
        drawArrow(canvas, rect.centerX(), rect.centerY(), min(rect.width(), rect.height()) / 2f, pointLeft)
    }

    private class Message(val text: String, val color: Int, val urgent: Boolean = false, val shorter: List<String> = emptyList())

    /** One line about what is happening right now, in order of importance. */
    private fun message(snapshot: OpenpilotUiSnapshot): Message? {
        val ttc = snapshot.leadTtcSec
        return when {
            snapshot.telemetryStale -> Message("TELEMETRY PAUSED", 0xFFFFA000.toInt(), urgent = true, shorter = listOf("DATA PAUSED", "PAUSED"))
            snapshot.isCalibrating -> Message("CALIBRATING ${snapshot.calPerc}%", 0xFFFFA000.toInt())
            snapshot.isBlindspotDangerLeft -> Message("\u25C0 BLIND SPOT", 0xFFFF4040.toInt(), urgent = true)
            snapshot.isBlindspotDangerRight -> Message("BLIND SPOT \u25B6", 0xFFFF4040.toInt(), urgent = true)
            snapshot.isRoadEdgeBlockedLeft -> Message("\u25C0 EDGE BLOCK", 0xFFFF6D00.toInt(), urgent = true)
            snapshot.isRoadEdgeBlockedRight -> Message("EDGE BLOCK \u25B6", 0xFFFF6D00.toInt(), urgent = true)
            snapshot.greenLightAlert -> Message("GREEN LIGHT \u25B2", 0xFF0DF87A.toInt(), urgent = true)
            snapshot.hudSections.showClosingTtc && ttc != null && ttc <= 2.5 ->
                Message("CLOSING \u00B7 TTC ${String.format(Locale.US, "%.1f", ttc)}s", 0xFFFF5252.toInt(), urgent = true)
            snapshot.lateralSaturated -> Message("STEER SATURATED", 0xFFFFA000.toInt(), urgent = true)
            snapshot.isLaneChanging -> {
                val label = if (snapshot.laneChangeState == 1) "PRE-LANE CHANGE" else "LANE CHANGE"
                Message(if (snapshot.laneChangeDirection == 1) "\u25C0 $label" else "$label \u25B6", 0xFF2EA8FF.toInt())
            }
            snapshot.leadDeparting || snapshot.spLeadDepartAlert -> Message("LEAD MOVING \u25B2", 0xFF3ADB6D.toInt())
            snapshot.standstillDurationSec >= 3 -> Message(
                String.format(Locale.US, "STOPPED %d:%02d", snapshot.standstillDurationSec / 60, snapshot.standstillDurationSec % 60),
                0xFF90A4AE.toInt(),
            )
            snapshot.isStopped -> Message("STOPPED", 0xFFE53935.toInt())
            snapshot.isStopping -> Message("STOPPING", 0xFFE53935.toInt())
            snapshot.speedLimitConfirmButton != null -> {
                val press = "PRESS ${snapshot.speedLimitConfirmButton}"
                val limit = (snapshot.speedLimitFinalLastMs * snapshot.speedConv).roundToInt()
                Message("$press FOR $limit", 0xFFFFD54F.toInt(), shorter = listOf("$press $limit"))
            }
            snapshot.activeSlowdownReason != null -> Message(snapshot.activeSlowdownReason!!, 0xFF00E5FF.toInt())
            snapshot.isEngaged && snapshot.gasPressed -> Message("GAS OVERRIDE", 0xFFFFA000.toInt())
            snapshot.isEngaged && snapshot.brakePressed -> Message("BRAKE", 0xFFFF5252.toInt())
            snapshot.streamType == CameraStreamType.DRIVER -> Message("DRIVER CAMERA", 0xFF7E8A97.toInt())
            snapshot.microphoneOn -> Message("MICROPHONE ON", 0xFF7E8A97.toInt())
            else -> null
        }
    }

    private fun drawMessage(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        if (plan[HudZone.NOTICE] == null && snapshot.phase == ConnectionPhase.DEMO_SIMULATION) {
            // Too cramped for both, and simulated speeds must not look real.
            drawNotice(canvas, rect, plan, snapshot)
            return
        }
        val message = message(snapshot)
        val toast = snapshot.hudToast
        // The answer to a tap may briefly cover ordinary messages, never a warning.
        val showToast = message?.urgent != true && toast.text.isNotEmpty() && timeProvider() < toast.expiresAtMs
        val (texts, color) = if (showToast) {
            listOf(toast.text) to toast.accentColor
        } else {
            (message ?: return).let { listOf(it.text) + it.shorter to it.color }
        }
        drawPill(canvas, rect, texts, 24f * plan.unit, plan.minDetail, color)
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
        strokePaint.strokeWidth = 1.5f * scale
        canvas.drawCircle(cx, cy, radius, strokePaint)

        canvas.save()
        canvas.rotate(-angleDeg, cx, cy)

        val rimR = radius * 0.64f
        val rimStroke = 3f * scale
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

    private fun linkQualityColor(grade: LinkQualityGrade): Int = when (grade) {
        LinkQualityGrade.EXCELLENT -> 0xFF80D8A6.toInt()
        LinkQualityGrade.GOOD -> 0xFF00E5FF.toInt()
        LinkQualityGrade.FAIR -> 0xFFFFB74D.toInt()
        LinkQualityGrade.POOR -> 0xFFFF5252.toInt()
        LinkQualityGrade.UNKNOWN -> 0xDDFFFFFF.toInt()
    }

    private fun drawBlindspotGlow(
        canvas: Canvas,
        safeRect: RectF,
        scale: Float,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val w = min(80f * scale, safeRect.width() * 0.3f)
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

    private fun drawGForceMeter(
        canvas: Canvas,
        rect: RectF,
        plan: HudLayoutPlan,
        snapshot: OpenpilotUiSnapshot,
    ) {
        val scale = plan.unit
        val radius = min(rect.width(), rect.height() - 24f * scale) / 2f
        val cx = rect.centerX()
        val cy = rect.top + radius
        val maxG = 0.6f

        fillPaint.shader = null
        fillPaint.color = 0xAA0C1018.toInt()
        canvas.drawCircle(cx, cy, radius, fillPaint)

        strokePaint.color = 0x33FFFFFF
        strokePaint.strokeWidth = scale
        canvas.drawCircle(cx, cy, radius, strokePaint)

        // 0.25G and 0.50G concentric reticle rings
        strokePaint.color = 0x24FFFFFF
        strokePaint.strokeWidth = scale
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
                canvas.drawCircle(cx + px * radius, cy + py * radius, 1.6f * scale, fillPaint)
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
        canvas.drawCircle(dotX, dotY, 6f * scale, fillPaint)
        fillPaint.color = dotColor
        canvas.drawCircle(dotX, dotY, 3.5f * scale, fillPaint)

        // Readout badge directly beneath circle
        val label = String.format(Locale.US, "%.2fG", totalG)
        textPaint.typeface = typefaceMonoBold
        drawText(canvas, label, cx, rect.bottom - 11f * scale, HudLayoutPlan.DETAIL_TEXT * scale, plan.minDetail, rect.width(), 0xEAFFFFFF.toInt())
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

    /**
     * Driver monitoring (awareness ring and head direction), model confidence and, where there is room, the driving
     * personality.
     */
    private fun drawMonitor(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        val bounds = RectF(rect)
        val showBall = snapshot.hudSections.showConfidenceBall
        val gap = 10f * u
        val circles = (if (snapshot.dmSeen) 1 else 0) + (if (showBall) 1 else 0)
        val r = min(bounds.height(), (bounds.width() - gap * (circles - 1)) / circles.coerceAtLeast(1)) / 2f
        val circlesW = circles * 2 * r + (circles - 1).coerceAtLeast(0) * gap

        val personality = snapshot.personality?.takeIf { snapshot.hudLayout == HudLayout.FULL }
        textPaint.typeface = typefaceBold
        textPaint.textSize = HudLayoutPlan.DETAIL_TEXT * u
        val chipW = personality?.let { textPaint.measureText(it.label) + 64f * u } ?: 0f
        val showChip = chipW > 0f && circlesW + gap + chipW <= bounds.width()
        // Next to the video the group is centred; on top of it, it stays in the corner.
        val total = circlesW + if (showChip) gap + chipW else 0f
        var x = if (RectF.intersects(bounds, videoRect)) bounds.left else bounds.centerX() - total / 2f
        if (snapshot.driverSide == DriverSide.RIGHT && RectF.intersects(bounds, videoRect)) x = bounds.right - total
        val cy = bounds.centerY()
        if (snapshot.dmSeen) {
            drawDriverMonitor(canvas, x + r, cy, r, u, snapshot)
            x += 2 * r + gap
        }
        if (showBall) {
            drawConfidenceBall(canvas, x + r, cy, r, u, snapshot)
            x += 2 * r + gap
        }
        if (showChip && personality != null) {
            val h = min(bounds.height(), 44f * u)
            noteRect.set(x, cy - h / 2f, x + chipW, cy + h / 2f)
            drawPersonalityChip(canvas, noteRect, u, personality)
        }
    }

    private fun drawDriverMonitor(canvas: Canvas, cx: Float, cy: Float, r: Float, u: Float, snapshot: OpenpilotUiSnapshot) {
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

        val stroke = 4f * u
        arcRect.set(cx - r + stroke / 2, cy - r + stroke / 2, cx + r - stroke / 2, cy + r - stroke / 2)
        strokePaint.strokeWidth = stroke
        strokePaint.color = 0x33FFFFFF
        canvas.drawArc(arcRect, 0f, 360f, false, strokePaint)

        // Awareness ring
        strokePaint.color = accent
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(arcRect, -90f, (360.0 * snapshot.dmAwareness).toFloat(), false, strokePaint)

        // 100-degree rotating head-pose cone when actively monitoring
        if ((snapshot.isEngaged || snapshot.dmIsActiveMode) && snapshot.dmFaceDetected) {
            val attentive = snapshot.dmAwareness >= 0.95 && !snapshot.dmDistracted
            strokePaint.color = if (attentive) 0xFF00FF40.toInt() else 0xFFFF7300.toInt()
            strokePaint.strokeWidth = stroke
            arcRect.set(cx - r * 0.80f, cy - r * 0.80f, cx + r * 0.80f, cy + r * 0.80f)
            canvas.drawArc(arcRect, (snapshot.dmRotationDeg - 180.0).toFloat() - 50f, 100f, false, strokePaint)
        }
        strokePaint.strokeCap = Paint.Cap.BUTT

        fillPaint.color = accent
        canvas.drawCircle(cx, cy - r * 0.18f, r * 0.23f, fillPaint)
        arcRect.set(cx - r * 0.44f, cy + r * 0.12f, cx + r * 0.44f, cy + r * 0.88f)
        canvas.drawArc(arcRect, 180f, 180f, true, fillPaint)
    }

    private fun drawConfidenceBall(canvas: Canvas, cx: Float, cy: Float, r: Float, u: Float, snapshot: OpenpilotUiSnapshot) {
        val live = snapshot.isEngaged || snapshot.confidenceSeen
        fillPaint.shader = null
        fillPaint.color = if (live) 0xE6101010.toInt() else 0x66101010
        canvas.drawCircle(cx, cy, r, fillPaint)

        strokePaint.color = if (live) 0x2EFFFFFF else 0x1AFFFFFF
        strokePaint.strokeWidth = 2f * u
        canvas.drawCircle(cx, cy, r * 0.80f, strokePaint)
        if (!live) return

        val conf = snapshot.modelConfidence.coerceIn(0.0, 1.0).toFloat()
        val dotR = r * (0.16f + 0.52f * conf)
        val (topColor, bottomColor) = when {
            conf > 0.5f -> 0xFF00FFCC.toInt() to 0xFF00FF26.toInt()
            conf > 0.2f -> 0xFFFFC800.toInt() to 0xFFFF7300.toInt()
            else -> 0xFFFF0015.toInt() to 0xFFFF0059.toInt()
        }
        fillPaint.shader = LinearGradient(cx, cy - dotR, cx, cy + dotR, topColor, bottomColor, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, dotR, fillPaint)
        fillPaint.shader = null
    }

    private fun drawPersonalityChip(canvas: Canvas, rect: RectF, u: Float, personality: DrivingPersonality) {
        drawCard(canvas, rect, u, radius = rect.height() / 2f)
        val barW = 5f * u
        for (i in 0 until 3) {
            val bh = (9f + i * 5.5f) * u
            fillPaint.color = if (i < personality.bars) 0xFFE8EEF2.toInt() else 0x44FFFFFF
            val bx = rect.left + 16f * u + i * (barW + 3f * u)
            canvas.drawRoundRect(bx, rect.centerY() + 10f * u - bh, bx + barW, rect.centerY() + 10f * u, 1.5f * u, 1.5f * u, fillPaint)
        }
        textPaint.typeface = typefaceBold
        val size = HudLayoutPlan.DETAIL_TEXT * u
        drawText(canvas, personality.label, rect.left + 48f * u, rect.centerY(), size, size, rect.width(), 0xFFE8EEF2.toInt(), Paint.Align.LEFT)
    }

    /** Slim vertical gauge of longitudinal acceleration: green = throttle, red = braking. */
    private fun drawAccelGauge(canvas: Canvas, rect: RectF, u: Float, snapshot: OpenpilotUiSnapshot) {
        val trackW = 8f * u
        val x = rect.centerX() - trackW / 2f
        val mid = rect.centerY()
        fillPaint.shader = null
        fillPaint.color = 0x80000000.toInt()
        canvas.drawRoundRect(x, rect.top, x + trackW, rect.bottom, trackW / 2f, trackW / 2f, fillPaint)

        val a = snapshot.effectiveAccelMs2.coerceIn(-3.5, 2.0)
        if (abs(a) > 0.03) {
            val half = rect.height() / 2f
            val len = if (a >= 0) (a / 2.0).toFloat() * half else (-a / 3.5).toFloat() * half
            fillPaint.color = if (a >= 0) 0xFF5EE08B.toInt() else 0xFFFF5252.toInt()
            canvas.drawRoundRect(x, if (a >= 0) mid - len else mid, x + trackW, if (a >= 0) mid else mid + len, trackW / 2f, trackW / 2f, fillPaint)
        }
        fillPaint.color = Color.WHITE
        canvas.drawRect(rect.left + u, mid - u, rect.right - u, mid + u, fillPaint)
    }

    /** Curved steering torque arc with optional EVPilot Lane Guard ticks & push band. */
    private fun drawCurvedTorqueArc(canvas: Canvas, rect: RectF, u: Float, snapshot: OpenpilotUiSnapshot) {
        val chordHalf = min(110f * u, rect.width() / 2f - 26f * u)
        val radius = chordHalf * 4.8f
        val halfSpanDeg = Math.toDegrees(asin((chordHalf / radius).toDouble())).toFloat()
        val cx = rect.centerX()
        val cy = rect.top + 17f * u + radius
        val thick = 12f * u
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeWidth = thick
        strokePaint.color = 0x661E242E
        canvas.drawArc(arcRect, -90f - halfSpanDeg, halfSpanDeg * 2f, false, strokePaint)

        // Graduation ticks if Lane Guard is active
        val showLg = snapshot.showsLaneGuard
        if (showLg) {
            strokePaint.color = 0x99FFFFFF.toInt()
            strokePaint.strokeWidth = thick * 0.14f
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
            strokePaint.strokeWidth = thick * 0.16f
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
            strokePaint.strokeWidth = thick * 0.15f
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

    private class Row(val key: String, val value: String, val color: Int)

    private fun steeringRows(snapshot: OpenpilotUiSnapshot): List<Row> {
        val (mode, color) = when (snapshot.effectiveSteeringMode) {
            LateralSteeringMode.ANGLE -> "ANGLE" to 0xFF3ADB6D.toInt()
            LateralSteeringMode.TORQUE -> "TORQUE" to COLOR_TORQUE_BLUE
            null -> "OFF" to 0xFF8A949E.toInt()
        }
        return listOf(
            Row("STEER", mode, color),
            Row("TARGET", if (snapshot.latActive) formatAngle(snapshot.targetSteeringAngleDeg) else "–", Color.WHITE),
            Row("ACTUAL", formatAngle(snapshot.steeringAngleDeg), Color.WHITE),
        )
    }

    private fun leadRows(snapshot: OpenpilotUiSnapshot): List<Row> {
        val lead = snapshot.leadOne?.takeIf { it.status }
        if (lead == null) {
            val dim = 0xFF8A949E.toInt()
            return listOf(Row("GAP", "– –", dim), Row("REL", "– –", dim), Row("LEAD", "– –", dim))
        }
        val gap = snapshot.leadTimeGapSec
        val gapColor = when {
            gap != null && gap < 0.8 -> 0xFFFF5A5A.toInt()
            gap != null && gap < 1.4 -> 0xFFFF9A3C.toInt()
            else -> 0xFF3ADB6D.toInt()
        }
        val unit = if (snapshot.isMetric) "km/h" else "mph"
        val relative = (lead.vRel * snapshot.speedConv).roundToInt()
        val speed = max(0.0, (snapshot.vEgo + lead.vRel) * snapshot.speedConv).roundToInt()
        // Takes the place of the relative speed, because an extra row would push other information off the screen.
        val closing = snapshot.leadTtcSec?.takeIf { snapshot.hudSections.showClosingTtc }?.let { ttc ->
            val color = when {
                ttc <= 2.5 -> 0xFFFF5A5A.toInt()
                ttc <= 4.5 -> 0xFFFF9A3C.toInt()
                else -> COLOR_LAT_CYAN
            }
            Row("TTC", "${String.format(Locale.US, "%.1f", ttc)} s", color)
        }
        return listOf(
            Row("GAP", if (gap != null) "${String.format(Locale.US, "%.1f", gap)} s" else "–", gapColor),
            closing ?: Row("REL", "${if (relative > 0) "+" else ""}$relative $unit", Color.WHITE),
            Row("LEAD", "$speed $unit", Color.WHITE),
        )
    }

    /** A small table: names on the left, values on the right. */
    private fun drawRows(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, rows: List<Row>) {
        val u = plan.unit
        drawCard(canvas, rect, u)
        val pad = 12f * u
        val rowH = (rect.height() - pad) / rows.size
        textPaint.typeface = typefaceBold
        for ((i, row) in rows.withIndex()) {
            val y = rect.top + pad / 2f + rowH * (i + 0.5f)
            val half = (rect.width() - 2 * pad) / 2f
            drawText(canvas, row.key, rect.left + pad, y, 17f * u, plan.minDetail, half, 0xFF9BA6B8.toInt(), Paint.Align.LEFT)
            drawText(canvas, row.value, rect.right - pad, y, 22f * u, plan.minDetail, half * 1.2f, row.color, Paint.Align.RIGHT)
        }
    }

    private fun clockText(snapshot: OpenpilotUiSnapshot): String {
        val nowMs = timeProvider()
        val minute = nowMs / 60_000L
        if (minute != cachedClockMinute || snapshot.clockMode != cachedClockMode) {
            val fmt = if (snapshot.clockMode == ClockMode.HOUR_24) clockFmt24 else clockFmt12
            clockDate.time = nowMs
            cachedClockStr = fmt.format(clockDate)
            cachedClockMinute = minute
            cachedClockMode = snapshot.clockMode
        }
        return cachedClockStr
    }

    /** One line about the comma itself. Shows as many facts as stay readable, most useful first. */
    private fun drawBottomBar(canvas: Canvas, rect: RectF, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot) {
        val u = plan.unit
        drawCard(canvas, rect, u, radius = 10f * u)
        val seen = snapshot.deviceSeen
        val calibrated = snapshot.calStatus == "calibrated"
        val cells = ArrayList<Row>(9)
        if (snapshot.clockMode != ClockMode.OFF) cells += Row("", clockText(snapshot), Color.WHITE)
        cells += Row("GEAR", formatGear(snapshot.gearShifter), Color.WHITE)
        cells += Row("CPU", if (snapshot.cpuTempC > 0.0) "${snapshot.cpuTempC.roundToInt()}°C" else "–", Color.WHITE)
        cells += Row(WIFI_CELL, "", Color.WHITE)
        cells += Row("CAL", if (calibrated) "100%" else "${snapshot.calPerc}%", if (calibrated) 0xFF3ADB6D.toInt() else 0xFFFF9A3C.toInt())
        if (snapshot.liveTrip.active || snapshot.isAnyAssisted) {
            val color = when {
                snapshot.comfortScore >= 85 -> 0xFF3ADB6D.toInt()
                snapshot.comfortScore >= 70 -> COLOR_LAT_CYAN
                snapshot.comfortScore >= 50 -> 0xFFFF9A3C.toInt()
                else -> 0xFFFF5252.toInt()
            }
            cells += Row("CMFT", "${snapshot.comfortScore}", color)
        }
        cells += Row("MEM", if (seen && snapshot.memoryUsagePercent > 0) "${snapshot.memoryUsagePercent}%" else "–", Color.WHITE)
        cells += Row("DISK", if (seen) "${(100.0 - snapshot.freeSpacePercent).roundToInt()}%" else "–", Color.WHITE)
        cells += Row("PWR", if (seen && snapshot.powerDrawW > 0.0) "${String.format(Locale.US, "%.1f", snapshot.powerDrawW)}W" else "–", Color.WHITE)
        if (snapshot.sunnypilotDetected && snapshot.spModel.activeName.isNotEmpty()) {
            val name = snapshot.spModel.activeName.let { if (it.length > 10) it.take(9) + "…" else it }
            cells += Row("MDL", name, COLOR_LAT_CYAN)
        }

        textPaint.typeface = typefaceBold
        textPaint.textSize = HudLayoutPlan.DETAIL_TEXT * u
        val space = textPaint.measureText(" ")
        fun widthOf(cell: Row) = when {
            cell.key == WIFI_CELL -> 28f * u
            cell.key.isEmpty() -> textPaint.measureText(cell.value)
            else -> textPaint.measureText(cell.key) + space + textPaint.measureText(cell.value)
        }
        val gap = 22f * u
        val shown = ArrayList<Row>(cells.size)
        var used = 0f
        for (cell in cells) {
            val w = widthOf(cell) + gap
            if (used + w > rect.width()) break
            shown += cell
            used += w
        }
        val spare = (rect.width() - used) / shown.size.coerceAtLeast(1)
        val y = rect.centerY() + textPaint.textSize * 0.35f
        var x = rect.left + (gap + spare) / 2f
        textPaint.textAlign = Paint.Align.LEFT
        for (cell in shown) {
            if (cell.key == WIFI_CELL) {
                drawWifiBars(canvas, x + 14f * u, rect.centerY(), u, snapshot.networkStrengthBars)
            } else {
                var valueX = x
                if (cell.key.isNotEmpty()) {
                    textPaint.color = 0xFF9A9A9A.toInt()
                    canvas.drawText(cell.key, x, y, textPaint)
                    valueX += textPaint.measureText(cell.key) + space
                }
                textPaint.color = cell.color
                canvas.drawText(cell.value, valueX, y, textPaint)
            }
            x += widthOf(cell) + gap + spare
        }
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawWifiBars(canvas: Canvas, cx: Float, cy: Float, u: Float, activeBars: Int) {
        val barW = 5f * u
        val gap = 2f * u
        val startX = cx - (4 * barW + 3 * gap) / 2f
        fillPaint.shader = null
        for (i in 0 until 4) {
            val h = (5f + i * 3.7f) * u
            fillPaint.color = if (i < activeBars) 0xFF3ADB6D.toInt() else 0x44FFFFFF
            val bx = startX + i * (barW + gap)
            canvas.drawRoundRect(bx, cy + 8f * u - h, bx + barW, cy + 8f * u, u, u, fillPaint)
        }
    }

    private fun connectionTitle(snapshot: OpenpilotUiSnapshot): String = when (snapshot.phase) {
        ConnectionPhase.DISCOVERING -> if (snapshot.overBluetooth) "Searching for comma over Bluetooth…" else "Searching for comma on Wi-Fi…"
        ConnectionPhase.CONNECTING -> if (snapshot.overBluetooth) "Connecting to comma over Bluetooth…" else "Connecting to ${snapshot.activeHost ?: "comma"}:${snapshot.activePort}…"
        else -> "Waiting for openpilot stream…"
    }

    private fun drawConnectingOverlay(canvas: Canvas, plan: HudLayoutPlan, snapshot: OpenpilotUiSnapshot, note: String?) {
        val u = plan.unit
        val area = plan.area
        val maxW = area.width - 24f * u
        textPaint.typeface = typefaceNormal
        val size = 32f * u
        val title = note ?: connectionTitle(snapshot)
        val lines = HudText.wrap(title, maxW) { textPaint.textSize = size; textPaint.measureText(it) } ?: listOf(title)
        val topology = snapshot.topologySummary
        val room = area.height - 24f * u - lines.size * 40f * u - (if (topology.isEmpty()) 0f else 30f * u)
        val logs = snapshot.connectionLog.takeLast((room / (26f * u)).toInt().coerceIn(0, 6))
        var y = area.centerY - (lines.size * 40f * u + (if (topology.isEmpty()) 0f else 30f * u) + logs.size * 26f * u) / 2f + 20f * u
        for (line in lines) {
            drawText(canvas, line, area.centerX, y, size, plan.minDetail, maxW, 0xDDFFFFFF.toInt())
            y += 40f * u
        }
        if (topology.isNotEmpty()) {
            val warn = topology.contains("P2P only", ignoreCase = true) || topology.contains("No local Wi-Fi", ignoreCase = true)
            textPaint.typeface = typefaceBold
            val color = if (warn) 0xFFFFCA28.toInt() else 0xFF80D8A6.toInt()
            drawText(canvas, topology, area.centerX, y, 20f * u, plan.minDetail, maxW, color)
            y += 30f * u
        }
        textPaint.typeface = typefaceMonoNormal
        for (line in logs) {
            drawText(canvas, line, area.centerX, y, HudLayoutPlan.DETAIL_TEXT * u, plan.minDetail, maxW, 0x88FFFFFF.toInt())
            y += 26f * u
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
        /** Calm surface around the video. */
        private const val BACKGROUND = 0xFF0B0E14.toInt()
        private const val FROZEN_AFTER_MS = 3_000L
        private const val WIFI_CELL = "WI-FI"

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
