package ai.comma.auto.ui

import ai.comma.auto.R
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
 * Live driving details in cards, with a small road camera:
 * - Steering: target and actual angle, rate, torques, side acceleration, 10 s trace, G-force, wheel angle
 * - Speed control: requested and actual acceleration, pedals, profile, 10 s trace
 * - Car ahead: distance, time gap, speeds, time to reach, second car
 * - Driver and road: attention, model confidence, lane lines, device health, link, model, comfort, trip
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
    private val labels = HashMap<Int, String>()

    /** Replaced in tests, where the platform cannot measure text. */
    internal var textWidth: (String, Paint) -> Float = { value, paint -> paint.measureText(value) }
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
        canvas.drawColor(BG_COLOR)
        canvas.save()
        canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
        renderSnapshot(
            canvas,
            (width - paddingLeft - paddingRight).toFloat(),
            (height - paddingTop - paddingBottom).toFloat(),
            snap,
            videoBmp,
        )
        canvas.restore()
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
        canvas.drawText(text(if (snap.isConnected) R.string.dash_paused else R.string.dash_not_connected), w / 2f, h / 2f, textPaint)
    }

    /**
     * Every size below is a multiple of the unit u. The unit is chosen so that the tallest card fits its row
     * and the widest line fits its card, so nothing can overlap or leave a card at any view size. Spare
     * height goes to the charts and to wider line spacing.
     */
    private fun drawCards(canvas: Canvas, w: Float, h: Float, snap: OpenpilotUiSnapshot, videoBmp: Bitmap?) {
        canvas.drawColor(BG_COLOR)
        if (w <= 0f || h <= 0f) return

        val pad = min(w, h) * 0.024f
        val gap = pad * 0.7f
        val maxUnit = MAX_UNIT * max(1f, resources.displayMetrics.density)
        val innerW = w - pad * 2f
        val right = w - pad

        if (w >= h * 1.15f) {
            val rowsH = h - pad * 2f - gap
            val bottomUnits = max(SPEED_UNITS, max(LEAD_UNITS, DRIVER_UNITS))
            val u = minOf(rowsH / (STEERING_UNITS + bottomUnits), innerW / LANDSCAPE_WIDTH_UNITS, maxUnit)
            val spare = rowsH - u * (STEERING_UNITS + bottomUnits)
            val topH = u * STEERING_UNITS + spare * 0.45f
            val camW = min((innerW - gap) * 0.42f, topH * 16f / 9f)

            val steerRect = RectF(pad, pad, right - camW - gap, pad + topH)
            val row2Top = steerRect.bottom + gap
            val bottom = h - pad
            val cardsW = innerW - gap * 2f
            val speedRect = RectF(pad, row2Top, pad + cardsW * 0.27f, bottom)
            val leadRect = RectF(speedRect.right + gap, row2Top, speedRect.right + gap + cardsW * 0.29f, bottom)

            drawSteeringCard(canvas, steerRect, u, snap)
            drawMiniCameraCard(canvas, RectF(steerRect.right + gap, pad, right, pad + topH), snap, videoBmp)
            drawLongitudinalCard(canvas, speedRect, u, snap)
            drawLeadCard(canvas, leadRect, u, snap)
            drawDriverAndRoadCard(canvas, RectF(leadRect.right + gap, row2Top, right, bottom), u, snap)
        } else {
            val camH = min(innerW * 9f / 16f, h * 0.18f)
            val cardsH = h - pad * 2f - gap * 4f - camH
            val totalUnits = STEERING_UNITS + SPEED_UNITS + LEAD_UNITS + DRIVER_UNITS
            val u = minOf(cardsH / totalUnits, innerW / PORTRAIT_WIDTH_UNITS, maxUnit)
            val spare = (cardsH - u * totalUnits) / 4f
            var y = pad
            fun nextRect(height: Float) = RectF(pad, y, right, y + height).also { y += height + gap }

            drawMiniCameraCard(canvas, nextRect(camH), snap, videoBmp)
            drawSteeringCard(canvas, nextRect(u * STEERING_UNITS + spare), u, snap)
            drawLongitudinalCard(canvas, nextRect(u * SPEED_UNITS + spare), u, snap)
            drawLeadCard(canvas, nextRect(u * LEAD_UNITS + spare), u, snap)
            drawDriverAndRoadCard(canvas, nextRect(u * DRIVER_UNITS + spare), u, snap)
        }
    }

    /** Line spacing for [rows] lines in a card that needs [neededUnits]: the minimum plus a share of spare height. */
    private fun rowPitch(rect: RectF, u: Float, neededUnits: Float, rows: Int): Float =
        ROW * u + ((rect.height() - neededUnits * u) / rows).coerceIn(0f, 6f * u)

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

    private fun drawSteeringCard(canvas: Canvas, rect: RectF, u: Float, snap: OpenpilotUiSnapshot) {
        drawCardShell(canvas, rect, 16f * u)

        val (modeText, modeColor) = when (snap.effectiveSteeringMode) {
            LateralSteeringMode.ANGLE -> R.string.dash_mode_angle to COLOR_GREEN
            LateralSteeringMode.TORQUE -> R.string.dash_mode_torque to COLOR_BLUE
            null -> R.string.dash_off to COLOR_DIM
        }
        val top = drawCardHeader(canvas, rect, u, text(R.string.dash_steering), text(modeText), modeColor)
        val innerL = rect.left + PAD * u
        val innerR = rect.right - PAD * u
        val statsW = (innerR - innerL) * 0.52f
        val colW = (statsW - 10f * u) / 2f
        val col2 = innerL + colW + 10f * u
        val none = text(R.string.dash_none)

        val targetStr = if (snap.latActive) formatDeg(snap.targetSteeringAngleDeg) else none
        drawBigKpi(canvas, innerL, top, colW, u, text(R.string.dash_target), targetStr, Color.WHITE)
        drawBigKpi(canvas, col2, top, colW, u, text(R.string.dash_actual), formatDeg(snap.steeringAngleDeg), COLOR_BLUE)

        val pitch = rowPitch(rect, u, STEERING_UNITS, 2)
        val row1 = top + KPI * u
        val row2 = row1 + pitch
        val rate = String.format(Locale.US, "%.1f°/s", snap.steeringRateDeg)
        val torque = if (snap.latActive) "${(snap.torqueOutput * 100).roundToInt()}%" else none
        val side = if (snap.latActive) {
            String.format(Locale.US, "%.1f/%.1f", snap.latAccelWant, snap.latAccelGot)
        } else {
            none
        }
        drawKvRow(canvas, innerL, row1, colW, u, text(R.string.dash_rate), rate, Color.WHITE)
        drawKvRow(canvas, col2, row1, colW, u, text(R.string.dash_torque), torque, Color.WHITE)
        val driverTorque = String.format(Locale.US, "%.1f", snap.steeringTorque)
        drawKvRow(canvas, innerL, row2, colW, u, text(R.string.dash_driver), driverTorque, Color.WHITE)
        drawKvRow(canvas, col2, row2, colW, u, text(R.string.dash_side), side, COLOR_CYAN)

        val scaleTop = rect.bottom - (PAD + SCALE) * u
        val plotL = innerL + statsW + 10f * u
        val plotBottom = scaleTop - 8f * u
        val gBoxW = ((innerR - plotL) * 0.36f).coerceIn(64f * u, 136f * u)
        val traceR = innerR - gBoxW - 8f * u
        drawDualTraceChart(
            canvas = canvas,
            rect = RectF(plotL, top, traceR, plotBottom),
            u = u,
            title = text(R.string.dash_side_chart),
            seriesA = snap.latAccelWantHistory,
            colorA = Color.WHITE,
            seriesB = snap.latAccelGotHistory,
            colorB = COLOR_BLUE,
            minSpan = 3.5f,
        )
        drawGForceCircle(canvas, RectF(traceR + 8f * u, top, innerR, plotBottom), u, snap)

        drawSteeringAngleScale(
            canvas = canvas,
            rect = RectF(innerL, scaleTop, innerR, scaleTop + SCALE * u),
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

        textPaint.textAlign = Paint.Align.CENTER
        drawFitted(canvas, text(R.string.dash_g_force), rect.centerX(), rect.top + 15f * u, rect.width() - 8f * u, LABEL * u)

        val availH = (rect.height() - 38f * u).coerceAtLeast(1f)
        val availW = (rect.width() - 12f * u).coerceAtLeast(1f)
        val radius = min(availW, availH) * 0.5f
        val cx = rect.centerX()
        val cy = rect.top + 19f * u + availH * 0.5f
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
        textPaint.textSize = LABEL * u
        textPaint.color = Color.WHITE
        canvas.drawText(String.format(Locale.US, "%.2f g", totalG), rect.centerX(), rect.bottom - 5f * u, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawSteeringAngleScale(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        targetDeg: Double?,
        actualDeg: Double,
    ) {
        val barH = 10f * u
        val barTop = rect.bottom - barH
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
            val triSz = 6f * u
            tracePath.reset()
            tracePath.moveTo(tx, track.top - 2f * u)
            tracePath.lineTo(tx - triSz, track.top - 2f * u - triSz * 1.3f)
            tracePath.lineTo(tx + triSz, track.top - 2f * u - triSz * 1.3f)
            tracePath.close()
            fillPaint.color = Color.WHITE
            canvas.drawPath(tracePath, fillPaint)
        }

        textPaint.typeface = typefaceBold
        textPaint.textSize = LABEL * u
        textPaint.color = COLOR_LABEL
        val baseline = rect.top + 12f * u
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("-360°", rect.left, baseline, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(text(R.string.dash_wheel_angle), cx, baseline, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("+360°", rect.right, baseline, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
    }

    private fun drawLongitudinalCard(canvas: Canvas, rect: RectF, u: Float, snap: OpenpilotUiSnapshot) {
        drawCardShell(canvas, rect, 16f * u)

        val (badge, color) = when {
            snap.scc.visionActive -> "SCC-V" to COLOR_CYAN
            snap.scc.mapActive -> "SCC-M" to COLOR_CYAN
            snap.isMadsLatOnly -> "MADS" to COLOR_CYAN
            snap.isStockAccLong -> text(R.string.dash_stock) to COLOR_CYAN
            snap.legacyExperimental && snap.isEngaged -> text(R.string.dash_experimental) to COLOR_ORANGE
            snap.autospeedActive && snap.isEngaged -> text(R.string.dash_autospeed) to COLOR_GREEN
            snap.isEngaged -> text(R.string.dash_engaged) to COLOR_GREEN
            else -> text(R.string.dash_standby) to COLOR_DIM
        }
        val top = drawCardHeader(canvas, rect, u, text(R.string.dash_speed_control), badge, color)
        val innerL = rect.left + PAD * u
        val innerR = rect.right - PAD * u
        val innerW = innerR - innerL
        val none = text(R.string.dash_none)

        val requested = if (snap.longActive) String.format(Locale.US, "%+.2f", snap.actuatorsAccel) else none
        val actual = String.format(Locale.US, "%+.2f", snap.aEgo)
        drawBigKpi(canvas, innerL, top, innerW * 0.48f, u, text(R.string.dash_requested_accel), requested, COLOR_GREEN)
        drawBigKpi(
            canvas,
            innerL + innerW * 0.52f,
            top,
            innerW * 0.48f,
            u,
            text(R.string.dash_actual_accel),
            actual,
            COLOR_ORANGE,
        )

        val rowTop = top + KPI * u
        val (pedal, pedalColor) = when {
            snap.brakePressed -> R.string.dash_pedal_brake to COLOR_RED
            snap.gasPressed -> R.string.dash_pedal_gas to COLOR_ORANGE
            else -> R.string.dash_pedal_none to Color.WHITE
        }
        val profile = buildString {
            append(snap.personality?.label?.sentenceCase() ?: none)
            if (snap.icbm.available && snap.icbm.state != "inactive") append(" • ICBM")
        }
        drawKvRow(canvas, innerL, rowTop, innerW * 0.36f, u, text(R.string.dash_pedal), text(pedal), pedalColor)
        drawKvRow(
            canvas,
            innerL + innerW * 0.41f,
            rowTop,
            innerW * 0.59f,
            u,
            text(R.string.dash_profile),
            profile,
            Color.WHITE,
        )

        drawDualTraceChart(
            canvas = canvas,
            rect = RectF(innerL, rowTop + (ROW + 6f) * u, innerR, rect.bottom - PAD * u),
            u = u,
            title = text(R.string.dash_accel_chart),
            seriesA = snap.accelCmdHistory,
            colorA = COLOR_GREEN,
            seriesB = snap.accelActualHistory,
            colorB = COLOR_ORANGE,
            minSpan = 3.0f,
        )
    }

    private fun drawLeadCard(canvas: Canvas, rect: RectF, u: Float, snap: OpenpilotUiSnapshot) {
        drawCardShell(canvas, rect, 16f * u)

        val lead = snap.leadOne?.takeIf { it.status }
        val (badge, badgeColor) = when {
            lead == null -> R.string.dash_lead_none to COLOR_DIM
            lead.radar -> R.string.dash_lead_radar to COLOR_CYAN
            else -> R.string.dash_lead_vision to COLOR_GREEN
        }
        val top = drawCardHeader(canvas, rect, u, text(R.string.dash_lead), text(badge), badgeColor)
        val innerL = rect.left + PAD * u
        val innerR = rect.right - PAD * u
        val colW = (innerR - innerL - 12f * u) / 2f
        val col2 = innerL + colW + 12f * u
        val none = text(R.string.dash_none)

        val distStr = lead?.let { snap.leadDistanceText(it.dRel) } ?: none
        val gapSec = lead?.let { if (snap.vEgo > 0.5) it.dRel / snap.vEgo else null }
        val gapStr = gapSec?.let { String.format(Locale.US, "%.1f s", it) } ?: none
        val gapColor = when {
            gapSec == null -> COLOR_DIM
            gapSec < 0.8 -> COLOR_RED
            gapSec < 1.4 -> COLOR_ORANGE
            else -> COLOR_GREEN
        }
        drawBigKpi(canvas, innerL, top, colW, u, text(R.string.dash_distance), distStr, Color.WHITE)
        drawBigKpi(canvas, col2, top, colW, u, text(R.string.dash_time_gap), gapStr, gapColor)

        // 0 to 3 s gap bar
        val barTop = top + KPI * u
        drawBar(canvas, innerL, barTop, innerR - innerL, 10f * u, gapSec?.let { (it / 3.0).toFloat() } ?: 0f, gapColor)
        textPaint.typeface = typefaceBold
        textPaint.textSize = LABEL * u
        textPaint.color = COLOR_LABEL
        canvas.drawText("0 s", innerL, barTop + 23f * u, textPaint)
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("3 s", innerR, barTop + 23f * u, textPaint)
        textPaint.textAlign = Paint.Align.LEFT

        val unitStr = text(if (snap.isMetric) R.string.unit_kmh else R.string.unit_mph)
        val relStr = lead?.let {
            val rel = (it.vRel * snap.speedConv).roundToInt()
            "${if (rel > 0) "+" else ""}$rel $unitStr"
        } ?: none
        val speedStr = lead?.let { "${max(0.0, (snap.vEgo + it.vRel) * snap.speedConv).roundToInt()} $unitStr" } ?: none
        val secondStr = snap.leadTwo?.takeIf { it.status }?.let { snap.leadDistanceText(it.dRel) } ?: none
        val ttc = snap.leadTtcSec
        val ttcStr = ttc?.let { String.format(Locale.US, "%.1f s", it) } ?: none
        val ttcColor = when {
            ttc == null -> COLOR_LABEL
            ttc <= 2.5 -> COLOR_RED
            ttc <= 4.5 -> COLOR_ORANGE
            else -> COLOR_GREEN
        }

        val row1 = barTop + LEAD_BAR * u
        val row2 = row1 + rowPitch(rect, u, LEAD_UNITS, 2)
        drawKvRow(canvas, innerL, row1, colW, u, text(R.string.dash_lead_speed), speedStr, Color.WHITE)
        drawKvRow(canvas, col2, row1, colW, u, text(R.string.dash_relative), relStr, Color.WHITE)
        drawKvRow(canvas, innerL, row2, colW, u, text(R.string.dash_catch_up), ttcStr, ttcColor)
        drawKvRow(canvas, col2, row2, colW, u, text(R.string.dash_second_car), secondStr, COLOR_LABEL)
    }

    private fun drawDriverAndRoadCard(canvas: Canvas, rect: RectF, u: Float, snap: OpenpilotUiSnapshot) {
        drawCardShell(canvas, rect, 16f * u)

        val device = snap.friendlyDeviceName.ifEmpty { text(R.string.dash_device) }
        val top = drawCardHeader(canvas, rect, u, text(R.string.dash_driver_road), device, COLOR_CYAN)
        val innerL = rect.left + PAD * u
        val innerR = rect.right - PAD * u
        val colW = (innerR - innerL - 16f * u) / 2f
        val none = text(R.string.dash_none)

        // Left column: progress bars and lane lines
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
            colW,
            u,
            label = text(if (snap.dmFaceDetected) R.string.dash_attention else R.string.dash_face_lost),
            fraction = snap.dmAwareness.toFloat(),
            color = dmColor,
        )
        val confColor = when {
            snap.modelConfidence > 0.5 -> COLOR_GREEN
            snap.modelConfidence > 0.2 -> COLOR_ORANGE
            else -> COLOR_RED
        }
        drawProgressRow(
            canvas,
            innerL,
            top + PROGRESS * u,
            colW,
            u,
            label = text(R.string.dash_confidence),
            fraction = snap.modelConfidence.toFloat(),
            color = confColor,
        )

        val lanesTop = top + PROGRESS * 2f * u
        textPaint.typeface = typefaceBold
        textPaint.color = COLOR_LABEL
        drawFitted(canvas, text(R.string.dash_lane_lines), innerL, lanesTop + 12f * u, colW, LABEL * u)
        val barGap = 6f * u
        val laneW = (colW - barGap * 3f) / 4f
        for (i in 0 until 4) {
            val prob = snap.laneLineProbs.getOrElse(i) { 0.0 }.coerceIn(0.0, 1.0).toFloat()
            val x = innerL + i * (laneW + barGap)
            drawBar(canvas, x, lanesTop + 18f * u, laneW, 8f * u, prob, if (prob > 0.5f) Color.WHITE else COLOR_DIM)
            textPaint.color = COLOR_LABEL
            val label = "${LANE_LABELS[i]} ${(prob * 100).roundToInt()}%"
            drawFitted(canvas, label, x, lanesTop + 39f * u, laneW, LABEL * u)
        }

        // Right column: readings
        val cpu = if (snap.cpuTempC > 0) "${snap.cpuTempC.roundToInt()}°C" else none
        val mem = if (snap.memoryUsagePercent > 0) "${snap.memoryUsagePercent}%" else none
        val disk = if (snap.deviceSeen) "${(100 - snap.freeSpacePercent).roundToInt()}%" else none
        val power = if (snap.powerDrawW > 0) String.format(Locale.US, "%.1f W", snap.powerDrawW) else none
        val gear = snap.gearShifter.take(1).uppercase(Locale.US).ifEmpty { none }
        val linkColor = when (snap.linkQuality) {
            LinkQualityGrade.EXCELLENT -> COLOR_GREEN
            LinkQualityGrade.GOOD -> COLOR_CYAN
            LinkQualityGrade.FAIR -> COLOR_ORANGE
            LinkQualityGrade.POOR -> COLOR_RED
            LinkQualityGrade.UNKNOWN -> COLOR_DIM
        }
        val delay = if (snap.linkStats.rttMs >= 0) " • ${snap.linkStats.rttMs} ms" else ""
        val nnlc = if (snap.spModel.nnlcModelName.isNotEmpty()) " • NNLC" else ""
        val comfortColor = when {
            snap.comfortScore >= 85 -> COLOR_GREEN
            snap.comfortScore >= 70 -> COLOR_CYAN
            snap.comfortScore >= 50 -> COLOR_ORANGE
            else -> COLOR_RED
        }
        val blend = if (snap.blendful.seen) " • BF ${(snap.blendful.trust * 100).roundToInt()}%" else ""

        val x = innerR - colW
        val pitch = rowPitch(rect, u, DRIVER_UNITS, 7)
        var y = top
        fun reading(label: Int, value: String, color: Int) {
            drawKvRow(canvas, x, y, colW, u, text(label), value, color)
            y += pitch
        }
        reading(R.string.dash_cpu_memory, "$cpu • $mem", Color.WHITE)
        reading(R.string.dash_disk_power, "$disk • $power", Color.WHITE)
        reading(R.string.dash_cal_gear, "${snap.calPerc}% • $gear", Color.WHITE)
        reading(R.string.dash_link, snap.linkQuality.label.sentenceCase() + delay, linkColor)
        reading(
            R.string.dash_model,
            snap.activeDrivingModelLabel + nnlc,
            if (snap.sunnypilotDetected) COLOR_CYAN else Color.WHITE,
        )
        reading(R.string.dash_comfort, "${snap.comfortScore} ${snap.comfortLabel.sentenceCase()}$blend", comfortColor)
        if (snap.liveTrip.active) {
            val distance = if (snap.isMetric) snap.liveTrip.distanceKm else snap.liveTrip.distanceMiles
            val unit = text(if (snap.isMetric) R.string.unit_km else R.string.unit_mi)
            val engaged = context.getString(R.string.dash_trip_engaged_fmt, distance, unit, snap.liveTrip.engagementPercent)
            val trip = if (snap.liveTrip.madsLatSec > 0L) {
                context.getString(R.string.dash_trip_assisted_fmt, engaged, snap.liveTrip.assistedPercent)
            } else {
                engaged
            }
            reading(R.string.dash_trip, trip, COLOR_CYAN)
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

        // Zero line, centred in the space below the title
        val plotTop = rect.top + 20f * u
        val midY = (plotTop + rect.bottom) / 2f
        strokePaint.color = 0x26FFFFFF
        strokePaint.strokeWidth = 1.5f
        canvas.drawLine(rect.left + 6f * u, midY, rect.right - 6f * u, midY, strokePaint)

        var maxAbs = minSpan
        for (v in seriesA) if (v.isFinite()) maxAbs = max(maxAbs, abs(v))
        for (v in seriesB) if (v.isFinite()) maxAbs = max(maxAbs, abs(v))

        val plotPad = 8f * u
        val plotW = (rect.width() - plotPad * 2f).coerceAtLeast(1f)
        val plotH = ((rect.bottom - plotTop) * 0.5f - 4f * u).coerceAtLeast(1f)

        drawSeries(canvas, seriesA, colorA, rect.left + plotPad, midY, plotW, plotH, maxAbs, u)
        drawSeries(canvas, seriesB, colorB, rect.left + plotPad, midY, plotW, plotH, maxAbs, u)

        textPaint.typeface = typefaceBold
        textPaint.color = COLOR_LABEL
        drawFitted(canvas, title, rect.left + 8f * u, rect.top + 15f * u, rect.width() - 16f * u, LABEL * u)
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
        strokePaint.strokeWidth = max(1.5f, 2.2f * u)
        canvas.drawPath(tracePath, strokePaint)
    }

    private fun drawBar(canvas: Canvas, x: Float, y: Float, width: Float, height: Float, fraction: Float, color: Int) {
        val radius = height / 2f
        fillPaint.color = 0xFF23262B.toInt()
        canvas.drawRoundRect(RectF(x, y, x + width, y + height), radius, radius, fillPaint)
        fillPaint.color = color
        canvas.drawRoundRect(RectF(x, y, x + width * fraction.coerceIn(0f, 1f), y + height), radius, radius, fillPaint)
    }

    private fun drawProgressRow(
        canvas: Canvas,
        x: Float,
        y: Float,
        width: Float,
        u: Float,
        label: String,
        fraction: Float,
        color: Int,
    ) {
        drawKvRow(canvas, x, y, width, u, label, "${(fraction * 100).roundToInt()}%", color)
        drawBar(canvas, x, y + 19f * u, width, 8f * u, fraction, color)
    }

    private fun drawCardShell(canvas: Canvas, rect: RectF, radius: Float) {
        fillPaint.shader = null
        fillPaint.color = CARD_BG
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = CARD_BORDER
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    /** Returns the top of the content area. */
    private fun drawCardHeader(
        canvas: Canvas,
        rect: RectF,
        u: Float,
        title: String,
        badge: String,
        badgeColor: Int,
    ): Float {
        val left = rect.left + PAD * u
        val right = rect.right - PAD * u
        val top = rect.top + PAD * u
        val badgeH = 20f * u
        val baseline = top + 14f * u

        textPaint.typeface = typefaceBold
        textPaint.textSize = BODY * u
        val titleW = min(textWidth(title, textPaint), (right - left) * 0.6f)
        textPaint.color = COLOR_LABEL
        drawFitted(canvas, title, left, baseline, titleW, BODY * u)

        textPaint.textSize = LABEL * u
        val room = right - left - titleW - 28f * u
        val badgeW = min(textWidth(badge, textPaint), room) + 18f * u
        val badgeRect = RectF(right - badgeW, top, right, top + badgeH)
        fillPaint.color = Color.argb(40, Color.red(badgeColor), Color.green(badgeColor), Color.blue(badgeColor))
        canvas.drawRoundRect(badgeRect, badgeH / 2f, badgeH / 2f, fillPaint)
        textPaint.color = badgeColor
        drawFitted(canvas, badge, badgeRect.left + 9f * u, baseline, room, LABEL * u)

        return top + HEADER * u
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
        textPaint.color = COLOR_LABEL
        drawFitted(canvas, label, x, y + 11f * u, maxW, LABEL * u)
        textPaint.color = color
        drawFitted(canvas, value, x, y + 37f * u, maxW, 26f * u)
    }

    /** One line of label and value whose top edge is [y]. A long line shrinks a little, then its value is cut short. */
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
        val baseline = y + 13f * u
        val gap = 6f * u
        textPaint.textSize = BODY * u
        textPaint.typeface = typefaceNormal
        val keyW = textWidth(key, textPaint)
        textPaint.typeface = typefaceBold
        val valueW = textWidth(value, textPaint)
        val scale = ((width - gap) / (keyW + valueW).coerceAtLeast(1f)).coerceIn(MIN_TEXT_SCALE, 1f)
        val size = BODY * u * scale

        textPaint.typeface = typefaceNormal
        textPaint.color = COLOR_KEY
        drawFitted(canvas, key, x, baseline, width * 0.7f, size)

        val valueRoom = width - gap - min(keyW * scale, width * 0.7f)
        textPaint.typeface = typefaceBold
        textPaint.color = valueColor
        textPaint.textAlign = Paint.Align.RIGHT
        drawFitted(canvas, value, x + width, baseline, valueRoom, size)
        textPaint.textAlign = Paint.Align.LEFT
    }

    /** Draws with the current paint, shrinking by at most [MIN_TEXT_SCALE] and then shortening the text to fit. */
    private fun drawFitted(canvas: Canvas, value: String, x: Float, baseline: Float, maxW: Float, size: Float) {
        textPaint.textSize = size
        val full = textWidth(value, textPaint)
        if (full > maxW && full > 0f) textPaint.textSize = size * (maxW / full).coerceAtLeast(MIN_TEXT_SCALE)
        var shown = value
        var length = value.length
        while (length > 0 && textWidth(shown, textPaint) > maxW + 0.5f) {
            length--
            shown = value.take(length).trimEnd() + "…"
        }
        if (length > 0) canvas.drawText(shown, x, baseline, textPaint)
    }

    private fun text(resId: Int): String = labels.getOrPut(resId) { context.getString(resId) }

    private fun String.sentenceCase(): String = lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }

    private fun formatDeg(deg: Double): String {
        val s = String.format(Locale.US, "%.1f", deg)
        return "${if (s == "-0.0") "0.0" else s}°"
    }

    companion object {
        private const val BG_COLOR = 0xFF0B0C0D.toInt()
        private const val CARD_BG = 0xFF17181A.toInt()
        private const val TRACE_BG = 0xFF111316.toInt()
        private const val CARD_BORDER = 0x16FFFFFF
        private const val COLOR_KEY = 0xFFA6A6A6.toInt()
        private const val COLOR_LABEL = 0xFF9A9A9A.toInt()
        private const val COLOR_DIM = 0xFF8A8A8A.toInt()
        private const val COLOR_GREEN = 0xFF3ADB6D.toInt()
        private const val COLOR_ORANGE = 0xFFFF9A3C.toInt()
        private const val COLOR_BLUE = 0xFF4D9DFF.toInt()
        private const val COLOR_CYAN = 0xFF00E5FF.toInt()
        private const val COLOR_RED = 0xFFFF5A5A.toInt()

        // Sizes in units of u
        private const val BODY = 13f
        private const val LABEL = 12f
        private const val PAD = 14f
        private const val HEADER = 30f
        private const val KPI = 46f
        private const val ROW = 19f
        private const val PROGRESS = 34f
        private const val SCALE = 40f
        private const val LEAD_BAR = 28f
        private const val MAX_UNIT = 1.5f
        private const val MIN_TEXT_SCALE = 0.8f

        // Least height of each card
        private const val STEERING_UNITS = PAD * 2f + HEADER + KPI + ROW * 2f + 8f + SCALE
        private const val SPEED_UNITS = PAD * 2f + HEADER + KPI + ROW + 6f + 60f
        private const val LEAD_UNITS = PAD * 2f + HEADER + KPI + LEAD_BAR + ROW * 2f
        private const val DRIVER_UNITS = PAD * 2f + HEADER + ROW * 7f

        // Least width at which the longest lines fit without shrinking much
        private const val LANDSCAPE_WIDTH_UNITS = 880f
        private const val PORTRAIT_WIDTH_UNITS = 400f

        private val LANE_LABELS = arrayOf("L2", "L1", "R1", "R2")
    }
}
