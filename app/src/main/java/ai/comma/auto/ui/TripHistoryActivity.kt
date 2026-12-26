package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.DriveEventType
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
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
    private lateinit var modelShowdownContainer: LinearLayout
    private lateinit var eventsContainer: LinearLayout
    private lateinit var btnMoreEvents: View
    private lateinit var tripsContainer: LinearLayout

    private var activeFilter = EventFilter.ALL
    private var shownEvents = EVENTS_PAGE

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trip_history)
        padForSystemBars(findViewById(R.id.tripHistoryRoot))

        orchestrator = CommaAutoApp.orchestrator(this)
        chartView = findViewById(R.id.driveSummaryChart)
        modelShowdownContainer = findViewById(R.id.modelShowdownContainer)
        eventsContainer = findViewById(R.id.eventsContainer)
        btnMoreEvents = findViewById(R.id.btnMoreEvents)
        tripsContainer = findViewById(R.id.tripsContainer)

        findViewById<MaterialButton>(R.id.btnTripBack).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnExport).setOnClickListener { button ->
            PopupMenu(this, button).apply {
                menu.add(R.string.action_export_csv).setOnMenuItemClickListener {
                    exportCsvReport()
                    true
                }
                menu.add(R.string.action_export_gpx).setOnMenuItemClickListener {
                    exportGpxRoute()
                    true
                }
            }.show()
        }
        findViewById<MaterialButton>(R.id.btnClearEvents).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.clear_events_title)
                .setMessage(R.string.clear_events_message)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_clear) { _, _ ->
                    orchestrator.eventRepo.clearAll()
                    toast(R.string.msg_events_cleared)
                    refreshData()
                    lifecycleScope.launch { showWeek(orchestrator) }
                }
                .show()
        }

        findViewById<ChipGroup>(R.id.eventFilterGroup).setOnCheckedStateChangeListener { _, checked ->
            activeFilter = when (checked.firstOrNull()) {
                R.id.btnEventFilterBookmarks -> EventFilter.BOOKMARKS
                R.id.btnEventFilterDisengages -> EventFilter.DISENGAGES
                R.id.btnEventFilterSafety -> EventFilter.SAFETY
                else -> EventFilter.ALL
            }
            shownEvents = EVENTS_PAGE
            refreshData()
        }
        btnMoreEvents.setOnClickListener {
            shownEvents += EVENTS_PAGE
            refreshData()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshData()
        lifecycleScope.launch { showWeek(orchestrator) }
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
                DriveEventType.ROAD_EDGE_BLOCK,
                DriveEventType.CLOSING_FAST,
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
        val speedUnit = getString(if (settings.isMetric) R.string.unit_kmh else R.string.unit_mph)
        val speedConv = if (settings.isMetric) MS_TO_KPH else MS_TO_MPH

        val models = orchestrator.modelLeaderboard()
        modelShowdownContainer.removeAllViews()
        if (models.isEmpty()) {
            modelShowdownContainer.addView(emptyMessageView(getString(R.string.models_empty)))
        } else {
            val distUnit = getString(if (settings.isMetric) R.string.unit_km else R.string.unit_mi)
            for (m in models.take(6)) {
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
                val forkTag = if (m.forkName.isNotBlank()) " · ${m.forkName}" else ""
                val title = TextView(this).apply {
                    text = getString(R.string.model_title_fmt, m.modelName + forkTag, countText(R.plurals.count_trips, m.tripCount))
                    setTextColor(getColor(R.color.comma_cyan))
                    textSize = 14f
                }
                val dist = if (settings.isMetric) m.totalDistanceKm else m.totalDistanceMiles
                val assisted = (m.avgEngagementPct + m.avgMadsPct).coerceIn(0, 100)
                val meta = TextView(this).apply {
                    text = getString(
                        R.string.model_meta_fmt,
                        dist,
                        distUnit,
                        assisted,
                        m.avgEngagementPct,
                        m.avgMadsPct,
                        m.avgComfortScore,
                        m.disengagementsPer100Mi,
                    )
                    setTextColor(getColor(R.color.comma_text_secondary))
                    textSize = 12f
                    setPadding(0, (4 * density).toInt(), 0, 0)
                }
                col.addView(title)
                col.addView(meta)
                card.addView(col)
                modelShowdownContainer.addView(card)
            }
        }

        btnMoreEvents.isVisible = filteredEvents.size > shownEvents
        eventsContainer.removeAllViews()
        if (filteredEvents.isEmpty()) {
            eventsContainer.addView(emptyMessageView(getString(R.string.events_empty)))
        } else {
            for (ev in filteredEvents.take(shownEvents)) {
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
                    text = getString(R.string.event_title_fmt, ev.type.label, ev.title)
                    setTextColor(ev.type.badgeColor)
                    textSize = 14f
                }
                val speedVal = (ev.speedMs * speedConv).roundToInt()
                val roadPart = if (ev.roadName.isNotEmpty()) " · ${ev.roadName}" else ""
                val clipPart = if (!ev.clipId.isNullOrEmpty()) getString(R.string.event_clip_fmt, ev.clipOffsetSec) else ""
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
            val distUnit = getString(if (settings.isMetric) R.string.unit_km else R.string.unit_mi)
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
                val road = trip.roadName.ifBlank { getString(R.string.trip_untitled) }
                val madsPart = if (trip.madsPercent > 0) getString(R.string.trip_mads_fmt, trip.madsPercent) else ""
                val title = TextView(this).apply {
                    text = getString(
                        R.string.trip_title_fmt,
                        road,
                        dist,
                        distUnit,
                        trip.engagementPercent,
                        madsPart,
                    )
                    setTextColor(getColor(R.color.comma_text_primary))
                    textSize = 14f
                }
                val mins = (trip.durationSec / 60L).coerceAtLeast(1L)
                val maxSpd = (trip.maxSpeedMs * speedConv).roundToInt()
                val peakG = maxOf(trip.peakLatG, trip.peakLongG)
                val modelPart = if (trip.drivingModel.isNotBlank()) " · ${trip.drivingModel}" else ""
                val meta = TextView(this).apply {
                    text = getString(
                        R.string.trip_meta_fmt,
                        dateFmt.format(Date(trip.startedAtMs)),
                        mins,
                        maxSpd,
                        speedUnit,
                        peakG,
                        trip.comfortScore,
                        modelPart,
                        trip.bookmarks,
                        trip.disengagements,
                    )
                    setTextColor(getColor(R.color.comma_text_secondary))
                    textSize = 12f
                    setPadding(0, (4 * density).toInt(), 0, 0)
                }
                col.addView(title)
                col.addView(meta)
                col.addView(
                    TextView(this).apply {
                        setText(R.string.replay_open)
                        setTextColor(getColor(R.color.comma_cyan))
                        textSize = 12f
                        setPadding(0, (4 * density).toInt(), 0, 0)
                    },
                )
                card.addView(col)
                card.setOnClickListener { startActivity(TripReplayActivity.createIntent(this, trip.id)) }
                tripsContainer.addView(card)
            }
        }
    }

    private fun emptyMessageView(message: String): TextView {
        val pad = (16 * resources.displayMetrics.density).toInt()
        return TextView(this).apply {
            text = message
            setTextColor(getColor(R.color.comma_text_secondary))
            textSize = 14f
            setPadding(0, pad / 2, 0, pad)
        }
    }

    private fun exportGpxRoute() {
        val settings = orchestrator.currentSettings()
        if (!settings.vehicleLocationEnabled) {
            toast(R.string.msg_gpx_off)
            return
        }
        val gpx = orchestrator.exportLatestGpx()
        if (!gpx.contains("<trkpt")) {
            toast(R.string.msg_gpx_none)
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_SUBJECT, "CommaAuto Route.gpx")
            putExtra(Intent.EXTRA_TEXT, gpx)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.action_export)))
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
        startActivity(Intent.createChooser(intent, getString(R.string.action_export)))
    }

    private companion object {
        const val EVENTS_PAGE = 40
    }
}
