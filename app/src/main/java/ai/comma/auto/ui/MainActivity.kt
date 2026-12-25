package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.CommaSettings
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Holds the four tabs together: navigation, links from other apps, and passing the current state on. */
class MainActivity : AppCompatActivity() {

    private val orchestrator: CommaConnectionOrchestrator by lazy { CommaAutoApp.orchestrator(this) }
    private val notificationPrompt = NotificationPrompt(this)
    private val shell = object : PhoneShell {
        override val activity: AppCompatActivity get() = this@MainActivity
        override val orchestrator: CommaConnectionOrchestrator get() = this@MainActivity.orchestrator
        override val notifications: NotificationPrompt get() = notificationPrompt
        override fun refresh() = this@MainActivity.refresh()
        override fun openDevice(field: Int?) = this@MainActivity.openDevice(field)
    }

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var scroll: ScrollView
    private lateinit var btnMore: View
    private lateinit var preview: PreviewCard
    private lateinit var destinations: Destinations
    private lateinit var driveTab: DriveTab
    private lateinit var libraryTab: LibraryTab
    private lateinit var deviceTab: DeviceTab
    private lateinit var settingsTab: SettingsTab

    private val closeSection = onBackPressedDispatcher.addCallback(enabled = false) { settingsTab.open(null) }
    private var currentTab = R.id.nav_drive
    private var titleTaps = 0
    private var lastTitleTapMs = 0L
    private var autoOpenedLiveSession = false

    /** A scanned key or shared place still waiting for an answer, so that turning the phone does not lose it. */
    private var pendingLink: Array<String>? = null
    private var openDialog: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bottomNav = findViewById(R.id.bottomNav)
        scroll = findViewById(R.id.tabScroll)
        btnMore = findViewById(R.id.btnDriveMore)
        padForSystemBars(findViewById(R.id.mainRoot), bottomBar = bottomNav)

        preview = PreviewCard(shell)
        destinations = Destinations(shell)
        driveTab = DriveTab(shell, destinations)
        libraryTab = LibraryTab(shell)
        deviceTab = DeviceTab(shell)
        settingsTab = SettingsTab(shell, onSectionChanged = ::showSelectedTab)

        val largeText = resources.configuration.fontScale >= LARGE_TEXT_SCALE
        if (largeText) stackControls()
        if (largeText || resources.configuration.screenHeightDp < SHORT_SCREEN_DP) preview.scrollWithContent()

        bottomNav.setOnItemSelectedListener {
            currentTab = it.itemId
            showSelectedTab()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) loadSelectedTab()
            true
        }
        bottomNav.setOnItemReselectedListener { if (it.itemId == R.id.nav_settings) settingsTab.open(null) }
        btnMore.setOnClickListener { driveTab.showMenu(it) }
        findViewById<View>(R.id.appTitle).setOnClickListener { onTitleTapped() }

        autoOpenedLiveSession = savedInstanceState?.getBoolean(STATE_LIVE_OPENED) ?: false
        savedInstanceState?.getString(STATE_SECTION)?.let { settingsTab.open(SettingsTab.Section.valueOf(it)) }
        bottomNav.selectedItemId = savedInstanceState?.getInt(STATE_TAB) ?: currentTab
        showSelectedTab()
        savedInstanceState?.getStringArray(STATE_LINK)?.let { link ->
            if (link[0] == LINK_PAIR) confirmPairing(Uri.parse(link[1])) else openSharedPlace(link[1], link[2])
        }
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        openDialog?.dismiss()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, currentTab)
        outState.putBoolean(STATE_LIVE_OPENED, autoOpenedLiveSession)
        outState.putStringArray(STATE_LINK, pendingLink)
        outState.putString(STATE_SECTION, settingsTab.openSection?.name)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        orchestrator.acquireClient()
        preview.hud.bind(orchestrator) { refresh() }
        loadSelectedTab()
        refresh()
    }

    override fun onStop() {
        preview.hud.unbind()
        orchestrator.releaseClient()
        super.onStop()
    }

    internal fun refresh() {
        val snap = orchestrator.uiState.snapshot()
        val settings = orchestrator.currentSettings()
        openLiveViewOnConnect(snap, settings)
        explainLinkUndo()
        preview.refresh(settings)
        preview.hud.describe(R.string.desc_car_preview, snap)
        preview.hud.invalidate()
        settingsTab.refresh(snap, settings)
        when (currentTab) {
            R.id.nav_drive -> driveTab.refresh(snap, settings)
            R.id.nav_library -> libraryTab.refresh(settings)
            R.id.nav_device -> deviceTab.refresh(snap, settings)
        }
    }

    /** Android Auto dropped soon after a direct link started. Shown once, whenever the user next sees the app. */
    private fun explainLinkUndo() {
        if (!orchestrator.settingsRepo.linkUndoPending || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (openDialog?.isShowing == true) return
        openDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.link_undo_title)
            .setMessage(R.string.link_undo_message)
            .setPositiveButton(R.string.action_ok) { _, _ -> orchestrator.settingsRepo.linkUndoPending = false }
            .setOnCancelListener { orchestrator.settingsRepo.linkUndoPending = false }
            .show()
    }

    private fun openDevice(field: Int?) {
        bottomNav.selectedItemId = R.id.nav_device
        val input = findViewById<EditText>(field ?: return)
        input.requestFocus()
        input.post { WindowCompat.getInsetsController(window, input).show(WindowInsetsCompat.Type.ime()) }
    }

    /** The slower lookups a tab needs once each time it opens. */
    private fun loadSelectedTab() {
        when (currentTab) {
            R.id.nav_library -> libraryTab.onShown()
            R.id.nav_device -> deviceTab.check()
        }
    }

    private fun showSelectedTab() {
        scroll.scrollTo(0, 0)
        for ((item, tab) in TABS) findViewById<View>(tab).isVisible = item == currentTab
        btnMore.isVisible = currentTab == R.id.nav_drive
        val section = settingsTab.openSection.takeIf { currentTab == R.id.nav_settings }
        val displaySettings = section == SettingsTab.Section.DISPLAY
        preview.show(visible = currentTab == R.id.nav_drive || displaySettings, withOptions = displaySettings)
        closeSection.isEnabled = section != null
        refresh()
    }

    private fun openLiveViewOnConnect(snap: OpenpilotUiSnapshot, settings: CommaSettings) {
        if (snap.phase == ConnectionPhase.CONNECTED) {
            if (settings.autoOpenLiveView && !autoOpenedLiveSession && !isFinishing) {
                autoOpenedLiveSession = true
                startActivity(LiveViewActivity.createIntent(this, detailsMode = false))
            }
        } else if (snap.phase == ConnectionPhase.DISCONNECTED) {
            autoOpenedLiveSession = false
        }
    }

    /** Buttons side by side would break words apart at large text sizes. */
    private fun stackControls() {
        for (id in listOf(R.id.rowWelcome, R.id.rowFraming, R.id.rowDriveStatus, R.id.rowCapture, R.id.rowConnect, R.id.rowParked)) {
            val row = findViewById<LinearLayout>(id)
            row.orientation = LinearLayout.VERTICAL
            for (child in row.children) {
                child.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
        }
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
        Toast.makeText(this, if (unlock) R.string.demo_unlocked else R.string.demo_hidden, Toast.LENGTH_LONG).show()
        refresh()
    }

    private fun handleIncomingIntent(intent: Intent) {
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_VIEW -> intent.data?.toString()
            else -> null
        } ?: return
        intent.action = null
        pendingLink = null
        intent.data?.takeIf { it.scheme == "commaauto" }?.let {
            confirmPairing(it)
            return
        }
        val name = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().ifBlank { getString(R.string.dest_name_shared) }
        openSharedPlace(raw, name)
    }

    private fun openSharedPlace(raw: String, name: String) {
        pendingLink = arrayOf(LINK_PLACE, raw, name)
        destinations.handleShared(raw, fallbackName = name) { pendingLink = null }
    }

    /** Any app or web page can open this link, so nothing changes until the user agrees. */
    private fun confirmPairing(uri: Uri) {
        val link = PairingLink.parse(uri)
        if (link == null) {
            Toast.makeText(this, R.string.pair_invalid, Toast.LENGTH_LONG).show()
            return
        }
        pendingLink = arrayOf(LINK_PAIR, uri.toString())
        val canJoin = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val message = getString(
            when {
                link.network == null -> R.string.pair_message
                canJoin -> R.string.pair_network_message
                else -> R.string.pair_network_too_old
            },
        )
        openDialog?.dismiss()
        openDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.pair_title)
            .setMessage(message)
            .setNegativeButton(R.string.action_cancel) { _, _ -> pendingLink = null }
            .setOnCancelListener { pendingLink = null }
            .setPositiveButton(R.string.pair_confirm) { _, _ ->
                pendingLink = null
                orchestrator.updateSettings(forceReconnect = true) { it.copy(accessKey = link.key, demoMode = false) }
                val joins = link.network != null && orchestrator.usePrivateNetwork(link.network)
                refresh()
                if (joins) startActivity(DirectLinkActivity.connectIntent(this))
            }
            .show()
    }

    private companion object {
        const val SHORT_SCREEN_DP = 480
        const val LARGE_TEXT_SCALE = 1.3f
        const val TITLE_TAPS_TO_UNLOCK = 7
        const val TITLE_TAP_WINDOW_MS = 1_500L
        const val STATE_TAB = "tab"
        const val STATE_LINK = "link"
        const val STATE_LIVE_OPENED = "live_opened"
        const val LINK_PAIR = "pair"
        const val LINK_PLACE = "place"
        const val STATE_SECTION = "section"
        val TABS = listOf(
            R.id.nav_drive to R.id.tabDrive,
            R.id.nav_library to R.id.tabLibrary,
            R.id.nav_device to R.id.tabDevice,
            R.id.nav_settings to R.id.tabSettings,
        )
    }
}
