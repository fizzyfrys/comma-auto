package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.bluetooth.BluetoothStatsClient
import ai.comma.auto.discovery.PrivateNetwork
import ai.comma.auto.service.CommaSettings
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.radiobutton.MaterialRadioButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "How do you want to connect?": three questions, every way with the best one first, then its setup step by step. */
class ConnectGuideActivity : AppCompatActivity() {
    private val orchestrator by lazy { CommaAutoApp.orchestrator(this) }
    private var state = GuideState()

    private lateinit var scroll: ScrollView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var txtProgress: TextView
    private lateinit var txtTitle: TextView
    private lateinit var txtText: TextView
    private lateinit var answers: RadioGroup
    private lateinit var ways: ViewGroup
    private lateinit var txtBluetooth: View
    private lateinit var btnAction: MaterialButton
    private lateinit var txtCheck: TextView
    private lateinit var btnNext: MaterialButton
    private lateinit var btnOther: MaterialButton

    private var bluetoothRefused = false
    private val bluetoothPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        bluetoothRefused = !BluetoothStatsClient.isAllowed(this)
        if (!bluetoothRefused) orchestrator.reconnectNow()
        if (state.page == GuidePage.STEPS) showStepState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_connect_guide)
        padForSystemBars(findViewById(R.id.connectGuideRoot))
        scroll = findViewById(R.id.guideScroll)
        progress = findViewById(R.id.guideProgress)
        txtProgress = findViewById(R.id.txtGuideProgress)
        txtTitle = findViewById(R.id.txtGuideTitle)
        txtText = findViewById(R.id.txtGuideText)
        answers = findViewById(R.id.guideAnswers)
        ways = findViewById(R.id.guideWays)
        txtBluetooth = findViewById(R.id.txtGuideBluetooth)
        btnAction = findViewById(R.id.btnGuideAction)
        txtCheck = findViewById(R.id.txtGuideCheck)
        btnNext = findViewById(R.id.btnGuideNext)
        btnOther = findViewById(R.id.btnGuideOther)

        findViewById<View>(R.id.btnBack).setOnClickListener { back() }
        onBackPressedDispatcher.addCallback { back() }

        state = GuideState.load(orchestrator.settingsRepo.connectGuide)
        if (savedInstanceState == null) {
            if (intent.getBooleanExtra(EXTRA_ALL, false)) state = state.copy(page = GuidePage.WAYS)
            state = withCurrentPicture(state)
        }
        show()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    if (state.page == GuidePage.STEPS) showStepState()
                    delay(REFRESH_MS)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        orchestrator.acquireClient()
    }

    override fun onStop() {
        orchestrator.releaseClient()
        super.onStop()
    }

    /** Stats only can also be changed on the Device tab and in the car, so an earlier answer may be out of date. */
    private fun withCurrentPicture(next: GuideState) =
        if (next.page == GuidePage.PICTURE) next.copy(video = !orchestrator.currentSettings().telemetryOnly) else next

    private fun go(next: GuideState) {
        state = withCurrentPicture(next)
        orchestrator.settingsRepo.connectGuide = state.save()
        show()
        scroll.scrollTo(0, 0)
    }

    private fun back() {
        when (state.page) {
            GuidePage.CAR, GuidePage.WAYS -> finish()
            GuidePage.PICTURE -> go(state.copy(page = GuidePage.CAR))
            GuidePage.HOTSPOT -> go(state.copy(page = GuidePage.PICTURE))
            GuidePage.STEPS -> go(if (state.step > 0) state.copy(step = state.step - 1) else state.copy(page = GuidePage.WAYS))
        }
    }

    private fun show() {
        answers.removeAllViews()
        ways.removeAllViews()
        val question = state.page < GuidePage.WAYS
        answers.isVisible = question
        progress.isVisible = question || state.page == GuidePage.STEPS
        txtProgress.isVisible = progress.isVisible
        ways.isVisible = state.page == GuidePage.WAYS
        txtBluetooth.isVisible = ways.isVisible
        btnAction.isVisible = false
        txtCheck.isVisible = false
        btnNext.isVisible = true
        when (state.page) {
            GuidePage.CAR -> ask(
                R.string.guide_ask_car, R.string.guide_ask_car_text,
                listOf(
                    AndroidAuto.CABLE to R.string.guide_car_cable,
                    AndroidAuto.WIRELESS to R.string.guide_car_wireless,
                    AndroidAuto.NONE to R.string.guide_car_none,
                ),
                { it.car }, { s, car -> s.copy(car = car) }, GuidePage.PICTURE,
            )
            GuidePage.PICTURE -> {
                ask(
                    R.string.guide_ask_picture, R.string.guide_ask_picture_text,
                    listOf(true to R.string.guide_picture_video, false to R.string.guide_picture_stats),
                    { it.video }, { s, video -> s.copy(video = video) }, GuidePage.HOTSPOT,
                )
                next(R.string.guide_next, enabled = state.video != null) {
                    orchestrator.setStatsOnly(state.video == false)
                    go(state.copy(page = GuidePage.HOTSPOT))
                }
            }
            GuidePage.HOTSPOT -> ask(
                R.string.guide_ask_hotspot, R.string.guide_ask_hotspot_text,
                listOf(true to R.string.guide_hotspot_ok, false to R.string.guide_hotspot_no),
                { it.hotspot }, { s, hotspot -> s.copy(hotspot = hotspot) }, GuidePage.WAYS,
            )
            GuidePage.WAYS -> showWays()
            GuidePage.STEPS -> showStep(state.way ?: return)
        }
        if (question) {
            other(R.string.guide_all_ways) {
                if (state.page == GuidePage.PICTURE) state.video?.let { orchestrator.setStatsOnly(!it) }
                go(state.copy(page = GuidePage.WAYS))
            }
        }
        ViewCompat.setAccessibilityPaneTitle(scroll, txtTitle.text) // a screen reader says it when the page changes
    }

    private fun title(@StringRes title: Int, @StringRes text: Int) {
        txtTitle.setText(title)
        txtText.setText(text)
        txtText.isVisible = true
    }

    private fun next(@StringRes label: Int, enabled: Boolean = true, action: () -> Unit) {
        btnNext.setText(label)
        btnNext.isEnabled = enabled
        btnNext.setOnClickListener { action() }
    }

    private fun other(@StringRes label: Int, action: () -> Unit) {
        btnOther.setText(label)
        btnOther.setOnClickListener { action() }
    }

    private fun showProgress(@StringRes format: Int, at: Int, of: Int) {
        txtProgress.text = getString(format, at, of)
        progress.max = of
        progress.progress = at
    }

    private fun <T> ask(
        @StringRes title: Int,
        @StringRes text: Int,
        options: List<Pair<T, Int>>,
        read: (GuideState) -> T?,
        answer: (GuideState, T) -> GuideState,
        then: GuidePage,
    ) {
        title(title, text)
        showProgress(R.string.guide_question_fmt, state.page.ordinal + 1, GuidePage.WAYS.ordinal)
        next(R.string.guide_next, enabled = read(state) != null) { go(state.copy(page = then)) }
        for ((value, label) in options) {
            val button = MaterialRadioButton(this).apply {
                id = View.generateViewId()
                isSaveEnabled = false // the guide keeps the answers itself
                setText(label)
                textSize = ANSWER_SP
                minHeight = (ANSWER_DP * resources.displayMetrics.density).toInt()
                isChecked = read(state) == value
            }
            answers.addView(button, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            button.setOnClickListener {
                state = answer(state, value)
                orchestrator.settingsRepo.connectGuide = state.save()
                btnNext.isEnabled = true
            }
        }
    }

    private fun showWays() {
        val best = state.recommendation
        title(if (best != null) R.string.guide_best_title else R.string.guide_all_ways, R.string.guide_ways_text)
        val inUse = ConnectWay.inUse(orchestrator.currentSettings(), state.way)
        if (best != null) {
            addWay(best.way, inUse, getString(best.reason), best = true)
            if (state.bluetoothFits) addWay(ConnectWay.BLUETOOTH, inUse, getString(R.string.way_bt_reason))
            layoutInflater.inflate(R.layout.item_connect_heading, ways)
        }
        // What can't work here comes last
        ConnectWay.entries.filter { it != best?.way && !(it == ConnectWay.BLUETOOTH && state.bluetoothFits) }
            .sortedBy { it.obstacle(state.car) != null }.forEach { addWay(it, inUse, null) }

        btnNext.isVisible = best == null
        btnOther.isVisible = best != null
        next(R.string.guide_help_me) { go(state.copy(page = GuidePage.CAR)) }
        other(R.string.guide_ask_again) { go(state.copy(page = GuidePage.CAR)) }
    }

    private fun addWay(way: ConnectWay, inUse: ConnectWay, reason: String?, best: Boolean = false) {
        val card = layoutInflater.inflate(R.layout.item_connect_way, ways, false)
        fun line(id: Int, text: String?) = card.findViewById<TextView>(id).run {
            isVisible = text != null
            this.text = text
        }
        val name = getString(way.label)
        val obstacle = way.obstacle(state.car)
        line(R.id.txtWayName, name)
        line(R.id.txtWayInUse, getString(R.string.way_in_use).takeIf { way == inUse })
        line(R.id.txtWayReason, reason)
        line(R.id.txtWayObstacle, obstacle?.let(::getString))
        line(R.id.txtWayWhat, getString(way.what))
        line(R.id.txtWayGood, getString(R.string.way_good_fmt, getString(way.goodFor)))
        line(R.id.txtWayNeeds, getString(R.string.way_needs_fmt, getString(way.needs)))
        line(R.id.txtWayData, getString(R.string.way_data_fmt, getString(way.data)))
        val button = card.findViewById<MaterialButton>(if (best) R.id.btnWayBest else R.id.btnWayChoose)
        val label = getString(if (way == state.way && state.step > 0) R.string.way_continue else R.string.way_choose)
        button.isVisible = true
        button.text = label
        button.contentDescription = getString(R.string.setting_value_fmt, label, name)
        button.setOnClickListener { choose(way) }
        ways.addView(card)
    }

    private fun choose(way: ConnectWay) {
        way.obstacle(car = null)?.let { tooOld ->
            toast(tooOld)
            return
        }
        orchestrator.chooseConnection(way.mode)
        // Another answer about the car can make the list of steps shorter
        val step = if (way == state.way) state.step.coerceAtMost(way.steps(state.car).lastIndex) else 0
        go(state.copy(page = GuidePage.STEPS, way = way, step = step))
    }

    private fun showStep(way: ConnectWay) {
        val steps = way.steps(state.car)
        val step = steps[state.step]
        title(step.title, step.text)
        txtText.isVisible = step != GuideStep.CHECK
        showProgress(R.string.guide_step_fmt, state.step + 1, steps.size)
        step.action?.let { action ->
            btnAction.isVisible = true
            btnAction.setText(action.label)
            btnAction.setOnClickListener { open(action) }
        }
        next(R.string.guide_done_next) { go(state.copy(step = state.step + 1)) }
        other(R.string.guide_all_ways) { go(state.copy(page = GuidePage.WAYS)) }
        showStepState()
    }

    /** The part of a step that changes by itself. */
    private fun showStepState() {
        val way = state.way ?: return
        val settings = orchestrator.currentSettings()
        when (way.steps(state.car)[state.step]) {
            GuideStep.PAIR -> showPaired(settings.accessKey, R.string.step_pair_done, done = true)
            GuideStep.PAIR_NETWORK -> {
                val hasNetwork = PrivateNetwork.of(settings.commaApSsid, settings.commaApPassphrase) != null
                showPaired(settings.accessKey, if (hasNetwork) R.string.step_pair_network_done else R.string.step_pair_network_missing, hasNetwork)
            }
            GuideStep.BT_ALLOW -> {
                val allowed = BluetoothStatsClient.isAllowed(this)
                val works = allowed && BluetoothStatsClient.isOn(this)
                txtCheck.isVisible = allowed || bluetoothRefused
                txtCheck.setTextIfChanged(
                    getString(if (works) R.string.step_bt_allow_done else if (allowed) R.string.bt_off else R.string.bt_permission),
                )
                txtCheck.setTextColor(getColor(if (works) R.color.comma_green_muted else R.color.comma_text_primary))
            }
            GuideStep.CHECK -> {
                val check = checkConnection(
                    way = way,
                    car = state.car,
                    mode = settings.connectivityMode,
                    snap = orchestrator.uiState.snapshot(),
                    statsOnly = settings.statsOnly,
                    problem = orchestrator.connectProblem,
                    link = orchestrator.linkStatus(),
                    over = arrivesOver(settings),
                    wirelessTestPassed = orchestrator.settingsRepo.wirelessLinkTestPassed,
                )
                txtCheck.isVisible = true
                txtCheck.setTextIfChanged(getString(check.text))
                txtCheck.setTextColor(getColor(if (check.works) R.color.comma_green_muted else R.color.comma_text_primary))
                if (check.works) next(R.string.guide_finish) { finishGuide() } else next(R.string.guide_look_again) { lookAgain(way) }
            }
            else -> Unit
        }
    }

    private fun showPaired(accessKey: String, @StringRes text: Int, done: Boolean) {
        txtCheck.isVisible = accessKey.isNotBlank()
        txtCheck.setTextIfChanged(getString(text))
        txtCheck.setTextColor(getColor(if (done) R.color.comma_green_muted else R.color.comma_text_primary))
    }

    /** The way the comma is reached now, or null when the app can't tell. */
    private fun arrivesOver(settings: CommaSettings): ConnectWay? {
        val host = orchestrator.uiState.snapshot().activeHost ?: return null
        return when {
            host.isEmpty() -> ConnectWay.BLUETOOTH // the only way without an address
            orchestrator.isStreamingOverLink() -> ConnectWay.inUse(settings, null)
            orchestrator.isOnUsbCable(host) -> ConnectWay.USB_CABLE
            // A typed or saved address can be anywhere, such as behind a VPN
            !orchestrator.isOnSharedNetwork(host) -> null
            else -> ConnectWay.SHARED_WIFI
        }
    }

    private fun finishGuide() {
        go(state.copy(page = GuidePage.WAYS, step = 0))
        orchestrator.settingsRepo.setWelcomeDismissed()
        finish()
    }

    /** An address typed for another network would be in the way. Direct links are tried again on their own screen. */
    private fun lookAgain(way: ConnectWay) {
        when {
            way.mode.isDirectLink -> open(GuideAction.DIRECT_LINK)
            way == ConnectWay.BLUETOOTH ->
                orchestrator.updateSettings(forceReconnect = true) { it.copy(connectivityMode = way.mode, demoMode = false) }
            else -> orchestrator.updateSettings(forceReconnect = true) {
                it.copy(connectivityMode = way.mode, manualHost = "", autoDiscover = true, demoMode = false)
            }
        }
    }

    private fun open(action: GuideAction) = when (action) {
        GuideAction.INSTALL_GUIDE ->
            openFirst(R.string.msg_no_browser, Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.install_guide_url))))
        GuideAction.MANAGE_COMMA -> startActivity(Intent(this, CommaControlActivity::class.java))
        // Android has no public name for this screen, so some phones only get the one above it
        GuideAction.TETHER_SETTINGS ->
            openFirst(R.string.guide_no_settings, Intent("android.settings.TETHER_SETTINGS"), Intent(Settings.ACTION_WIRELESS_SETTINGS))
        GuideAction.WIFI_SETTINGS -> openFirst(R.string.guide_no_settings, Intent(Settings.ACTION_WIFI_SETTINGS))
        GuideAction.DIRECT_LINK -> {
            // Turned off to protect Android Auto, or changed on the Device tab
            state.way?.mode?.takeIf { it != orchestrator.currentSettings().connectivityMode }?.let(orchestrator::chooseConnection)
            startActivity(Intent(this, DirectLinkActivity::class.java))
        }
        GuideAction.ALLOW_BLUETOOTH -> bluetoothPermission.launch(BluetoothStatsClient.PERMISSIONS)
    }

    private fun openFirst(@StringRes none: Int, vararg screens: Intent) {
        for (screen in screens) {
            try {
                startActivity(screen)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        toast(none)
    }

    companion object {
        private const val EXTRA_ALL = "all"
        private const val REFRESH_MS = 500L
        private const val ANSWER_SP = 16f
        private const val ANSWER_DP = 56

        /** Goes on where the user left off. */
        fun intent(context: Context): Intent = Intent(context, ConnectGuideActivity::class.java)

        /** Opens the list of every way, for choosing without the questions. */
        fun allWaysIntent(context: Context): Intent = intent(context).putExtra(EXTRA_ALL, true)
    }
}
