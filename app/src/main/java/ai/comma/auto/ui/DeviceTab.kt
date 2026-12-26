package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.device.DeviceStatus
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.ConnectProblem
import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The connection and the comma itself. */
internal class DeviceTab(shell: PhoneShell) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator
    private val connection = ConnectionCard(shell) { check() }

    private val txtState: TextView = activity.findViewById(R.id.txtDeviceState)
    private val txtFiles: View = activity.findViewById(R.id.txtDeviceFiles)
    private val txtSsh: View = activity.findViewById(R.id.txtDeviceSsh)
    private val btnCheck: View = activity.findViewById(R.id.btnDeviceCheck)
    private var checking: Job? = null

    init {
        btnCheck.setOnClickListener { check() }
        activity.findViewById<View>(R.id.btnYourCar).setOnClickListener {
            activity.startActivity(Intent(activity, YourCarActivity::class.java))
        }
        activity.findViewById<View>(R.id.btnCommaDrives).setOnClickListener {
            activity.startActivity(Intent(activity, CommaDrivesActivity::class.java))
        }
        activity.findViewById<View>(R.id.btnCommaControls).setOnClickListener {
            activity.startActivity(Intent(activity, CommaControlActivity::class.java))
        }
    }

    /** What the card was last checked for, so that finding or connecting to a comma updates it once. */
    private var checkedFor: Pair<String?, Boolean>? = null

    fun refresh(snap: OpenpilotUiSnapshot, settings: CommaSettings) {
        connection.refresh(snap, settings)
        val now = orchestrator.knownHost() to (snap.phase == ConnectionPhase.CONNECTED)
        if (checkedFor != null && checkedFor != now) check()
        if (now.first == null) showSearch(snap)
    }

    private fun showSearch(snap: OpenpilotUiSnapshot) = txtState.setTextIfChanged(
        when {
            orchestrator.connectProblem == ConnectProblem.ACCESS_KEY -> activity.getString(R.string.device_found_needs_key)
            snap.phase == ConnectionPhase.DISCOVERING || snap.phase == ConnectionPhase.CONNECTING ->
                activity.getString(R.string.device_searching)
            snap.overBluetooth && snap.phase == ConnectionPhase.CONNECTED -> activity.getString(R.string.device_over_bt)
            else -> activity.getString(R.string.device_no_address)
        },
    )

    /** Looks once at the address the app already knows. Runs when the tab opens and when asked, never in a loop. */
    fun check() {
        checking?.cancel()
        show(null)
        val snap = orchestrator.uiState.snapshot()
        val host = orchestrator.knownHost()
        checkedFor = host to (snap.phase == ConnectionPhase.CONNECTED)
        btnCheck.isEnabled = host != null
        if (host == null) {
            showSearch(snap)
            return
        }
        txtState.text = activity.getString(R.string.device_checking_fmt, host)
        checking = activity.lifecycleScope.launch {
            show(CommaAutoApp.deviceTools(activity).probe.check(host))
        }
    }

    private fun show(status: DeviceStatus?) {
        txtFiles.isVisible = status?.filesOpenToNetwork == true
        txtSsh.isVisible = status?.sshOn == true
        status?.let {
            txtState.text = activity.getString(R.string.device_state_fmt, it.host, activity.getString(it.stream.label))
        }
    }
}
