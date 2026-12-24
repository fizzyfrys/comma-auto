package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.HudLayout
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.app.Dialog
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
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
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
 * recording and Browser view toggles, and the RiView-style card Details mode.
 */
class LiveViewActivity : AppCompatActivity() {

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var liveViewRoot: FrameLayout
    private lateinit var liveHudView: LiveHudPreviewView
    private lateinit var detailsDashboardView: DetailsDashboardView
    private lateinit var txtLiveStatusPill: TextView
    private lateinit var controlsOverlay: View
    private lateinit var btnLiveExit: View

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
    private var openDialog: Dialog? = null
    private val notifications = NotificationPrompt(this)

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
        btnLiveExit = findViewById(R.id.btnLiveExit)
        keepOverlaysClearOfCutouts()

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
                    if (!orchestrator.uiState.snapshot().canCapture) return true
                    orchestrator.bookmarkMoment()
                    toast(R.string.msg_marked)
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
                        toast(R.string.msg_layout_fmt, getString(next.labelRes))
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
                cm?.setPrimaryClip(ClipData.newPlainText(getString(R.string.action_browser), url))
                toast(R.string.msg_address_copied)
            }
        }

        btnLiveCam.setOnClickListener {
            openDialog(showCameraChoices(orchestrator) { refreshOverlayLabels() })
        }

        btnLiveLayout.setOnClickListener {
            openDialog(
                showChoices(
                    R.string.label_layout,
                    HudLayout.entries,
                    // Details replaces the layout, so any choice there has to count as a change.
                    orchestrator.currentSettings().hudLayout.takeUnless { detailsMode },
                    { getString(it.labelRes) },
                ) { layout ->
                    orchestrator.updateSettings { it.copy(hudLayout = layout) }
                    detailsMode = false
                    applyModeVisibility()
                    refreshOverlayLabels()
                },
            )
        }

        btnLiveDetails.setOnClickListener {
            detailsMode = !detailsMode
            applyModeVisibility()
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveRecord.setOnClickListener {
            toggleRecording(orchestrator, notifications)
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLivePip.setOnClickListener {
            enterPipIfSupported()
        }

        btnLiveBrowser.setOnClickListener {
            toggleBrowserView(orchestrator, notifications)
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveBookmark.setOnClickListener {
            orchestrator.bookmarkMoment()
            toast(R.string.msg_marked)
            refreshOverlayLabels()
            scheduleControlsHide()
        }

        btnLiveSnapshot.setOnClickListener {
            lifecycleScope.launch {
                val snap = withContext(Dispatchers.IO) {
                    orchestrator.captureHudSnapshot(exportToGallery = false)
                }
                toast(if (snap != null) R.string.msg_snapshot_saved else R.string.msg_snapshot_failed)
            }
            scheduleControlsHide()
        }

        btnLiveSaveLoop.setOnClickListener {
            openDialog(saveLastSeconds(orchestrator, "Live View") { refreshOverlayLabels() })
        }

        btnLiveExit.setOnClickListener {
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

    override fun onDestroy() {
        openDialog?.dismiss()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // A dialog can bring the system bars back.
        if (hasFocus && !isInPictureInPictureMode) applyImmersiveMode()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (notifications.isShowing) return // the permission question also counts as leaving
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
            btnLiveExit.visibility = View.GONE
            openDialog?.dismiss()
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
            toast(R.string.msg_pip_unavailable)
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
        btnLiveExit.visibility = vis
        if (visible) {
            refreshOverlayLabels()
            scheduleControlsHide()
        } else {
            handler.removeCallbacks(hideControlsRunnable)
        }
    }

    private fun scheduleControlsHide() {
        handler.removeCallbacks(hideControlsRunnable)
        if (isInPictureInPictureMode || !controlsVisible) return
        val accessibility = getSystemService(AccessibilityManager::class.java)
        if (accessibility.isTouchExplorationEnabled) return // a screen reader user could not find them again
        val delayMs = accessibility.getRecommendedTimeoutMillis(AUTO_HIDE_MS, AccessibilityManager.FLAG_CONTENT_CONTROLS)
        handler.postDelayed(hideControlsRunnable, delayMs.toLong())
    }

    /** Keeps the controls on screen until [dialog] closes. */
    private fun openDialog(dialog: Dialog?) {
        if (dialog == null) {
            scheduleControlsHide()
            return
        }
        handler.removeCallbacks(hideControlsRunnable)
        openDialog = dialog
        dialog.setOnDismissListener {
            openDialog = null
            scheduleControlsHide()
        }
    }

    /** The picture fills the screen; only text and buttons move away from the camera cutout and any visible bars. */
    private fun keepOverlaysClearOfCutouts() {
        val overlays = findViewById<View>(R.id.liveOverlays)
        ViewCompat.setOnApplyWindowInsetsListener(liveViewRoot) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            overlays.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            liveHudView.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            detailsDashboardView.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun refreshOverlayLabels() {
        if (!controlsVisible || isInPictureInPictureMode) return
        val snap = orchestrator.uiState.snapshot()
        val settings = orchestrator.currentSettings()

        liveHudView.describe(R.string.desc_live_view, snap)
        detailsDashboardView.describe(R.string.desc_details, snap)
        btnLiveCam.text = getString(R.string.setting_value_fmt, getString(R.string.label_camera), getString(settings.cameraMode.labelRes))
        btnLiveLayout.text = getString(R.string.setting_value_fmt, getString(R.string.label_layout), getString(settings.hudLayout.labelRes))
        btnLiveDetails.text = getString(
            if (detailsMode) R.string.action_hud_view else R.string.action_details,
        )
        btnLiveRecord.isEnabled = snap.canCapture || snap.isRecording
        btnLiveBookmark.isEnabled = snap.canCapture
        btnLiveSnapshot.isEnabled = snap.canCapture
        btnLiveSaveLoop.isEnabled = snap.canCapture
        btnLiveRecord.text = if (snap.isRecording) {
            getString(R.string.action_rec_sec_fmt, snap.recordingDurationSec)
        } else {
            getString(R.string.action_record)
        }
        btnLiveRecord.setTextColor(
            getColor(if (snap.isRecording) R.color.comma_red_text else R.color.comma_text_primary),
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
        parts += getString(snap.statusRes())
        if (settings.telemetryOnly && snap.canCapture) {
            parts += getString(R.string.stats_only)
            parts += getString(R.string.stats_only_rate_fmt, snap.telemetryFps)
        } else if (snap.videoFps > 0 || snap.telemetryFps > 0) {
            parts += getString(R.string.live_fps_hz_fmt, snap.videoFps, snap.telemetryFps)
        }
        if (snap.linkStats.rttMs >= 0) {
            parts += getString(R.string.live_rtt_fmt, snap.linkStats.rttMs)
        }
        if (snap.isRecording) {
            parts += getString(R.string.live_recording_fmt, snap.recordingDurationSec)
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
        private const val AUTO_HIDE_MS = 4_500

        fun createIntent(context: Context, detailsMode: Boolean = false): Intent {
            return Intent(context, LiveViewActivity::class.java).apply {
                putExtra(EXTRA_DETAILS_MODE, detailsMode)
            }
        }
    }
}
