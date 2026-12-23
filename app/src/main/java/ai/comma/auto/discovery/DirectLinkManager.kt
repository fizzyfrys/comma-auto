package ai.comma.auto.discovery

import ai.comma.auto.R
import ai.comma.auto.model.ConnectivityMode
import androidx.annotation.MainThread
import androidx.annotation.StringRes

/** Where the check with wireless Android Auto stands. Only the user can tell whether it stayed smooth. */
enum class WirelessTest { NONE, RUNNING, ASK }

data class LinkStatus(
    val link: DirectLink? = null,
    /** A link is being made. */
    val starting: Boolean = false,
    /** Another device has joined. */
    val occupied: Boolean = false,
    val reason: LinkReason? = LinkReason.MODE_OFF,
    val test: WirelessTest = WirelessTest.NONE,
    val testSecondsLeft: Int = 0,
    /** Android Auto is running and may be using the phone's Wi-Fi, so the test makes sense. */
    val canTestWireless: Boolean = false,
    /** The setup the user asked for is still going on. */
    val setup: Boolean = false,
    /** How the last setup ended by itself, good or bad. */
    @StringRes val setupResult: Int? = null,
)

/** Keeps the app in the foreground for Android, which only lets such apps join a network. */
interface LinkService {
    val running: Boolean

    /** False when Android refuses. True means it was asked, not that it runs yet. */
    fun start(): Boolean
    fun stop()
}

/**
 * Makes, watches and removes the direct link that [CarLinkPolicy] allows. Everything runs on the main thread,
 * and [tick] does the work about once a second. Failed tries wait longer each time.
 */
@MainThread
class DirectLinkManager(
    private val host: Host,
    private val makers: Map<ConnectivityMode, LinkMaker>,
    private val service: LinkService,
    private val clock: () -> Long,
) {
    data class Config(val mode: ConnectivityMode, val name: String, val password: String, val permissionGranted: Boolean, val sdk: Int) {
        val complete: Boolean get() = name.isNotBlank() && password.length in 8..63
        override fun toString(): String = "Config($mode)" // never the password
    }

    /** What the manager needs from the app. */
    interface Host {
        fun config(): Config
        fun isConnected(): Boolean

        /** Data arrives from the comma over the direct link itself. */
        fun isStreaming(): Boolean

        /** The comma reports that the car moves, over any connection. */
        fun isMoving(): Boolean

        /** This phone only, so none of these is part of a settings backup. */
        var wirelessTestPassed: Boolean
        var approvedNetwork: String

        /** Android Auto sessions in a row in which joining looked declined. */
        var declinedSessions: Int

        fun onStatus(status: LinkStatus)

        /** The link traffic has to use from now on, or null for the ordinary network. */
        fun onLink(link: DirectLink?)

        /** Android Auto dropped soon after a link was started: go back to the ordinary network and tell the user. */
        fun onUndo()
    }

    private class Held(val config: Config, val origin: LinkOrigin, val maker: LinkMaker, val fromSetup: Boolean) {
        var link: DirectLink? = null
        var readyAt = 0L
    }

    private val wifiWatch = WifiWatch()
    private var wifi = WifiUse.UNKNOWN
    private var projection = CarProjection.UNKNOWN
    private var projectionSince = 0L

    private var wanted = false
    private var stoppedAt = Long.MIN_VALUE / 2
    private var setup = false
    private var setupSince = 0L
    private var setupResult: Int? = null
    private var streamingSince: Long? = null
    private var test = WirelessTest.NONE

    private var held: Held? = null
    private var tried: Config? = null

    /** Last time a link was started or came up during a drive. */
    private var touchedAt: Long? = null
    private var releasedAt = Long.MIN_VALUE / 2
    private var connectedAt: Long? = null
    private var failures = 0
    private var blockedUntil = 0L
    private var blockedBy: LinkReason? = null
    private var givenUp = false
    private var serviceAskedAt: Long? = null

    /** Tries to join in this Android Auto session that found nothing, and those that Android or the user may have declined. */
    private var misses = 0
    private var declines = 0
    private var lastRunningAt: Long? = null

    var status = LinkStatus()
        private set

    /** Nothing left to do or to tidy up, so [tick] no longer has to be called. */
    val idle: Boolean
        get() = held == null && makers.values.all { it.idle } &&
            (!wanted || host.config().mode == ConnectivityMode.AUTO_LAN) && clock() - stoppedAt >= LINGER_MS

    /** Call when starting to follow Android Auto and the network; what was known before may be out of date. */
    fun forgetCar() {
        projection = CarProjection.UNKNOWN
        wifi = WifiUse.UNKNOWN
        wifiWatch.reset()
        touchedAt = null
        connectedAt = null
    }

    fun start() {
        if (!wanted) forgetFailures()
        // The user followed the advice, or Android may allow more now
        if (blockedBy == LinkReason.OPEN_APP_ONCE) forgetFailures()
        wanted = true
    }

    /** Removes the link at once, but watches Android Auto a little longer: its end is what usually stops the app. */
    fun stop() {
        if (!wanted) return
        wanted = false
        stoppedAt = clock()
        release()
        publish(LinkReason.MODE_OFF)
    }

    /** On when the user asks for the link on the setup screen. It ends by itself, or with that screen. */
    fun setSetup(on: Boolean) {
        forgetFailures()
        if (on) forgetTries() else dropSetupSearch()
        // The result stays when the screen goes dark or closes after the setup has ended
        if (on || setup) setupResult = null
        setup = on
        setupSince = clock()
        streamingSince = null
        if (!on) test = WirelessTest.NONE
        step()
    }

    private fun endSetup(@StringRes result: Int) {
        dropSetupSearch()
        setup = false
        setupResult = result
        test = WirelessTest.NONE
    }

    /** Android's question must not come up, or stay, after the setup. */
    private fun dropSetupSearch() {
        if (held?.let { it.fromSetup && it.link == null } == true) release()
    }

    /**
     * Wireless Android Auto may be waiting for the Wi-Fi, so a setup lasts no longer than it has to. The search
     * itself is limited by its [LinkMaker].
     */
    private fun checkSetup(mode: ConnectivityMode) {
        if (!setup) return
        val now = clock()
        val current = held
        val upSince = current?.readyAt?.takeIf { current.link != null }
        val streaming = if (upSince != null && host.isStreaming()) streamingSince ?: now else null
        streamingSince = streaming
        val limit = if (mode == ConnectivityMode.COMMA_AP_SCOPED) SETUP_MS else SETUP_PHONE_MS
        when {
            streaming != null && now - streaming >= WORKED_MS && test == WirelessTest.NONE -> endSetup(R.string.link_setup_worked)
            host.isMoving() -> endSetup(R.string.link_setup_moving)
            current != null && upSince == null -> Unit
            now - (upSince ?: setupSince) >= limit ->
                endSetup(if (upSince != null) R.string.link_setup_no_picture else R.string.link_setup_timeout)
        }
    }

    fun startWirelessTest() {
        if (!setup || !status.canTestWireless) return
        forgetFailures()
        test = WirelessTest.RUNNING
        step()
    }

    fun finishWirelessTest(smooth: Boolean) {
        if (smooth && test == WirelessTest.ASK) host.wirelessTestPassed = true
        test = WirelessTest.NONE
        step()
    }

    fun onProjection(running: Boolean) {
        val next = if (running) CarProjection.RUNNING else CarProjection.NONE
        if (next == projection) return
        val dropped = projection == CarProjection.RUNNING
        val cameBack = projection == CarProjection.UNKNOWN && lastRunningAt?.let { clock() - it < SAME_SESSION_MS } == true
        projection = next
        projectionSince = clock()
        if (running && !cameBack) {
            forgetFailures()
            forgetTries()
            setupResult = null
        }
        lastRunningAt = if (running) clock() else null // its end was seen, so the next one is a new session
        wifiWatch.reset()
        wifi = WifiUse.CHECKING
        val touched = touchedAt
        touchedAt = null
        val linked = held != null || clock() - releasedAt < BLAME_AFTER_MS
        val blame = dropped && linked && touched != null && clock() - touched < UNDO_MS && (wanted || clock() - stoppedAt < LINGER_MS)
        if (blame && host.config().mode != ConnectivityMode.AUTO_LAN) {
            test = WirelessTest.NONE
            release()
            host.wirelessTestPassed = false
            host.onUndo()
        }
        step()
    }

    /** [interfaces] as in [WifiWatch.update]. */
    fun tick(interfaces: Collection<String>?) {
        wifi = wifiWatch.update(interfaces, clock())
        if (projection == CarProjection.RUNNING) lastRunningAt = clock()
        makers.values.forEach { it.tick() }
        step()
    }

    private fun inputs(config: Config) = LinkInputs(
        mode = if (wanted) config.mode else ConnectivityMode.AUTO_LAN,
        configured = config.complete,
        permissionGranted = config.permissionGranted,
        sdk = config.sdk,
        projection = projection,
        projectionForMs = clock() - projectionSince,
        wifi = wifi,
        setup = setup,
        approved = host.approvedNetwork == config.name,
        wirelessTestRunning = test != WirelessTest.NONE,
        wirelessTestPassed = host.wirelessTestPassed,
        connected = isConnected(),
    )

    /** Streams end and start again every few minutes, which is not a reason to change networks. */
    private fun isConnected(): Boolean {
        if (host.isConnected()) connectedAt = clock()
        return connectedAt?.let { clock() - it < RECONNECT_MS } == true
    }

    private fun step() {
        val config = host.config()
        if (config != tried) {
            tried = config
            forgetFailures()
            forgetTries()
            setupResult = null
        }
        checkSetup(config.mode)
        val now = inputs(config)
        held?.let { if (it.config != config || !CarLinkPolicy.mayKeep(it.origin, now)) release() }
        val current = held
        if (current == null) {
            publish(makeIfAllowed(config, now))
            return
        }
        if (test == WirelessTest.RUNNING && current.link != null && clock() - current.readyAt >= TEST_MS) test = WirelessTest.ASK
        publish(null)
    }

    /** Returns why nothing was started, or null when something was. */
    private fun makeIfAllowed(config: Config, now: LinkInputs): LinkReason? {
        val plan = CarLinkPolicy.decide(now)
        if (plan.kind == LinkKind.NONE) {
            if (test == WirelessTest.RUNNING && plan.reason != LinkReason.CHECKING_WIFI) test = WirelessTest.NONE
            stopService()
            return plan.reason
        }
        if (!setup && declines >= MAX_DECLINES) return LinkReason.NOT_ACCEPTED
        if (!setup && misses >= MAX_MISSES) return LinkReason.NOT_FOUND
        if (givenUp || clock() < blockedUntil) return blockedBy
        val maker = makers[config.mode] ?: return LinkReason.NOT_SUPPORTED
        if (!maker.idle) return LinkReason.CHECKING_WIFI
        if (plan.kind == LinkKind.JOIN_COMMA && !service.running) {
            waitForService()?.let { return it }
            return LinkReason.CHECKING_WIFI
        }
        val whileProjecting = projection == CarProjection.RUNNING
        val origin = LinkOrigin(config.mode, whileProjecting, whileProjecting && plan.kind == LinkKind.GROUP_AUTO_BAND)
        val next = Held(config, origin, maker, fromSetup = setup)
        held = next
        if (whileProjecting) touchedAt = clock()
        // A phone or place without a free 5 GHz channel gets another try on any band
        val fiveGhz = plan.kind == LinkKind.GROUP_5GHZ && failures == 0
        // During setup the user may still have to answer Android's question
        val searchMs = if (setup) SETUP_SEARCH_MS else DRIVE_SEARCH_MS
        maker.start(LinkRequest(config.name, config.password, fiveGhz, searchMs)) { event -> if (held === next) onEvent(next, event) }
        return if (held === next) null else blockedBy
    }

    private fun waitForService(): LinkReason? {
        val asked = serviceAskedAt
        if (asked == null && service.start()) {
            serviceAskedAt = clock()
            return null
        }
        if (asked != null && clock() - asked < SERVICE_START_MS) return null
        serviceAskedAt = null
        failed(LinkReason.OPEN_APP_ONCE, final = false)
        return LinkReason.OPEN_APP_ONCE
    }

    private fun onEvent(from: Held, event: LinkEvent) {
        when (event) {
            is LinkEvent.Ready -> {
                from.link = event.link
                from.readyAt = clock()
                if (from.origin.whileProjecting) touchedAt = clock()
                if (event.link.mode == ConnectivityMode.COMMA_AP_SCOPED) {
                    host.approvedNetwork = from.config.name
                    host.declinedSessions = 0
                    declines = 0
                }
                host.onLink(event.link)
                publish(null)
            }
            is LinkEvent.Failed -> {
                release()
                if (from.config.mode == ConnectivityMode.COMMA_AP_SCOPED) countTry(event.reason)
                failed(event.reason, event.final)
                publish(event.reason)
            }
            LinkEvent.Lost -> {
                if (from.link != null && clock() - from.readyAt >= LASTED_MS) {
                    forgetFailures()
                    forgetTries()
                } else if (from.config.mode == ConnectivityMode.COMMA_AP_SCOPED) {
                    countTry(LinkReason.LOST)
                }
                release()
                failed(LinkReason.LOST, final = false)
                publish(LinkReason.LOST)
            }
        }
    }

    /** What the user sees and answers during setup does not count. */
    private fun countTry(reason: LinkReason) {
        if (setup) return
        when (reason) {
            LinkReason.WIFI_OFF -> Unit // nothing was tried
            LinkReason.NOT_ACCEPTED -> {
                if (declines++ > 0) return
                host.declinedSessions++
                if (host.declinedSessions < DECLINED_SESSIONS) return
                host.declinedSessions = 0
                host.approvedNetwork = "" // from now on only the setup screen may ask
            }
            else -> misses++
        }
    }

    private fun forgetTries() {
        misses = 0
        declines = 0
    }

    private fun failed(reason: LinkReason, final: Boolean) {
        blockedBy = reason
        // Android may ask the user again with every try, so during setup the user decides when to try
        givenUp = final || setup
        blockedUntil = clock() + BACKOFF_MS[failures.coerceAtMost(BACKOFF_MS.lastIndex)]
        failures++
        if (test == WirelessTest.RUNNING) test = WirelessTest.NONE
        if (setup) endSetup(setupText(reason))
    }

    @StringRes
    private fun setupText(reason: LinkReason): Int = when (reason) {
        LinkReason.NOT_FOUND, LinkReason.NOT_ACCEPTED, LinkReason.NOT_JOINED -> R.string.link_setup_not_joined
        LinkReason.LOST -> R.string.link_setup_lost
        else -> reason.label
    }

    private fun forgetFailures() {
        failures = 0
        blockedUntil = 0L
        blockedBy = null
        givenUp = false
        serviceAskedAt = null
    }

    private fun release() {
        val previous = held ?: return
        held = null
        if (previous.origin.whileProjecting) releasedAt = clock()
        previous.maker.stop()
        stopService()
        if (previous.link != null) host.onLink(null)
    }

    private fun stopService() {
        if (service.running || serviceAskedAt != null) service.stop()
        serviceAskedAt = null
    }

    private fun publish(reason: LinkReason?) {
        val current = held
        val running = projection == CarProjection.RUNNING
        val next = LinkStatus(
            link = current?.link,
            starting = current != null && current.link == null,
            occupied = current?.maker?.occupied == true,
            reason = reason,
            test = test,
            testSecondsLeft = if (test == WirelessTest.RUNNING) {
                val done = if (current?.link != null) clock() - current.readyAt else 0L
                ((TEST_MS - done).coerceAtLeast(0L) / 1000L).toInt()
            } else {
                0
            },
            canTestWireless = running && current == null && !host.wirelessTestPassed && (wifi == WifiUse.BUSY || wifi == WifiUse.UNKNOWN) &&
                clock() - projectionSince >= CarLinkPolicy.PROJECTION_STABLE_MS,
            setup = setup,
            setupResult = setupResult,
        )
        if (next == status) return
        status = next
        host.onStatus(next)
    }

    companion object {
        const val UNDO_MS = 120_000L
        const val TEST_MS = 120_000L
        const val LINGER_MS = 15_000L

        /** How long after a link has gone Android Auto's end may still be its fault. */
        const val BLAME_AFTER_MS = 15_000L
        const val WORKED_MS = 5_000L
        const val SETUP_MS = 180_000L

        /** Longer, because the user first types the password on the comma. */
        const val SETUP_PHONE_MS = 600_000L
        const val DRIVE_SEARCH_MS = 45_000L
        const val SETUP_SEARCH_MS = 150_000L

        /** For one Android Auto session, and then a new one or the setup screen has to come first. */
        const val MAX_MISSES = 4
        const val MAX_DECLINES = 2
        private const val DECLINED_SESSIONS = 2

        /** Closing and opening the app within this time does not count as a new session, unless its end was seen. */
        private const val SAME_SESSION_MS = 600_000L
        private const val SERVICE_START_MS = 5_000L
        private const val RECONNECT_MS = 60_000L
        private const val LASTED_MS = 60_000L
        internal val BACKOFF_MS = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L, 300_000L)
    }
}
