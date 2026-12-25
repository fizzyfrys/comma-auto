package ai.comma.auto.discovery

import ai.comma.auto.model.ConnectivityMode
import android.Manifest
import android.net.Network
import android.os.Build
import java.net.InetAddress
import java.net.Socket
import javax.net.SocketFactory

/** [searchMs] limits how long to look for a network. [password] stays out of toString so that it cannot end up in a log. */
class LinkRequest(val name: String, val password: String, val fiveGhz: Boolean = false, val searchMs: Long = 45_000L)

/** A direct link that has an IPv4 address and can carry traffic. */
data class DirectLink(
    val mode: ConnectivityMode,
    /** This phone's address on the link. */
    val phoneAddress: String,
    /** The comma's address, when the link itself tells. */
    val commaHost: String? = null,
    /** Set when traffic has to be sent through this network on purpose. */
    val network: Network? = null,
)

sealed interface LinkEvent {
    data class Ready(val link: DirectLink) : LinkEvent

    /** [final] when trying again cannot help until something is changed. */
    data class Failed(val reason: LinkReason, val final: Boolean = false) : LinkEvent
    data object Lost : LinkEvent
}

/** Makes and removes one kind of link. Main thread only. */
interface LinkMaker {
    /** False while something is still being tidied up. */
    val idle: Boolean

    /** Another device is on the link. */
    val occupied: Boolean

    fun start(request: LinkRequest, onEvent: (LinkEvent) -> Unit)

    /** Called about once a second, for whatever has to be checked or timed. */
    fun tick()

    /** Safe to call at any time. No events follow. */
    fun stop()
}

/**
 * Sockets for talking to the comma. They go through [network] while the phone is on the comma's private network, and
 * wherever Android sends them otherwise. Internet lookups must not use this.
 */
class CommaSockets : SocketFactory() {
    @Volatile
    var network: Network? = null

    private val current: SocketFactory get() = network?.socketFactory ?: getDefault()

    override fun createSocket(): Socket = current.createSocket()
    override fun createSocket(host: String, port: Int): Socket = current.createSocket(host, port)
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        current.createSocket(host, port, localHost, localPort)

    override fun createSocket(host: InetAddress, port: Int): Socket = current.createSocket(host, port)
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        current.createSocket(address, port, localAddress, localPort)
}

/** What Android wants the user to allow for [mode]. Joining the comma's private network has a question of its own. */
fun linkPermissions(mode: ConnectivityMode, sdk: Int = Build.VERSION.SDK_INT): List<String> = when {
    mode != ConnectivityMode.WIFI_DIRECT_AP -> emptyList()
    sdk >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
    else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
}
