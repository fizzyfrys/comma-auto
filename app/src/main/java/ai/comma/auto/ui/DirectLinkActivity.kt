package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.discovery.LinkStatus
import ai.comma.auto.discovery.PrivateNetwork
import ai.comma.auto.discovery.WifiDirectGroupController
import ai.comma.auto.discovery.WirelessTest
import ai.comma.auto.discovery.linkPermissions
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.service.CommaSettings
import android.Manifest
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One-time setup of the chosen direct link. The link runs outside a drive only while this screen is open and
 * the user asked for it, so nothing on the phone changes just by looking. It ends by itself once it has worked.
 */
class DirectLinkActivity : AppCompatActivity() {
    private val orchestrator by lazy { CommaAutoApp.orchestrator(this) }
    private val mode get() = orchestrator.currentSettings().connectivityMode

    private lateinit var btnToggle: MaterialButton
    private lateinit var btnAllow: View
    private lateinit var btnPassword: MaterialButton
    private lateinit var btnTest: MaterialButton
    private lateinit var txtState: TextView
    private lateinit var txtWireless: TextView
    private lateinit var editName: EditText
    private lateinit var editPassword: EditText

    private var passwordShown = false
    private var dialog: Dialog? = null
    private var smoothQuestion: Dialog? = null

    /** Set while the screen still counts as open after Android covered it with its own question. */
    private var leavingLater = false
    private var connectOnStart = false
    private val handler = Handler(Looper.getMainLooper())
    private val leave = Runnable {
        leavingLater = false
        ask(false)
        orchestrator.releaseClient()
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (!isAllowed()) toast(R.string.link_permission_denied)
        refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_direct_link)
        padForSystemBars(findViewById(R.id.directLinkRoot))
        btnToggle = findViewById(R.id.btnLinkToggle)
        btnAllow = findViewById(R.id.btnLinkAllow)
        btnPassword = findViewById(R.id.btnLinkPassword)
        btnTest = findViewById(R.id.btnWirelessTest)
        txtState = findViewById(R.id.txtLinkState)
        txtWireless = findViewById(R.id.txtWireless)
        editName = findViewById(R.id.editNetworkName)
        editPassword = findViewById(R.id.editNetworkPassword)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        btnAllow.setOnClickListener { requestPermission() }
        btnToggle.setOnClickListener { toggle() }
        btnPassword.setOnClickListener {
            passwordShown = !passwordShown
            refresh()
        }
        findViewById<View>(R.id.btnLinkCopy).setOnClickListener { copyPassword() }
        btnTest.setOnClickListener { onTest() }

        val settings = orchestrator.currentSettings()
        val fromPhone = mode == ConnectivityMode.WIFI_DIRECT_AP
        setText(R.id.txtLinkMode, getString(mode.labelRes))
        setText(R.id.txtLinkIntro, getString(if (fromPhone) R.string.link_intro_phone else R.string.link_intro_comma))
        setText(R.id.txtLinkSteps, getString(if (fromPhone) R.string.link_steps_phone else R.string.link_steps_comma))
        findViewById<View>(R.id.groupPhoneLink).isVisible = fromPhone
        findViewById<View>(R.id.groupCommaLink).isVisible = !fromPhone
        findViewById<View>(R.id.cardWireless).isVisible = fromPhone
        editName.setText(settings.commaApSsid)
        editPassword.setText(settings.commaApPassphrase)
        refresh()
        if (savedInstanceState == null) {
            if (!isAllowed()) requestPermission()
            connectOnStart = !fromPhone && intent.getBooleanExtra(EXTRA_CONNECT, false)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    refresh()
                    delay(REFRESH_MS)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (leavingLater) {
            leavingLater = false
            handler.removeCallbacks(leave)
        } else {
            orchestrator.acquireClient()
        }
        if (connectOnStart) {
            connectOnStart = false
            toggle()
        }
    }

    override fun onStop() {
        // Android's question about joining may cover this screen completely on some phones
        leavingLater = !isFinishing && mode == ConnectivityMode.COMMA_AP_SCOPED && orchestrator.linkStatus().starting
        if (leavingLater) handler.postDelayed(leave, QUESTION_MS) else leave.run()
        super.onStop()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        if (leavingLater) {
            handler.removeCallbacks(leave)
            leave.run()
        }
        super.onDestroy()
    }

    private fun ask(on: Boolean) {
        orchestrator.setLinkSetup(on)
        keepScreenOn()
    }

    /** The link would end with the screen, in the middle of typing the password on the comma. */
    private fun keepScreenOn() {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (orchestrator.linkStatus().setup) window.addFlags(flag) else window.clearFlags(flag)
    }

    private fun toggle() {
        val on = isOn(orchestrator.linkStatus())
        if (!on && mode == ConnectivityMode.COMMA_AP_SCOPED) {
            if (orchestrator.isCarMoving()) {
                toast(R.string.link_only_parked)
                return
            }
            if (!saveNetwork()) return
        }
        ask(!on)
        refresh()
    }

    private fun isOn(status: LinkStatus) = status.setup && (status.link != null || status.starting)

    private fun saveNetwork(): Boolean {
        val network = PrivateNetwork.typed(editName.text.toString(), editPassword.text.toString())
        if (network == null) {
            toast(R.string.link_enter_both)
            return false
        }
        editName.setText(network.name)
        editPassword.setText(network.password)
        return orchestrator.usePrivateNetwork(network)
    }

    private fun isAllowed() = linkPermissions(mode).all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun requestPermission() {
        val wanted = linkPermissions(mode)
        // Android 12 ignores a request for the precise location alone
        val coarse = listOf(Manifest.permission.ACCESS_COARSE_LOCATION).filter { Manifest.permission.ACCESS_FINE_LOCATION in wanted }
        permission.launch((wanted + coarse).toTypedArray())
    }

    private fun refresh() {
        val settings = orchestrator.currentSettings()
        val status = orchestrator.linkStatus()
        if (settings.connectivityMode == ConnectivityMode.AUTO_LAN) {
            finish() // turned off to protect Android Auto; the main screen explains it
            return
        }
        keepScreenOn()
        showPhoneLink(settings)
        txtState.setTextIfChanged(
            when {
                orchestrator.isStreamingOverLink() -> getString(R.string.link_state_streaming)
                else -> status.setupText(this)
            },
        )
        val allowed = isAllowed()
        btnAllow.isVisible = !allowed
        btnToggle.isEnabled = allowed && status.test == WirelessTest.NONE
        btnToggle.setText(
            when {
                isOn(status) -> R.string.link_turn_off
                mode == ConnectivityMode.COMMA_AP_SCOPED -> R.string.action_save_connect
                else -> R.string.link_turn_on
            },
        )
        showWireless(status, allowed)
    }

    private fun showPhoneLink(settings: CommaSettings) {
        val name = WifiDirectGroupController.normalizeSsid(settings.wifiDirectSsid)
        setText(R.id.txtLinkName, getString(R.string.setting_value_fmt, getString(R.string.link_name), name))
        val password = if (passwordShown) settings.wifiDirectPassphrase else getString(R.string.link_password_hidden)
        setText(R.id.txtLinkPassword, getString(R.string.setting_value_fmt, getString(R.string.link_password), password))
        btnPassword.setText(if (passwordShown) R.string.link_password_hide else R.string.link_password_show)
    }

    private fun showWireless(status: LinkStatus, allowed: Boolean) {
        val passed = orchestrator.settingsRepo.wirelessLinkTestPassed
        txtWireless.setTextIfChanged(
            when {
                status.test == WirelessTest.RUNNING -> getString(R.string.link_wireless_running_fmt, status.testSecondsLeft)
                passed -> getString(R.string.link_wireless_passed)
                else -> getString(R.string.link_wireless_text)
            },
        )
        btnTest.setText(if (passed) R.string.link_wireless_revoke else R.string.link_wireless_test)
        btnTest.isEnabled = allowed && status.test == WirelessTest.NONE
        if (status.test != WirelessTest.ASK) {
            smoothQuestion?.dismiss() // the setup has ended, so an answer would no longer count
            smoothQuestion = null
        } else if (dialog?.isShowing != true) {
            question(R.string.link_wireless_ask_title, R.string.link_wireless_ask_message)
                .setNegativeButton(R.string.link_wireless_no) { _, _ -> orchestrator.finishWirelessLinkTest(false) }
                .setPositiveButton(R.string.link_wireless_yes) { _, _ -> orchestrator.finishWirelessLinkTest(true) }
                .setCancelable(false)
                .open()
            smoothQuestion = dialog
        }
    }

    private fun onTest() {
        if (orchestrator.settingsRepo.wirelessLinkTestPassed) {
            orchestrator.settingsRepo.wirelessLinkTestPassed = false
            refresh()
            return
        }
        if (!orchestrator.linkStatus().canTestWireless) {
            toast(R.string.link_wireless_need_car)
            return
        }
        question(R.string.link_wireless_test, R.string.link_wireless_confirm)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.link_wireless_start) { _, _ ->
                ask(true)
                orchestrator.startWirelessLinkTest()
                refresh()
            }
            .open()
    }

    private fun question(@StringRes title: Int, @StringRes message: Int) =
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)

    private fun MaterialAlertDialogBuilder.open() {
        dialog?.dismiss()
        dialog = show()
    }

    private fun copyPassword() {
        val clip = ClipData.newPlainText(getString(R.string.link_password), orchestrator.currentSettings().wifiDirectPassphrase)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(clip)
        toast(R.string.msg_password_copied)
    }

    private fun setText(id: Int, text: String) = findViewById<TextView>(id).setTextIfChanged(text)

    companion object {
        private const val REFRESH_MS = 500L
        private const val QUESTION_MS = 60_000L
        private const val EXTRA_CONNECT = "connect"

        /** Opens the screen and starts joining at once, for right after the user agreed to that. */
        fun connectIntent(context: Context): Intent = Intent(context, DirectLinkActivity::class.java).putExtra(EXTRA_CONNECT, true)
    }
}
