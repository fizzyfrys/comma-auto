package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.HudPreset
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.ReadinessStatus
import ai.comma.auto.service.SavedCommaHost
import ai.comma.auto.service.SavedPlace
import ai.comma.auto.service.SharedPlaceParser
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var previewCard: MaterialCardView
    private lateinit var hudPreview: LiveHudPreviewView
    private lateinit var statusBadge: TextView
    private lateinit var previewHeaderLabel: TextView
    private lateinit var btnVehicleProfile: MaterialButton
    private lateinit var btnPreviewNight: MaterialButton

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var tabDrive: LinearLayout
    private lateinit var tabConnect: LinearLayout
    private lateinit var tabHud: LinearLayout
    private lateinit var tabDrives: LinearLayout

    private lateinit var btnLiveView: MaterialButton
    private lateinit var btnDetailsView: MaterialButton
    private lateinit var btnQuickRecord: MaterialButton
    private lateinit var btnOpenRecordings: MaterialButton
    private lateinit var btnToggleBrowserView: MaterialButton
    private lateinit var btnNavigateDialog: MaterialButton
    private lateinit var btnSendHome: MaterialButton
    private lateinit var btnSendWork: MaterialButton
    private lateinit var btnBookmarkMoment: MaterialButton
    private lateinit var btnCaptureSnapshot: MaterialButton
    private lateinit var btnSaveLoop: MaterialButton
    private lateinit var txtDriveLinkStats: TextView
    private lateinit var txtDriveTripSummary: TextView
    private lateinit var txtReadinessSummary: TextView

    private lateinit var editHost: TextInputEditText
    private lateinit var editAccessKey: TextInputEditText
    private lateinit var editPort: TextInputEditText
    private lateinit var switchAutoDiscover: MaterialSwitch
    private lateinit var switchListen: MaterialSwitch
    private lateinit var switchDemoMode: MaterialSwitch
    private lateinit var btnDemoScenario: MaterialButton
    private lateinit var switchFallbackSavedHosts: MaterialSwitch
    private lateinit var btnConnect: MaterialButton
    private lateinit var btnScan: MaterialButton
    private lateinit var btnSavedHosts: MaterialButton
    private lateinit var btnSaveCurrentHost: MaterialButton
    private lateinit var btnTestConnection: MaterialButton
    private lateinit var txtTopologySummary: TextView

    private lateinit var txtInsightsSummary: TextView
    private lateinit var txtEventsSummary: TextView
    private lateinit var switchVehicleLocation: MaterialSwitch
    private lateinit var txtParkedSpot: TextView
    private lateinit var btnOpenParkedSpot: MaterialButton
    private lateinit var btnClearParkedSpot: MaterialButton
    private lateinit var btnTripAnalytics: MaterialButton
    private lateinit var btnDrivesGallery: MaterialButton

    private lateinit var btnPresetHighway: MaterialButton
    private lateinit var btnPresetPro: MaterialButton
    private lateinit var btnPresetSunny: MaterialButton
    private lateinit var btnPresetStealth: MaterialButton
    private lateinit var btnPresetCity: MaterialButton
    private lateinit var btnCameraMode: MaterialButton
    private lateinit var btnPathTheme: MaterialButton
    private lateinit var btnHudLayout: MaterialButton
    private lateinit var btnNightMode: MaterialButton
    private lateinit var btnGeneration: MaterialButton
    private lateinit var btnSpeedLimitStyle: MaterialButton
    private lateinit var btnVideoScale: MaterialButton
    private lateinit var btnLeadStyle: MaterialButton
    private lateinit var btnClockMode: MaterialButton
    private lateinit var btnOverspeedTolerance: MaterialButton
    private lateinit var btnAudioCopilotMode: MaterialButton
    private lateinit var btnHudSections: MaterialButton
    private lateinit var switchMetric: MaterialSwitch
    private lateinit var switchBadges: MaterialSwitch
    private lateinit var switchAutoOpenLive: MaterialSwitch
    private lateinit var switchAutoRecord: MaterialSwitch
    private lateinit var switchDashcamLoop: MaterialSwitch
    private lateinit var switchSpokenNav: MaterialSwitch
    private lateinit var switchAutoStarEvent: MaterialSwitch
    private lateinit var btnSettingsBackup: MaterialButton

    private lateinit var diagnosticsSummary: TextView
    private lateinit var btnExportBundle: MaterialButton
    private lateinit var connectionLogText: TextView

    private var updatingUi = false
    private var titleTaps = 0
    private var lastTitleTapMs = 0L
    private var autoOpenedLiveSession = false
    private var previewNightState: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        orchestrator = CommaAutoApp.orchestrator(this)
        bindViews()
        loadInitialSettings()
        wireInteractions()
        handleIncomingNavIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingNavIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        orchestrator.acquireClient()
        hudPreview.bind(orchestrator) { refreshDiagnostics() }
        refreshDiagnostics()
    }

    override fun onStop() {
        hudPreview.unbind()
        orchestrator.releaseClient()
        super.onStop()
    }

    private fun bindViews() {
        previewCard = findViewById(R.id.previewCard)
        hudPreview = findViewById(R.id.hudPreview)
        statusBadge = findViewById(R.id.statusBadge)
        previewHeaderLabel = findViewById(R.id.previewHeaderLabel)
        btnVehicleProfile = findViewById(R.id.btnVehicleProfile)
        btnPreviewNight = findViewById(R.id.btnPreviewNight)

        bottomNav = findViewById(R.id.bottomNav)
        tabDrive = findViewById(R.id.tabDrive)
        tabConnect = findViewById(R.id.tabConnect)
        tabHud = findViewById(R.id.tabHud)
        tabDrives = findViewById(R.id.tabDrives)

        btnLiveView = findViewById(R.id.btnLiveView)
        btnDetailsView = findViewById(R.id.btnDetailsView)
        btnQuickRecord = findViewById(R.id.btnQuickRecord)
        btnOpenRecordings = findViewById(R.id.btnOpenRecordings)
        btnToggleBrowserView = findViewById(R.id.btnToggleBrowserView)
        btnNavigateDialog = findViewById(R.id.btnNavigateDialog)
        btnSendHome = findViewById(R.id.btnSendHome)
        btnSendWork = findViewById(R.id.btnSendWork)
        btnBookmarkMoment = findViewById(R.id.btnBookmarkMoment)
        btnCaptureSnapshot = findViewById(R.id.btnCaptureSnapshot)
        btnSaveLoop = findViewById(R.id.btnSaveLoop)
        txtDriveLinkStats = findViewById(R.id.txtDriveLinkStats)
        txtDriveTripSummary = findViewById(R.id.txtDriveTripSummary)
        txtReadinessSummary = findViewById(R.id.txtReadinessSummary)

        editHost = findViewById(R.id.editHost)
        editPort = findViewById(R.id.editPort)
        editAccessKey = findViewById(R.id.editAccessKey)
        switchAutoDiscover = findViewById(R.id.switchAutoDiscover)
        switchListen = findViewById(R.id.switchListen)
        switchDemoMode = findViewById(R.id.switchDemoMode)
        btnDemoScenario = findViewById(R.id.btnDemoScenario)
        switchFallbackSavedHosts = findViewById(R.id.switchFallbackSavedHosts)
        btnConnect = findViewById(R.id.btnConnect)
        btnScan = findViewById(R.id.btnScan)
        btnSavedHosts = findViewById(R.id.btnSavedHosts)
        btnSaveCurrentHost = findViewById(R.id.btnSaveCurrentHost)
        btnTestConnection = findViewById(R.id.btnTestConnection)
        txtTopologySummary = findViewById(R.id.txtTopologySummary)

        txtInsightsSummary = findViewById(R.id.txtInsightsSummary)
        txtEventsSummary = findViewById(R.id.txtEventsSummary)
        switchVehicleLocation = findViewById(R.id.switchVehicleLocation)
        txtParkedSpot = findViewById(R.id.txtParkedSpot)
        btnOpenParkedSpot = findViewById(R.id.btnOpenParkedSpot)
        btnClearParkedSpot = findViewById(R.id.btnClearParkedSpot)
        btnTripAnalytics = findViewById(R.id.btnTripAnalytics)
        btnDrivesGallery = findViewById(R.id.btnDrivesGallery)

        btnPresetHighway = findViewById(R.id.btnPresetHighway)
        btnPresetPro = findViewById(R.id.btnPresetPro)
        btnPresetSunny = findViewById(R.id.btnPresetSunny)
        btnPresetStealth = findViewById(R.id.btnPresetStealth)
        btnPresetCity = findViewById(R.id.btnPresetCity)
        btnCameraMode = findViewById(R.id.btnCameraMode)
        btnPathTheme = findViewById(R.id.btnPathTheme)
        btnHudLayout = findViewById(R.id.btnHudLayout)
        btnNightMode = findViewById(R.id.btnNightMode)
        btnGeneration = findViewById(R.id.btnGeneration)
        btnSpeedLimitStyle = findViewById(R.id.btnSpeedLimitStyle)
        btnVideoScale = findViewById(R.id.btnVideoScale)
        btnLeadStyle = findViewById(R.id.btnLeadStyle)
        btnClockMode = findViewById(R.id.btnClockMode)
        btnOverspeedTolerance = findViewById(R.id.btnOverspeedTolerance)
        btnAudioCopilotMode = findViewById(R.id.btnAudioCopilotMode)
        btnHudSections = findViewById(R.id.btnHudSections)
        switchMetric = findViewById(R.id.switchMetric)
        switchBadges = findViewById(R.id.switchBadges)
        switchAutoOpenLive = findViewById(R.id.switchAutoOpenLive)
        switchAutoRecord = findViewById(R.id.switchAutoRecord)
        switchDashcamLoop = findViewById(R.id.switchDashcamLoop)
        switchSpokenNav = findViewById(R.id.switchSpokenNav)
        switchAutoStarEvent = findViewById(R.id.switchAutoStarEvent)
        btnSettingsBackup = findViewById(R.id.btnSettingsBackup)

        diagnosticsSummary = findViewById(R.id.diagnosticsSummary)
        btnExportBundle = findViewById(R.id.btnExportBundle)
        connectionLogText = findViewById(R.id.connectionLogText)

        // Settings are the source of truth. Restoring old view state after rotation would fire the
        // listeners and overwrite changes made meanwhile from the car.
        for (view in listOf(
            switchAutoDiscover, switchDemoMode, switchFallbackSavedHosts, switchVehicleLocation, switchMetric,
            switchBadges, switchAutoOpenLive, switchAutoRecord, switchDashcamLoop, switchSpokenNav, switchAutoStarEvent,
        )) {
            view.isSaveEnabled = false
        }
    }

    private fun loadInitialSettings() {
        updatingUi = true
        val s = orchestrator.currentSettings()
        editHost.setText(s.manualHost)
        editPort.setText(String.format(Locale.US, "%d", s.port))
        editAccessKey.setText(s.accessKey)
        switchAutoDiscover.isChecked = s.autoDiscover
        switchDemoMode.isChecked = s.demoMode
        switchFallbackSavedHosts.isChecked = s.fallbackToSavedHosts
        switchVehicleLocation.isChecked = s.vehicleLocationEnabled
        switchMetric.isChecked = s.isMetric
        switchBadges.isChecked = s.showTelemetryBadges
        switchAutoOpenLive.isChecked = s.autoOpenLiveView
        switchAutoRecord.isChecked = s.autoRecordOnDrive
        switchDashcamLoop.isChecked = s.dashcamLoopBuffer
        switchSpokenNav.isChecked = s.spokenNavGuidance
        switchAutoStarEvent.isChecked = s.autoStarOnEvent
        updateButtonLabels(s)
        updateDemoControls()
        selectTab(R.id.nav_drive)
        updatingUi = false
    }

    /** Seven quick taps on the app name show or hide the demo controls. */
    private fun onTitleTapped() {
        val now = SystemClock.elapsedRealtime()
        titleTaps = if (now - lastTitleTapMs <= TITLE_TAP_WINDOW_MS) titleTaps + 1 else 1
        lastTitleTapMs = now
        if (titleTaps < TITLE_TAPS_TO_UNLOCK) return
        titleTaps = 0

        val unlock = !orchestrator.demoControlsVisible()
        orchestrator.setDemoUnlocked(unlock)
        updatingUi = true
        switchDemoMode.isChecked = unlock
        updatingUi = false
        updateDemoControls()
        Toast.makeText(this, if (unlock) R.string.demo_unlocked else R.string.demo_hidden, Toast.LENGTH_LONG).show()
        refreshDiagnostics()
    }

    private fun enteredAccessKey(): String = editAccessKey.text?.toString().orEmpty().trim()

    /** Shown only while the comma allows it; the comma can withdraw it at any moment. */
    private fun updateListenSwitch() {
        val snap = orchestrator.uiState.snapshot()
        switchListen.visibility = if (snap.microphoneAllowed) View.VISIBLE else View.GONE
        if (switchListen.isChecked != snap.microphoneOn) {
            updatingUi = true
            switchListen.isChecked = snap.microphoneOn
            updatingUi = false
        }
    }

    private fun updateDemoControls() {
        val visibility = if (orchestrator.demoControlsVisible()) View.VISIBLE else View.GONE
        switchDemoMode.visibility = visibility
        btnDemoScenario.visibility = visibility
    }

    private fun selectTab(itemId: Int) {
        tabDrive.visibility = if (itemId == R.id.nav_drive) View.VISIBLE else View.GONE
        tabConnect.visibility = if (itemId == R.id.nav_connect) View.VISIBLE else View.GONE
        tabHud.visibility = if (itemId == R.id.nav_hud) View.VISIBLE else View.GONE
        tabDrives.visibility = if (itemId == R.id.nav_drives) View.VISIBLE else View.GONE
        previewCard.visibility = if (itemId == R.id.nav_drive || itemId == R.id.nav_hud) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun wireInteractions() {
        bottomNav.setOnItemSelectedListener { item ->
            selectTab(item.itemId)
            true
        }

        hudPreview.setOnClickListener {
            startActivity(LiveViewActivity.createIntent(this, detailsMode = false))
        }
        btnLiveView.setOnClickListener {
            startActivity(LiveViewActivity.createIntent(this, detailsMode = false))
        }
        btnDetailsView.setOnClickListener {
            startActivity(LiveViewActivity.createIntent(this, detailsMode = true))
        }
        btnQuickRecord.setOnClickListener {
            val started = orchestrator.toggleRecording()
            Toast.makeText(
                this,
                if (started) "Recording Live Copy MP4…" else "Saving Live Copy MP4…",
                Toast.LENGTH_SHORT,
            ).show()
            refreshDiagnostics()
        }
        val openRecordingsListener = View.OnClickListener {
            startActivity(Intent(this, RecordingsActivity::class.java))
        }
        btnOpenRecordings.setOnClickListener(openRecordingsListener)
        btnDrivesGallery.setOnClickListener(openRecordingsListener)
        btnToggleBrowserView.setOnClickListener {
            val url = orchestrator.toggleBrowserView()
            Toast.makeText(
                this,
                if (url != null) "Browser View: $url" else "Browser View stopped",
                Toast.LENGTH_LONG,
            ).show()
            refreshDiagnostics()
        }
        btnNavigateDialog.setOnClickListener {
            showNavigateDialog()
        }
        btnSendHome.setOnClickListener {
            val home = orchestrator.settingsRepo.getHomePlace()
            if (home != null) {
                dispatchPlaceToComma(home)
            } else {
                showManualPlaceInputDialog("home")
            }
        }
        btnSendWork.setOnClickListener {
            val work = orchestrator.settingsRepo.getWorkPlace()
            if (work != null) {
                dispatchPlaceToComma(work)
            } else {
                showManualPlaceInputDialog("work")
            }
        }
        btnBookmarkMoment.setOnClickListener {
            orchestrator.bookmarkMoment()
            Toast.makeText(this, "★ Moment bookmarked", Toast.LENGTH_SHORT).show()
            hudPreview.invalidate()
            refreshDiagnostics()
        }
        btnCaptureSnapshot.setOnClickListener {
            lifecycleScope.launch {
                val snap = withContext(Dispatchers.IO) {
                    orchestrator.captureHudSnapshot(exportToGallery = false)
                }
                val msg = if (snap != null) "Saved snapshot ${snap.fileName}" else "Snapshot failed"
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                refreshDiagnostics()
            }
        }
        btnSaveLoop.setOnClickListener {
            orchestrator.saveDashcamLoopClipAsync("Phone Companion") { clip ->
                val msg = if (clip != null) {
                    "Saved ${clip.durationSec}s dashcam loop (${clip.fileName})"
                } else {
                    "Buffer empty — enable Dashcam Loop during stream"
                }
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                refreshDiagnostics()
            }
        }

        btnVehicleProfile.setOnClickListener {
            val next = orchestrator.updateSettings { current ->
                val nextProfile = when (current.displayProfile) {
                    CommaSettings.DISPLAY_STANDARD_800X480 -> CommaSettings.DISPLAY_WIDESCREEN_1280X720
                    CommaSettings.DISPLAY_WIDESCREEN_1280X720 -> CommaSettings.DISPLAY_COOLWALK_TILE
                    else -> CommaSettings.DISPLAY_STANDARD_800X480
                }
                current.copy(displayProfile = nextProfile)
            }
            updateButtonLabels(next)
        }

        btnPreviewNight.setOnClickListener {
            previewNightState = when (previewNightState) {
                null -> false
                false -> true
                true -> null
            }
            hudPreview.previewNightOverride = previewNightState
            btnPreviewNight.text = getString(
                when (previewNightState) {
                    null -> R.string.preview_night_auto
                    false -> R.string.preview_night_day
                    true -> R.string.preview_night_night
                },
            )
        }

        switchAutoDiscover.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(autoDiscover = isChecked) }
        }

        findViewById<View>(R.id.appTitle).setOnClickListener { onTitleTapped() }

        switchListen.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.setListening(isChecked)
        }

        switchDemoMode.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(demoMode = isChecked) }
            refreshDiagnostics()
        }

        btnDemoScenario.setOnClickListener {
            val next = orchestrator.cycleDemoScenario()
            updateButtonLabels(orchestrator.currentSettings())
            Toast.makeText(this, "Demo Scenario: ${next.displayName}", Toast.LENGTH_SHORT).show()
            hudPreview.invalidate()
            refreshDiagnostics()
        }

        switchFallbackSavedHosts.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(fallbackToSavedHosts = isChecked) }
        }

        switchVehicleLocation.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(vehicleLocationEnabled = isChecked) }
            refreshDiagnostics()
        }

        switchMetric.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(isMetric = isChecked) }
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
            refreshDiagnostics()
        }

        switchBadges.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(showTelemetryBadges = isChecked) }
            hudPreview.invalidate()
        }

        switchAutoOpenLive.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(autoOpenLiveView = isChecked) }
        }

        switchAutoRecord.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(autoRecordOnDrive = isChecked) }
        }

        switchDashcamLoop.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(dashcamLoopBuffer = isChecked) }
            refreshDiagnostics()
        }

        switchSpokenNav.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(spokenNavGuidance = isChecked) }
        }

        switchAutoStarEvent.setOnCheckedChangeListener { _, isChecked ->
            if (updatingUi) return@setOnCheckedChangeListener
            orchestrator.updateSettings { it.copy(autoStarOnEvent = isChecked) }
        }

        btnConnect.setOnClickListener {
            val host = editHost.text?.toString().orEmpty().trim()
            val port = editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 5001
            editPort.setText(String.format(Locale.US, "%d", port))
            val next = orchestrator.updateSettings(forceReconnect = true) {
                it.copy(manualHost = host, port = port, demoMode = false, accessKey = enteredAccessKey())
            }
            updatingUi = true
            switchDemoMode.isChecked = false
            updatingUi = false
            updateButtonLabels(next)
            refreshDiagnostics()
        }

        btnScan.setOnClickListener {
            editHost.setText("")
            val port = editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 5001
            val next = orchestrator.updateSettings(forceReconnect = true) {
                it.copy(manualHost = "", port = port, autoDiscover = true, demoMode = false, accessKey = enteredAccessKey())
            }
            updatingUi = true
            switchAutoDiscover.isChecked = true
            switchDemoMode.isChecked = false
            updatingUi = false
            updateButtonLabels(next)
            refreshDiagnostics()
        }

        btnSavedHosts.setOnClickListener { showSavedHostsDialog() }
        btnSaveCurrentHost.setOnClickListener { showSaveCurrentHostDialog() }
        btnTestConnection.setOnClickListener {
            val snap = orchestrator.uiState.snapshot()
            val host = editHost.text?.toString()?.trim().orEmpty()
                .ifEmpty { snap.activeHost.orEmpty() }
                .ifEmpty { "192.168.43.1" }
            val port = editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: 5001
            orchestrator.updateSettings { it.copy(accessKey = enteredAccessKey()) }
            btnTestConnection.isEnabled = false
            lifecycleScope.launch {
                val result = orchestrator.testHostConnection(host, port)
                btnTestConnection.isEnabled = true
                Toast.makeText(
                    this@MainActivity,
                    "$host:$port — ${result.detail}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }

        btnTripAnalytics.setOnClickListener {
            startActivity(Intent(this, TripHistoryActivity::class.java))
        }

        btnOpenParkedSpot.setOnClickListener {
            val spot = orchestrator.settingsRepo.getParkedLocation() ?: return@setOnClickListener
            val geoUri = Uri.parse(
                String.format(
                    Locale.US,
                    "geo:%.6f,%.6f?q=%.6f,%.6f(Parked+Car)",
                    spot.latitude,
                    spot.longitude,
                    spot.latitude,
                    spot.longitude,
                ),
            )
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, geoUri))
            }.onFailure {
                Toast.makeText(this, "No maps app installed to open parked spot", Toast.LENGTH_SHORT).show()
            }
        }

        btnClearParkedSpot.setOnClickListener {
            orchestrator.settingsRepo.clearParkedLocation()
            refreshDiagnostics()
        }

        val applyPresetAction: (HudPreset) -> Unit = { preset ->
            val updated = orchestrator.applyPreset(preset)
            updatingUi = true
            switchBadges.isChecked = updated.showTelemetryBadges
            updatingUi = false
            updateButtonLabels(updated)
            hudPreview.invalidate()
            Toast.makeText(this, "Preset: ${preset.displayName}", Toast.LENGTH_SHORT).show()
        }
        btnPresetHighway.setOnClickListener { applyPresetAction(HudPreset.HIGHWAY) }
        btnPresetPro.setOnClickListener { applyPresetAction(HudPreset.TELEMETRY_PRO) }
        btnPresetSunny.setOnClickListener { applyPresetAction(HudPreset.SUNNYPILOT) }
        btnPresetStealth.setOnClickListener { applyPresetAction(HudPreset.NIGHT_STEALTH) }
        btnPresetCity.setOnClickListener { applyPresetAction(HudPreset.CITY_WIDE) }

        btnCameraMode.setOnClickListener {
            orchestrator.cycleCameraMode()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnPathTheme.setOnClickListener {
            orchestrator.cyclePathTheme()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnHudLayout.setOnClickListener {
            orchestrator.cycleHudLayout()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnNightMode.setOnClickListener {
            orchestrator.cycleNightMode()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnGeneration.setOnClickListener {
            orchestrator.cycleGeneration()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnSpeedLimitStyle.setOnClickListener {
            orchestrator.cycleSpeedLimitStyle()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnVideoScale.setOnClickListener {
            orchestrator.cycleVideoScaleMode()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnLeadStyle.setOnClickListener {
            orchestrator.cycleLeadIndicatorStyle()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnClockMode.setOnClickListener {
            orchestrator.cycleClockMode()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnOverspeedTolerance.setOnClickListener {
            orchestrator.cycleOverspeedTolerance()
            updateButtonLabels(orchestrator.currentSettings())
            hudPreview.invalidate()
        }

        btnAudioCopilotMode.setOnClickListener {
            val next = orchestrator.cycleAudioCopilotMode()
            updateButtonLabels(orchestrator.currentSettings())
            Toast.makeText(this, "Co-Pilot Audio: ${next.displayName}", Toast.LENGTH_SHORT).show()
        }

        btnHudSections.setOnClickListener {
            showHudSectionsDialog()
        }

        btnSettingsBackup.setOnClickListener {
            showSettingsBackupDialog()
        }

        btnExportBundle.setOnClickListener {
            val report = orchestrator.buildDiagnosticsBundle()
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "CommaAuto Diagnostics Bundle")
                putExtra(Intent.EXTRA_TEXT, report)
            }
            startActivity(Intent.createChooser(intent, "Share Diagnostics Bundle"))
        }
    }

    private fun showSavedHostsDialog() {
        val hosts = orchestrator.settingsRepo.getSavedHosts()
        if (hosts.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Saved Comma Hosts")
                .setMessage("No saved hosts yet. Enter a host or connect to a comma device and tap Save Host.")
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val labels = hosts.map { "${it.name} (${it.host}:${it.port})" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Connect to Saved Host")
            .setItems(labels) { _, which ->
                val chosen = hosts[which]
                connectToHost(chosen.host, chosen.port)
            }
            .setNeutralButton("Remove a Host") { _, _ ->
                showRemoveSavedHostDialog(hosts)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showRemoveSavedHostDialog(hosts: List<SavedCommaHost>) {
        val labels = hosts.map { "${it.name} (${it.host}:${it.port})" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Remove Saved Host")
            .setItems(labels) { _, which ->
                val chosen = hosts[which]
                orchestrator.settingsRepo.removeHost(chosen.host)
                refreshDiagnostics()
                Toast.makeText(this, "Removed ${chosen.name}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSaveCurrentHostDialog() {
        val snap = orchestrator.uiState.snapshot()
        val candidateHost = editHost.text?.toString()?.trim().orEmpty().ifEmpty { snap.activeHost.orEmpty() }
        if (candidateHost.isBlank()) {
            Toast.makeText(this, "Enter or connect to a host IP first", Toast.LENGTH_SHORT).show()
            return
        }
        val port = editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: snap.activePort
        val defaultName = snap.friendlyDeviceName.ifBlank { candidateHost }

        val input = EditText(this).apply {
            setText(defaultName)
            hint = "Nickname (e.g. Rivian R1T / Tailscale)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Save Host ($candidateHost:$port)")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val label = input.text?.toString()?.trim().orEmpty().ifEmpty { candidateHost }
                orchestrator.settingsRepo.saveHost(SavedCommaHost(label, candidateHost, port))
                refreshDiagnostics()
                Toast.makeText(this, "Saved $label", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun connectToHost(host: String, port: Int) {
        editHost.setText(host)
        editPort.setText(String.format(Locale.US, "%d", port))
        val next = orchestrator.updateSettings(forceReconnect = true) {
            it.copy(manualHost = host, port = port, demoMode = false)
        }
        updatingUi = true
        switchDemoMode.isChecked = false
        updatingUi = false
        updateButtonLabels(next)
        refreshDiagnostics()
    }

    private fun showHudSectionsDialog() {
        val current = orchestrator.currentSettings().hudSections
        val labels = arrayOf(
            "Road Name Tab",
            "Speed Limit Sign",
            "Torque / Lane Guard Arc",
            "Model Confidence Ball",
            "Nav Banner & Road Guidance",
            "Bottom Status Bar (Detailed)",
            "2D G-Force Meter (Detailed)",
            "Heading Compass",
            "Live Trip Strip (Detailed)",
            "sunnypilot MADS / SCC / ICBM",
            "Blendful Lane Ribbon",
            "Closing-Rate TTC",
        )
        val checked = booleanArrayOf(
            current.showRoadName,
            current.showSpeedLimit,
            current.showTorqueBar,
            current.showConfidenceBall,
            current.showNavGuidance,
            current.showStatusBar,
            current.showGForceMeter,
            current.showCompass,
            current.showTripStrip,
            current.showSunnypilotHud,
            current.showBlendfulRibbon,
            current.showClosingTtc,
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("HUD Sections")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Apply") { _, _ ->
                orchestrator.updateSettings { settings ->
                    settings.copy(
                        hudSections = settings.hudSections.copy(
                            showRoadName = checked[0],
                            showSpeedLimit = checked[1],
                            showTorqueBar = checked[2],
                            showConfidenceBall = checked[3],
                            showNavGuidance = checked[4],
                            showStatusBar = checked[5],
                            showGForceMeter = checked[6],
                            showCompass = checked[7],
                            showTripStrip = checked[8],
                            showSunnypilotHud = checked[9],
                            showBlendfulRibbon = checked[10],
                            showClosingTtc = checked[11],
                        ),
                    )
                }
                hudPreview.invalidate()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSettingsBackupDialog() {
        val actions = arrayOf(
            "Share Backup JSON",
            "Copy Backup JSON to Clipboard",
            "Restore from Pasted JSON…",
        )
        MaterialAlertDialogBuilder(this)
            .setTitle("Settings & Host Backup")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        val json = orchestrator.exportSettingsBackup()
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "CommaAuto Settings Backup")
                            putExtra(Intent.EXTRA_TEXT, json)
                        }
                        startActivity(Intent.createChooser(intent, "Share Settings Backup JSON"))
                    }
                    1 -> {
                        val json = orchestrator.exportSettingsBackup()
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("CommaAuto Backup JSON", json))
                        Toast.makeText(this, "Copied backup JSON to clipboard", Toast.LENGTH_SHORT).show()
                    }
                    else -> showRestoreJsonInputDialog()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showRestoreJsonInputDialog() {
        val input = EditText(this).apply {
            hint = "{\"schemaVersion\":1,...}"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            maxLines = 8
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Paste CommaAuto Backup JSON")
            .setView(input)
            .setPositiveButton("Restore") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (orchestrator.importSettingsBackup(raw)) {
                    loadInitialSettings()
                    refreshDiagnostics()
                    hudPreview.invalidate()
                    Toast.makeText(this, "Settings backup restored", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Invalid CommaAuto backup JSON", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showNavigateDialog() {
        val repo = orchestrator.settingsRepo
        val home = repo.getHomePlace()
        val work = repo.getWorkPlace()
        val saved = repo.getSavedPlaces()
        val recents = repo.getRecentPlaces()

        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        items += "Enter Maps Link or Lat,Lon…"
        actions += { showManualPlaceInputDialog(saveSlot = null) }

        if (home != null) {
            items += "Send Home: ${home.name}"
            actions += { dispatchPlaceToComma(home) }
        }
        items += if (home != null) "Update Home…" else "Set Home…"
        actions += { showManualPlaceInputDialog(saveSlot = "home") }

        if (work != null) {
            items += "Send Work: ${work.name}"
            actions += { dispatchPlaceToComma(work) }
        }
        items += if (work != null) "Update Work…" else "Set Work…"
        actions += { showManualPlaceInputDialog(saveSlot = "work") }

        for (place in saved) {
            items += "Saved: ${place.name}"
            actions += { dispatchPlaceToComma(place) }
        }
        for (place in recents.take(6)) {
            items += "Recent: ${place.name}"
            actions += { dispatchPlaceToComma(place) }
        }

        if (orchestrator.uiState.snapshot().navValid) {
            items += "Clear Active Destination"
            actions += {
                orchestrator.clearDestination()
                Toast.makeText(this, "Requested nav destination clear", Toast.LENGTH_SHORT).show()
            }
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Navigate on comma")
            .setItems(items.toTypedArray()) { _, which ->
                actions[which].invoke()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showManualPlaceInputDialog(saveSlot: String?) {
        val title = when (saveSlot) {
            "home" -> "Set Home Address / Coords"
            "work" -> "Set Work Address / Coords"
            else -> "Send Destination to comma"
        }
        val input = EditText(this).apply {
            hint = "Paste Google Maps URL, geo:, or lat, lon"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("Parse") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (raw.isEmpty()) return@setPositiveButton
                resolveAndHandleSharedText(raw, fallbackName = saveSlot?.replaceFirstChar { it.uppercase() } ?: "Destination", directSlot = saveSlot)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleIncomingNavIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action ?: return
        val raw = when (action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.data?.toString()
            else -> null
        } ?: return
        if (intent.data?.scheme == "commaauto") {
            intent.action = null
            val link = intent.data?.takeIf { it.isHierarchical && it.host == "pair" } // other apps can send anything
            confirmPairing(link?.getQueryParameter("k").orEmpty())
            return
        }
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().ifBlank { "Shared Destination" }
        intent.action = null
        resolveAndHandleSharedText(raw, fallbackName = subject, directSlot = null)
    }

    /** Any app or web page can open this link, so nothing changes until the user agrees. */
    private fun confirmPairing(key: String) {
        if (!PAIRING_KEY.matches(key)) {
            Toast.makeText(this, R.string.pair_invalid, Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pair_title)
            .setMessage(R.string.pair_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.pair_confirm) { _, _ ->
                editAccessKey.setText(key)
                orchestrator.updateSettings(forceReconnect = true) { it.copy(accessKey = key, demoMode = false) }
                updatingUi = true
                switchDemoMode.isChecked = false
                updatingUi = false
                refreshDiagnostics()
            }
            .show()
    }

    private fun resolveAndHandleSharedText(rawText: String, fallbackName: String, directSlot: String?) {
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                val resolved = SharedPlaceParser.resolveShortLinkIfNeeded(rawText)
                SharedPlaceParser.parseSharedText(resolved, fallbackName = fallbackName)
            }
            if (parsed == null) {
                Toast.makeText(this@MainActivity, "Could not find coordinates in shared link", Toast.LENGTH_LONG).show()
                return@launch
            }
            when (directSlot) {
                "home" -> {
                    orchestrator.settingsRepo.setHomePlace(parsed.copy(tag = "home"))
                    Toast.makeText(this@MainActivity, "Saved Home: ${parsed.name}", Toast.LENGTH_SHORT).show()
                }
                "work" -> {
                    orchestrator.settingsRepo.setWorkPlace(parsed.copy(tag = "work"))
                    Toast.makeText(this@MainActivity, "Saved Work: ${parsed.name}", Toast.LENGTH_SHORT).show()
                }
                else -> {
                    val coordSummary = String.format(Locale.US, "%.5f, %.5f", parsed.latitude, parsed.longitude)
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("Send to comma Navigation?")
                        .setMessage("${parsed.name}\n$coordSummary")
                        .setPositiveButton("Send Now") { _, _ ->
                            dispatchPlaceToComma(parsed)
                        }
                        .setNeutralButton("Save Place") { _, _ ->
                            orchestrator.settingsRepo.addSavedPlace(parsed)
                            Toast.makeText(this@MainActivity, "Saved ${parsed.name}", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
        }
    }

    private fun dispatchPlaceToComma(place: SavedPlace) {
        val sent = orchestrator.sendDestination(place)
        val msg = if (sent) {
            "Sent destination: ${place.name}"
        } else {
            "Comma DataChannel not open — connect first"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun updateButtonLabels(settings: CommaSettings) {
        btnCameraMode.text = getString(R.string.label_cam_fmt, settings.cameraMode.displayName)
        btnPathTheme.text = getString(R.string.label_theme_fmt, settings.pathTheme.displayName)
        btnHudLayout.text = getString(R.string.label_hud_fmt, settings.hudLayout.displayName)
        btnNightMode.text = getString(R.string.label_night_fmt, settings.nightMode.displayName)
        btnGeneration.text = getString(R.string.label_gen_fmt, settings.generation.displayName)
        btnSpeedLimitStyle.text = getString(R.string.label_sign_fmt, settings.speedLimitStyle.displayName)
        btnVideoScale.text = getString(R.string.label_framing_fmt, settings.videoScaleMode.displayName)
        btnLeadStyle.text = getString(R.string.label_lead_fmt, settings.leadIndicatorStyle.displayName)
        btnClockMode.text = getString(R.string.label_clock_fmt, settings.clockMode.displayName)
        val spdUnit = if (settings.isMetric) "km/h" else "mph"
        btnOverspeedTolerance.text = getString(R.string.label_overspeed_fmt, settings.overspeedTolerance, spdUnit)
        btnAudioCopilotMode.text = getString(R.string.label_audio_copilot_fmt, settings.audioCopilotMode.displayName)
        btnDemoScenario.text = getString(R.string.action_demo_scenario_fmt, settings.demoScenario.displayName)
        val activeColor = getColor(R.color.comma_cyan)
        val inactiveColor = getColor(R.color.comma_text_secondary)
        btnPresetHighway.setTextColor(if (settings.activePreset == HudPreset.HIGHWAY) activeColor else inactiveColor)
        btnPresetPro.setTextColor(if (settings.activePreset == HudPreset.TELEMETRY_PRO) activeColor else inactiveColor)
        btnPresetSunny.setTextColor(if (settings.activePreset == HudPreset.SUNNYPILOT) activeColor else inactiveColor)
        btnPresetStealth.setTextColor(if (settings.activePreset == HudPreset.NIGHT_STEALTH) activeColor else inactiveColor)
        btnPresetCity.setTextColor(if (settings.activePreset == HudPreset.CITY_WIDE) activeColor else inactiveColor)
        btnVehicleProfile.text = settings.displayProfile
        previewHeaderLabel.text = getString(R.string.preview_header_fmt, settings.displayProfile)
        applyPreviewProfileLayout(settings.displayProfile)
    }

    private fun applyPreviewProfileLayout(profile: String) {
        val isCoolwalk = profile == CommaSettings.DISPLAY_COOLWALK_TILE
        val targetHeightDp = when (profile) {
            CommaSettings.DISPLAY_WIDESCREEN_1280X720 -> 196
            CommaSettings.DISPLAY_COOLWALK_TILE -> 244
            else -> 220
        }
        hudPreview.previewCompactCoolwalk = isCoolwalk
        val targetPx = (targetHeightDp * resources.displayMetrics.density).toInt()
        if (hudPreview.layoutParams.height != targetPx) {
            hudPreview.layoutParams = hudPreview.layoutParams.apply { height = targetPx }
            hudPreview.requestLayout()
        }
    }

    private val parkedTimeFmt = SimpleDateFormat("MMM d h:mm a", Locale.US)

    private fun TextView.setTextIfChanged(value: CharSequence) {
        if (!text.contentEquals(value)) {
            text = value
        }
    }

    private fun refreshDiagnostics() {
        updateListenSwitch()
        val snap = orchestrator.uiState.snapshot()
        val settings = orchestrator.currentSettings()

        if (snap.phase == ConnectionPhase.CONNECTED) {
            if (settings.autoOpenLiveView && !autoOpenedLiveSession && !isFinishing) {
                autoOpenedLiveSession = true
                startActivity(LiveViewActivity.createIntent(this, detailsMode = false))
            }
        } else if (snap.phase == ConnectionPhase.DISCONNECTED) {
            autoOpenedLiveSession = false
        }

        statusBadge.setTextIfChanged(
            if (snap.telemetryStale && snap.isConnected) {
                getString(R.string.status_stale_fmt, snap.phase.label.uppercase(Locale.US))
            } else {
                snap.phase.label.uppercase(Locale.US)
            },
        )

        btnQuickRecord.setTextIfChanged(
            if (snap.isRecording) {
                getString(R.string.action_rec_sec_fmt, snap.recordingDurationSec)
            } else {
                getString(R.string.action_record)
            },
        )
        btnQuickRecord.setTextColor(
            getColor(if (snap.isRecording) R.color.comma_red else R.color.comma_text_primary),
        )
        btnSaveLoop.setTextIfChanged(
            if (snap.dashcamBufferSec > 0) {
                getString(R.string.action_save_loop_fmt, snap.dashcamBufferSec)
            } else {
                getString(R.string.action_save_loop)
            },
        )
        btnToggleBrowserView.setTextIfChanged(
            if (snap.browserViewUrl != null) {
                getString(R.string.action_browser_on)
            } else {
                getString(R.string.action_browser)
            },
        )
        btnToggleBrowserView.setTextColor(
            getColor(if (snap.browserViewUrl != null) R.color.comma_green else R.color.comma_text_primary),
        )

        val homePlace = orchestrator.settingsRepo.getHomePlace()
        val workPlace = orchestrator.settingsRepo.getWorkPlace()
        btnSendHome.setTextIfChanged(
            if (homePlace != null) {
                getString(R.string.action_send_home_named, homePlace.name)
            } else {
                getString(R.string.action_send_home)
            },
        )
        btnSendWork.setTextIfChanged(
            if (workPlace != null) {
                getString(R.string.action_send_work_named, workPlace.name)
            } else {
                getString(R.string.action_send_work)
            },
        )

        txtDriveLinkStats.setTextIfChanged(
            if (snap.isConnected) {
                val linkDetail = if (snap.linkStats.rttMs >= 0) {
                    getString(
                        R.string.link_rtt_kbps_fmt,
                        snap.linkQuality.label,
                        snap.linkStats.rttMs,
                        snap.linkStats.videoBitrateKbps,
                    )
                } else {
                    getString(R.string.link_rtt_pending)
                }
                getString(
                    R.string.drive_link_stats_fmt,
                    snap.activeHost ?: snap.phase.label,
                    snap.videoFps,
                    snap.telemetryFps,
                    linkDetail,
                )
            } else {
                getString(R.string.drive_link_stats_idle)
            },
        )

        val unitLabel = getString(if (settings.isMetric) R.string.unit_km else R.string.unit_mi)
        txtDriveTripSummary.setTextIfChanged(
            if (snap.liveTrip.active) {
                val distVal = if (settings.isMetric) snap.liveTrip.distanceKm else snap.liveTrip.distanceMiles
                val peakG = maxOf(snap.liveTrip.peakLatG, snap.liveTrip.peakLongG)
                getString(
                    R.string.drive_trip_summary_fmt,
                    distVal,
                    unitLabel,
                    snap.liveTrip.engagementPercent,
                    peakG,
                    snap.liveTrip.bookmarks,
                )
            } else {
                getString(R.string.drive_trip_summary_idle)
            },
        )

        val readiness = orchestrator.readinessReport()
        txtReadinessSummary.text = getString(R.string.drive_readiness_fmt, readiness.summaryLine)
        txtReadinessSummary.setTextColor(
            getColor(
                when (readiness.overallStatus) {
                    ReadinessStatus.READY -> R.color.comma_green
                    ReadinessStatus.ATTENTION -> R.color.comma_amber
                    ReadinessStatus.OFFLINE -> R.color.comma_text_secondary
                },
            ),
        )

        val hostCount = orchestrator.settingsRepo.getSavedHosts().size
        btnSavedHosts.setTextIfChanged(getString(R.string.action_saved_hosts_fmt, hostCount))
        txtTopologySummary.setTextIfChanged(snap.topologySummary.ifEmpty { "Checking network…" })

        val insights = orchestrator.driveInsights.summary()
        val weekDist = if (settings.isMetric) insights.weekDistanceKm else insights.weekDistanceMiles
        val lifeDist = if (settings.isMetric) insights.lifetimeDistanceKm else insights.lifetimeDistanceMiles
        val mins = (insights.weekDurationSec / 60L).toInt()
        txtInsightsSummary.setTextIfChanged(
            getString(
                R.string.insights_summary_fmt,
                insights.weekDrives,
                weekDist,
                unitLabel,
                mins,
                insights.engagementPercent,
                insights.lifetimeDrives,
                lifeDist,
                unitLabel,
            ),
        )

        val recentEvents = orchestrator.eventRepo.listEvents()
        val recentTrips = orchestrator.driveInsights.listRecentTrips()
        txtEventsSummary.setTextIfChanged(
            getString(
                R.string.events_summary_fmt,
                recentEvents.size,
                recentTrips.size,
            ),
        )

        val parked = orchestrator.settingsRepo.getParkedLocation()
        if (!settings.vehicleLocationEnabled) {
            txtParkedSpot.setTextIfChanged(getString(R.string.parked_spot_disabled))
            btnOpenParkedSpot.isEnabled = false
            btnClearParkedSpot.isEnabled = false
        } else if (parked == null) {
            txtParkedSpot.setTextIfChanged(getString(R.string.parked_spot_waiting))
            btnOpenParkedSpot.isEnabled = false
            btnClearParkedSpot.isEnabled = false
        } else {
            txtParkedSpot.setTextIfChanged(
                getString(
                    R.string.parked_spot_coords_fmt,
                    parked.latitude,
                    parked.longitude,
                    parkedTimeFmt.format(Date(parked.timestampMs)),
                ),
            )
            btnOpenParkedSpot.isEnabled = true
            btnClearParkedSpot.isEnabled = true
        }

        val hostStr = snap.activeHost?.let { "$it:${snap.activePort}" } ?: "—"
        val deviceLabel = snap.friendlyDeviceName.ifEmpty { snap.deviceType }
        val deviceInfo = if (deviceLabel.isNotEmpty()) {
            val sensorSuffix = if (snap.sensor.isNotEmpty()) "/${snap.sensor}" else ""
            " ($deviceLabel$sensorSuffix)"
        } else {
            ""
        }
        val modeInfo = when {
            snap.isLongOnly -> "Long-Only"
            snap.isMadsLatOnly -> "MADS"
            snap.isStockAccLong -> "Lat-Only"
            snap.autospeedActive -> "1.0 Autospeed"
            else -> "openpilot Long"
        }
        val personalityStr = snap.personality?.let { " | ${it.label}" } ?: ""
        val tempStr = if (snap.maxTempC > 0.0) " | ${snap.maxTempC.toInt()}°C" else ""
        val rttStr = if (snap.linkStats.rttMs >= 0) {
            " | ${snap.linkStats.rttMs}ms RTT (${snap.linkStats.videoBitrateKbps} kbps)"
        } else {
            ""
        }
        val browserStr = snap.browserViewUrl?.let { " | Web: $it" } ?: ""
        diagnosticsSummary.setTextIfChanged(
            getString(
                R.string.diagnostics_summary_fmt,
                hostStr,
                deviceInfo,
                snap.videoFps,
                snap.telemetryFps,
                modeInfo,
                personalityStr,
                tempStr,
                rttStr,
                browserStr,
            ),
        )
        connectionLogText.setTextIfChanged(
            if (snap.connectionLog.isEmpty()) {
                getString(R.string.connection_log_waiting)
            } else {
                snap.connectionLog.joinToString("\n")
            },
        )
    }

    private companion object {
        const val TITLE_TAPS_TO_UNLOCK = 7
        val PAIRING_KEY = Regex("[A-Z2-9]{16}")
        const val TITLE_TAP_WINDOW_MS = 1_500L
    }
}
