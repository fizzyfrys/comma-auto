package ai.comma.auto.discovery

import ai.comma.auto.R
import ai.comma.auto.model.ConnectivityMode
import android.os.Build
import androidx.annotation.StringRes

/** What Android says about the car. It never says whether Android Auto runs over the cable or over Wi-Fi. */
enum class CarProjection { UNKNOWN, NONE, RUNNING }

/** Whether anything may be using this phone's Wi-Fi radio. */
enum class WifiUse {
    /** Nothing seen, but not for long enough to be sure. */
    CHECKING,
    FREE,
    BUSY,
    /** An interface the app does not recognise, or none could be read. */
    UNKNOWN,
}

enum class LinkKind { NONE, GROUP_5GHZ, GROUP_AUTO_BAND, JOIN_COMMA }

/** Why there is no direct link, or not yet. */
enum class LinkReason(@StringRes val label: Int) {
    MODE_OFF(R.string.link_off),
    NOT_SET_UP(R.string.link_not_set_up),
    ANDROID_TOO_OLD(R.string.link_android_too_old),
    NEEDS_PERMISSION(R.string.link_needs_permission),
    CAR_UNKNOWN(R.string.link_car_unknown),
    NO_CAR(R.string.link_no_car),
    CAR_SETTLING(R.string.link_car_settling),
    CHECKING_WIFI(R.string.link_checking_wifi),
    CAR_MAY_USE_WIFI(R.string.link_car_may_use_wifi),
    WIFI_BUSY(R.string.link_wifi_busy),
    ALREADY_CONNECTED(R.string.link_already_connected),

    // These come from trying, not from the policy
    OPEN_APP_ONCE(R.string.link_open_app_once),
    NOT_SUPPORTED(R.string.link_not_supported),
    OTHER_GROUP(R.string.link_other_group),
    GROUP_FAILED(R.string.link_group_failed),
    WIFI_OFF(R.string.link_wifi_off),
    NOT_FOUND(R.string.link_not_found),

    /** Declined, or Android is asking again although it was allowed before. Trying again could repeat the question. */
    NOT_ACCEPTED(R.string.link_not_accepted),
    NOT_JOINED(R.string.link_not_joined),
    LOST(R.string.link_lost),
}

data class LinkPlan(val kind: LinkKind, val reason: LinkReason? = null)

/** Everything the decision depends on. */
data class LinkInputs(
    val mode: ConnectivityMode,
    /** Name and password are there. */
    val configured: Boolean,
    val permissionGranted: Boolean = true,
    val sdk: Int = Build.VERSION_CODES.TIRAMISU,
    val projection: CarProjection = CarProjection.UNKNOWN,
    val projectionForMs: Long = 0,
    val wifi: WifiUse = WifiUse.UNKNOWN,
    /** The user is on the setup screen and asked for the link. */
    val setup: Boolean = false,
    /** Android has approved the comma's private network before, so it will not ask during a drive. */
    val approved: Boolean = false,
    val wirelessTestRunning: Boolean = false,
    val wirelessTestPassed: Boolean = false,
    /** The comma is already reached over a network both share. */
    val connected: Boolean = false,
)

/** What was true when a link was made. [besideWireless]: Android Auto may have been using the Wi-Fi. */
data class LinkOrigin(val mode: ConnectivityMode, val whileProjecting: Boolean, val besideWireless: Boolean = false)

/**
 * Decides whether a direct link may be made or kept. Android Auto comes first: whatever is not known to be
 * safe is not done, and the reason is shown instead.
 */
object CarLinkPolicy {
    const val PROJECTION_STABLE_MS = 15_000L
    const val WIFI_FREE_MS = 10_000L

    fun decide(now: LinkInputs): LinkPlan {
        val join = now.mode == ConnectivityMode.COMMA_AP_SCOPED
        return when {
            now.mode == ConnectivityMode.AUTO_LAN -> no(LinkReason.MODE_OFF)
            join && now.sdk < Build.VERSION_CODES.TIRAMISU -> no(LinkReason.ANDROID_TOO_OLD)
            !now.configured || (join && !now.approved && !now.setup) -> no(LinkReason.NOT_SET_UP)
            !now.permissionGranted -> no(LinkReason.NEEDS_PERMISSION)
            now.projection == CarProjection.UNKNOWN -> no(LinkReason.CAR_UNKNOWN)
            now.projection == CarProjection.NONE && !now.setup -> no(LinkReason.NO_CAR)
            now.projection == CarProjection.RUNNING && now.projectionForMs < PROJECTION_STABLE_MS -> no(LinkReason.CAR_SETTLING)
            now.connected && !now.setup -> no(LinkReason.ALREADY_CONNECTED)
            now.wifi == WifiUse.CHECKING -> no(LinkReason.CHECKING_WIFI)
            join -> if (now.wifi == WifiUse.FREE) LinkPlan(LinkKind.JOIN_COMMA) else no(LinkReason.WIFI_BUSY)
            now.wifi == WifiUse.FREE -> LinkPlan(LinkKind.GROUP_5GHZ)
            // Without a set band, Android can put the group on the channel its Wi-Fi already uses
            now.projection == CarProjection.NONE || now.wirelessTestPassed || (now.setup && now.wirelessTestRunning) ->
                LinkPlan(LinkKind.GROUP_AUTO_BAND)
            else -> no(LinkReason.CAR_MAY_USE_WIFI)
        }
    }

    /**
     * A link made during setup ends when Android Auto starts, because Android Auto may be about to need the
     * Wi-Fi. A link made during a drive ends with the drive.
     */
    fun mayKeep(link: LinkOrigin, now: LinkInputs): Boolean = when {
        now.mode != link.mode || !now.configured || !now.permissionGranted -> false
        link.besideWireless && !now.wirelessTestPassed && !(now.setup && now.wirelessTestRunning) -> false
        link.whileProjecting -> now.projection == CarProjection.RUNNING
        else -> now.setup && now.projection == CarProjection.NONE
    }

    private fun no(reason: LinkReason) = LinkPlan(LinkKind.NONE, reason)
}

/** Turns the phone's network interfaces into a [WifiUse]. Free counts only after [CarLinkPolicy.WIFI_FREE_MS]. */
class WifiWatch {
    private var freeSince: Long? = null

    /** [interfaces] are the names of all interfaces with any address, or null when they could not be read. */
    fun update(interfaces: Collection<String>?, nowMs: Long): WifiUse {
        val seen = classify(interfaces)
        if (seen != WifiUse.FREE) {
            freeSince = null
            return seen
        }
        val since = freeSince ?: nowMs.also { freeSince = it }
        return if (nowMs - since >= CarLinkPolicy.WIFI_FREE_MS) WifiUse.FREE else WifiUse.CHECKING
    }

    fun reset() {
        freeSince = null
    }

    companion object {
        private val WIFI = listOf("wlan", "v4-wlan", "swlan", "p2p", "ap", "softap", "wifi", "wigig", "aware", "nan")
        private val NOT_WIFI = listOf(
            "rmnet", "r_rmnet", "v4-rmnet", "ccmni", "v4-ccmni", "pdp", "qmi", "wwan", "epdg", "tun", "ppp", "wg", "tap",
            "ipsec", "dummy", "sit", "ip6tnl", "ip_vti", "ip6_vti", "ifb", "gre", "rndis", "usb", "ncm", "eth", "bt-pan",
        )

        internal fun classify(interfaces: Collection<String>?): WifiUse {
            if (interfaces.isNullOrEmpty()) return WifiUse.UNKNOWN
            val names = interfaces.map { it.lowercase() }
            return when {
                names.any { name -> WIFI.any { name.startsWith(it) } } -> WifiUse.BUSY
                names.any { name -> name != "lo" && NOT_WIFI.none { name.startsWith(it) } } -> WifiUse.UNKNOWN
                else -> WifiUse.FREE
            }
        }
    }
}
