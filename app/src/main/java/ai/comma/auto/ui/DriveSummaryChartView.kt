package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.model.KM_TO_MILE
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.DriveInsightsSummary
import ai.comma.auto.service.TripSessionRecord
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Canvas analytics card displaying 4 top drive KPI badges
 * (engaged, this week, marks, peak g) and a 7-bar recent-trip
 * distance + engagement-% vertical chart.
 */
class DriveSummaryChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }

    private var trips: List<TripSessionRecord> = emptyList()
    private var events: List<DriveEvent> = emptyList()
    private var insights: DriveInsightsSummary = DriveInsightsSummary()
    private var isMetric: Boolean = false

    fun setData(
        trips: List<TripSessionRecord>,
        events: List<DriveEvent>,
        insights: DriveInsightsSummary,
        isMetric: Boolean,
    ) {
        this.trips = trips
        this.events = events
        this.insights = insights
        this.isMetric = isMetric
        contentDescription = context.getString(
            R.string.desc_drive_chart_fmt,
            insights.engagementPercent,
            weekDistance(insights, isMetric),
            events.count { it.type == DriveEventType.MANUAL_BOOKMARK },
            min(trips.size, MAX_BARS),
        )
        invalidate()
    }

    private fun weekDistance(insights: DriveInsightsSummary, isMetric: Boolean): String = String.format(
        Locale.US,
        "%.1f %s",
        if (isMetric) insights.weekDistanceKm else insights.weekDistanceMiles,
        context.getString(if (isMetric) R.string.unit_km else R.string.unit_mi),
    )

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        renderChart(canvas, width.toFloat(), height.toFloat(), trips, events, insights, isMetric)
    }

    fun renderChart(
        canvas: Canvas,
        w: Float,
        h: Float,
        trips: List<TripSessionRecord>,
        events: List<DriveEvent>,
        insights: DriveInsightsSummary,
        isMetric: Boolean,
    ) {
        if (w <= 0f || h <= 0f) return
        val u = (min(w, h * 2.1f) / 360f).coerceIn(0.6f, max(2.2f, resources.displayMetrics.density))
        val radius = 16f * u
        val rect = RectF(0f, 0f, w, h)

        fillPaint.color = 0xFF141923.toInt()
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = 0xFF2B3548.toInt()
        strokePaint.strokeWidth = max(1.5f, 2f * u)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        val pad = 16f * u
        val innerW = w - pad * 2f

        // 4 Top KPI Badges
        val unitLabel = context.getString(if (isMetric) R.string.unit_km else R.string.unit_mi)
        val bookmarksCount = events.count { it.type == DriveEventType.MANUAL_BOOKMARK }
        val peakG = trips.maxOfOrNull { max(it.peakLatG, it.peakLongG) } ?: 0.0

        val kpis = listOf(
            Triple(context.getString(R.string.chart_engaged), "${insights.engagementPercent}%", 0xFF0DF87A.toInt()),
            Triple(context.getString(R.string.chart_week), weekDistance(insights, isMetric), 0xFF00E5FF.toInt()),
            Triple(context.getString(R.string.chart_marks), "$bookmarksCount", 0xFFFFD54F.toInt()),
            Triple(context.getString(R.string.chart_peak), String.format(Locale.US, "%.2f", peakG), 0xFFFF9A3C.toInt()),
        )

        val kpiGap = 6f * u
        val kpiW = (innerW - kpiGap * 3f) / 4f
        val kpiH = 52f * u
        for ((idx, kpi) in kpis.withIndex()) {
            val left = pad + idx * (kpiW + kpiGap)
            val box = RectF(left, pad, left + kpiW, pad + kpiH)
            fillPaint.color = 0xFF0E131D.toInt()
            canvas.drawRoundRect(box, 10f * u, 10f * u, fillPaint)
            strokePaint.color = 0xFF243047.toInt()
            strokePaint.strokeWidth = 1.2f
            canvas.drawRoundRect(box, 10f * u, 10f * u, strokePaint)

            textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.textSize = 13f * u
            textPaint.color = 0xFF9BA6B8.toInt()
            canvas.drawText(kpi.first, box.left + 8f * u, box.top + 18f * u, textPaint)

            var valSize = 17f * u
            textPaint.textSize = valSize
            val maxValW = kpiW - 16f * u
            while (valSize > 10f && textPaint.measureText(kpi.second) > maxValW) {
                valSize -= 1f
                textPaint.textSize = valSize
            }
            textPaint.color = kpi.third
            canvas.drawText(kpi.second, box.left + 8f * u, box.bottom - 10f * u, textPaint)
        }

        // Chart Area
        val chartTop = pad + kpiH + 14f * u
        val chartBottom = h - pad - 32f * u

        textPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textPaint.textSize = 13f * u
        textPaint.color = 0xFF9BA6B8.toInt()
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(context.getString(R.string.chart_title_fmt, unitLabel), pad, chartTop + 10f * u, textPaint)

        // Reserve 16*u above barsTop so the peak bar's top percentage label sits clearly above the track
        val labelHeadroom = 16f * u
        val barsTop = chartTop + 20f * u + labelHeadroom
        val barsBottom = chartBottom
        val barsH = (barsBottom - barsTop).coerceAtLeast(24f * u)

        // Subtle horizontal gridlines
        strokePaint.color = 0x1EFFFFFF
        strokePaint.strokeWidth = 1f
        for (i in 0..2) {
            val gy = barsTop + (barsH * i / 2f)
            canvas.drawLine(pad, gy, w - pad, gy, strokePaint)
        }

        val recent = trips.take(MAX_BARS).reversed()
        if (recent.isEmpty()) {
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 15f * u
            textPaint.color = 0xFF9BA6B8.toInt()
            canvas.drawText(context.getString(R.string.chart_empty), w * 0.5f, barsTop + barsH * 0.55f, textPaint)
            textPaint.textAlign = Paint.Align.LEFT
            return
        }

        val maxDist = recent.maxOfOrNull {
            if (isMetric) it.distanceKm else it.distanceMiles
        }?.coerceAtLeast(1.0) ?: 1.0

        val slotW = innerW / MAX_BARS
        val barW = min(slotW * 0.54f, 44f * u)
        val dayFmt = SimpleDateFormat("M/d", Locale.US)

        for ((i, trip) in recent.withIndex()) {
            val dist = if (isMetric) trip.distanceKm else (trip.distanceKm * KM_TO_MILE)
            val frac = (dist / maxDist).toFloat().coerceIn(0.08f, 1f)
            val cx = pad + slotW * (i + 0.5f)
            val barTop = barsBottom - barsH * frac
            val eng = trip.engagementPercent
            val barColor = when {
                eng >= 80 -> 0xFF0DF87A.toInt()
                eng >= 55 -> 0xFF00E5FF.toInt()
                else -> 0xFFFF9A3C.toInt()
            }

            // Faint background track
            fillPaint.color = 0xFF1A2232.toInt()
            canvas.drawRoundRect(RectF(cx - barW / 2f, barsTop, cx + barW / 2f, barsBottom), 6f * u, 6f * u, fillPaint)

            // Active distance bar colored by engagement
            fillPaint.color = barColor
            canvas.drawRoundRect(RectF(cx - barW / 2f, barTop, cx + barW / 2f, barsBottom), 6f * u, 6f * u, fillPaint)

            // Top engagement % label always above barTop
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = 13f * u
            textPaint.color = barColor
            canvas.drawText("$eng%", cx, barTop - 5f * u, textPaint)

            // Bottom date + distance label
            textPaint.color = 0xFF9BA6B8.toInt()
            val dateLabel = if (trip.startedAtMs > 0L) dayFmt.format(Date(trip.startedAtMs)) else "#${i + 1}"
            canvas.drawText(dateLabel, cx, barsBottom + 15f * u, textPaint)
            canvas.drawText(String.format(Locale.US, "%.0f", dist), cx, barsBottom + 30f * u, textPaint)
        }
        textPaint.textAlign = Paint.Align.LEFT
    }

    private companion object {
        const val MAX_BARS = 7
    }
}
