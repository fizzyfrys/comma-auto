package ai.comma.auto.device

import ai.comma.auto.R
import androidx.annotation.StringRes

/**
 * The comma settings this app may change. Only harmless display settings belong here, and only ones that
 * every supported openpilot and sunnypilot version has. Nothing that affects driving, monitoring, recording
 * or access.
 */
enum class DeviceSetting(internal val param: String, @StringRes val label: Int, @StringRes val note: Int) {
    METRIC_UNITS("IsMetric", R.string.device_setting_metric, R.string.device_setting_metric_note),
}

/** Everything the app can do on the comma. There is deliberately no way to run any other command. */
sealed class DeviceAction(
    @StringRes val label: Int,
    /** Changing actions are refused by the comma unless it is parked. */
    val changesDevice: Boolean,
) {
    data object ReadInfo : DeviceAction(R.string.device_action_info, false)
    data object StreamerStatus : DeviceAction(R.string.device_action_status, false)
    data object StartStreamer : DeviceAction(R.string.device_action_start, true)

    /** Swaps the script on the comma for the one in this app, where it is, and starts it again if it was running. */
    data object UpdateStreamer : DeviceAction(R.string.device_action_update_script, true)
    data object StopStreamer : DeviceAction(R.string.device_action_stop, true)
    data class SetAutostart(val on: Boolean) :
        DeviceAction(if (on) R.string.device_action_autostart_on else R.string.device_action_autostart_off, true)

    /** Stops the stream too; [StartStreamer] brings it back. Every paired phone needs the new key. */
    data object NewKey : DeviceAction(R.string.device_action_new_key, true)
    data object Reboot : DeviceAction(R.string.device_action_reboot, true)

    /** Only looks for an update. It does not download or install one. */
    data object CheckForUpdate : DeviceAction(R.string.device_action_update, true)

    /** The comma's private network. */
    data object NetworkStatus : DeviceAction(R.string.device_action_network_status, false)

    /**
     * Moves the comma to another network, which can cut the connection. There is no "on": the parked phone could
     * not reach the comma any more to turn it off. [SetAutoNetwork] covers every use.
     */
    data object NetworkOff : DeviceAction(R.string.device_action_network_off, true)

    /** Only reads the name and password, but the comma makes them up the first time. */
    data object NetworkLogin : DeviceAction(R.string.device_action_network_login, true)

    /** Lets the streaming script switch the network on and off with the car. */
    data class SetAutoNetwork(val on: Boolean) :
        DeviceAction(if (on) R.string.device_action_network_auto_on else R.string.device_action_network_auto_off, true)

    /** Lets a phone connect with a USB cable. The script then also blocks the comma's uploads over that cable. */
    data class SetCable(val on: Boolean) :
        DeviceAction(if (on) R.string.device_action_cable_on else R.string.device_action_cable_off, true)

    data class ChangeSetting(val setting: DeviceSetting, val on: Boolean) : DeviceAction(setting.label, true)

    companion object {
        val all: List<DeviceAction> by lazy {
            listOf(ReadInfo, StreamerStatus, StartStreamer, UpdateStreamer, StopStreamer, SetAutostart(true), SetAutostart(false), NewKey, Reboot, CheckForUpdate) +
                listOf(NetworkStatus, NetworkOff, NetworkLogin, SetAutoNetwork(true), SetAutoNetwork(false), SetCable(true), SetCable(false)) +
                DeviceSetting.entries.flatMap { listOf(ChangeSetting(it, true), ChangeSetting(it, false)) }
        }
    }
}
