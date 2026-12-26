package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.StopPlace
import ai.comma.auto.service.WeekStats
import ai.comma.auto.service.WeekSummary
import android.app.Activity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** Fills the "Last 7 days" card of the trips screen. */
internal suspend fun Activity.showWeek(orchestrator: CommaConnectionOrchestrator) {
    val settings = orchestrator.currentSettings()
    val summary = withContext(Dispatchers.IO) {
        WeekSummary.of(
            orchestrator.driveInsights.listRecentTrips(),
            orchestrator.eventRepo.listEvents(),
            settings.vehicleLocationEnabled,
            System.currentTimeMillis(),
        )
    }
    showWeek(summary, settings.isMetric)
}

internal fun Activity.showWeek(summary: WeekSummary, metric: Boolean) {
    val week = summary.week
    findViewById<TextView>(R.id.txtWeek).text = if (week.drives == 0) {
        getString(R.string.week_empty)
    } else {
        listOfNotNull(
            getString(
                R.string.week_totals_fmt,
                countText(R.plurals.count_drives, week.drives),
                week.distance(metric),
                getString(if (metric) R.string.unit_km else R.string.unit_mi),
                week.assistedPercent,
            ),
            rateText(week, metric),
            summary.before?.let { changeText(week, it, metric) },
            getString(R.string.week_trips_missing).takeIf { !summary.tripsComplete },
        ).joinToString("\n")
    }

    findViewById<TextView>(R.id.txtWeekPlaces).isVisible = week.drives > 0 || summary.places.isNotEmpty()
    val note = findViewById<TextView>(R.id.txtWeekPlacesNote)
    note.text = listOfNotNull(
        getString(R.string.week_places_none).takeIf { summary.places.isEmpty() && summary.unplaced == 0 },
        summary.unplaced.takeIf { it > 0 }?.let { getString(R.string.week_unplaced_fmt, countText(R.plurals.count_disengagements, it)) },
        getString(R.string.week_events_missing).takeIf { !summary.eventsComplete },
    ).joinToString("\n")
    note.isVisible = note.text.isNotEmpty() && (week.drives > 0 || summary.places.isNotEmpty())

    val list = findViewById<LinearLayout>(R.id.weekPlaces)
    list.removeAllViews()
    for (place in summary.places) {
        val row = layoutInflater.inflate(R.layout.item_week_place, list, false) as MaterialButton
        row.text = placeText(place)
        if (place.latitude != null && place.longitude != null) {
            row.setOnClickListener { openMap(place.latitude, place.longitude, R.string.week_map_label) }
        } else {
            row.icon = null
            row.isClickable = false
            row.isFocusable = false
        }
        list.addView(row)
    }
}

private fun Activity.rateText(week: WeekStats, metric: Boolean): String {
    val rate = week.disengagementsPer100(metric)
        ?: return getString(R.string.week_no_rate_fmt, countText(R.plurals.count_disengagements, week.disengagements))
    return getString(R.string.week_rate_fmt, rate, getString(if (metric) R.string.unit_km else R.string.unit_mi))
}

/** Only says something when there was enough driving in both weeks. */
private fun Activity.changeText(week: WeekStats, before: WeekStats, metric: Boolean): String? {
    val now = week.disengagementsPer100(metric) ?: return null
    val then = before.disengagementsPer100(metric) ?: return null
    val change = ((now - then) * 10).roundToInt() / 10.0
    if (change == 0.0) return getString(R.string.week_same_fmt, before.assistedPercent)
    return getString(if (change < 0) R.string.week_fewer_fmt else R.string.week_more_fmt, abs(change), before.assistedPercent)
}

private fun Activity.placeText(place: StopPlace): String {
    val where = place.roadName.ifEmpty { getString(R.string.week_spot) }
    val who = listOfNotNull(
        place.stoppedItself.takeIf { it > 0 }?.let { getString(R.string.week_stopped_itself_fmt, it) },
        (place.times - place.stoppedItself).takeIf { it > 0 }?.let { getString(R.string.week_took_over_fmt, it) },
    )
    return getString(R.string.week_place_fmt, where, place.times, who.joinToString(" · "))
}
