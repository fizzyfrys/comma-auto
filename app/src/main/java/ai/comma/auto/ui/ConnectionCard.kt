package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.SavedCommaHost
import ai.comma.auto.webrtc.WebrtcdApiClient
import android.content.Intent
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.util.Locale

/** How the phone finds and proves itself to the comma. [onAddressChanged] runs after a new address or key was saved. */
internal class ConnectionCard(private val shell: PhoneShell, private val onAddressChanged: () -> Unit) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator

    private val editHost: EditText = activity.findViewById(R.id.editHost)
    private val editPort: EditText = activity.findViewById(R.id.editPort)
    private val editAccessKey: EditText = activity.findViewById(R.id.editAccessKey)
    private val btnTest: MaterialButton = activity.findViewById(R.id.btnTestConnection)
    private val btnSavedHosts: MaterialButton = activity.findViewById(R.id.btnSavedHosts)
    private val btnMore: MaterialButton = activity.findViewById(R.id.btnConnectionMore)
    private val moreOptions: View = activity.findViewById(R.id.connectionMore)
    private val listenView: View = activity.findViewById(R.id.switchListen)
    private val btnConnectBy: MaterialButton = activity.findViewById(R.id.btnConnectBy)
    private val txtConnectBy: TextView = activity.findViewById(R.id.txtConnectBy)
    private val btnLinkSetup: View = activity.findViewById(R.id.btnLinkSetup)
    private val txtTopology: TextView = activity.findViewById(R.id.txtTopologySummary)

    private val statsOnlyView: View = activity.findViewById(R.id.switchStatsOnly)
    private val statsOnly = SettingSwitch(activity.findViewById(R.id.switchStatsOnly)) {
        orchestrator.setStatsOnly(it)
        shell.refresh()
    }
    private val listen = SettingSwitch(activity.findViewById(R.id.switchListen)) { orchestrator.setListening(it) }
    private val autoDiscover = SettingSwitch(activity.findViewById(R.id.switchAutoDiscover)) { on ->
        orchestrator.updateSettings { it.copy(autoDiscover = on) }
    }
    private val fallback = SettingSwitch(activity.findViewById(R.id.switchFallbackSavedHosts)) { on ->
        orchestrator.updateSettings { it.copy(fallbackToSavedHosts = on) }
    }

    /** What the fields were last filled with, so that a refresh does not undo what is being typed. */
    private var filled: Triple<String, Int, String>? = null

    init {
        activity.findViewById<View>(R.id.btnConnect).setOnClickListener {
            connect(editHost.text?.toString().orEmpty().trim(), enteredPort())
        }
        activity.findViewById<View>(R.id.btnScan).setOnClickListener {
            editHost.setText("")
            orchestrator.updateSettings(forceReconnect = true) {
                it.overWifi().copy(manualHost = "", port = enteredPort(), autoDiscover = true, demoMode = false, accessKey = enteredKey())
            }
            changed()
        }
        btnConnectBy.setOnClickListener { activity.startActivity(ConnectGuideActivity.allWaysIntent(activity)) }
        btnLinkSetup.setOnClickListener { activity.startActivity(Intent(activity, DirectLinkActivity::class.java)) }
        btnTest.setOnClickListener { test() }
        btnSavedHosts.setOnClickListener { showSavedHosts() }
        activity.findViewById<View>(R.id.btnSaveCurrentHost).setOnClickListener { saveCurrentHost() }
        btnMore.setOnClickListener { showMoreOptions(!moreOptions.isVisible) }
        showMoreOptions(false)
    }

    fun refresh(snap: OpenpilotUiSnapshot, settings: CommaSettings) {
        val stored = Triple(settings.manualHost, settings.port, settings.accessKey)
        if (stored != filled) {
            filled = stored
            editHost.setText(settings.manualHost)
            editPort.setText(portText(settings.port))
            editAccessKey.setText(settings.accessKey)
        }
        val direct = settings.connectivityMode.isDirectLink
        val way = ConnectWay.inUse(settings, GuideState.load(orchestrator.settingsRepo.connectGuide).way)
        btnConnectBy.showSetting(R.string.connect_by, activity.getString(way.label))
        txtConnectBy.setTextIfChanged(
            when {
                direct -> orchestrator.linkStatus().describe(activity)
                way == ConnectWay.BLUETOOTH -> activity.getString(R.string.connect_by_bt_help)
                way == ConnectWay.USB_CABLE -> activity.getString(R.string.connect_by_usb_help)
                else -> activity.getString(R.string.connect_by_wifi_help)
            },
        )
        btnLinkSetup.isVisible = direct
        statsOnly.show(settings.statsOnly)
        statsOnlyView.isEnabled = !settings.overBluetooth
        autoDiscover.show(settings.autoDiscover)
        fallback.show(settings.fallbackToSavedHosts)
        // Shown only while the comma allows it; the comma can withdraw it at any moment.
        listenView.isVisible = snap.microphoneAllowed
        listen.show(snap.microphoneOn)
        btnSavedHosts.setTextIfChanged(
            activity.getString(R.string.action_saved_hosts_fmt, orchestrator.settingsRepo.getSavedHosts().size),
        )
        txtTopology.setTextIfChanged(snap.topologySummary.ifEmpty { activity.getString(R.string.topology_checking) })
    }

    private fun showMoreOptions(show: Boolean) {
        moreOptions.isVisible = show
        btnMore.setText(if (show) R.string.connection_less else R.string.connection_more)
    }

    private fun enteredKey(): String = editAccessKey.text?.toString().orEmpty().trim()

    private fun enteredPort(): Int =
        editPort.text?.toString()?.trim()?.toIntOrNull()?.coerceIn(1, 65535) ?: WebrtcdApiClient.DEFAULT_PORT

    private fun portText(port: Int) = String.format(Locale.US, "%d", port)

    /** An address means nothing over Bluetooth, so using one goes back to the shared network. */
    private fun CommaSettings.overWifi() = if (overBluetooth) copy(connectivityMode = ConnectivityMode.AUTO_LAN) else this

    private fun connect(host: String, port: Int) {
        editHost.setText(host)
        editPort.setText(portText(port))
        orchestrator.updateSettings(forceReconnect = true) {
            it.overWifi().copy(manualHost = host, port = port, demoMode = false, accessKey = enteredKey())
        }
        changed()
    }

    private fun changed() {
        shell.refresh()
        onAddressChanged()
    }

    private fun test() {
        val host = editHost.text?.toString()?.trim().orEmpty().ifEmpty { orchestrator.knownHost().orEmpty() }
        if (host.isEmpty()) {
            activity.toast(R.string.msg_host_needed)
            return
        }
        val port = enteredPort()
        val key = enteredKey()
        filled = filled?.copy(third = key) // saving the key must not refill the address being typed
        orchestrator.updateSettings { it.copy(accessKey = key) }
        btnTest.isEnabled = false
        activity.lifecycleScope.launch {
            val result = orchestrator.testHostConnection(host, port)
            btnTest.isEnabled = true
            val message = activity.getString(R.string.msg_check_result_fmt, "$host:$port", result.detail)
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun hostLabels(hosts: List<SavedCommaHost>): Array<String> =
        hosts.map { activity.getString(R.string.hosts_item_fmt, it.name, it.host, it.port) }.toTypedArray()

    private fun showSavedHosts() {
        val hosts = orchestrator.settingsRepo.getSavedHosts()
        if (hosts.isEmpty()) {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.hosts_empty_title)
                .setMessage(R.string.hosts_empty_message)
                .setPositiveButton(R.string.action_ok, null)
                .show()
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.hosts_title)
            .setItems(hostLabels(hosts)) { _, which -> connect(hosts[which].host, hosts[which].port) }
            .setNeutralButton(R.string.hosts_remove) { _, _ -> showRemoveHost(hosts) }
            .setNegativeButton(R.string.action_close, null)
            .show()
    }

    private fun showRemoveHost(hosts: List<SavedCommaHost>) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.hosts_remove_title)
            .setItems(hostLabels(hosts)) { _, which ->
                orchestrator.settingsRepo.removeHost(hosts[which].host)
                shell.refresh()
                activity.toast(R.string.msg_removed_fmt, hosts[which].name)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun saveCurrentHost() {
        val snap = orchestrator.uiState.snapshot()
        val host = editHost.text?.toString()?.trim().orEmpty().ifEmpty { orchestrator.knownHost().orEmpty() }
        if (host.isEmpty()) {
            activity.toast(R.string.msg_host_needed)
            return
        }
        val port = enteredPort()
        val input = EditText(activity).apply {
            setText(snap.friendlyDeviceName.ifBlank { host })
            hint = activity.getString(R.string.hosts_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val box = LinearLayout(activity).apply {
            val pad = (18 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.hosts_save_title_fmt, "$host:$port"))
            .setView(box)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty().ifEmpty { host }
                orchestrator.settingsRepo.saveHost(SavedCommaHost(name, host, port))
                shell.refresh()
                activity.toast(R.string.msg_saved_fmt, name)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
