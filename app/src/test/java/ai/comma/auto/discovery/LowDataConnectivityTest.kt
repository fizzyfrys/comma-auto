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
    }

    @Test
    fun p2pInterfaceExcludedByDefaultButAllowedWhenOptIn() {
        assertTrue(CommaDiscoveryManager.isExcludedInterface("p2p0"))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("p2p-wlan0-0"))
        assertFalse(CommaDiscoveryManager.isExcludedInterface("p2p0", allowP2p = true))
        assertFalse(CommaDiscoveryManager.isExcludedInterface("p2p-wlan0-0", allowP2p = true))
        // Cellular and VPN stay excluded even when P2P is opted in
        assertTrue(CommaDiscoveryManager.isExcludedInterface("rmnet0", allowP2p = true))
        assertTrue(CommaDiscoveryManager.isExcludedInterface("tun0", allowP2p = true))
    }

    @Test
    fun wifiDirectSsidAndPassphraseNormalization() {
        assertEquals("DIRECT-CA-CommaAuto", WifiDirectGroupController.normalizeSsid(""))
        assertEquals("DIRECT-CA-MyCar", WifiDirectGroupController.normalizeSsid("MyCar"))
        assertEquals("DIRECT-Custom", WifiDirectGroupController.normalizeSsid("DIRECT-Custom"))
        assertEquals(32, WifiDirectGroupController.normalizeSsid("A".repeat(40)).length)

        assertEquals("commaauto5g", WifiDirectGroupController.normalizePassphrase("short"))
        assertEquals("mysecret123", WifiDirectGroupController.normalizePassphrase("mysecret123"))
    }
}
