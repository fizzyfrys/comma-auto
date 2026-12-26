package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.TripSessionRecord
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.slider.Slider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Plays back one trip from what this phone saved: its route, events and recordings. */
class TripReplayActivity : AppCompatActivity() {

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var routeView: TripRouteView
    private lateinit var slider: Slider
    private lateinit var txtMoment: TextView
    private lateinit var txtRecording: TextView
    private lateinit var btnPlay: MaterialButton
    private lateinit var btnRecording: MaterialButton
    private lateinit var btnMaps: MaterialButton

    private val clock = SimpleDateFormat("h:mm:ss a", Locale.US)
    private var replay: TripReplay? = null
    private var isMetric = false

    /** Null until the trip is loaded for the first time. */
    private var positionMs: Long? = null
    private var loadJob: Job? = null
    private var playJob: Job? = null
    private var playWhenLoaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trip_replay)
        padForSystemBars(findViewById(R.id.tripReplayRoot))
        orchestrator = CommaAutoApp.orchestrator(this)
        routeView = findViewById(R.id.replayRoute)
        slider = findViewById(R.id.replaySlider)
        txtMoment = findViewById(R.id.txtReplayMoment)
        txtRecording = findViewById(R.id.txtReplayRecording)
        btnPlay = findViewById(R.id.btnReplayPlay)
        btnRecording = findViewById(R.id.btnReplayRecording)
        btnMaps = findViewById(R.id.btnReplayMaps)

        // Leaves room for the slider under the route on a phone held sideways.
        val routeHeightDp = (resources.configuration.screenHeightDp * 0.4f).coerceIn(130f, 300f)
        routeView.updateLayoutParams { height = (routeHeightDp * resources.displayMetrics.density).toInt() }

        if (savedInstanceState != null && savedInstanceState.containsKey(STATE_POSITION)) {
            positionMs = savedInstanceState.getLong(STATE_POSITION)
            playWhenLoaded = savedInstanceState.getBoolean(STATE_PLAYING)
        }

        findViewById<View>(R.id.btnReplayBack).setOnClickListener { finish() }
        btnPlay.setOnClickListener { if (playJob == null) play() else pause() }
        slider.setLabelFormatter { value -> clock.format(Date((replay?.startMs ?: 0L) + (value * 1_000).toLong())) }
        slider.addOnChangeListener { _, value, fromUser ->
            val start = replay?.startMs
            if (fromUser && start != null) showMoment(start + (value * 1_000).toLong())
        }
        btnRecording.setOnClickListener {
            val clip = positionMs?.let { replay?.clipAt(it) }?.clip ?: return@setOnClickListener
            pause()
            playVideo(clip)
        }
        btnMaps.setOnClickListener { openInMaps() }
    }

    /** Loads again on every return, because a trip that is still going on can have grown. */
    override fun onStart() {
        super.onStart()
        val tripId = intent.getStringExtra(EXTRA_TRIP_ID)
        loadJob = lifecycleScope.launch {
            val settings = orchestrator.currentSettings()
            val useLocation = settings.vehicleLocationEnabled
            isMetric = settings.isMetric
            val loaded = withContext(Dispatchers.IO) {
                orchestrator.driveInsights.listRecentTrips().firstOrNull { it.id == tripId }?.let { trip ->
                    val events = orchestrator.eventRepo.listEvents()
                    trip to TripReplay(
                        trip = trip,
                        route = if (useLocation) orchestrator.tripRouteStore.listRoutes().firstOrNull { it.tripId == tripId }?.points.orEmpty() else emptyList(),
                        allEvents = if (useLocation) events else events.map { it.copy(latitude = null, longitude = null) },
                        allClips = orchestrator.clipStore.listClips(),
                    )
                }
            }
            if (loaded == null) {
                toast(R.string.replay_trip_gone)
                finish()
            } else {
                showTrip(loaded.first, loaded.second, useLocation)
            }
        }
    }

    override fun onStop() {
        loadJob?.cancel()
        // Turning the phone also stops the screen, but then playback goes on in the new one.
        playWhenLoaded = isChangingConfigurations && (playJob != null || playWhenLoaded)
        pause()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        positionMs?.let { outState.putLong(STATE_POSITION, it) }
        outState.putBoolean(STATE_PLAYING, playWhenLoaded)
    }

    private fun showTrip(trip: TripSessionRecord, replay: TripReplay, useLocation: Boolean) {
        this.replay = replay
        findViewById<TextView>(R.id.txtReplayTitle).text = trip.roadName.ifBlank { getString(R.string.trip_untitled) }
        findViewById<TextView>(R.id.txtReplaySummary).text = getString(
            R.string.replay_summary_fmt,
            SimpleDateFormat("EEE, MMM d · h:mm a", Locale.US).format(Date(trip.startedAtMs)),
            if (isMetric) trip.distanceKm else trip.distanceMiles,
            getString(if (isMetric) R.string.unit_km else R.string.unit_mi),
            (trip.durationSec / 60L).coerceAtLeast(1L),
        )

        val hasRoute = replay.points.isNotEmpty()
        routeView.isVisible = hasRoute
        findViewById<View>(R.id.txtReplayLegend).isVisible = hasRoute
        btnMaps.isVisible = replay.points.isNotEmpty() || replay.events.any { replay.spotOf(it) != null }
        findViewById<TextView>(R.id.txtReplayNoRoute).apply {
            isVisible = !hasRoute
            setText(if (useLocation) R.string.replay_no_route else R.string.replay_no_route_location_off)
        }
        if (hasRoute) routeView.setReplay(replay, isMetric)

        val seconds = (replay.endMs - replay.startMs) / 1_000f
        slider.value = 0f
        slider.valueTo = seconds
        slider.isEnabled = true
        btnPlay.isEnabled = true
        btnRecording.isVisible = replay.clips.isNotEmpty()
        showEvents(replay.events)
        showMoment(positionMs ?: replay.startMs)
        if (playWhenLoaded) play()
        playWhenLoaded = false
    }

    private fun showMoment(timeMs: Long) {
        val replay = replay ?: return
        val time = timeMs.coerceIn(replay.startMs, replay.endMs)
        positionMs = time
        slider.value = ((time - replay.startMs) / 1_000f).coerceIn(0f, slider.valueTo)
        routeView.showTime(time)

        val clockText = clock.format(Date(time))
        val moment = replay.at(time)
        txtMoment.setTextIfChanged(
            when {
                moment != null -> getString(
                    R.string.replay_moment_fmt,
                    clockText,
                    speed(moment.speedMs),
                    getString(
                        when (moment.who) {
                            WhoDrove.OPENPILOT -> R.string.replay_who_openpilot
                            WhoDrove.STEERING_ONLY -> R.string.replay_who_steering
                            WhoDrove.DRIVER -> R.string.replay_who_driver
                            WhoDrove.OPENPILOT_JUST_STOPPED -> R.string.replay_who_stopped
                        },
                    ),
                )
                replay.points.isEmpty() -> clockText
                else -> getString(R.string.replay_moment_gap_fmt, clockText)
            },
        )
        btnMaps.isEnabled = replay.spotAt(time) != null
        val clip = replay.clipAt(time)
        btnRecording.isEnabled = clip != null
        txtRecording.setTextIfChanged(
            when {
                clip != null -> getString(
                    R.string.replay_recording_at_fmt,
                    String.format(Locale.US, "%d:%02d", clip.offsetSec / 60, clip.offsetSec % 60),
                )
                replay.clips.isEmpty() -> getString(R.string.replay_no_recordings)
                else -> getString(R.string.replay_no_recording_now)
            },
        )
    }

    private fun speed(ms: Double) = getString(
        R.string.replay_speed_fmt,
        (ms * if (isMetric) MS_TO_KPH else MS_TO_MPH).roundToInt(),
        getString(if (isMetric) R.string.unit_kmh else R.string.unit_mph),
    )

    private fun play() {
        val replay = replay ?: return
        if ((positionMs ?: 0L) >= replay.endMs) showMoment(replay.startMs)
        btnPlay.setText(R.string.replay_pause)
        // A screen reader would otherwise read out every step.
        txtMoment.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        playJob = lifecycleScope.launch {
            var before = SystemClock.elapsedRealtime()
            while ((positionMs ?: 0L) < replay.endMs) {
                delay(FRAME_MS)
                val now = SystemClock.elapsedRealtime()
                showMoment((positionMs ?: 0L) + (now - before) * PLAY_SPEED)
                before = now
            }
            pause()
        }
    }

    private fun pause() {
        playJob?.cancel()
        playJob = null
        btnPlay.setText(R.string.replay_play)
        txtMoment.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun showEvents(events: List<DriveEvent>) {
        val list = findViewById<LinearLayout>(R.id.replayEvents)
        list.removeAllViews()
        findViewById<View>(R.id.txtReplayNoEvents).isVisible = events.isEmpty()
        events.forEach { list.addView(eventCard(it)) }
    }

    private fun eventCard(event: DriveEvent): View {
        val density = resources.displayMetrics.density
        val pad = (12 * density).toInt()
        val letter = TextView(this).apply {
            text = event.type.letter
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(getColor(R.color.comma_bg))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(event.type.badgeColor)
            }
            minWidth = (28 * density).toInt()
            minHeight = minWidth
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val title = TextView(this).apply {
            text = getString(R.string.event_title_fmt, event.type.label, event.title)
            setTextColor(event.type.badgeColor)
            textSize = 14f
        }
        val detail = TextView(this).apply {
            text = listOf(clock.format(Date(event.timestampMs)), speed(event.speedMs), event.roadName)
                .filter { it.isNotBlank() }.joinToString(" · ")
            setTextColor(getColor(R.color.comma_text_secondary))
            textSize = 12f
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, 0, 0)
            addView(title)
            addView(detail)
        }
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (48 * density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
            addView(letter)
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        return MaterialCardView(this).apply {
            setCardBackgroundColor(getColor(R.color.comma_surface))
            strokeColor = getColor(R.color.comma_border)
            strokeWidth = density.toInt()
            radius = 12f * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (8 * density).toInt() }
            addView(row)
            setOnClickListener {
                pause()
                showMoment(event.timestampMs)
                this@TripReplayActivity.findViewById<ScrollView>(R.id.replayScroll).smoothScrollTo(0, 0)
            }
        }
    }

    private fun openInMaps() {
        val spot = positionMs?.let { replay?.spotAt(it) } ?: return
        val uri = String.format(Locale.US, "geo:%1\$.6f,%2\$.6f?q=%1\$.6f,%2\$.6f", spot.lat, spot.lon)
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
            .onFailure { toast(R.string.msg_no_maps_app) }
    }

    companion object {
        private const val EXTRA_TRIP_ID = "trip_id"
        private const val STATE_POSITION = "position"
        private const val STATE_PLAYING = "playing"
        private const val PLAY_SPEED = 20L
        private const val FRAME_MS = 50L

        fun createIntent(context: Context, tripId: String): Intent =
            Intent(context, TripReplayActivity::class.java).putExtra(EXTRA_TRIP_ID, tripId)
    }
}
