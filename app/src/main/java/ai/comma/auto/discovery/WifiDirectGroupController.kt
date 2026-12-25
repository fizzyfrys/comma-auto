package ai.comma.auto.discovery

import ai.comma.auto.model.ConnectivityMode
import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Looper
import android.os.SystemClock
import java.net.Inet4Address
import java.net.NetworkInterface

/** The part of Android's Wi-Fi Direct that [WifiDirectGroupController] uses. Answers arrive on the main thread. */
internal interface P2pDriver {
    data class Group(val name: String, val isOwner: Boolean, val interfaceName: String?, val hasClients: Boolean = false)

    /** False when this phone has no Wi-Fi Direct. */
    fun open(): Boolean

    /** [done] gets null once Android has accepted the request, which does not mean that the group exists. */
    fun create(request: LinkRequest, done: (LinkEvent.Failed?) -> Unit)
    fun group(found: (Group?) -> Unit)
    fun remove(done: () -> Unit)
    fun ipv4Of(interfaceName: String): String?
    fun close()
}

/**
 * A Wi-Fi network made by this phone, which the comma joins like any other. It uses a Wi-Fi Direct group, so
 * it shares no mobile data and needs no hotspot plan. Groups made by others are never touched: one of them
 * may be carrying Android Auto.
 */
class WifiDirectGroupController internal constructor(
    private val p2p: P2pDriver,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : LinkMaker {
    constructor(context: Context) : this(AndroidP2p(context.applicationContext))

    private enum class Step { IDLE, CREATING, CONFIRMING, UP, REMOVING }

    private var step = Step.IDLE
    private var stepSince = 0L
    private var checkedAt = 0L

    /** Changes with every start and stop, so that late answers can be recognised. */
    private var attempt = 0
    private var name = ""
    private var onEvent: (LinkEvent) -> Unit = {}

    override val idle: Boolean get() = step == Step.IDLE

    override var occupied = false
        private set

    override fun start(request: LinkRequest, onEvent: (LinkEvent) -> Unit) {
        val current = ++attempt
        name = request.name
        this.onEvent = onEvent
        occupied = false
        enter(Step.CREATING)
        if (!p2p.open()) return fail(LinkEvent.Failed(LinkReason.NOT_SUPPORTED, final = true))
        p2p.group { existing ->
            if (current != attempt) return@group
            when {
                existing == null -> create(request, current)
                isOurs(existing) -> p2p.remove { if (current == attempt) create(request, current) }
                else -> fail(LinkEvent.Failed(LinkReason.OTHER_GROUP))
            }
        }
    }

    private fun create(request: LinkRequest, current: Int) = p2p.create(request) { failure ->
        when {
            current != attempt -> Unit // stop() is already removing it
            failure != null -> fail(failure)
            else -> enter(Step.CONFIRMING)
        }
    }

    override fun tick() {
        val current = attempt
        val now = clock()
        when (step) {
            Step.IDLE -> Unit
            Step.CREATING -> if (now - stepSince >= TIMEOUT_MS) fail(LinkEvent.Failed(LinkReason.GROUP_FAILED))
            Step.CONFIRMING -> {
                if (now - stepSince >= TIMEOUT_MS) return fail(LinkEvent.Failed(LinkReason.GROUP_FAILED))
                p2p.group { group ->
                    if (current != attempt || step != Step.CONFIRMING || group == null || !isOurs(group)) return@group
                    val address = group.interfaceName?.let(p2p::ipv4Of) ?: return@group
                    enter(Step.UP)
                    onEvent(LinkEvent.Ready(DirectLink(ConnectivityMode.WIFI_DIRECT_AP, address)))
                }
            }
            Step.UP -> {
                if (now - checkedAt < CHECK_MS) return
                checkedAt = now
                p2p.group { group ->
                    if (current != attempt || step != Step.UP) return@group
                    if (group != null && isOurs(group)) {
                        occupied = group.hasClients
                    } else {
                        remove()
                        onEvent(LinkEvent.Lost)
                    }
                }
            }
            // The group can still appear a moment after it was asked for, so keep looking for a while
            Step.REMOVING ->
                if (now - stepSince >= REMOVE_MS) {
                    enter(Step.IDLE)
                    p2p.close()
                } else {
                    removeOurs()
                }
        }
    }

    override fun stop() {
        if (step != Step.IDLE && step != Step.REMOVING) remove()
    }

    private fun fail(failure: LinkEvent.Failed) {
        remove()
        onEvent(failure)
    }

    private fun remove() {
        attempt++
        occupied = false
        enter(Step.REMOVING)
        removeOurs()
    }

    private fun removeOurs() {
        val current = attempt
        p2p.group { group -> if (current == attempt && group != null && isOurs(group)) p2p.remove {} }
    }

    private fun isOurs(group: P2pDriver.Group) = group.isOwner && group.name == name

    private fun enter(next: Step) {
        step = next
        stepSince = clock()
        checkedAt = 0L
    }

    companion object {
        const val DEFAULT_PREFIX = "DIRECT-CA-"
        private const val TIMEOUT_MS = 15_000L
        private const val CHECK_MS = 5_000L
        private const val REMOVE_MS = 6_000L

        internal fun normalizeSsid(raw: String): String {
            val trimmed = raw.trim().ifEmpty { "${DEFAULT_PREFIX}CommaAuto" }
            val prefixed = if (trimmed.startsWith("DIRECT-")) trimmed else "$DEFAULT_PREFIX$trimmed"
            return prefixed.take(32)
        }
    }
}

@SuppressLint("MissingPermission") // the policy checks it, and a refusal is handled
private class AndroidP2p(private val context: Context) : P2pDriver {
    private val manager by lazy { context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager }
    private var channel: WifiP2pManager.Channel? = null

    override fun open(): Boolean {
        if (channel == null) {
            channel = runCatching { manager?.initialize(context, Looper.getMainLooper(), null) }.getOrNull()
        }
        return channel != null
    }

    override fun create(request: LinkRequest, done: (LinkEvent.Failed?) -> Unit) {
        try {
            val config = WifiP2pConfig.Builder()
                .setNetworkName(request.name)
                .setPassphrase(request.password)
                .enablePersistentMode(false)
                .setGroupOperatingBand(
                    if (request.fiveGhz) WifiP2pConfig.GROUP_OWNER_BAND_5GHZ else WifiP2pConfig.GROUP_OWNER_BAND_AUTO,
                )
                .build()
            val open = channel ?: return done(LinkEvent.Failed(LinkReason.GROUP_FAILED))
            manager?.createGroup(
                open,
                config,
                listener { reason ->
                    done(
                        when (reason) {
                            null -> null
                            WifiP2pManager.P2P_UNSUPPORTED -> LinkEvent.Failed(LinkReason.NOT_SUPPORTED, final = true)
                            else -> LinkEvent.Failed(LinkReason.GROUP_FAILED)
                        },
                    )
                },
            )
        } catch (_: SecurityException) {
            done(LinkEvent.Failed(LinkReason.NEEDS_PERMISSION, final = true))
        } catch (_: IllegalArgumentException) {
            done(LinkEvent.Failed(LinkReason.NOT_SET_UP, final = true)) // the name or password breaks Android's rules
        }
    }

    override fun group(found: (P2pDriver.Group?) -> Unit) {
        val open = channel ?: return found(null)
        try {
            manager?.requestGroupInfo(open) { group ->
                found(
                    group?.let {
                        P2pDriver.Group(it.networkName.orEmpty(), it.isGroupOwner, it.`interface`, it.clientList.isNotEmpty())
                    },
                )
            }
        } catch (_: SecurityException) {
            found(null)
        }
    }

    override fun remove(done: () -> Unit) {
        val open = channel ?: return done()
        manager?.removeGroup(open, listener { done() })
    }

    override fun ipv4Of(interfaceName: String): String? = runCatching {
        NetworkInterface.getByName(interfaceName)?.inetAddresses?.toList()?.firstOrNull { it is Inet4Address }?.hostAddress
    }.getOrNull()

    override fun close() {
        channel?.close()
        channel = null
    }

    private fun listener(done: (Int?) -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = done(null)
        override fun onFailure(reason: Int) = done(reason)
    }
}
