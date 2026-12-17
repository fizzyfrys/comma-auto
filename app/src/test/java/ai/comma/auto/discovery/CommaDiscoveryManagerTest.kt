package ai.comma.auto.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
        assertEquals(1, CommaDiscoveryManager.interfacePriority("wlan0"))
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
}
