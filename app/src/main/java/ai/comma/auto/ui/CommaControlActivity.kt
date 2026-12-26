package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.device.Autostart
import ai.comma.auto.device.CarState
import ai.comma.auto.device.DeviceAction
import ai.comma.auto.device.DeviceInfo
import ai.comma.auto.device.DeviceOutcome
import ai.comma.auto.device.DeviceProblem
import ai.comma.auto.device.DeviceSetting
import ai.comma.auto.device.NetworkState
import ai.comma.auto.device.StreamerInfo
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch

/** Beta: sets up streaming over SSH, step by step, and offers the few other things the app may do on a parked comma. */
class CommaControlActivity : AppCompatActivity() {
    private val model by lazy {
        val factory = viewModelFactory {
            initializer { CommaControlViewModel(CommaAutoApp.orchestrator(application), CommaAutoApp.deviceTools(application)) }
        }
        ViewModelProvider(this, factory)[CommaControlViewModel::class.java]
    }

    private lateinit var btnNext: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var txtResult: TextView
    private lateinit var changeRows: Map<DeviceAction, MaterialButton>
    private lateinit var btnMetric: MaterialButton
    private lateinit var btnAutostart: MaterialButton
    private lateinit var btnNetworkAuto: MaterialButton
    private lateinit var btnCable: MaterialButton

    private var dialog: Dialog? = null
    private var dialogFor: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_comma_control)
        padForSystemBars(findViewById(R.id.commaControlRoot))
        btnNext = findViewById(R.id.btnNextStep)
        progress = findViewById(R.id.progressAction)
        progress.isIndeterminate = true
        txtResult = findViewById(R.id.txtResult)
        btnMetric = findViewById(R.id.btnMetric)
        btnAutostart = findViewById(R.id.btnAutostart)
        btnNetworkAuto = findViewById(R.id.btnNetworkAuto)
        btnCable = findViewById(R.id.btnCable)
        changeRows = mapOf(
            DeviceAction.CheckForUpdate to findViewById(R.id.btnCheckUpdate),
            DeviceAction.StopStreamer to findViewById(R.id.btnStopStream),
            DeviceAction.NewKey to findViewById(R.id.btnNewKey),
            DeviceAction.Reboot to findViewById(R.id.btnReboot),
            DeviceAction.NetworkOff to findViewById(R.id.btnNetworkOff),
            DeviceAction.NetworkLogin to findViewById(R.id.btnNetworkLogin),
        )

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRefresh).setOnClickListener { model.run(DeviceAction.ReadInfo) }
        btnNext.setOnClickListener { onNext() }
        for ((action, row) in changeRows) row.setOnClickListener { confirm(action) }
        btnAutostart.setOnClickListener {
            confirm(DeviceAction.SetAutostart(on = model.state.value.info?.streamer?.autostart != Autostart.ON))
        }
        btnMetric.setOnClickListener {
            val on = model.state.value.info?.settings?.get(DeviceSetting.METRIC_UNITS) ?: return@setOnClickListener
            confirm(DeviceAction.ChangeSetting(DeviceSetting.METRIC_UNITS, !on))
        }
        findViewById<View>(R.id.btnNetworkCheck).setOnClickListener { model.run(DeviceAction.NetworkStatus) }
        btnNetworkAuto.setOnClickListener {
            confirm(DeviceAction.SetAutoNetwork(on = !(model.state.value.network?.automatic ?: return@setOnClickListener)))
        }
        btnCable.setOnClickListener { confirm(DeviceAction.SetCable(on = !(model.state.value.network?.cable ?: return@setOnClickListener))) }
        findViewById<View>(R.id.btnCopyKey).setOnClickListener { copyKey() }
        findViewById<View>(R.id.btnShareKey).setOnClickListener {
            model.state.value.publicKey?.let { shareText(it, R.string.setup_key_subject) }
        }
        findViewById<View>(R.id.btnForgetComma).setOnClickListener {
            ask(R.string.access_forget_title, getString(R.string.access_forget_message), R.string.access_forget) { model.forgetComma() }
        }
        findViewById<View>(R.id.btnDeleteKey).setOnClickListener {
            ask(R.string.access_delete_title, getString(R.string.access_delete_message), R.string.clip_action_delete) { model.deleteKey() }
        }

        show(model.state.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(::show) }
        }
    }

    override fun onStart() {
        super.onStart()
        model.onShown()
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.onHidden()
        super.onStop()
    }

    override fun onDestroy() {
        dialog?.setOnDismissListener(null) // after a rotation the question is asked again
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun onNext() {
        val state = model.state.value
        if (state.running != null) {
            model.cancel()
            return
        }
        when (state.step) {
            SetupStep.ADD_ADDRESS -> askForAddress()
            SetupStep.CREATE_KEY -> model.createKey()
            SetupStep.CONNECT, SetupStep.DONE -> model.run(DeviceAction.ReadInfo)
            SetupStep.UPDATE -> confirm(DeviceAction.UpdateStreamer)
            SetupStep.START -> confirm(DeviceAction.StartStreamer)
            SetupStep.AUTOSTART -> confirm(DeviceAction.SetAutostart(true))
        }
    }

    private fun askForAddress() {
        val input = EditText(this).apply {
            hint = getString(R.string.hint_comma_ip)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val box = LinearLayout(this).apply {
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.action_enter_address)
            .setView(box)
            .setPositiveButton(R.string.action_save) { _, _ -> model.useAddress(input.text.toString().trim()) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun show(state: CommaControlState) {
        showSteps(state)
        showInfo(state.info)

        findViewById<TextView>(R.id.txtParked).setText(
            when (state.info?.car) {
                CarState.PARKED -> R.string.controls_parked
                CarState.DRIVING -> R.string.controls_driving
                CarState.UNKNOWN -> R.string.device_parked_unknown
                null -> R.string.controls_need_parked
            },
        )
        val streamer = state.info?.streamer
        for ((action, row) in changeRows) row.isEnabled = state.canChange
        changeRows.getValue(DeviceAction.StopStreamer).isEnabled = state.canChange && streamer?.running == true
        showNetwork(state)
        val metric = state.info?.settings?.get(DeviceSetting.METRIC_UNITS)
        btnMetric.isEnabled = state.canChange && metric != null
        btnMetric.showSetting(R.string.device_setting_metric, onOff(metric))

        val autostartOn = streamer?.autostart == Autostart.ON
        btnAutostart.setText(if (autostartOn) R.string.device_action_autostart_off else R.string.device_action_autostart_on)
        btnAutostart.isEnabled = state.canChange && (autostartOn || streamer?.running == true)
        findViewById<View>(R.id.btnRefresh).isEnabled = state.running == null && state.trusted && state.publicKey != null && state.host != null
        findViewById<View>(R.id.btnForgetComma).isEnabled = state.running == null && state.trusted
        findViewById<View>(R.id.btnDeleteKey).isEnabled = state.running == null && state.publicKey != null

        val finished = state.finished
        if (finished != null && finished !== dialogFor) {
            dialogFor = finished
            askAbout(finished.first, finished.second, state.pairing)
        }
    }

    private fun showSteps(state: CommaControlState) {
        val info = state.info
        setText(R.id.txtStepAddress, state.host?.let { getString(R.string.setup_address_fmt, it) } ?: getString(R.string.setup_address_needed))
        setText(R.id.txtStepKey, getString(if (state.publicKey != null) R.string.setup_key_ready else R.string.setup_key_missing))
        val keyNeeded = state.publicKey != null && info == null
        for (id in listOf(R.id.txtKeyHelp, R.id.txtKeyWarning, R.id.rowKey)) findViewById<View>(id).isVisible = keyNeeded
        setText(
            R.id.txtStepConnect,
            getString(
                when {
                    info != null -> R.string.setup_connected
                    state.trusted -> R.string.setup_trusted
                    else -> R.string.setup_not_connected
                },
            ),
        )
        setText(R.id.txtStepStart, if (info == null) getString(R.string.setup_stream_unknown) else streamText(info.streamer))
        setText(
            R.id.txtStepAutostart,
            getString(
                when (info?.streamer?.autostart) {
                    Autostart.ON -> R.string.setup_autostart_on
                    Autostart.PAUSED -> R.string.setup_autostart_paused
                    Autostart.OFF -> if (state.autostartGone) R.string.setup_autostart_gone else R.string.setup_autostart_off
                    null -> R.string.setup_autostart_unknown
                },
            ),
        )

        progress.isVisible = state.running != null
        btnNext.setText(
            when {
                state.running != null -> R.string.action_cancel
                state.step == SetupStep.ADD_ADDRESS -> R.string.action_enter_address
                state.step == SetupStep.CREATE_KEY -> R.string.setup_create_key
                state.step == SetupStep.CONNECT -> R.string.action_save_connect
                state.step == SetupStep.UPDATE -> R.string.device_action_update_script
                state.step == SetupStep.START -> R.string.device_action_start
                state.step == SetupStep.AUTOSTART -> R.string.device_action_autostart_on
                else -> R.string.device_action_info
            },
        )
        btnNext.isEnabled = when {
            state.running != null -> true
            state.step in listOf(SetupStep.UPDATE, SetupStep.START, SetupStep.AUTOSTART) -> state.canChange
            else -> state.keyLoaded || state.step == SetupStep.ADD_ADDRESS
        }

        val message = when {
            state.running != null -> getString(R.string.setup_working_fmt, getString(state.running.label))
            state.keyFailed -> getString(R.string.setup_key_failed)
            state.finished != null -> resultText(state.finished.second, state.pairing, state.usesNetwork)
            else -> null
        }
        txtResult.isVisible = message != null
        message?.let { txtResult.setTextIfChanged(it) }
    }

    private fun streamText(streamer: StreamerInfo?): String {
        val waiting = streamer?.waitingFor
        return when {
            streamer == null -> getString(R.string.setup_stream_unreadable)
            streamer.hot -> getString(R.string.setup_stream_hot)
            streamer.running -> getString(R.string.setup_stream_on)
            waiting != null -> when {
                waiting.startsWith("openpilot is not running yet") || waiting.startsWith("openpilot is still starting") ->
                    getString(R.string.setup_stream_starting)
                waiting == "it starts once the car is off" -> getString(R.string.setup_stream_when_off)
                else -> getString(R.string.setup_stream_waits_fmt, waiting)
            }
            streamer.autostartProblem != null -> getString(R.string.setup_stream_problem_fmt, streamer.autostartProblem)
            else -> getString(R.string.setup_stream_off)
        }
    }

    private fun resultText(outcome: DeviceOutcome, pairing: CommaControlState.Pairing?, usesNetwork: Boolean): String? = when (outcome) {
        is DeviceOutcome.Info, is DeviceOutcome.ConfirmComma -> null
        is DeviceOutcome.Streamer -> getString(
            when {
                pairing == CommaControlState.Pairing.PAIRED && outcome.info.running -> R.string.result_started_paired
                pairing == CommaControlState.Pairing.PAIRED -> R.string.result_new_key
                outcome.info.running -> R.string.result_streaming
                else -> R.string.result_stopped
            },
        )
        is DeviceOutcome.Updated -> listOfNotNull(getString(outcome.result.label), outcome.detail).joinToString("\n")
        is DeviceOutcome.SettingChanged ->
            getString(R.string.setting_value_fmt, getString(outcome.setting.label), onOff(outcome.on))
        is DeviceOutcome.Update -> updateText(outcome.info.available, outcome.info.downloaded, outcome.info.state)
        is DeviceOutcome.Network -> when {
            outcome.notes != null -> getString(R.string.result_cable_fmt, outcome.notes)
            else -> getString(if (usesNetwork) R.string.result_network_used else R.string.result_network)
        }
        DeviceOutcome.NetworkSwitching -> getString(R.string.result_network_switching)
        DeviceOutcome.Rebooting -> getString(R.string.result_rebooting)
        is DeviceOutcome.NotParked ->
            getString(if (outcome.car == CarState.DRIVING) R.string.device_not_parked else R.string.device_parked_unknown)
        is DeviceOutcome.DifferentComma -> getString(R.string.device_different)
        is DeviceOutcome.Failed -> listOfNotNull(
            getString(outcome.problem.label),
            outcome.detail.takeIf { outcome.problem == DeviceProblem.STREAMER_REFUSED },
        ).joinToString(" ")
    }

    private fun showInfo(info: DeviceInfo?) {
        if (info == null) {
            setText(R.id.txtInfo, getString(R.string.info_none))
            return
        }
        val lines = listOfNotNull(
            getString(
                R.string.info_car_fmt,
                getString(
                    when (info.car) {
                        CarState.PARKED -> R.string.info_car_off
                        CarState.DRIVING -> R.string.info_car_on
                        CarState.UNKNOWN -> R.string.info_unknown
                    },
                ),
            ),
            (info.version ?: info.description)?.let { getString(R.string.info_version_fmt, it) },
            info.branch?.let { getString(R.string.info_branch_fmt, it) },
            info.freeBytes?.let { free ->
                getString(R.string.info_storage_fmt, size(free), info.totalBytes?.let(::size) ?: getString(R.string.info_unknown))
            },
            info.temperatureC?.let { getString(R.string.info_temperature_fmt, it) },
            updateText(info.update.available, info.update.downloaded, info.update.state),
            info.streamer?.let { getString(R.string.info_driver_camera_fmt, onOff(it.driverViewAllowed)) },
            info.streamer?.let { getString(R.string.info_microphone_fmt, onOff(it.soundAllowed)) },
            getString(R.string.info_other_script).takeIf { info.streamer?.installed == true && !info.streamer.matchesApp },
        )
        setText(R.id.txtInfo, lines.joinToString("\n"))
    }

    private fun showNetwork(state: CommaControlState) {
        val network = state.network
        val name = network?.name
        val switchedOn = when (network?.state) {
            NetworkState.ON -> R.string.value_on
            NetworkState.OFF -> R.string.value_off
            NetworkState.UNAVAILABLE -> R.string.network_unavailable
            null -> R.string.info_unknown
        }
        val lines = listOfNotNull(
            getString(R.string.network_state_fmt, getString(switchedOn)),
            name?.let { getString(R.string.network_name_fmt, it) },
        )
        val outdated = network?.cable == null && state.info?.streamer?.installed == true && !state.info.streamer.matchesApp
        setText(
            R.id.txtNetwork,
            when {
                network == null -> getString(if (outdated) R.string.info_other_script else R.string.network_not_checked)
                outdated -> (lines + getString(R.string.info_other_script)).joinToString("\n")
                else -> lines.joinToString("\n")
            },
        )
        findViewById<View>(R.id.btnNetworkCheck).isEnabled = state.running == null && state.info != null
        // The comma can only use it while streaming runs, and says nothing about it with an older script
        val usable = state.canChange && state.info?.streamer?.running == true && network?.automatic != null &&
            network.state != NetworkState.UNAVAILABLE
        btnNetworkAuto.isEnabled = usable || (state.canChange && network?.automatic == true)
        changeRows.getValue(DeviceAction.NetworkLogin).isEnabled = usable
        changeRows.getValue(DeviceAction.NetworkOff).isEnabled = state.canChange && network?.automatic != null
        // The block on the comma's uploads works only while streaming runs
        btnCable.isEnabled = state.canChange && (network?.cable == true || (network?.cable == false && state.info?.streamer?.running == true))
        btnCable.showSetting(R.string.cable_setting, onOff(network?.cable))
        btnNetworkAuto.showSetting(R.string.network_auto, onOff(network?.automatic))
    }

    private fun updateText(available: Boolean, downloaded: Boolean, state: String?): String = when {
        downloaded -> getString(R.string.info_update_downloaded)
        available -> getString(R.string.info_update_available)
        state.isNullOrBlank() || state == "idle" -> getString(R.string.info_update_none)
        else -> getString(R.string.info_update_state_fmt, state)
    }

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

    private fun onOff(on: Boolean?): String =
        getString(if (on == null) R.string.info_unknown else if (on) R.string.value_on else R.string.value_off)

    private fun confirm(action: DeviceAction) {
        val joinsNetwork = action == DeviceAction.NetworkLogin || action == DeviceAction.SetAutoNetwork(true)
        if (joinsNetwork && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            toast(R.string.link_android_too_old)
            return
        }
        val message = when (action) {
            DeviceAction.StartStreamer -> getString(R.string.confirm_start)
            DeviceAction.UpdateStreamer -> getString(R.string.confirm_update_script)
            DeviceAction.StopStreamer -> getString(R.string.confirm_stop)
            DeviceAction.NewKey -> getString(R.string.confirm_new_key)
            DeviceAction.Reboot -> getString(R.string.confirm_reboot)
            DeviceAction.CheckForUpdate -> getString(R.string.confirm_update)
            is DeviceAction.SetAutostart ->
                getString(if (action.on) R.string.confirm_autostart_on else R.string.confirm_autostart_off)
            is DeviceAction.ChangeSetting ->
                getString(R.string.confirm_setting_fmt, onOff(!action.on), onOff(action.on), getString(action.setting.note))
            DeviceAction.NetworkOff -> getString(R.string.confirm_network_off)
            DeviceAction.NetworkLogin -> getString(R.string.confirm_network_login)
            is DeviceAction.SetAutoNetwork ->
                getString(if (action.on) R.string.confirm_network_auto_on else R.string.confirm_network_auto_off)
            is DeviceAction.SetCable -> getString(if (action.on) R.string.confirm_cable_on else R.string.confirm_cable_off)
            DeviceAction.ReadInfo, DeviceAction.StreamerStatus, DeviceAction.NetworkStatus -> return
        }
        ask(action.label, message, action.label) { model.run(action) }
    }

    /** The questions an outcome can raise. Everything else is only shown as text. */
    private fun askAbout(action: DeviceAction, outcome: DeviceOutcome, pairing: CommaControlState.Pairing?) {
        when {
            outcome is DeviceOutcome.ConfirmComma -> ask(
                R.string.device_confirm_title,
                getString(R.string.device_confirm_message, outcome.key.fingerprint),
                R.string.setup_trust,
                onClosed = model::finishedHandled,
            ) { model.trust(outcome.key, action) }
            pairing == CommaControlState.Pairing.ASK -> ask(
                R.string.pair_title,
                getString(R.string.pair_replace_message),
                R.string.pair_confirm,
                onClosed = model::finishedHandled,
            ) { outcome.accessKey?.let { model.usePairingKey(it.value) } }
        }
    }

    private fun ask(
        @StringRes title: Int,
        message: String,
        @StringRes yes: Int,
        onClosed: () -> Unit = {},
        onYes: () -> Unit,
    ) {
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setOnDismissListener { onClosed() }
            .show()
    }

    private fun copyKey() {
        val key = model.state.value.publicKey ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(getString(R.string.setup_key_subject), key))
        toast(R.string.msg_key_copied)
    }

    private fun setText(id: Int, text: String) = findViewById<TextView>(id).setTextIfChanged(text)
}
