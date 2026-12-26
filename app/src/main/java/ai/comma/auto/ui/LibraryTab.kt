package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.device.DriveDownloader
import ai.comma.auto.service.CommaSettings
import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** Everything kept on this phone. */
internal class LibraryTab(private val shell: PhoneShell) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator

    private val txtInsights: TextView = activity.findViewById(R.id.txtInsightsSummary)
    private val btnClips: MaterialButton = activity.findViewById(R.id.btnClips)
    private val btnSnapshots: MaterialButton = activity.findViewById(R.id.btnSnapshots)
    private val btnTrips: MaterialButton = activity.findViewById(R.id.btnTripAnalytics)
    private val btnSavedDrives: View = activity.findViewById(R.id.btnSavedDrives)
    private val parkedCard: View = activity.findViewById(R.id.parkedCard)
    private val txtParked: TextView = activity.findViewById(R.id.txtParkedSpot)
    private val btnOpenParked: View = activity.findViewById(R.id.btnOpenParkedSpot)
    private val btnClearParked: View = activity.findViewById(R.id.btnClearParkedSpot)

    init {
        btnClips.setOnClickListener { activity.startActivity(RecordingsActivity.createIntent(activity, snapshots = false)) }
        btnSnapshots.setOnClickListener { activity.startActivity(RecordingsActivity.createIntent(activity, snapshots = true)) }
        btnTrips.setOnClickListener { activity.startActivity(Intent(activity, TripHistoryActivity::class.java)) }
        btnSavedDrives.setOnClickListener { activity.startActivity(Intent(activity, CommaDrivesActivity::class.java)) }
        btnOpenParked.setOnClickListener { openParkedSpot() }
        btnClearParked.setOnClickListener {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.parked_clear_title)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_clear) { _, _ ->
                    orchestrator.settingsRepo.clearParkedLocation()
                    orchestrator.uiState.notifyNow() // for the home screen widget
                    shell.refresh()
                }
                .show()
        }
    }

    /** Counts files, so only for when the tab opens. */
    fun onShown() {
        val clips = orchestrator.clipStore.listClips().size
        val snapshots = orchestrator.snapshotCapturer.listSnapshots().size
        btnClips.showSummary(R.string.library_clips, activity.countText(R.plurals.count_recordings, clips))
        btnSnapshots.showSummary(R.string.library_snapshots, activity.countText(R.plurals.count_snapshots, snapshots))
        btnSavedDrives.isVisible = !File(activity.filesDir, DriveDownloader.FOLDER).list().isNullOrEmpty()
    }

    fun refresh(settings: CommaSettings) {
        val metric = settings.isMetric
        val unit = activity.getString(if (metric) R.string.unit_km else R.string.unit_mi)
        val insights = orchestrator.driveInsights.summary()
        txtInsights.setTextIfChanged(
            activity.getString(
                R.string.insights_summary_fmt,
                insights.weekDrives,
                if (metric) insights.weekDistanceKm else insights.weekDistanceMiles,
                unit,
                (insights.weekDurationSec / 60L).toInt(),
                insights.engagementPercent,
                insights.lifetimeDrives,
                if (metric) insights.lifetimeDistanceKm else insights.lifetimeDistanceMiles,
                unit,
            ),
        )
        btnTrips.showSummary(
            R.string.action_open_trip_analytics,
            activity.getString(
                R.string.events_summary_fmt,
                activity.countText(R.plurals.count_trips, orchestrator.driveInsights.listRecentTrips().size),
                activity.countText(R.plurals.count_events, orchestrator.eventRepo.listEvents().size),
            ),
        )

        parkedCard.isVisible = settings.vehicleLocationEnabled
        if (!settings.vehicleLocationEnabled) return
        val spot = orchestrator.settingsRepo.getParkedLocation()
        txtParked.setTextIfChanged(
            if (spot == null) {
                activity.getString(R.string.parked_spot_waiting)
            } else {
                activity.getString(
                    R.string.parked_spot_coords_fmt,
                    spot.latitude,
                    spot.longitude,
                    parkedTime(spot.timestampMs),
                )
            },
        )
        btnOpenParked.isEnabled = spot != null
        btnClearParked.isEnabled = spot != null
    }

    private fun openParkedSpot() {
        val spot = orchestrator.settingsRepo.getParkedLocation() ?: return
        activity.openMap(spot.latitude, spot.longitude, R.string.section_parked)
    }
}
