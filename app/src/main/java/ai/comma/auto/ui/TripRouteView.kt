package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.service.DriveEventType
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** The letter that marks an event on the route and in the list, so that colour is not the only sign. */
internal val DriveEventType.letter: String
    get() = when (this) {
        DriveEventType.MANUAL_BOOKMARK -> "B"
        DriveEventType.DISENGAGEMENT -> "D"
        DriveEventType.CRITICAL_ALERT -> "!"
        DriveEventType.BLINDSPOT_CONFLICT -> "S"
        DriveEventType.ROAD_EDGE_BLOCK -> "E"
        DriveEventType.CLOSING_FAST -> "C"
        DriveEventType.HARD_BRAKE -> "H"
        DriveEventType.STEER_SATURATED -> "W"
        DriveEventType.THERMAL_WARNING -> "T"
        DriveEventType.LEAD_DEPARTED -> "L"
    }

/** Draws a trip's route, north up, without any map behind it. */
class TripRouteView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        typeface = Typeface.DEFAULT_BOLD
    }
    private val dashes = DashPathEffect(floatArrayOf(8f * density, 7f * density), 0f)

    private var replay: TripReplay? = null
    private var isMetric = false
    private var timeMs = 0L

    private val runs = ArrayList<Pair<WhoDrove, Path>>()
    private var centerLat = 0.0
    private var centerLon = 0.0
    private var lonShrink = 1.0
    private var pixelsPerMeter = 1.0

    internal fun setReplay(replay: TripReplay, isMetric: Boolean) {
        this.replay = replay
        this.isMetric = isMetric
        contentDescription = context.getString(
            R.string.desc_replay_route_fmt,
            context.countText(R.plurals.count_events, replay.events.count { replay.spotOf(it) != null }),
        )
        layOutRoute()
        invalidate()
    }

    fun showTime(timeMs: Long) {
        this.timeMs = timeMs
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layOutRoute()

    private fun layOutRoute() {
        runs.clear()
        val replay = replay ?: return
        if (width == 0 || height == 0 || replay.points.isEmpty()) return
        // shortcut: a route across the 180th meridian is drawn far too wide, unwrap longitudes if anyone drives there
        val spots = replay.points.map { ReplaySpot(it.lat, it.lon) } + replay.events.mapNotNull { replay.spotOf(it) }
        val south = spots.minOf { it.lat }
        val north = spots.maxOf { it.lat }
        val west = spots.minOf { it.lon }
        val east = spots.maxOf { it.lon }
        centerLat = (south + north) / 2
        centerLon = (west + east) / 2
        lonShrink = cos(Math.toRadians(centerLat))
        val wide = max((east - west) * METERS_PER_DEGREE * lonShrink, SMALLEST_AREA_M)
        val high = max((north - south) * METERS_PER_DEGREE, SMALLEST_AREA_M)
        val edge = edge()
        pixelsPerMeter = min(max(width - 2 * edge, 1f) / wide, max(height - 2 * edge, 1f) / high)

        var path: Path? = null
        for (i in 0 until replay.points.size - 1) {
            if (replay.isGapAfter(i)) {
                path = null
                continue
            }
            val from = replay.points[i]
            val to = replay.points[i + 1]
            if (path == null || runs.last().first != from.whoDrove) {
                path = Path().apply { moveTo(x(from.lon), y(from.lat)) }
                runs += from.whoDrove to path
            }
            path.lineTo(x(to.lon), y(to.lat))
        }
    }

    /** Room around the route for the marks, the scale and the north arrow. */
    private fun edge() = textPaint.textSize * 2.4f

    private fun x(lon: Double) = (width / 2 + (lon - centerLon) * METERS_PER_DEGREE * lonShrink * pixelsPerMeter).toFloat()

    private fun y(lat: Double) = (height / 2 - (lat - centerLat) * METERS_PER_DEGREE * pixelsPerMeter).toFloat()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val replay = replay ?: return
        val first = replay.points.firstOrNull() ?: return
        val last = replay.points.last()

        for ((who, path) in runs) {
            line.color = context.getColor(
                when (who) {
                    WhoDrove.OPENPILOT -> R.color.comma_green
                    WhoDrove.STEERING_ONLY -> R.color.comma_cyan
                    else -> R.color.comma_text_primary
                },
            )
            line.strokeWidth = (if (who == WhoDrove.OPENPILOT) 6f else if (who == WhoDrove.STEERING_ONLY) 4f else 2f) * density
            line.pathEffect = if (who == WhoDrove.STEERING_ONLY) dashes else null
            canvas.drawPath(path, line)
        }
        line.pathEffect = null

        // Start is named below its mark and the end above, so both can be read when a trip ends where it began.
        drawEnd(canvas, x(first.lon), y(first.lat), R.string.replay_start, textPaint.textSize * 1.7f)
        drawEnd(canvas, x(last.lon), y(last.lat), R.string.replay_end, -textPaint.textSize)

        val radius = textPaint.textSize * 0.75f
        textPaint.textAlign = Paint.Align.CENTER
        for (event in replay.events) {
            val spot = replay.spotOf(event) ?: continue
            val cx = x(spot.lon)
            val cy = y(spot.lat)
            fill.color = context.getColor(R.color.comma_bg)
            canvas.drawCircle(cx, cy, radius + 1.5f * density, fill)
            fill.color = event.type.badgeColor
            canvas.drawCircle(cx, cy, radius, fill)
            textPaint.color = context.getColor(R.color.comma_bg)
            canvas.drawText(event.type.letter, cx, cy + textPaint.textSize * 0.36f, textPaint)
        }

        drawCar(canvas, replay)
        drawScaleAndNorth(canvas)
    }

    private fun drawEnd(canvas: Canvas, cx: Float, cy: Float, label: Int, textOffset: Float) {
        fill.color = context.getColor(R.color.comma_text_primary)
        canvas.drawCircle(cx, cy, 5f * density, fill)
        val text = context.getString(label)
        val half = textPaint.measureText(text) / 2
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = context.getColor(R.color.comma_text_primary)
        canvas.drawText(text, cx.coerceIn(half, max(half, width - half)), cy + textOffset, textPaint)
    }

    /** A filled dot, or an empty ring at the last known place while nothing was saved. */
    private fun drawCar(canvas: Canvas, replay: TripReplay) {
        val now = replay.at(timeMs)?.spot
        val spot = now ?: replay.lastSpotBefore(timeMs) ?: return
        val cx = x(spot.lon)
        val cy = y(spot.lat)
        line.strokeWidth = 3f * density
        if (now != null) {
            fill.color = context.getColor(R.color.comma_bg)
            canvas.drawCircle(cx, cy, 11f * density, fill)
            fill.color = context.getColor(R.color.comma_text_primary)
            canvas.drawCircle(cx, cy, 6f * density, fill)
        }
        line.color = context.getColor(R.color.comma_text_primary)
        canvas.drawCircle(cx, cy, 10f * density, line)
    }

    private fun drawScaleAndNorth(canvas: Canvas) {
        val pad = 10f * density
        val bar = scaleBar(width * 0.3 / pixelsPerMeter, isMetric)
        val length = (bar.meters * pixelsPerMeter).toFloat()
        val bottom = height - pad
        val color = context.getColor(R.color.comma_text_secondary)
        line.color = color
        line.strokeWidth = 2f * density
        canvas.drawLine(pad, bottom, pad + length, bottom, line)
        canvas.drawLine(pad, bottom, pad, bottom - 5f * density, line)
        canvas.drawLine(pad + length, bottom, pad + length, bottom - 5f * density, line)
        val unit = when {
            bar.large -> if (isMetric) R.string.unit_km else R.string.unit_mi
            else -> if (isMetric) R.string.unit_m else R.string.unit_ft
        }
        textPaint.color = color
        textPaint.textAlign = Paint.Align.LEFT
        val value = String.format(Locale.US, if (bar.value < 1) "%.1f" else "%.0f", bar.value)
        canvas.drawText("$value ${context.getString(unit)}", pad + 4f * density, bottom - 6f * density, textPaint)

        textPaint.textAlign = Paint.Align.CENTER
        val north = width - pad - textPaint.textSize / 2
        canvas.drawText(context.getString(R.string.replay_north), north, pad + textPaint.textSize * 1.7f, textPaint)
        canvas.drawLine(north, pad, north - 4f * density, pad + 6f * density, line)
        canvas.drawLine(north, pad, north + 4f * density, pad + 6f * density, line)
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_320.0
        const val SMALLEST_AREA_M = 100.0
    }
}
