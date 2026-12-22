package ai.comma.auto.ui

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.LateralSteeringMode
import ai.comma.auto.model.LinkQualityGrade
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * RiView-inspired 4-card live telemetry dashboard with mini PiP road camera window:
 * - STEERING (mode badge, target/actual deg, rate/torque/lat accel, -360..+360 scale, 10s trace)
 * - LIVE CAMERA (embedded PiP view via OpenpilotCanvasRenderer)
 * - LONGITUDINAL (cmd/actual accel, pedals, personality/source, 10s trace)
 * - LEAD (distance, 0..3s gap bar, rel speed, lead speed, RADAR/VISION chip)
 * - DRIVER & ROAD (DM awareness, model confidence, 4 lane line bars, road edges, CPU/MEM/DISK/PWR/CAL/GEAR)
 */
class DetailsDashboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val pipRenderer = OpenpilotCanvasRenderer()
    private var orchestrator: CommaConnectionOrchestrator? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val tracePath = Path()
    private val clipPath = Path()
    private val typefaceBold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    private val typefaceNormal = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    private val typefaceMonoBold = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

    private val stateListener: () -> Unit = {
        if (visibility == View.VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    private val frameListener: () -> Unit = {
        if (visibility == View.VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    fun bind(orchestrator: CommaConnectionOrchestrator) {
        this.orchestrator?.uiState?.removeListener(stateListener)
        this.orchestrator?.uiState?.removeFrameListener(frameListener)
        this.orchestrator = orchestrator
        orchestrator.uiState.addListener(stateListener)
        orchestrator.uiState.addFrameListener(frameListener)
        invalidate()
    }

    fun unbind() {
        orchestrator?.uiState?.removeListener(stateListener)
        orchestrator?.uiState?.removeFrameListener(frameListener)
        orchestrator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val orch = orchestrator ?: return
        val snap = orch.uiState.snapshot()
        val videoBmp = orch.currentVideoBitmap()
        renderSnapshot(canvas, width.toFloat(), height.toFloat(), snap, videoBmp)
    }

    fun renderSnapshot(
        canvas: Canvas,
        w: Float,
        h: Float,
        snap: OpenpilotUiSnapshot,
        videoBmp: Bitmap?,
    ) {
        drawCards(canvas, w, h, snap, videoBmp)
        val live = snap.phase == ConnectionPhase.DEMO_SIMULATION || (snap.isConnected && !snap.telemetryStale)
        if (!live && w > 0f && h > 0f) drawNotLiveBanner(canvas, w, h, snap)
    }

    /** Old numbers must not look current, so dim the cards and say why. */
    private fun drawNotLiveBanner(canvas: Canvas, w: Float, h: Float, snap: OpenpilotUiSnapshot) {
        fillPaint.color = 0xCC06090F.toInt()
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        textPaint.typeface = typefaceBold
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = 0xFFFFFFFF.toInt()
        textPaint.textSize = min(w, h) * 0.06f
        canvas.drawText(if (snap.isConnected) "Data paused" else "Not connected", w / 2f, h / 2f, textPaint)
    }

    private fun drawCards(canvas: Canvas, w: Float, h: Float, snap: OpenpilotUiSnapshot, videoBmp: Bitmap?) {
        canvas.drawColor(BG_COLOR)
        if (w <= 0f || h <= 0f) return

        val pad = min(w, h) * 0.024f
        val gap = pad * 0.7f
        val landscape = w >= h * 1.15f

        if (landscape) {
            val topH = (h - pad * 2f - gap) * 0.45f
            val botH = (h - pad * 2f - gap) - topH
            val camW = min((w - pad * 2f - gap) * 0.42f, topH * 16f / 9f)
            val steerW = (w - pad * 2f - gap) - camW

            val steerRect = RectF(pad, pad, pad + steerW, pad + topH)
            val camRect = RectF(steerRect.right + gap, pad, w - pad, pad + topH)

            val row2Top = steerRect.bottom + gap
            val cardW = (w - pad * 2f - gap * 2f) / 3f
            val longRect = RectF(pad, row2Top, pad + cardW, row2Top + botH)
            val leadRect = RectF(longRect.right + gap, row2Top, longRect.right + gap + cardW, row2Top + botH)
            val driverRect = RectF(leadRect.right + gap, row2Top, w - pad, row2Top + botH)

            drawSteeringCard(canvas, steerRect, snap)
            drawMiniCameraCard(canvas, camRect, snap, videoBmp)
            drawLongitudinalCard(canvas, longRect, snap)
            drawLeadCard(canvas, leadRect, snap)
            drawDriverAndRoadCard(canvas, driverRect, snap)
        } else {
            val innerW = w - pad * 2f
            val camH = (innerW * 9f / 16f).coerceAtMost(h * 0.24f)
            val remH = (h - pad * 2f - gap * 4f - camH).coerceAtLeast(200f)
            val cardH = remH / 4f
            var y = pad
            drawMiniCameraCard(canvas, RectF(pad, y, w - pad, y + camH), snap, videoBmp)
            y += camH + gap
            drawSteeringCard(canvas, RectF(pad, y, w - pad, y + cardH), snap)
            y += cardH + gap
            drawLongitudinalCard(canvas, RectF(pad, y, w - pad, y + cardH), snap)
            y += cardH + gap
            drawLeadCard(canvas, RectF(pad, y, w - pad, y + cardH), snap)
            y += cardH + gap
            drawDriverAndRoadCard(canvas, RectF(pad, y, w - pad, min(h - pad, y + cardH)), snap)
        }
    }

    private fun drawMiniCameraCard(
        canvas: Canvas,
        rect: RectF,
        snap: OpenpilotUiSnapshot,
        videoBmp: Bitmap?,
    ) {
        val radius = min(rect.width(), rect.height()) * 0.06f
        drawCardShell(canvas, rect, radius)

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        canvas.translate(rect.left, rect.top)
        pipRenderer.render(
            canvas = canvas,
            width = rect.width().roundToInt().coerceAtLeast(1),
            height = rect.height().roundToInt().coerceAtLeast(1),
            visibleArea = null,
            snapshot = snap,
            videoBitmap = videoBmp,
            showTelemetryBadges = false,
            isPipMode = true,
        )
        canvas.restore()

        strokePaint.color = CARD_BORDER
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    private fun drawSteeringCard(canvas: Canvas, rect: RectF, snap: OpenpilotUiSnapshot) {
        val u = (min(rect.width(), rect.height()) / 260f).coerceIn(0.45f, 1.5f)
        drawCardShell(canvas, rect, 16f * u)

        val (modeText, modeColor) = when (snap.effectiveSteeringMode) {
            LateralSteeringMode.ANGLE -> "ANGLE" to COLOR_GREEN
            LateralSteeringMode.TORQUE -> "TORQUE" to COLOR_BLUE
            null -> "OFF" to COLOR_DIM
        }
        val contentTop = drawCardHeader(canvas, rect, u, "STEERING", modeText, modeColor)
        val pad = 16f * u
        val innerL = rect.left + pad
        val innerR = rect.right - pad
        val innerW = innerR - innerL

        // Left stats column + right trace graph
        val statsW = innerW * 0.48f
        val graphL = innerL + statsW + 14f * u
        val scaleH = 38f * u
        val scaleTop = rect.bottom - pad - scaleH

        // Target & Actual big KPIs
        val targetStr = if (snap.latActive) formatDeg(snap.targetSteeringAngleDeg) else "–"
        val actualStr = formatDeg(snap.steeringAngleDeg)
        drawBigKpi(canvas, innerL, contentTop, statsW * 0.48f, u, "TARGET", targetStr, Color.WHITE)
        drawBigKpi(canvas, innerL + statsW * 0.52f, contentTop, statsW * 0.48f, u, "ACTUAL", actualStr, COLOR_BLUE)

        val kvY1 = contentTop + 56f * u
        val kvY2 = kvY1 + 22f * u
        drawKvRow(canvas, innerL, kvY1, statsW * 0.48f, u, "Rate", "${String.format(Locale.US, "%.1f", snap.steeringRateDeg)}°/s", Color.WHITE)
        drawKvRow(canvas, innerL + statsW * 0.52f, kvY1, statsW * 0.48f, u, "Torque", if (snap.latActive) "${(snap.torqueOutput * 100).roundToInt()}%" else "–", Color.WHITE)
        drawKvRow(canvas, innerL, kvY2, statsW * 0.48f, u, "Driver", String.format(Locale.US, "%.1f", snap.steeringTorque), Color.WHITE)
        val latStr = if (snap.latActive) "${String.format(Locale.US, "%.1f", snap.latAccelWant)}/${String.format(Locale.US, "%.1f", snap.latAccelGot)}" else "–"
        drawKvRow(canvas, innerL + statsW * 0.52f, kvY2, statsW * 0.48f, u, "Lat m/s²", latStr, COLOR_CYAN)

        // 10s lateral accel dual trace + 2D G-Force Friction Circle
        val plotTop = contentTop + 4f * u
        val plotBottom = (scaleTop - 12f * u).coerceAtLeast(contentTop + 56f * u)
        val plotTotalW = (innerR - graphL).coerceAtLeast(80f * u)
        val gGap = 10f * u
        val gBoxW = (plotTotalW * 0.32f).coerceIn(64f * u, 136f * u)
        val traceRight = (innerR - gBoxW - gGap).coerceAtLeast(graphL + 60f * u)
        val graphRect = RectF(graphL, plotTop, traceRight, plotBottom)
        drawDualTraceChart(
            canvas = canvas,
            rect = graphRect,
            u = u,
            title = "LAT ACCEL (10s)",
            seriesA = snap.latAccelWantHistory,
            colorA = Color.WHITE,
            seriesB = snap.latAccelGotHistory,
            colorB = COLOR_BLUE,
            minSpan = 3.5f,
        )

        val gRect = RectF(traceRight + gGap, plotTop, innerR, plotBottom)
        drawGForceCircle(canvas, gRect, u, snap)

        // Full-turn -360..+360 scale bar across bottom
        drawSteeringAngleScale(
            canvas = canvas,
            rect = RectF(innerL, scaleTop, innerR, scaleTop + scaleH),
            u = u,
            targetDeg = if (snap.latActive) snap.targetSteeringAngleDeg else null,
            actualDeg = snap.steeringAngleDeg,
        )
    }

    private fun drawGForceCircle(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        snap: OpenpilotUiSnapshot,
    ) {
        fillPaint.color = TRACE_BG
        canvas.drawRoundRect(rect, 10f * u, 10f * u, fillPaint)
        strokePaint.color = 0x18FFFFFF
        strokePaint.strokeWidth = 1.5f
        canvas.drawRoundRect(rect, 10f * u, 10f * u, strokePaint)

        textPaint.typeface = typefaceBold
        textPaint.textSize = max(8f, 9.5f * u)
        textPaint.color = COLOR_LABEL
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("G-FORCE", rect.centerX(), rect.top + 13f * u, textPaint)

        val availH = (rect.height() - 32f * u).coerceAtLeast(24f)
        val availW = (rect.width() - 16f * u).coerceAtLeast(24f)
        val radius = min(availW, availH) * 0.45f
        val cx = rect.centerX()
        val cy = rect.top + 16f * u + availH * 0.5f
        val maxG = 0.6f

        strokePaint.color = 0x26FFFFFF
        strokePaint.strokeWidth = 1.2f
        canvas.drawCircle(cx, cy, radius, strokePaint)
        canvas.drawCircle(cx, cy, radius * (0.30f / maxG), strokePaint)
        canvas.drawLine(cx - radius, cy, cx + radius, cy, strokePaint)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, strokePaint)

        val latH = snap.gForceLatHistory
        val longH = snap.gForceLongHistory
        val count = min(latH.size, longH.size)
        for (i in 0 until count) {
            val frac = (i + 1f) / count.toFloat()
            var px = (latH[i] / maxG).coerceIn(-0.92f, 0.92f)
            var py = (-longH[i] / maxG).coerceIn(-0.92f, 0.92f)
            val m = hypot(px, py)
            if (m > 0.92f) {
                px *= 0.92f / m
                py *= 0.92f / m
            }
            fillPaint.color = Color.argb((frac * 95f).roundToInt(), 0, 229, 255)
            canvas.drawCircle(cx + px * radius, cy + py * radius, max(1.5f, 2.2f * u), fillPaint)
        }

        var gx = snap.lateralG.toFloat() / maxG
        var gy = -snap.longitudinalG.toFloat() / maxG
        val gMag = hypot(gx, gy)
        if (gMag > 0.90f) {
            gx *= 0.90f / gMag
            gy *= 0.90f / gMag
        }
        val totalG = snap.totalG
        val dotColor = when {
            totalG > 0.45 -> COLOR_RED
            totalG > 0.25 -> COLOR_ORANGE
            else -> COLOR_GREEN
        }
        fillPaint.color = Color.argb(68, Color.red(dotColor), Color.green(dotColor), Color.blue(dotColor))
        canvas.drawCircle(cx + gx * radius, cy + gy * radius, max(4f, 8f * u), fillPaint)
        fillPaint.color = dotColor
        canvas.drawCircle(cx + gx * radius, cy + gy * radius, max(2.5f, 4.5f * u), fillPaint)

        textPaint.typeface = typefaceMonoBold
        textPaint.textSize = max(8.5f, 10.5f * u)
        textPaint.color = Color.WHITE
        canvas.drawText(String.format(Locale.US, "%.2fG", totalG), rect.centerX(), rect.bottom - 5f * u, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawSteeringAngleScale(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        targetDeg: Double?,
        actualDeg: Double,
    ) {
        val barH = 12f * u
        val barTop = rect.centerY()
        val track = RectF(rect.left, barTop, rect.right, barTop + barH)
        fillPaint.color = 0xFF23262B.toInt()
        canvas.drawRoundRect(track, barH / 2f, barH / 2f, fillPaint)

        val cx = track.centerX()
        fun degToX(deg: Double): Float {
            val frac = (deg / 360.0).coerceIn(-1.0, 1.0).toFloat()
            return cx + frac * (track.width() * 0.5f)
        }

        // Actual steering bar from center
        val ax = degToX(actualDeg)
        fillPaint.color = COLOR_BLUE
        val actualRect = if (ax >= cx) RectF(cx, track.top, ax, track.bottom) else RectF(ax, track.top, cx, track.bottom)
        canvas.drawRoundRect(actualRect, barH / 2f, barH / 2f, fillPaint)

        // Center detent
        fillPaint.color = 0x88FFFFFF.toInt()
        canvas.drawRect(cx - 1.5f * u, track.top - 3f * u, cx + 1.5f * u, track.bottom + 3f * u, fillPaint)

        // Target triangle marker above bar
        if (targetDeg != null) {
            val tx = degToX(targetDeg)
            val triSz = 6.5f * u
            tracePath.reset()
            tracePath.moveTo(tx, track.top - 2f * u)
            tracePath.lineTo(tx - triSz, track.top - 2f * u - triSz * 1.4f)
            tracePath.lineTo(tx + triSz, track.top - 2f * u - triSz * 1.4f)
            tracePath.close()
            fillPaint.color = Color.WHITE
            canvas.drawPath(tracePath, fillPaint)
        }

        textPaint.typeface = typefaceBold
        textPaint.textSize = max(9f, 10.5f * u)
        textPaint.color = COLOR_LABEL
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("-360°", rect.left, rect.top + 11f * u, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("STEERING ANGLE", cx, rect.top + 11f * u, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("+360°", rect.right, rect.top + 11f * u, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawLongitudinalCard(canvas: Canvas, rect: RectF, snap: OpenpilotUiSnapshot) {
        val u = (min(rect.width(), rect.height()) / 240f).coerceIn(0.45f, 1.5f)
        drawCardShell(canvas, rect, 16f * u)

        val (badge, color) = when {
            snap.scc.visionActive -> "SCC-V" to COLOR_CYAN
            snap.scc.mapActive -> "SCC-M" to COLOR_CYAN
            snap.isMadsLatOnly -> "MADS" to COLOR_CYAN
            snap.isStockAccLong -> "STOCK" to COLOR_CYAN
            snap.autospeedActive && snap.isEngaged -> "AUTO 1.0" to COLOR_GREEN
            snap.isEngaged -> "ENGAGED" to COLOR_GREEN
            else -> "STANDBY" to COLOR_DIM
        }
        val top = drawCardHeader(canvas, rect, u, "LONGITUDINAL", badge, color)
        val pad = 16f * u
        val innerL = rect.left + pad
        val innerR = rect.right - pad
        val innerW = innerR - innerL

        val cmdVal = if (snap.longActive) String.format(Locale.US, "%+.2f", snap.actuatorsAccel) else "–"
        val actVal = String.format(Locale.US, "%+.2f", snap.aEgo)
        drawBigKpi(canvas, innerL, top, innerW * 0.48f, u, "CMD m/s²", cmdVal, COLOR_GREEN)
        drawBigKpi(canvas, innerL + innerW * 0.52f, top, innerW * 0.48f, u, "ACTUAL m/s²", actVal, COLOR_ORANGE)

        val kvY = top + 56f * u
        val pedalStr = when {
            snap.brakePressed -> "BRAKE"
            snap.gasPressed -> "GAS"
            else -> "NONE"
        }
        val pedalColor = if (snap.brakePressed) COLOR_RED else if (snap.gasPressed) COLOR_ORANGE else Color.WHITE
        val profileText = buildString {
            append(snap.personality?.label ?: "–")
            if (snap.icbm.available && snap.icbm.state != "inactive") {
                append(" • ICBM")
            }
        }
        drawKvRow(canvas, innerL, kvY, innerW * 0.48f, u, "Pedal", pedalStr, pedalColor)
        drawKvRow(canvas, innerL + innerW * 0.52f, kvY, innerW * 0.48f, u, "Profile", profileText, Color.WHITE)

        val graphTop = kvY + 26f * u
        val graphRect = RectF(innerL, graphTop, innerR, (rect.bottom - pad).coerceAtLeast(graphTop + 44f * u))
        drawDualTraceChart(
            canvas = canvas,
            rect = graphRect,
            u = u,
            title = "ACCEL CMD vs ACTUAL (10s)",
            seriesA = snap.accelCmdHistory,
            colorA = COLOR_GREEN,
            seriesB = snap.accelActualHistory,
            colorB = COLOR_ORANGE,
            minSpan = 3.0f,
        )
    }

    private fun drawLeadCard(canvas: Canvas, rect: RectF, snap: OpenpilotUiSnapshot) {
        val u = (min(rect.width(), rect.height()) / 240f).coerceIn(0.45f, 1.5f)
        drawCardShell(canvas, rect, 16f * u)

        val lead = snap.leadOne?.takeIf { it.status }
        val (badge, badgeColor) = when {
            lead == null -> "NONE" to COLOR_DIM
            lead.radar -> "RADAR" to COLOR_CYAN
            else -> "VISION" to COLOR_GREEN
        }
        val top = drawCardHeader(canvas, rect, u, "LEAD", badge, badgeColor)
        val pad = 16f * u
        val innerL = rect.left + pad
        val innerR = rect.right - pad
        val innerW = innerR - innerL

        val distStr = lead?.let { "${it.dRel.roundToInt()} m" } ?: "–"
        val gapSec = lead?.let { if (snap.vEgo > 0.5) it.dRel / snap.vEgo else null }
        val gapStr = gapSec?.let { "${String.format(Locale.US, "%.1f", it)} s" } ?: "–"
        val gapColor = when {
            gapSec == null -> COLOR_DIM
            gapSec < 0.8 -> COLOR_RED
            gapSec < 1.4 -> COLOR_ORANGE
            else -> COLOR_GREEN
        }

        drawBigKpi(canvas, innerL, top, innerW * 0.48f, u, "DISTANCE", distStr, Color.WHITE)
        drawBigKpi(canvas, innerL + innerW * 0.52f, top, innerW * 0.48f, u, "TIME GAP", gapStr, gapColor)

        // 0..3.0s Gap bar
        val barTop = top + 64f * u
        val barH = 14f * u
        val track = RectF(innerL, barTop, innerR, barTop + barH)
        fillPaint.color = 0xFF23262B.toInt()
        canvas.drawRoundRect(track, barH / 2f, barH / 2f, fillPaint)
        if (gapSec != null) {
            val frac = (gapSec / 3.0).coerceIn(0.0, 1.0).toFloat()
            fillPaint.color = gapColor
            canvas.drawRoundRect(RectF(track.left, track.top, track.left + track.width() * frac, track.bottom), barH / 2f, barH / 2f, fillPaint)
        }
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(9f, 10.5f * u)
        textPaint.color = COLOR_LABEL
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("0s", innerL, barTop + barH + 14f * u, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("3.0s", innerR, barTop + barH + 14f * u, textPaint)
        textPaint.textAlign = Paint.Align.LEFT

        val unitStr = if (snap.isMetric) "km/h" else "mph"
        val relStr = if (lead != null) {
            val rel = (lead.vRel * snap.speedConv).roundToInt()
            "${if (rel > 0) "+" else ""}$rel $unitStr"
        } else {
            "–"
        }
        val leadSpeedStr = if (lead != null) {
            "${max(0.0, (snap.vEgo + lead.vRel) * snap.speedConv).roundToInt()} $unitStr"
        } else {
            "–"
        }
        val lead2Str = snap.leadTwo?.takeIf { it.status }?.let { "${it.dRel.roundToInt()} m" } ?: "–"
        val ttc = snap.leadTtcSec
        val ttcStr = ttc?.let { "${String.format(Locale.US, "%.1f", it)} s" } ?: "–"
        val ttcColor = when {
            ttc == null -> COLOR_LABEL
            ttc <= 2.5 -> COLOR_RED
            ttc <= 4.5 -> COLOR_ORANGE
            else -> COLOR_GREEN
        }

        val kvY1 = barTop + barH + 30f * u
        val kvY2 = kvY1 + 21f * u
        drawKvRow(canvas, innerL, kvY1, innerW, u, "Relative speed", relStr, Color.WHITE)
        drawKvRow(canvas, innerL, kvY2, innerW, u, "Lead speed", leadSpeedStr, Color.WHITE)
        drawKvRow(canvas, innerL, kvY2 + 21f * u, innerW, u, "Closing TTC", ttcStr, ttcColor)
        drawKvRow(canvas, innerL, kvY2 + 42f * u, innerW, u, "Secondary lead", lead2Str, COLOR_LABEL)
    }

    private fun drawDriverAndRoadCard(canvas: Canvas, rect: RectF, snap: OpenpilotUiSnapshot) {
        val u = (min(rect.width(), rect.height()) / 240f).coerceIn(0.45f, 1.5f)
        drawCardShell(canvas, rect, 16f * u)

        val deviceChip = snap.friendlyDeviceName.ifEmpty { "DEVICE" }.uppercase(Locale.US)
        val top = drawCardHeader(canvas, rect, u, "DRIVER & ROAD", deviceChip, COLOR_CYAN)
        val pad = 16f * u
        val innerL = rect.left + pad
        val innerR = rect.right - pad
        val innerW = innerR - innerL

        // DM Awareness progress bar
        val dmColor = when {
            !snap.dmFaceDetected -> COLOR_DIM
            snap.dmAwareness < 0.2 -> COLOR_RED
            snap.dmAwareness < 0.95 || snap.dmDistracted -> COLOR_ORANGE
            else -> COLOR_GREEN
        }
        drawProgressRow(
            canvas,
            innerL,
            top,
            innerW,
            u,
            label = if (snap.dmFaceDetected) "Driver awareness" else "Driver face lost",
            valueText = "${(snap.dmAwareness * 100).roundToInt()}%",
            fraction = snap.dmAwareness.toFloat(),
            color = dmColor,
        )

        // Model Confidence progress bar
        val confColor = when {
            snap.modelConfidence > 0.5 -> COLOR_GREEN
            snap.modelConfidence > 0.2 -> COLOR_ORANGE
            else -> COLOR_RED
        }
        drawProgressRow(
            canvas,
            innerL,
            top + 36f * u,
            innerW,
            u,
            label = "Model confidence",
            valueText = "${(snap.modelConfidence * 100).roundToInt()}%",
            fraction = snap.modelConfidence.toFloat(),
            color = confColor,
        )

        // 4 Lane Line Confidence bars
        val laneTop = top + 72f * u
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(9f, 11f * u)
        textPaint.color = COLOR_LABEL
        canvas.drawText("LANE LINES (L2 / L1 / R1 / R2)", innerL, laneTop, textPaint)

        val barGap = 8f * u
        val laneBarW = (innerW - barGap * 3f) / 4f
        val laneBarTop = laneTop + 10f * u
        for (i in 0 until 4) {
            val prob = snap.laneLineProbs.getOrElse(i) { 0.0 }.coerceIn(0.0, 1.0).toFloat()
            val bx = innerL + i * (laneBarW + barGap)
            fillPaint.color = 0xFF23262B.toInt()
            canvas.drawRoundRect(RectF(bx, laneBarTop, bx + laneBarW, laneBarTop + 10f * u), 5f * u, 5f * u, fillPaint)
            fillPaint.color = if (prob > 0.5f) Color.WHITE else COLOR_DIM
            canvas.drawRoundRect(RectF(bx, laneBarTop, bx + laneBarW * prob, laneBarTop + 10f * u), 5f * u, 5f * u, fillPaint)
            textPaint.textSize = max(8f, 10f * u)
            textPaint.color = COLOR_LABEL
            canvas.drawText("${LANE_LABELS[i]} ${(prob * 100).roundToInt()}%", bx, laneBarTop + 22f * u, textPaint)
        }

        val healthY = laneBarTop + 34f * u
        val cpu = if (snap.cpuTempC > 0) "${snap.cpuTempC.roundToInt()}°C" else "–"
        val mem = if (snap.memoryUsagePercent > 0) "${snap.memoryUsagePercent}%" else "–"
        val disk = if (snap.deviceSeen) "${(100 - snap.freeSpacePercent).roundToInt()}%" else "–"
        val pwr = if (snap.powerDrawW > 0) "${String.format(Locale.US, "%.1f", snap.powerDrawW)}W" else "–"
        val gear = snap.gearShifter.take(1).uppercase(Locale.US).ifEmpty { "–" }
        drawKvRow(canvas, innerL, healthY, innerW, u, "CPU / MEM / DISK", "$cpu • $mem • $disk", Color.WHITE)
        drawKvRow(canvas, innerL, healthY + 17f * u, innerW, u, "PWR / CAL / GEAR", "$pwr • ${snap.calPerc}% • $gear", Color.WHITE)

        val linkColor = when (snap.linkQuality) {
            LinkQualityGrade.EXCELLENT -> COLOR_GREEN
            LinkQualityGrade.GOOD -> COLOR_CYAN
            LinkQualityGrade.FAIR -> COLOR_ORANGE
            LinkQualityGrade.POOR -> COLOR_RED
            LinkQualityGrade.UNKNOWN -> COLOR_DIM
        }
        val linkText = if (snap.linkStats.rttMs >= 0) {
            "${snap.linkQuality.label} • ${snap.linkStats.rttMs}ms"
        } else {
            snap.linkQuality.label
        }
        drawKvRow(canvas, innerL, healthY + 34f * u, innerW, u, "LINK", linkText, linkColor)

        val modelLabel = snap.activeDrivingModelLabel +
            (snap.spModel.nnlcModelName.takeIf { it.isNotEmpty() }?.let { " • NNLC" } ?: "")
        drawKvRow(canvas, innerL, healthY + 51f * u, innerW, u, "MODEL", modelLabel, if (snap.sunnypilotDetected) COLOR_CYAN else Color.WHITE)

        val comfortColor = when {
            snap.comfortScore >= 85 -> COLOR_GREEN
            snap.comfortScore >= 70 -> COLOR_CYAN
            snap.comfortScore >= 50 -> COLOR_ORANGE
            else -> COLOR_RED
        }
        val blendPart = if (snap.blendful.seen) " • BF ${(snap.blendful.trust * 100).roundToInt()}%" else ""
        drawKvRow(canvas, innerL, healthY + 68f * u, innerW, u, "COMFORT", "${snap.comfortScore}/100 ${snap.comfortLabel}$blendPart", comfortColor)

        if (snap.liveTrip.active) {
            val tripDist = if (snap.isMetric) snap.liveTrip.distanceKm else snap.liveTrip.distanceMiles
            val unit = if (snap.isMetric) "km" else "mi"
            val madsPart = if (snap.liveTrip.madsLatSec > 0L) " • ${snap.liveTrip.assistedPercent}% AST" else ""
            val tripStr = String.format(Locale.US, "%.1f %s • %d%% ENG%s", tripDist, unit, snap.liveTrip.engagementPercent, madsPart)
            drawKvRow(canvas, innerL, healthY + 85f * u, innerW, u, "TRIP", tripStr, COLOR_CYAN)
        }
    }

    private fun drawDualTraceChart(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        title: String,
        seriesA: FloatArray,
        colorA: Int,
        seriesB: FloatArray,
        colorB: Int,
        minSpan: Float,
    ) {
        fillPaint.color = TRACE_BG
        canvas.drawRoundRect(rect, 10f * u, 10f * u, fillPaint)
        strokePaint.color = 0x18FFFFFF
        strokePaint.strokeWidth = 1.5f
        canvas.drawRoundRect(rect, 10f * u, 10f * u, strokePaint)

        // Zero horizontal center line
        val midY = rect.centerY()
        strokePaint.color = 0x26FFFFFF
        strokePaint.strokeWidth = 1.5f
        canvas.drawLine(rect.left + 6f * u, midY, rect.right - 6f * u, midY, strokePaint)

        var maxAbs = minSpan
        for (v in seriesA) if (v.isFinite()) maxAbs = max(maxAbs, abs(v))
        for (v in seriesB) if (v.isFinite()) maxAbs = max(maxAbs, abs(v))

        val plotPad = 8f * u
        val plotW = (rect.width() - plotPad * 2f).coerceAtLeast(10f)
        val plotH = (rect.height() * 0.5f - plotPad).coerceAtLeast(8f)

        drawSeries(canvas, seriesA, colorA, rect.left + plotPad, midY, plotW, plotH, maxAbs, u)
        drawSeries(canvas, seriesB, colorB, rect.left + plotPad, midY, plotW, plotH, maxAbs, u)

        textPaint.typeface = typefaceBold
        textPaint.textSize = max(8.5f, 10f * u)
        textPaint.color = COLOR_LABEL
        canvas.drawText(title, rect.left + 8f * u, rect.top + 14f * u, textPaint)
    }

    private fun drawSeries(
        canvas: Canvas,
        data: FloatArray,
        color: Int,
        left: Float,
        midY: Float,
        width: Float,
        halfH: Float,
        maxAbs: Float,
        u: Float,
    ) {
        if (data.size < 2) return
        tracePath.reset()
        val denom = (data.size - 1).toFloat()
        for (i in data.indices) {
            val x = left + (i / denom) * width
            val norm = (data[i] / maxAbs).coerceIn(-1f, 1f)
            val y = midY - norm * halfH
            if (i == 0) tracePath.moveTo(x, y) else tracePath.lineTo(x, y)
        }
        strokePaint.color = color
        strokePaint.strokeWidth = max(1.8f, 2.5f * u)
        canvas.drawPath(tracePath, strokePaint)
    }

    private fun drawProgressRow(
        canvas: Canvas,
        x: Float,
        y: Float,
        width: Float,
        u: Float,
        label: String,
        valueText: String,
        fraction: Float,
        color: Int,
    ) {
        textPaint.typeface = typefaceNormal
        textPaint.textSize = max(10f, 13f * u)
        textPaint.color = 0xFFA6A6A6.toInt()
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(label, x, y + 12f * u, textPaint)

        textPaint.typeface = typefaceBold
        textPaint.color = color
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(valueText, x + width, y + 12f * u, textPaint)
        textPaint.textAlign = Paint.Align.LEFT

        val barTop = y + 18f * u
        val barH = 9f * u
        fillPaint.color = 0xFF23262B.toInt()
        canvas.drawRoundRect(RectF(x, barTop, x + width, barTop + barH), barH / 2f, barH / 2f, fillPaint)
        val clamped = fraction.coerceIn(0f, 1f)
        fillPaint.color = color
        canvas.drawRoundRect(RectF(x, barTop, x + width * clamped, barTop + barH), barH / 2f, barH / 2f, fillPaint)
    }

    private fun drawCardShell(canvas: Canvas, rect: RectF, radius: Float) {
        fillPaint.shader = null
        fillPaint.color = CARD_BG
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = CARD_BORDER
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    private fun drawCardHeader(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        title: String,
        badge: String,
        badgeColor: Int,
    ): Float {
        val pad = 16f * u
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(10f, 13f * u)
        textPaint.color = COLOR_LABEL
        textPaint.textAlign = Paint.Align.LEFT
        val titleY = rect.top + pad + 11f * u
        canvas.drawText(title, rect.left + pad, titleY, textPaint)

        textPaint.textSize = max(9f, 11.5f * u)
        val bw = textPaint.measureText(badge) + 18f * u
        val bh = 22f * u
        val badgeRect = RectF(rect.right - pad - bw, rect.top + pad - 4f * u, rect.right - pad, rect.top + pad - 4f * u + bh)
        fillPaint.color = Color.argb(40, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor))
        canvas.drawRoundRect(badgeRect, bh / 2f, bh / 2f, fillPaint)
        textPaint.color = badgeColor
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(badge, badgeRect.centerX(), badgeRect.centerY() + textPaint.textSize * 0.35f, textPaint)
        textPaint.textAlign = Paint.Align.LEFT

        return rect.top + pad + 32f * u
    }

    private fun drawBigKpi(
        canvas: Canvas,
        x: Float,
        y: Float,
        maxW: Float,
        u: Float,
        label: String,
        value: String,
        color: Int,
    ) {
        textPaint.typeface = typefaceBold
        textPaint.textSize = max(9f, 11f * u)
        textPaint.color = COLOR_LABEL
        canvas.drawText(label, x, y + 10f * u, textPaint)

        var size = max(16f, 28f * u)
        textPaint.textSize = size
        val measured = textPaint.measureText(value)
        if (measured > maxW && measured > 0f) {
            size = (size * (maxW / measured)).coerceAtLeast(12f)
            textPaint.textSize = size
        }
        textPaint.color = color
        canvas.drawText(value, x, y + 16f * u + size, textPaint)
    }

    private fun drawKvRow(
        canvas: Canvas,
        x: Float,
        y: Float,
        width: Float,
        u: Float,
        key: String,
        value: String,
        valueColor: Int,
    ) {
        textPaint.typeface = typefaceNormal
        textPaint.textSize = max(10f, 13f * u)
        textPaint.color = 0xFFA6A6A6.toInt()
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(key, x, y, textPaint)

        textPaint.typeface = typefaceBold
        textPaint.color = valueColor
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(value, x + width, y, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun formatDeg(deg: Double): String {
        val s = String.format(Locale.US, "%.1f", deg)
        return "${if (s == "-0.0") "0.0" else s}°"
    }

    companion object {
        private const val BG_COLOR = 0xFF0B0C0D.toInt()
        private const val CARD_BG = 0xFF17181A.toInt()
        private const val TRACE_BG = 0xFF111316.toInt()
        private const val CARD_BORDER = 0x16FFFFFF
        private const val COLOR_LABEL = 0xFF8C8C8C.toInt()
        private const val COLOR_DIM = 0xFF8A8A8A.toInt()
        private const val COLOR_GREEN = 0xFF3ADB6D.toInt()
        private const val COLOR_ORANGE = 0xFFFF9A3C.toInt()
        private const val COLOR_BLUE = 0xFF4D9DFF.toInt()
        private const val COLOR_CYAN = 0xFF00E5FF.toInt()
        private const val COLOR_RED = 0xFFFF5A5A.toInt()
        private val LANE_LABELS = arrayOf("L2", "L1", "R1", "R2")
    }
}
