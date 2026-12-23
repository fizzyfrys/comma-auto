package ai.comma.auto.discovery

import ai.comma.auto.model.ConnectivityMode
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.net.Inet4Address

/**
 * Joins the comma's private network for this app only; other apps keep using mobile data. Android asks the user
 * the first time. The link lasts exactly as long as the one callback held here, and Android 13 and 14 would search
 * without end, so every search has a time limit.
 */
class CommaApConnector(
    context: Context,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : LinkMaker {
    private val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val power = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var held: Joining? = null

    override val idle: Boolean get() = held == null
    override val occupied: Boolean get() = held?.ready == true

    override fun start(request: LinkRequest, onEvent: (LinkEvent) -> Unit) {
        stop()
        val joining = Joining(request.searchMs, onEvent)
        held = joining
        if (isWifiOff()) return joining.end(LinkEvent.Failed(LinkReason.WIFI_OFF)) // Android would refuse at once
        try {
            val specifier = WifiNetworkSpecifier.Builder().setSsid(request.name).setWpa2Passphrase(request.password).build()
            val network = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            manager.requestNetwork(network, joining, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            joining.end(LinkEvent.Failed(LinkReason.NOT_SET_UP, final = true)) // the name or password breaks Android's rules
        } catch (_: RuntimeException) {
            joining.end(LinkEvent.Failed(LinkReason.NOT_JOINED)) // refused, or too many requests
        }
    }

    override fun tick() {
        held?.checkTime(clock())
    }

    override fun stop() {
        val joining = held ?: return
        held = null
        // Android has already dropped it after onUnavailable, and says so by throwing
        runCatching { manager.unregisterNetworkCallback(joining) }
    }

    private fun isScreenOn() = power?.isInteractive != false

    private fun isWifiOff() = wifi?.isWifiEnabled == false

    private inner class Joining(
        private val searchMs: Long,
        private val onEvent: (LinkEvent) -> Unit,
    ) : ConnectivityManager.NetworkCallback() {
        private val startedAt = clock()
        private var joinedAt: Long? = null

        /** Android pauses its search while the screen is off, so the time taken then says nothing about a question. */
        private var screenStayedOn = isScreenOn()
        var ready = false
            private set

        override fun onAvailable(network: Network) {
            if (held === this) joinedAt = clock()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (held !== this || ready) return
            val address = linkProperties.linkAddresses.firstOrNull { it.address is Inet4Address }?.address?.hostAddress ?: return
            val gateway = linkProperties.routes.firstNotNullOfOrNull { route ->
                (route.gateway as? Inet4Address)?.takeUnless { it.isAnyLocalAddress }?.hostAddress
            }
            ready = true
            onEvent(LinkEvent.Ready(DirectLink(ConnectivityMode.COMMA_AP_SCOPED, address, gateway ?: PrivateNetwork.COMMA_ADDRESS, network)))
        }

        /** Android does not say why. From version 15 on it also ends a search by itself, after three scans 10 seconds apart. */
        override fun onUnavailable() = end(
            LinkEvent.Failed(
                when {
                    isWifiOff() -> LinkReason.WIFI_OFF
                    joinedAt != null -> LinkReason.NOT_JOINED
                    sdk >= ENDS_SEARCHES && (clock() - startedAt >= THREE_SCANS_MS || !screenStayedOn) -> LinkReason.NOT_FOUND
                    else -> LinkReason.NOT_ACCEPTED
                },
            ),
        )

        override fun onLost(network: Network) = end(LinkEvent.Lost)

        fun checkTime(now: Long) {
            if (ready) return
            if (!isScreenOn()) screenStayedOn = false
            val joined = joinedAt
            when {
                joined != null -> if (now - joined >= ADDRESS_TIMEOUT_MS) end(LinkEvent.Failed(LinkReason.NOT_JOINED))
                now - startedAt < searchMs -> Unit
                // Where Android ends searches by itself, one that goes on is most likely waiting for an answer to its question
                sdk >= ENDS_SEARCHES && screenStayedOn -> end(LinkEvent.Failed(LinkReason.NOT_ACCEPTED))
                else -> end(LinkEvent.Failed(LinkReason.NOT_FOUND))
            }
        }

        fun end(event: LinkEvent) {
            if (held !== this) return
            stop()
            onEvent(event)
        }
    }

    private companion object {
        const val ADDRESS_TIMEOUT_MS = 30_000L
        const val THREE_SCANS_MS = 20_000L
        const val ENDS_SEARCHES = Build.VERSION_CODES.VANILLA_ICE_CREAM
    }
}
