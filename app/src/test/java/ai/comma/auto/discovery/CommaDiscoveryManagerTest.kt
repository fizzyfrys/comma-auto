package ai.comma.auto.discovery

import ai.comma.auto.webrtc.WebrtcdApiClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommaDiscoveryManagerTest {

    @Test
    fun excludesLoopbackCellularVpnAndWirelessAaP2pInterfaces() {
        assertTrue(CommaDiscoveryManager.isExcludedInterface("lo"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("rmnet_data0"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("v4-rmnet_data2"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("tun0"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("wg0"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("p2p-wlan0-0"))

        assertFalse(CommaDiscoveryManager.isExcludedInterface("swlan0"))
        assertFalse(CommaDiscoveryManager.isExcludedInterface("ap0"))
        assertFalse(CommaDiscoveryManager.isExcludedInterface("wlan0"))
        assertFalse(CommaDiscoveryManager.isExcludedInterface("eth0"))
        assertFalse(CommaDiscoveryManager.isExcludedInterface("rndis0"))
    }

    @Test
    fun prioritizesHotspotAndTetherAheadOfStandardWifi() {
        val ifaces = listOf(
            "p2p-wlan0-0" to "192.168.49.1",
            "rmnet_data0" to "100.64.0.1",
            "wlan0" to "192.168.1.50",
            "swlan0" to "192.168.43.1",
        )
        assertEquals("192.168.43.1", CommaDiscoveryManager.selectBestLanIpv4(ifaces))
        assertEquals(0, CommaDiscoveryManager.interfacePriority("swlan0"))
        assertEquals(0, CommaDiscoveryManager.interfacePriority("rndis0"))

        val both = listOf("wlan0" to "192.168.1.20", "rndis0" to "192.168.204.1")
        assertTrue(CommaDiscoveryManager.isOnUsbCable("192.168.204.50", both))
        assertFalse("over Wi-Fi", CommaDiscoveryManager.isOnUsbCable("192.168.1.5", both))
        assertFalse("elsewhere", CommaDiscoveryManager.isOnUsbCable("100.64.0.2", both))
        assertFalse("can't tell", CommaDiscoveryManager.isOnUsbCable("192.168.1.5", both + ("usb0" to "192.168.1.1")))
        for (odd in listOf("", "fd00::5", "comma")) assertFalse(CommaDiscoveryManager.isOnUsbCable(odd, both))
        assertEquals(1, CommaDiscoveryManager.interfacePriority("wlan0"))
    }

    @Test
    fun knowsThePhonesOwnHotspotAndIsSilentWhenUnsure() {
        val comma = "192.168.43.50"
        fun on(vararg names: String, joined: Set<String> = emptySet()) =
            CommaDiscoveryManager.isOnHotspot(comma, names.map { it to "192.168.43.1" }, joined)
        for (name in listOf("swlan0", "ap0", "wlan1", "ap_br_swlan0")) assertTrue(name, on(name))
        for (name in listOf("wlan0", "rndis0", "usb0", "ncm0", "p2p-wlan0-0", "tun0", "rmnet_data0")) assertFalse(name, on(name))
        assertFalse(on())
        assertFalse("can't tell", on("swlan0", "wlan0"))
        assertFalse("a guest on another Wi-Fi", on("wlan1", joined = setOf("wlan1")))
        assertFalse("elsewhere", CommaDiscoveryManager.isOnHotspot("192.168.1.5", listOf("swlan0" to "192.168.43.1")))
    }

    @Test
    fun summarizesWiredVsWirelessAaNetworkTopologiesAccurately() {
        val staAp = CommaDiscoveryManager.detectNetworkTopologySummary(
            listOf("p2p-wlan0-0" to "192.168.49.1", "swlan0" to "192.168.43.1"),
        )
        assertTrue(staAp.contains("Wireless AA + Phone Hotspot"))

        val p2pOnly = CommaDiscoveryManager.detectNetworkTopologySummary(
            listOf("p2p-wlan0-0" to "192.168.49.1", "rmnet_data0" to "10.1.2.3"),
        )
        assertTrue(p2pOnly.contains("Wireless AA P2P only"))

        val wiredLan = CommaDiscoveryManager.detectNetworkTopologySummary(
            listOf("wlan0" to "192.168.5.10"),
        )
        assertTrue(wiredLan.contains("Wi-Fi / LAN"))

        val vpnOnly = CommaDiscoveryManager.detectNetworkTopologySummary(
            listOf("tun0" to "100.90.1.4"),
        )
        assertTrue(vpnOnly.contains("VPN / Tailscale"))
    }

    @Test
    fun subnetPrefix24ValidatesIpv4Octets() {
        assertEquals("192.168.43", CommaDiscoveryManager.subnetPrefix24("192.168.43.12"))
        assertNull(CommaDiscoveryManager.subnetPrefix24("300.1.2.3"))
        assertNull(CommaDiscoveryManager.subnetPrefix24("192.168.256.1"))
        assertNull(CommaDiscoveryManager.subnetPrefix24("192.168.1"))
    }

    @Test
    fun theAddressSweepCanBeLeftOut() = runBlocking {
        val steps = mutableListOf<String>()
        CommaDiscoveryManager(RuntimeEnvironment.getApplication()).discover(port = 1, sweep = false) { steps += it }
        assertTrue(steps.toString(), steps.any { it.startsWith("Listening for mDNS") } && steps.none { it.startsWith("Scanning") })
    }

    @Test
    fun probeBatchReturnsEarlyWhenFastHostResponds() = runBlocking {
        val fastServer = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port = fastServer.localPort
        val slowServer = ServerSocket(port, 5, InetAddress.getByName("127.0.0.2"))

        val fastThread = thread(isDaemon = true) {
            runCatching {
                fastServer.accept().use { sock ->
                    val buf = ByteArray(1024)
                    sock.getInputStream().read(buf)
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray()
                    sock.getOutputStream().write(resp)
                    sock.getOutputStream().flush()
                }
            }
        }
        val slowThread = thread(isDaemon = true) {
            runCatching {
                slowServer.accept().use {
                    Thread.sleep(3_000L)
                }
            }
        }
        try {
            val manager = CommaDiscoveryManager(RuntimeEnvironment.getApplication(), WebrtcdApiClient())
            val startNs = System.nanoTime()
            val winner = manager.probeBatch(
                hosts = listOf("127.0.0.2", "127.0.0.1"),
                port = port,
                timeoutMs = 2_000,
                maxConcurrency = 2,
            )
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            assertEquals("127.0.0.1", winner)
            assertTrue("Expected probeBatch to fail fast (<1500ms), took ${elapsedMs}ms", elapsedMs < 1_500L)
        } finally {
            runCatching { fastServer.close() }
            runCatching { slowServer.close() }
            fastThread.join(500)
            slowThread.interrupt()
            slowThread.join(500)
        }
    }
}
