package ai.comma.auto.widget

import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.CommaSettingsRepository
import ai.comma.auto.service.ConnectProblem
import ai.comma.auto.service.DriveInsightsRepository
import ai.comma.auto.service.ParkedLocation
import ai.comma.auto.service.TripSessionRecord
import ai.comma.auto.ui.MainActivity
import ai.comma.auto.ui.driveStatus
import ai.comma.auto.ui.mapIntent
import ai.comma.auto.ui.parkedTime
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Everything the widget shows. */
internal data class WidgetContent(val status: String, val drive: String?, val parked: String?, val spot: ParkedLocation?)

/** [snap] is null while nothing in this process has used the connection yet. */
internal fun Context.widgetContent(
    snap: OpenpilotUiSnapshot?,
    problem: ConnectProblem?,
    ending: Boolean,
    metric: Boolean,
    trip: TripSessionRecord?,
    spot: ParkedLocation?,
): WidgetContent {
    val idle = snap == null || ending || snap.phase == ConnectionPhase.DISCONNECTED
    val drive = trip?.let {
        getString(
            R.string.widget_drive_fmt,
            if (metric) it.distanceKm else it.distanceMiles,
            getString(if (metric) R.string.unit_km else R.string.unit_mi),
            it.assistedPercent,
        )
    }
    // With the comma connected the spot moves along with the car
    val parked = spot.takeIf { snap?.phase != ConnectionPhase.CONNECTED || ending }
    return WidgetContent(
        status = if (idle) getString(R.string.status_disconnected) else driveStatus(snap!!, problem).line(this),
        drive = drive,
        parked = parked?.let {
            getString(if (it.moving) R.string.widget_last_seen_fmt else R.string.widget_parked_fmt, parkedTime(it.timestampMs))
        },
        spot = parked,
    )
}

/**
 * Keeps the home screen widget in step with the app, only while one is placed and only when something it shows
 * has changed. It never wakes the phone. The launcher keeps the last picture after Android ends the app, so every
 * start of the app draws it again, and "Live" is taken back as soon as the last screen closes.
 */
internal class HomeWidget(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val listener: () -> Unit = { changes.trySend(Unit) }
    private val drawLock = Any()
    private var job: Job? = null

    @Volatile
    private var orchestrator: CommaConnectionOrchestrator? = null
    private var shown: WidgetContent? = null

    fun start() {
        scope.launch {
            if (placedIds().isEmpty()) return@launch
            setPlaced(true)
            listener()
        }
    }

    @Synchronized
    fun follow(source: CommaConnectionOrchestrator) {
        orchestrator = source
        if (job != null) source.uiState.addListener(listener)
    }

    @Synchronized
    fun setPlaced(placed: Boolean) {
        if (placed == (job != null)) return
        if (placed) {
            orchestrator?.uiState?.addListener(listener)
            job = scope.launch {
                for (change in changes) {
                    draw(force = false)
                    delay(MIN_INTERVAL_MS) // telemetry reports changes many times a second
                }
            }
        } else {
            orchestrator?.uiState?.removeListener(listener)
            job?.cancel()
            job = null
        }
    }

    /** For a new or resized widget, which needs drawing even when nothing has changed. */
    fun redraw(onDone: () -> Unit) {
        setPlaced(true)
        scope.launch {
            try {
                draw(force = true)
            } finally {
                onDone()
            }
        }
    }

    private fun placedIds(): IntArray =
        AppWidgetManager.getInstance(app)?.getAppWidgetIds(ComponentName(app, CommaWidgetProvider::class.java)) ?: IntArray(0)

    /** The widget is never worth ending a drive for, so a launcher that misbehaves is only logged. */
    private fun draw(force: Boolean) {
        synchronized(drawLock) {
            runCatching {
                val content = content()
                if (!force && content == shown) return
                val manager = AppWidgetManager.getInstance(app)
                for (id in placedIds()) manager.updateAppWidget(id, views(manager, id, content))
                shown = content
            }.onFailure { Log.w("HomeWidget", "Could not update the widget", it) }
        }
    }

    private fun content(): WidgetContent {
        val source = orchestrator
        val settings = source?.settingsRepo ?: CommaSettingsRepository(app)
        val insights = source?.driveInsights ?: DriveInsightsRepository(app)
        return app.widgetContent(
            snap = source?.uiState?.snapshot(),
            problem = source?.connectProblem,
            ending = source?.isLingering == true,
            metric = (source?.currentSettings() ?: settings.load()).isMetric,
            trip = insights.listRecentTrips(1).firstOrNull(),
            spot = settings.getParkedLocation(),
        )
    }

    private fun views(manager: AppWidgetManager, id: Int, content: WidgetContent): RemoteViews {
        val small = views(R.layout.widget_small, content, all = false)
        val tall = views(R.layout.widget_small, content, all = true)
        val wide = views(R.layout.widget_wide, content, all = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return RemoteViews(
                mapOf(SizeF(100f, 40f) to small, SizeF(100f, TALL_DP.toFloat()) to tall, SizeF(WIDE_DP.toFloat(), 40f) to wide),
            )
        }
        // Width and height with the phone upright
        val options = manager.getAppWidgetOptions(id)
        return when {
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) >= WIDE_DP -> wide
            options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) >= TALL_DP -> tall
            else -> small
        }
    }

    /** Without [all] there is room for one line under the status: the parked spot, or else the last drive. */
    private fun views(layout: Int, content: WidgetContent, all: Boolean) = RemoteViews(app.packageName, layout).apply {
        val drive = content.drive.takeIf { all || content.parked == null }
        setTextViewText(R.id.widgetStatus, content.status)
        setTextViewText(R.id.widgetDrive, drive)
        setViewVisibility(R.id.widgetDrive, if (drive == null) View.GONE else View.VISIBLE)
        setTextViewText(R.id.widgetParked, content.parked)
        setViewVisibility(R.id.widgetParked, if (content.parked == null) View.GONE else View.VISIBLE)
        setOnClickPendingIntent(
            android.R.id.background,
            open(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)),
        )
        content.spot?.let {
            setContentDescription(R.id.widgetParked, app.getString(R.string.widget_parked_desc_fmt, content.parked))
            setOnClickPendingIntent(R.id.widgetParked, open(app.mapIntent(it.latitude, it.longitude, R.string.section_parked)))
        }
    }

    private fun open(intent: Intent): PendingIntent = PendingIntent.getActivity(
        app,
        0,
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private companion object {
        const val MIN_INTERVAL_MS = 1_000L
        const val WIDE_DP = 250
        const val TALL_DP = 120
    }
}
