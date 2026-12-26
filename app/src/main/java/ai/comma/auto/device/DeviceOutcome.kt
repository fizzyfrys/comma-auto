package ai.comma.auto.device

import ai.comma.auto.R
import ai.comma.auto.discovery.PrivateNetwork
import androidx.annotation.StringRes

enum class CarState { PARKED, DRIVING, UNKNOWN }

enum class Autostart {
    OFF,
    ON,
    /** The comma restarted while streaming, so the script waits for a manual start. */
    PAUSED,
}

data class StreamerInfo(
    val installed: Boolean,
    val running: Boolean = false,
    val autostart: Autostart = Autostart.OFF,
    /** Read only: these can be changed on the comma itself and nowhere else. */
    val driverViewAllowed: Boolean = false,
    val soundAllowed: Boolean = false,
    /** False when the comma has another version of the script than the one in this app. */
    val matchesApp: Boolean = false,
    /** Ready, but stopped until the next drive. */
    val hot: Boolean = false,
    /** The script's own words for what autostart still waits for. */
    val waitingFor: String? = null,
    /** The script's own words for why autostart gave up. */
    val autostartProblem: String? = null,
)

data class DeviceInfo(
    val car: CarState,
    val version: String?,
    val branch: String?,
    /** The comma's own summary, such as "0.10.3 / release-tizi / 1a2b3c4 / Dec 01". */
    val description: String?,
    val freeBytes: Long?,
    val totalBytes: Long?,
    /** Hottest processor core. */
    val temperatureC: Int?,
    val update: UpdateInfo,
    /** False also when the comma has never saved the setting, which it treats as off. */
    val settings: Map<DeviceSetting, Boolean>,
    val streamer: StreamerInfo?,
    val network: NetworkInfo? = null,
)

data class UpdateInfo(
    /** The comma's own words, such as "idle" or "checking...". */
    val state: String?,
    val available: Boolean,
    /** Ready to install with the next reboot. */
    val downloaded: Boolean,
)

enum class NetworkState { ON, OFF, UNAVAILABLE }

/** What the comma said about its private network and the USB cable. Anything it left out is null. */
data class NetworkInfo(val state: NetworkState?, val name: String? = null, val automatic: Boolean? = null, val cable: Boolean? = null)

/** The key phones pair with. Printing the object does not reveal it. */
class AccessKey internal constructor(val value: String) {
    override fun toString(): String = "AccessKey(hidden)"
    override fun equals(other: Any?): Boolean = other is AccessKey && other.value == value
    override fun hashCode(): Int = value.hashCode()
}

enum class DeviceProblem(@StringRes val label: Int) {
    NO_SSH_KEY(R.string.device_problem_no_ssh_key),
    UNREACHABLE(R.string.device_problem_unreachable),
    LOGIN_REFUSED(R.string.device_problem_login),
    /** The action may or may not have happened; read the status before trying again. */
    INTERRUPTED(R.string.device_problem_interrupted),
    /** The streaming script said no. The detail is its own explanation. */
    STREAMER_REFUSED(R.string.device_problem_streamer),
    UPDATER_OFF(R.string.device_problem_updater),
    WRITE_FAILED(R.string.device_problem_write),
    /** The command ran, but reading the result back did not show the change. */
    NOT_CONFIRMED(R.string.device_problem_not_confirmed),
}

/** How swapping the script went. Whatever happened, the comma has one complete script. */
enum class UpdateResult(@StringRes val label: Int) {
    DONE(R.string.result_updated),
    CHECK_FAILED(R.string.result_update_check_failed),
    NEW_BUT_OFF(R.string.result_update_new_off),
    OLD_BUT_OFF(R.string.result_update_old_off),
}

sealed interface DeviceOutcome {
    /** There when the comma printed it, for pairing this phone without a QR code. */
    val accessKey: AccessKey? get() = null

    /** There when the comma printed it, so that nobody has to type it. */
    val networkLogin: PrivateNetwork? get() = null

    data class Info(val info: DeviceInfo) : DeviceOutcome

    /** [accessKey] is there after a start or a new key. [network] is null with an older script. */
    data class Streamer(
        val info: StreamerInfo,
        override val accessKey: AccessKey? = null,
        val network: NetworkInfo? = null,
    ) : DeviceOutcome

    /** [detail] is the script's own explanation if [result] is not [UpdateResult.DONE]. */
    data class Updated(val result: UpdateResult, val now: Streamer, val detail: String? = null) : DeviceOutcome {
        override val accessKey: AccessKey? get() = now.accessKey
    }
    data object Rebooting : DeviceOutcome
    data class Update(val info: UpdateInfo) : DeviceOutcome
    data class SettingChanged(val setting: DeviceSetting, val on: Boolean) : DeviceOutcome

    data class Network(
        val info: NetworkInfo,
        override val networkLogin: PrivateNetwork? = null,
        override val accessKey: AccessKey? = null,
        /** The script's own remarks about the change, for example that streaming has to be started again first. */
        val notes: String? = null,
    ) : DeviceOutcome

    /**
     * The comma turns its private network off a few seconds after it was asked. That can cut the connection, so
     * the result can only be seen after connecting again.
     */
    data object NetworkSwitching : DeviceOutcome

    /** Refused by the comma, with nothing changed by the refused step. */
    data class NotParked(val car: CarState) : DeviceOutcome

    /** First contact: show [key]'s fingerprint, and call [DeviceControl.trust] only if the user agrees. */
    data class ConfirmComma(val key: HostKey) : DeviceOutcome

    /** Not the comma that was trusted before. Nothing was sent to it. */
    data class DifferentComma(val trusted: HostKey?, val found: HostKey) : DeviceOutcome
    data class Failed(val problem: DeviceProblem, val detail: String? = null) : DeviceOutcome
}
