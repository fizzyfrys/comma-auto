package ai.comma.auto.discovery

import ai.comma.auto.model.ConnectivityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LowDataConnectivityTest {
    @Test
    fun connectivityModeCyclesAllOptions() {
        assertEquals(ConnectivityMode.WIFI_DIRECT_AP, ConnectivityMode.AUTO_LAN.next())
        assertEquals(ConnectivityMode.COMMA_AP_SCOPED, ConnectivityMode.WIFI_DIRECT_AP.next())
        assertEquals(ConnectivityMode.AUTO_LAN, ConnectivityMode.COMMA_AP_SCOPED.next())
        assertEquals(ConnectivityMode.AUTO_LAN, ConnectivityMode.BLUETOOTH.next())
    }

    @Test
    fun onADirectLinkOnlyThatLinkIsSearched() {
        assertTrue(CommaDiscoveryManager.isExcludedInterface("p2p0"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("p2p-wlan0-0"))

        val comma = DirectLink(ConnectivityMode.COMMA_AP_SCOPED, "192.168.43.7", "192.168.43.1")
        assertEquals(listOf("192.168.43.1"), CommaDiscoveryManager.linkHosts(comma, "192.168.1.42"))

        val group = DirectLink(ConnectivityMode.WIFI_DIRECT_AP, "192.168.49.1")
        val hosts = CommaDiscoveryManager.linkHosts(group, "192.168.49.77")
        assertEquals("192.168.49.77", hosts.first())
        assertEquals(253, hosts.size)
        assertFalse(hosts.contains("192.168.49.1"))
        assertTrue(hosts.all { it.startsWith("192.168.49.") })
        assertFalse(CommaDiscoveryManager.linkHosts(group, "192.168.1.42").contains("192.168.1.42"))
    }

    @Test
    fun wifiDirectNameNormalization() {
        assertEquals("DIRECT-CA-CommaAuto", WifiDirectGroupController.normalizeSsid(""))
        assertEquals("DIRECT-CA-MyCar", WifiDirectGroupController.normalizeSsid("MyCar"))
        assertEquals("DIRECT-Custom", WifiDirectGroupController.normalizeSsid("DIRECT-Custom"))
        assertEquals(32, WifiDirectGroupController.normalizeSsid("A".repeat(40)).length)
    }
}
