package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.DriveEventType
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Companion analytics activity displaying weekly summary KPIs, 7-bar recent drive chart,
 * filterable Drive Event Timeline, CSV export, and per-session trip cards.
 */
class TripHistoryActivity : AppCompatActivity() {

    private enum class EventFilter {
        ALL,
        BOOKMARKS,
        DISENGAGES,
        SAFETY,
    }

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var chartView: DriveSummaryChartView
    private lateinit var btnFilterAll: MaterialButton
    private lateinit var btnFilterBookmarks: MaterialButton
    private lateinit var btnFilterDisengages: MaterialButton
    private lateinit var btnFilterSafety: MaterialButton
    private lateinit var eventsContainer: LinearLayout
    private lateinit var tripsContainer: LinearLayout

    private var activeFilter = EventFilter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trip_history)

        orchestrator = CommaAutoApp.orchestrator(this)
        chartView = findViewById(R.id.driveSummaryChart)
        btnFilterAll = findViewById(R.id.btnEventFilterAll)
        btnFilterBookmarks = findViewById(R.id.btnEventFilterBookmarks)
        btnFilterDisengages = findViewById(R.id.btnEventFilterDisengages)
        btnFilterSafety = findViewById(R.id.btnEventFilterSafety)
        eventsContainer = findViewById(R.id.eventsContainer)
        tripsContainer = findViewById(R.id.tripsContainer)

        findViewById<MaterialButton>(R.id.btnTripBack).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnExportTripsCsv).setOnClickListener { exportCsvReport() }
        findViewById<MaterialButton>(R.id.btnClearEvents).setOnClickListener {
            orchestrator.eventRepo.clearAll()
            Toast.makeText(this, "Cleared event timeline", Toast.LENGTH_SHORT).show()
            refreshData()
        }

        btnFilterAll.setOnClickListener { setFilter(EventFilter.ALL) }
        btnFilterBookmarks.setOnClickListener { setFilter(EventFilter.BOOKMARKS) }
        btnFilterDisengages.setOnClickListener { setFilter(EventFilter.DISENGAGES) }
        btnFilterSafety.setOnClickListener { setFilter(EventFilter.SAFETY) }

        updateFilterStyles()
        refreshData()
    }

    override fun onResume() {
        super.onResume()
        refreshData()
    }

    private fun setFilter(filter: EventFilter) {
        activeFilter = filter
        updateFilterStyles()
        refreshData()
    }

    private fun updateFilterStyles() {
        val activeColor = getColor(R.color.comma_cyan)
        val inactiveColor = getColor(R.color.comma_text_secondary)
        btnFilterAll.setTextColor(if (activeFilter == EventFilter.ALL) activeColor else inactiveColor)
        btnFilterBookmarks.setTextColor(if (activeFilter == EventFilter.BOOKMARKS) activeColor else inactiveColor)
        btnFilterDisengages.setTextColor(if (activeFilter == EventFilter.DISENGAGES) activeColor else inactiveColor)
        btnFilterSafety.setTextColor(if (activeFilter == EventFilter.SAFETY) activeColor else inactiveColor)
    }

    private fun refreshData() {
        val settings = orchestrator.currentSettings()
        val trips = orchestrator.driveInsights.listRecentTrips()
        val allEvents = orchestrator.eventRepo.listEvents()
        val insights = orchestrator.driveInsights.summary()

        chartView.setData(trips, allEvents, insights, settings.isMetric)

        val filterSet: Set<DriveEventType>? = when (activeFilter) {
            EventFilter.ALL -> null
            EventFilter.BOOKMARKS -> setOf(DriveEventType.MANUAL_BOOKMARK)
            EventFilter.DISENGAGES -> setOf(DriveEventType.DISENGAGEMENT)
            EventFilter.SAFETY -> setOf(
                DriveEventType.CRITICAL_ALERT,
                DriveEventType.BLINDSPOT_CONFLICT,
                DriveEventType.HARD_BRAKE,
                DriveEventType.STEER_SATURATED,
                DriveEventType.THERMAL_WARNING,
                DriveEventType.LEAD_DEPARTED,
            )
        }
        val filteredEvents = if (filterSet == null) allEvents else allEvents.filter { it.type in filterSet }

        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val gapBottom = (8 * density).toInt()
        val dateFmt = SimpleDateFormat("MMM d · h:mm a", Locale.US)
        val speedUnit = if (settings.isMetric) "km/h" else "mph"
        val speedConv = if (settings.isMetric) MS_TO_KPH else MS_TO_MPH

        eventsContainer.removeAllViews()
        if (filteredEvents.isEmpty()) {
            eventsContainer.addView(emptyMessageView(getString(R.string.events_empty)))
        } else {
            for (ev in filteredEvents.take(40)) {
                val card = MaterialCardView(this).apply {
                    setCardBackgroundColor(getColor(R.color.comma_surface))
                    strokeColor = getColor(R.color.comma_border)
                    strokeWidth = (1 * density).toInt()
                    radius = 12f * density
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { setMargins(0, 0, 0, gapBottom) }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad, pad, pad)
                }
                val topLine = TextView(this).apply {
                    text = "${ev.type.label.uppercase(Locale.US)}  ·  ${ev.title}"
                    setTextColor(ev.type.badgeColor)
                    textSize = 13f
                }
                val speedVal = (ev.speedMs * speedConv).roundToInt()
                val roadPart = if (ev.roadName.isNotEmpty()) " · ${ev.roadName}" else ""
                val clipPart = if (!ev.clipId.isNullOrEmpty()) " · Clip @${ev.clipOffsetSec}s" else ""
                val subLine = TextView(this).apply {
                    text = "${dateFmt.format(Date(ev.timestampMs))} · $speedVal $speedUnit$roadPart$clipPart\n${ev.detail}"
                    setTextColor(getColor(R.color.comma_text_secondary))
                    textSize = 12f
                    setPadding(0, (4 * density).toInt(), 0, 0)
                }
                col.addView(topLine)
                col.addView(subLine)
                card.addView(col)
                eventsContainer.addView(card)
            }
        }

        tripsContainer.removeAllViews()
        if (trips.isEmpty()) {
            tripsContainer.addView(emptyMessageView(getString(R.string.trips_empty)))
        } else {
            val distUnit = if (settings.isMetric) "km" else "mi"
            for (trip in trips.take(20)) {
                val card = MaterialCardView(this).apply {
                    setCardBackgroundColor(getColor(R.color.comma_surface))
                    strokeColor = getColor(R.color.comma_border)
                    strokeWidth = (1 * density).toInt()
                    radius = 12f * density
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { setMargins(0, 0, 0, gapBottom) }
                }
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad, pad, pad)
                }
                val dist = if (settings.isMetric) trip.distanceKm else trip.distanceMiles
                val road = trip.roadName.ifBlank { "Drive Session" }
                val title = TextView(this).apply {
                    text = String.format(
                        Locale.US,
                        "%s · %.1f %s · %d%% engaged",
                        road,
                        dist,
                        distUnit,
                        trip.engagementPercent,
                    )
                    setTextColor(getColor(R.color.comma_text_primary))
                    textSize = 13f
                }
                val mins = (trip.durationSec / 60L).coerceAtLeast(1L)
                val maxSpd = (trip.maxSpeedMs * speedConv).roundToInt()
                val peakG = maxOf(trip.peakLatG, trip.peakLongG)
                val meta = TextView(this).apply {
                    text = String.format(
                        Locale.US,
                        "%s · %d min · max %d %s · %.2fG peak · %d marks · %d disengages",
                        dateFmt.format(Date(trip.startedAtMs)),
                        mins,
                        maxSpd,
                        speedUnit,
                        peakG,
                        trip.bookmarks,
                        trip.disengagements,
                    )
                    setTextColor(getColor(R.color.comma_text_secondary))
                    textSize = 11.5f
                    setPadding(0, (4 * density).toInt(), 0, 0)
                }
                col.addView(title)
                col.addView(meta)
                card.addView(col)
                tripsContainer.addView(card)
            }
        }
    }

    private fun emptyMessageView(message: String): TextView {
        val pad = (16 * resources.displayMetrics.density).toInt()
        return TextView(this).apply {
            text = message
            setTextColor(getColor(R.color.comma_text_secondary))
            textSize = 12.5f
            setPadding(0, pad / 2, 0, pad)
        }
    }

    private fun exportCsvReport() {
        val settings = orchestrator.currentSettings()
        val tripsCsv = orchestrator.driveInsights.exportTripsCsv(settings.isMetric)
        val eventsCsv = orchestrator.eventRepo.exportCsv(
            isMetric = settings.isMetric,
            includeLocation = settings.vehicleLocationEnabled,
        )
        val combined = buildString {
            appendLine("# CommaAuto Trips")
            appendLine(tripsCsv.trimEnd())
            appendLine()
            appendLine("# CommaAuto Events")
            appendLine(eventsCsv.trimEnd())
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/csv"
            putExtra(Intent.EXTRA_SUBJECT, "CommaAuto Trips & Events CSV")
            putExtra(Intent.EXTRA_TEXT, combined)
        }
        startActivity(Intent.createChooser(intent, "Share CommaAuto CSV"))
    }
}
