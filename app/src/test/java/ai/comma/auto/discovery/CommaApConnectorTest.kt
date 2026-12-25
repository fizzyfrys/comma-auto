package ai.comma.auto.discovery

import ai.comma.auto.model.ConnectivityMode
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.wifi.WifiManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommaApConnectorTest {
    private var now = 0L
    private val context = RuntimeEnvironment.getApplication() as Context
    private val callbacks: Set<ConnectivityManager.NetworkCallback>
        get() = shadowOf(context.getSystemService(ConnectivityManager::class.java)).networkCallbacks
    private val connector = connector(sdk = 34)
    private val events = ArrayList<LinkEvent>()
    private val network: Network = ShadowNetwork.newInstance(7)

    private fun connector(sdk: Int) = CommaApConnector(context, sdk) { now }

    private fun start(password: String = "password1", on: CommaApConnector = connector) =
        on.start(LinkRequest("CommaAuto-AB23", password, searchMs = 45_000)) { events += it }

    private fun lastReason() = (events.last() as LinkEvent.Failed).reason

    private fun properties(vararg addresses: String) = LinkProperties().apply {
        for (address in addresses) {
            val link = ReflectionHelpers.callConstructor(LinkAddress::class.java, ClassParameter.from(String::class.java, address))
            ReflectionHelpers.callInstanceMethod<Boolean>(this, "addLinkAddress", ClassParameter.from(LinkAddress::class.java, link))
        }
    }

    @Test
    fun readyOnceThereIsAnIpv4Address() {
        start()
        val callback = callbacks.single()
        callback.onAvailable(network)
        callback.onLinkPropertiesChanged(network, properties("fe80::1/64"))
        assertTrue(events.isEmpty())
        callback.onLinkPropertiesChanged(network, properties("fe80::1/64", "192.168.43.20/24"))
        callback.onLinkPropertiesChanged(network, properties("192.168.43.20/24"))
        val link = (events.single() as LinkEvent.Ready).link
        assertEquals(DirectLink(ConnectivityMode.COMMA_AP_SCOPED, "192.168.43.20", "192.168.43.1", network), link)

        connector.stop()
        assertTrue(callbacks.isEmpty())
        callback.onLost(network)
        assertEquals("late answers are ignored", 1, events.size)
    }

    @Test
    fun oneCallbackAtATimeAndNoneAfterAFailure() {
        start()
        val first = callbacks.single()
        start()
        val second = callbacks.single()
        first.onUnavailable()
        assertTrue(events.isEmpty())
        second.onUnavailable()
        assertEquals(LinkEvent.Failed(LinkReason.NOT_ACCEPTED), events.single())
        assertTrue(callbacks.isEmpty())
        assertTrue(connector.idle)
        connector.stop()
    }

    @Test
    fun givesUpWithoutAnAddress() {
        start()
        now = 40_000
        connector.tick()
        callbacks.single().onAvailable(network)
        now += 29_000
        connector.tick()
        assertTrue("the time limit for searching no longer counts", events.isEmpty())
        now += 1_000
        connector.tick()
        assertEquals(LinkEvent.Failed(LinkReason.NOT_JOINED), events.single())
    }

    @Test
    fun aSearchThatFindsNothingEndsByItself() {
        start()
        now = 44_000
        connector.tick()
        assertTrue(events.isEmpty())
        now = 45_000
        connector.tick()
        assertEquals(LinkEvent.Failed(LinkReason.NOT_FOUND), events.single())
        assertTrue("Android stops scanning", callbacks.isEmpty())
        assertTrue(connector.idle)
    }

    @Test
    fun newerAndroidEndsASearchItselfUnlessItIsAsking() {
        val newer = connector(sdk = 35)
        start(on = newer)
        now += 25_000
        callbacks.single().onUnavailable()
        assertEquals("three scans found nothing", LinkReason.NOT_FOUND, lastReason())
        start(on = newer)
        now += 5_000
        callbacks.single().onUnavailable()
        assertEquals("too early for that, so it was declined", LinkReason.NOT_ACCEPTED, lastReason())
        start(on = newer)
        now += 45_000
        newer.tick()
        assertEquals("still open, so it waits for an answer", LinkReason.NOT_ACCEPTED, lastReason())
    }

    @Test
    fun aDarkScreenIsNotTakenForADeclinedQuestion() {
        val power = org.robolectric.Shadows.shadowOf(context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager)
        val newer = connector(35)
        start(on = newer)
        now += 5_000
        power.setIsInteractive(false)
        newer.tick()
        power.setIsInteractive(true)
        now += 600_000
        newer.tick()
        assertEquals(LinkReason.NOT_FOUND, lastReason())
    }

    @Test
    fun wifiThatIsOffIsNotTakenForADeclinedQuestion() {
        @Suppress("DEPRECATION")
        context.getSystemService(WifiManager::class.java).isWifiEnabled = false
        start()
        assertEquals(LinkEvent.Failed(LinkReason.WIFI_OFF), events.single())
        assertTrue(callbacks.isEmpty())
    }

    @Test
    fun aPasswordAndroidRejectsIsFinal() {
        start("pässwörd1")
        assertEquals(LinkEvent.Failed(LinkReason.NOT_SET_UP, final = true), events.single())
        assertTrue(callbacks.isEmpty())
    }
}
