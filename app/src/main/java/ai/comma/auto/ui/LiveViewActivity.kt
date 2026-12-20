package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Dedicated full-screen HUD & telemetry dashboard viewer with Picture-in-Picture (PiP),
 * Live Copy MP4 recording toggle, Browser View server toggle, and RiView-style 4-card Details mode.
 */
class LiveViewActivity : AppCompatActivity() {

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var liveViewRoot: FrameLayout
    private lateinit var liveHudView: LiveHudPreviewView
    private lateinit var detailsDashboardView: DetailsDashboardView
    private lateinit var txtLiveStatusPill: TextView
    private lateinit var controlsOverlay: View

    private lateinit var btnLiveCam: MaterialButton
    private lateinit var btnLiveLayout: MaterialButton
    private lateinit var btnLiveDetails: MaterialButton
    private lateinit var btnLiveRecord: MaterialButton
    private lateinit var btnLivePip: MaterialButton
    private lateinit var btnLiveBrowser: MaterialButton
    private lateinit var btnLiveBookmark: MaterialButton
    private lateinit var btnLiveSnapshot: MaterialButton
    private lateinit var btnLiveSaveLoop: MaterialButton

    private val handler = Handler(Looper.getMainLooper())
    private var detailsMode: Boolean = false
    private var controlsVisible: Boolean = true
    private var hasStartedClient: Boolean = false

    private val hideControlsRunnable = Runnable {
        if (!isInPictureInPictureMode) {
            setControlsVisible(false)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live_view)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveMode()

        orchestrator = CommaAutoApp.orchestrator(this)
        detailsMode = intent?.getBooleanExtra(EXTRA_DETAILS_MODE, false) ?: false

        liveViewRoot = findViewById(R.id.liveViewRoot)
        liveHudView = findViewById(R.id.liveHudView)
        detailsDashboardView = findViewById(R.id.detailsDashboardView)
        txtLiveStatusPill = findViewById(R.id.txtLiveStatusPill)
        controlsOverlay = findViewById(R.id.controlsOverlay)

        btnLiveCam = findViewById(R.id.btnLiveCam)
        btnLiveLayout = findViewById(R.id.btnLiveLayout)
        btnLiveDetails = findViewById(R.id.btnLiveDetails)
        btnLiveRecord = findViewById(R.id.btnLiveRecord)
        btnLivePip = findViewById(R.id.btnLivePip)
        btnLiveBrowser = findViewById(R.id.btnLiveBrowser)
        btnLiveBookmark = findViewById(R.id.btnLiveBookmark)
        btnLiveSnapshot = findViewById(R.id.btnLiveSnapshot)
        btnLiveSaveLoop = findViewById(R.id.btnLiveSaveLoop)

        val toggleOverlayClickListener = View.OnClickListener {
            if (!isInPictureInPictureMode) {
                setControlsVisible(!controlsVisible)
            }
        }
        liveViewRoot.setOnClickListener(toggleOverlayClickListener)
        detailsDashboardView.setOnClickListener(toggleOverlayClickListener)

        val hudGestureDetector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    liveHudView.performClick()
                    if (!isInPictureInPictureMode) {
                        setControlsVisible(!controlsVisible)
                    }
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    orchestrator.bookmarkMoment()
                    Toast.makeText(this@LiveViewActivity, "★ Moment bookmarked", Toast.LENGTH_SHORT).show()
                    refreshOverlayLabels()
                    return true
                }

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float,
                ): Boolean {
                    if (abs(velocityX) > 450f && abs(velocityX) > abs(velocityY) * 1.4f) {
                        val next = orchestrator.cycleHudLayout()
                        Toast.makeText(this@LiveViewActivity, "HUD Layout: ${next.displayName}", Toast.LENGTH_SHORT).show()
                        refreshOverlayLabels()
                        return true
                    }
                    return false
                }
            },
        )
        installHudGestures(hudGestureDetector)

        txtLiveStatusPill.setOnClickListener {
            val url = orchestrator.uiState.snapshot().browserViewUrl
            if (!url.isNullOrBlank()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("CommaAuto Browser View URL", url))
                Toast.makeText(this, "Copied $url", Toast.LENGTH_SHORT).show()
            }
        }

        btnLiveCam.setOnClickListener {
            orchestrator.cycleCameraMode()
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveLayout.setOnClickListener {
            orchestrator.cycleHudLayout()
            if (detailsMode) {
                detailsMode = false
                applyModeVisibility()
            }
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveDetails.setOnClickListener {
            detailsMode = !detailsMode
            applyModeVisibility()
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveRecord.setOnClickListener {
            val started = orchestrator.toggleRecording()
            Toast.makeText(
                this,
                if (started) "Recording Live Copy MP4…" else "Saving Live Copy MP4…",
                Toast.LENGTH_SHORT,
            ).show()
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLivePip.setOnClickListener {
            enterPipIfSupported()
        }

        btnLiveBrowser.setOnClickListener {
            val url = orchestrator.toggleBrowserView()
            Toast.makeText(
                this,
                if (url != null) "Browser View active: $url" else "Browser View stopped",
                Toast.LENGTH_LONG,
            ).show()
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveBookmark.setOnClickListener {
            orchestrator.bookmarkMoment()
            Toast.makeText(this, "★ Moment bookmarked", Toast.LENGTH_SHORT).show()
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveSnapshot.setOnClickListener {
            lifecycleScope.launch {
                val snap = withContext(Dispatchers.IO) {
                    orchestrator.captureHudSnapshot(exportToGallery = false)
                }
                val msg = if (snap != null) "Saved ${snap.fileName}" else "Snapshot failed"
                Toast.makeText(this@LiveViewActivity, msg, Toast.LENGTH_SHORT).show()
            }
            scheduleControlsHide()
        }

        btnLiveSaveLoop.setOnClickListener {
            orchestrator.saveDashcamLoopClipAsync("Live View") { clip ->
                val msg = if (clip != null) {
                    "Saved ${clip.durationSec}s dashcam loop"
                } else {
                    "Buffer empty — enable Dashcam Loop during stream"
                }
                Toast.makeText(this@LiveViewActivity, msg, Toast.LENGTH_SHORT).show()
            }
            scheduleControlsHide()
        }

        findViewById<MaterialButton>(R.id.btnLiveExit).setOnClickListener {
            finish()
        }

        applyModeVisibility()
        refreshOverlayLabels()
        scheduleControlsHide()
    }

    override fun onStart() {
        super.onStart()
        if (!hasStartedClient) {
            orchestrator.acquireClient()
            hasStartedClient = true
        }
        liveHudView.bind(orchestrator) {
            refreshOverlayLabels()
        }
        detailsDashboardView.bind(orchestrator)
        refreshOverlayLabels()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(hideControlsRunnable)
        liveHudView.unbind()
        detailsDashboardView.unbind()
        if (hasStartedClient) {
            orchestrator.releaseClient()
            hasStartedClient = false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val snap = orchestrator.uiState.snapshot()
        val shouldPip = snap.isConnected ||
            snap.phase == ConnectionPhase.DEMO_SIMULATION ||
            orchestrator.isRecording()
        if (shouldPip && !isInPictureInPictureMode) {
            enterPipIfSupported()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        liveHudView.isPipMode = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            handler.removeCallbacks(hideControlsRunnable)
            controlsOverlay.visibility = View.GONE
            txtLiveStatusPill.visibility = View.GONE
            liveHudView.visibility = View.VISIBLE
            detailsDashboardView.visibility = View.GONE
        } else {
            applyModeVisibility()
            setControlsVisible(true)
            applyImmersiveMode()
        }
    }

    private fun enterPipIfSupported() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "Picture-in-Picture unavailable on this device", Toast.LENGTH_SHORT).show()
            return
        }
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        enterPictureInPictureMode(params)
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun installHudGestures(detector: GestureDetector) {
        liveHudView.setOnTouchListener { _, event -> detector.onTouchEvent(event) }
    }

    private fun applyModeVisibility() {
        if (isInPictureInPictureMode) return
        liveHudView.visibility = if (detailsMode) View.GONE else View.VISIBLE
        detailsDashboardView.visibility = if (detailsMode) View.VISIBLE else View.GONE
    }

    private fun setControlsVisible(visible: Boolean) {
        controlsVisible = visible
        val vis = if (visible) View.VISIBLE else View.GONE
        controlsOverlay.visibility = vis
        txtLiveStatusPill.visibility = vis
        if (visible) {
            refreshOverlayLabels()
            scheduleControlsHide()
        } else {
            handler.removeCallbacks(hideControlsRunnable)
        }
    }

    private fun scheduleControlsHide() {
        handler.removeCallbacks(hideControlsRunnable)
        if (!isInPictureInPictureMode && controlsVisible) {
            handler.postDelayed(hideControlsRunnable, AUTO_HIDE_MS)
        }
    }

    private fun refreshOverlayLabels() {
        if (!controlsVisible || isInPictureInPictureMode) return
        val snap = orchestrator.uiState.snapshot()
        val settings = orchestrator.currentSettings()

        btnLiveCam.text = getString(R.string.label_cam_fmt, settings.cameraMode.displayName)
        btnLiveLayout.text = getString(R.string.label_hud_fmt, settings.hudLayout.displayName)
        btnLiveDetails.text = getString(
            if (detailsMode) R.string.action_hud_view else R.string.action_details,
        )
        btnLiveRecord.text = if (snap.isRecording) {
            getString(R.string.action_rec_sec_fmt, snap.recordingDurationSec)
        } else {
            getString(R.string.action_record)
        }
        btnLiveRecord.setTextColor(
            getColor(if (snap.isRecording) R.color.comma_red else R.color.comma_text_primary),
        )
        btnLiveBrowser.text = getString(
            if (snap.browserViewUrl != null) R.string.action_browser_on else R.string.action_browser,
        )
        btnLiveBrowser.setTextColor(
            getColor(if (snap.browserViewUrl != null) R.color.comma_green else R.color.comma_text_primary),
        )
        btnLiveSaveLoop.text = if (snap.dashcamBufferSec > 0) {
            getString(R.string.action_save_loop_fmt, snap.dashcamBufferSec)
        } else {
            getString(R.string.action_save_loop)
        }

        val parts = mutableListOf<String>()
        parts += snap.phase.label.uppercase(java.util.Locale.US)
        if (snap.videoFps > 0 || snap.telemetryFps > 0) {
            parts += getString(R.string.live_fps_hz_fmt, snap.videoFps, snap.telemetryFps)
        }
        if (snap.linkStats.rttMs >= 0) {
            parts += getString(R.string.live_rtt_fmt, snap.linkStats.rttMs)
        }
        if (snap.isRecording) {
            parts += getString(R.string.action_rec_sec_fmt, snap.recordingDurationSec)
        }
        if (snap.browserViewUrl != null) {
            parts += getString(R.string.live_web_pill_fmt, snap.browserViewUrl)
        }
        txtLiveStatusPill.text = parts.joinToString(" · ")
    }

    private fun applyImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    companion object {
        private const val EXTRA_DETAILS_MODE = "extra_details_mode"
        private const val AUTO_HIDE_MS = 4_500L

        fun createIntent(context: Context, detailsMode: Boolean = false): Intent {
            return Intent(context, LiveViewActivity::class.java).apply {
                putExtra(EXTRA_DETAILS_MODE, detailsMode)
            }
        }
    }
}
