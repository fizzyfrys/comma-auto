package ai.comma.auto.device

import ai.comma.auto.R
import androidx.annotation.StringRes

enum class StreamState(@StringRes val label: Int) {
    STREAMING(R.string.device_streaming),
    KEY_NEEDED(R.string.device_key_needed),
    WRONG_KEY(R.string.device_wrong_key),
    /** Something answers on the stream's port but has not proved it is the paired comma, or is still starting. */
    UNVERIFIED(R.string.device_unverified),
    /** The comma is there but not streaming, which is normal while it is parked. */
    NOT_STREAMING(R.string.device_not_streaming),
    UNREACHABLE(R.string.device_unreachable),
}

/** One look at one comma. It says nothing about being parked: an open port is no proof of that. */
data class DeviceStatus(
    val host: String,
    val stream: StreamState,
    /** The comma's file server answers without a password, so everyone on this network can use it. */
    val filesOpenToNetwork: Boolean = false,
    val sshOn: Boolean = false,
) {
    val reachable: Boolean get() = stream != StreamState.UNREACHABLE
}
