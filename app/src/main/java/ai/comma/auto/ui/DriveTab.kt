package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.service.ConnectProblem
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.ReadinessReport
import ai.comma.auto.service.ReadinessStatus
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.PopupMenu
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class DriveTab(private val shell: PhoneShell) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator

    private val welcomeCard: View = activity.findViewById(R.id.welcomeCard)
    private val framingCard: View = activity.findViewById(R.id.framingCard)
    private val txtStatus: TextView = activity.findViewById(R.id.txtDriveStatus)
    private val btnAction: MaterialButton = activity.findViewById(R.id.btnDriveAction)
    private val txtProblem: TextView = activity.findViewById(R.id.txtDriveProblem)
    private val btnGuide: View = activity.findViewById(R.id.btnDriveGuide)
    private val captureControls: View = activity.findViewById(R.id.captureControls)
    private val btnRecord: MaterialButton = activity.findViewById(R.id.btnQuickRecord)
    private val btnMark: MaterialButton = activity.findViewById(R.id.btnBookmarkMoment)
    private val btnSaveLoop: MaterialButton = activity.findViewById(R.id.btnSaveLoop)
    private val btnBrowserOn: MaterialButton = activity.findViewById(R.id.btnBrowserOn)
    private val txtTrip: TextView = activity.findViewById(R.id.txtDriveTripSummary)

    init {
        for (id in listOf(R.id.btnWelcomeGuide, R.id.btnDriveGuide)) {
            activity.findViewById<View>(id).setOnClickListener { activity.startActivity(ConnectGuideActivity.intent(activity)) }
        }
        activity.findViewById<View>(R.id.btnWelcomeAddress).setOnClickListener { shell.openDevice(R.id.editHost) }
        activity.findViewById<View>(R.id.btnWelcomeDismiss).setOnClickListener {
            orchestrator.settingsRepo.setWelcomeDismissed()
            shell.refresh()
        }
        activity.findViewById<View>(R.id.btnFramingSwitch).setOnClickListener {
            orchestrator.updateSettings { it.copy(videoScaleMode = VideoScaleMode.AUTOMATIC) }
            shell.refresh()
        }
        activity.findViewById<View>(R.id.btnFramingDismiss).setOnClickListener {
            orchestrator.settingsRepo.setFramingHintDismissed()
            shell.refresh()
        }
        txtStatus.setOnClickListener { showChecks() }
        btnAction.setOnClickListener { onAction(currentStatus().action) }
        btnRecord.setOnClickListener {
            activity.toggleRecording(orchestrator, shell.notifications)
            shell.refresh()
        }
        btnMark.setOnClickListener {
            orchestrator.bookmarkMoment()
            activity.toast(R.string.msg_marked)
            shell.refresh()
        }
        btnSaveLoop.setOnClickListener {
            activity.saveLastSeconds(orchestrator, "Phone Companion") { shell.refresh() }
        }
        btnBrowserOn.setOnClickListener { showBrowserView() }
        txtTrip.setOnClickListener { activity.startActivity(Intent(activity, TripHistoryActivity::class.java)) }
    }

    fun showMenu(anchor: View) {
        val snap = orchestrator.uiState.snapshot()
        PopupMenu(activity, anchor).apply {
            fun item(@StringRes title: Int, enabled: Boolean = true, action: () -> Unit) {
                menu.add(title).setEnabled(enabled).setOnMenuItemClickListener {
                    action()
                    true
                }
            }
            item(R.string.action_live_view) { openLiveView(details = false) }
            item(R.string.action_details) { openLiveView(details = true) }
            item(R.string.action_snapshot, enabled = snap.canCapture) { takeSnapshot() }
            item(if (snap.browserViewUrl == null) R.string.action_browser_start else R.string.action_browser_stop) {
                activity.toggleBrowserView(orchestrator, shell.notifications)
                shell.refresh()
            }
            item(R.string.checks_title) { showChecks() }
        }.show()
    }

    fun refresh(snap: OpenpilotUiSnapshot, settings: CommaSettings) {
        val welcome = !snap.canCapture && orchestrator.knownHost() == null &&
            orchestrator.connectProblem != ConnectProblem.ACCESS_KEY && !orchestrator.settingsRepo.isWelcomeDismissed()
        welcomeCard.isVisible = welcome
        // Filling the screen was the default before Automatic, so most people never chose it.
        framingCard.isVisible = !welcome && settings.videoScaleMode == VideoScaleMode.FILL_SCREEN &&
            !orchestrator.settingsRepo.isFramingHintDismissed()
        captureControls.isVisible = !welcome || snap.isRecording

        val status = currentStatus()
        val statsOnly = snap.statsOnly && !snap.phoneHot && snap.canCapture
        txtStatus.setTextIfChanged(
            if (statsOnly) activity.getString(R.string.drive_stats_only_fmt, status.line(activity)) else status.line(activity),
        )
        txtStatus.setTextColor(activity.getColor(status.color))
        btnAction.isVisible = status.action != null && !welcome
        status.action?.let { btnAction.setTextIfChanged(activity.getString(it.label)) }

        val problem = status.help?.let { activity.getString(it) } ?: problemLine(snap, orchestrator.readinessReport())
        txtProblem.isVisible = problem != null
        btnGuide.isVisible = status.help != null && !welcome // only a failed connection has a help text
        problem?.let { txtProblem.setTextIfChanged(it) }
        txtProblem.setTextColor(
            activity.getColor(if (status.help != null) R.color.comma_text_secondary else R.color.comma_amber),
        )

        btnRecord.isEnabled = snap.canCapture || snap.isRecording
        btnMark.isEnabled = snap.canCapture
        btnSaveLoop.isEnabled = snap.canCapture
        btnRecord.setTextIfChanged(
            if (snap.isRecording) {
                activity.getString(R.string.action_rec_sec_fmt, snap.recordingDurationSec)
            } else {
                activity.getString(R.string.action_record)
            },
        )
        btnSaveLoop.setTextIfChanged(
            if (snap.dashcamBufferSec > 0) {
                activity.getString(R.string.action_save_loop_fmt, snap.dashcamBufferSec)
            } else {
                activity.getString(R.string.action_save_loop)
            },
        )
        btnBrowserOn.isVisible = snap.browserViewUrl != null
        snap.browserViewUrl?.let { btnBrowserOn.showSummary(R.string.action_browser_on, it) }
        txtTrip.setTextIfChanged(tripLine(snap, settings.isMetric))
    }

    private fun currentStatus() = driveStatus(orchestrator.uiState.snapshot(), orchestrator.connectProblem)

    private fun onAction(action: DriveAction?) {
        when (action) {
            DriveAction.ENTER_ADDRESS -> shell.openDevice(R.id.editHost)
            DriveAction.ENTER_KEY -> shell.openDevice(R.id.editAccessKey)
            DriveAction.CHECK_COMMA -> shell.openDevice()
            DriveAction.OPEN_HOTSPOT -> activity.openHotspotSettings()
            DriveAction.TRY_AGAIN -> orchestrator.reconnectNow()
            DriveAction.SHOW_VIDEO -> orchestrator.showVideoAnyway()
            DriveAction.EXIT_DEMO -> orchestrator.setDemoUnlocked(false)
            null -> return
        }
        shell.refresh()
    }

    private fun openLiveView(details: Boolean) =
        activity.startActivity(LiveViewActivity.createIntent(activity, detailsMode = details))

    private fun takeSnapshot() {
        activity.lifecycleScope.launch {
            val snap = withContext(Dispatchers.IO) { orchestrator.captureHudSnapshot(exportToGallery = false) }
            activity.toast(if (snap != null) R.string.msg_snapshot_saved else R.string.msg_snapshot_failed)
            shell.refresh()
        }
    }

    private fun showBrowserView() {
        val url = orchestrator.uiState.snapshot().browserViewUrl ?: return
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.action_browser_on)
            .setMessage(activity.getString(R.string.browser_on_message, url))
            .setPositiveButton(R.string.action_ok, null)
            .setNeutralButton(R.string.action_copy_address) { _, _ ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText(activity.getString(R.string.action_browser), url))
                activity.toast(R.string.msg_address_copied)
            }
            .setNegativeButton(R.string.action_stop) { _, _ ->
                orchestrator.stopBrowserView()
                shell.refresh()
            }
            .show()
    }

    private fun showChecks() {
        val snap = orchestrator.uiState.snapshot()
        val report = orchestrator.readinessReport()
        val lines = report.checks.map { check ->
            val good = check.ok && !check.warning
            activity.getString(if (good) R.string.check_ok_fmt else R.string.check_warn_fmt, checkName(check.name), check.detail)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.checks_title)
            .setMessage((listOf(linkLine(snap)) + lines).joinToString("\n"))
            .setPositiveButton(R.string.action_ok, null)
            .show()
    }

    private fun linkLine(snap: OpenpilotUiSnapshot): String {
        if (!snap.isConnected) return currentStatus().line(activity)
        if (snap.overBluetooth) {
            return activity.getString(R.string.connect_by_bt) + " · " + activity.getString(R.string.stats_only_rate_fmt, snap.telemetryFps)
        }
        val delay = if (snap.linkStats.rttMs >= 0) {
            activity.getString(R.string.link_rtt_fmt, snap.linkStats.rttMs)
        } else {
            activity.getString(R.string.link_rtt_pending)
        }
        val host = snap.activeHost ?: activity.getString(snap.statusRes())
        if (snap.statsOnly) return activity.getString(R.string.drive_link_stats_only_fmt, host, snap.telemetryFps, delay)
        return activity.getString(R.string.drive_link_stats_fmt, host, snap.videoFps, delay)
    }

    private fun problemLine(snap: OpenpilotUiSnapshot, report: ReadinessReport): String? {
        if (!snap.canCapture || snap.telemetryStale || report.overallStatus != ReadinessStatus.ATTENTION) return null
        val problems = report.checks.filter { !it.ok || it.warning }.take(2)
            .joinToString(" · ") { "${checkName(it.name)}: ${it.detail}" }
        return activity.getString(R.string.drive_check_fmt, problems)
    }

    /** The evaluator's own names also go into diagnostics, so they stay as they are there. */
    private fun checkName(name: String): String = when (name) {
        "Link", "WebRTC Link" -> activity.getString(R.string.check_connection)
        "Fork / Model" -> activity.getString(R.string.check_software)
        "Thermal" -> activity.getString(R.string.check_temperature)
        "Disk Free" -> activity.getString(R.string.check_storage)
        "Map / Limits" -> activity.getString(R.string.label_sign)
        else -> name
    }

    private fun tripLine(snap: OpenpilotUiSnapshot, isMetric: Boolean): String {
        val trip = snap.liveTrip
        if (!trip.active) {
            val last = orchestrator.driveInsights.listRecentTrips(1).firstOrNull() ?: return activity.getString(R.string.drive_trip_summary_idle)
            return activity.getString(
                R.string.drive_trip_summary_last_fmt,
                if (isMetric) last.distanceKm else last.distanceMiles,
                activity.getString(if (isMetric) R.string.unit_km else R.string.unit_mi),
                last.assistedPercent,
                activity.resources.getQuantityString(R.plurals.count_disengagements, last.disengagements, last.disengagements),
            )
        }
        return activity.getString(
            R.string.drive_trip_summary_fmt,
            if (isMetric) trip.distanceKm else trip.distanceMiles,
            activity.getString(if (isMetric) R.string.unit_km else R.string.unit_mi),
            trip.engagementPercent,
            maxOf(trip.peakLatG, trip.peakLongG),
            trip.bookmarks,
        )
    }
}
