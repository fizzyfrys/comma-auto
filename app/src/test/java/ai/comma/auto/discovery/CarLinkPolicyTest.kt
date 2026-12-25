package ai.comma.auto.discovery

import ai.comma.auto.model.ConnectivityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarLinkPolicyTest {
    private val phone = LinkInputs(
        mode = ConnectivityMode.WIFI_DIRECT_AP,
        configured = true,
        projection = CarProjection.RUNNING,
        projectionForMs = 15_000,
        wifi = WifiUse.FREE,
    )
    private val comma = phone.copy(mode = ConnectivityMode.COMMA_AP_SCOPED, approved = true)
    private val parked = phone.copy(projection = CarProjection.NONE, setup = true)

    @Test
    fun table() {
        val table = listOf(
            // The default changes nothing, whatever the car does
            phone.copy(mode = ConnectivityMode.AUTO_LAN) to LinkReason.MODE_OFF,
            phone.copy(mode = ConnectivityMode.AUTO_LAN, setup = true) to LinkReason.MODE_OFF,
            phone.copy(mode = ConnectivityMode.BLUETOOTH, setup = true) to LinkReason.MODE_OFF,

            // Wired
            phone to LinkKind.GROUP_5GHZ,
            comma to LinkKind.JOIN_COMMA,

            // Android Auto not there, unknown, or just started
            phone.copy(projection = CarProjection.NONE) to LinkReason.NO_CAR,
            comma.copy(projection = CarProjection.NONE) to LinkReason.NO_CAR,
            phone.copy(projection = CarProjection.UNKNOWN) to LinkReason.CAR_UNKNOWN,
            parked.copy(projection = CarProjection.UNKNOWN) to LinkReason.CAR_UNKNOWN,
            phone.copy(projectionForMs = 14_999) to LinkReason.CAR_SETTLING,
            phone.copy(projectionForMs = 0, setup = true) to LinkReason.CAR_SETTLING,

            // Wireless, or not known to be wired
            phone.copy(wifi = WifiUse.CHECKING) to LinkReason.CHECKING_WIFI,
            phone.copy(wifi = WifiUse.BUSY) to LinkReason.CAR_MAY_USE_WIFI,
            phone.copy(wifi = WifiUse.UNKNOWN) to LinkReason.CAR_MAY_USE_WIFI,
            phone.copy(wifi = WifiUse.BUSY, setup = true) to LinkReason.CAR_MAY_USE_WIFI,
            phone.copy(wifi = WifiUse.BUSY, wirelessTestRunning = true) to LinkReason.CAR_MAY_USE_WIFI,
            phone.copy(wifi = WifiUse.BUSY, setup = true, wirelessTestRunning = true) to LinkKind.GROUP_AUTO_BAND,
            phone.copy(wifi = WifiUse.BUSY, wirelessTestPassed = true) to LinkKind.GROUP_AUTO_BAND,
            phone.copy(wifi = WifiUse.UNKNOWN, wirelessTestPassed = true) to LinkKind.GROUP_AUTO_BAND,

            // The test is about the phone-made link, so it never opens the way to the comma's private network
            comma.copy(wifi = WifiUse.BUSY, wirelessTestPassed = true, setup = true, wirelessTestRunning = true) to LinkReason.WIFI_BUSY,
            comma.copy(wifi = WifiUse.UNKNOWN, wirelessTestPassed = true) to LinkReason.WIFI_BUSY,
            comma.copy(wifi = WifiUse.CHECKING) to LinkReason.CHECKING_WIFI,

            // Setup without a car
            parked to LinkKind.GROUP_5GHZ,
            parked.copy(wifi = WifiUse.BUSY) to LinkKind.GROUP_AUTO_BAND,
            comma.copy(projection = CarProjection.NONE, setup = true, approved = false) to LinkKind.JOIN_COMMA,
            comma.copy(projection = CarProjection.NONE, setup = true, wifi = WifiUse.BUSY) to LinkReason.WIFI_BUSY,

            // Android's question must not appear during a drive
            comma.copy(approved = false) to LinkReason.NOT_SET_UP,

            // Missing pieces
            phone.copy(configured = false) to LinkReason.NOT_SET_UP,
            phone.copy(permissionGranted = false) to LinkReason.NEEDS_PERMISSION,
            comma.copy(sdk = 32) to LinkReason.ANDROID_TOO_OLD,
            phone.copy(sdk = 29) to LinkKind.GROUP_5GHZ,

            // A working connection is left alone, except during setup
            phone.copy(connected = true) to LinkReason.ALREADY_CONNECTED,
            comma.copy(connected = true) to LinkReason.ALREADY_CONNECTED,
            parked.copy(connected = true) to LinkKind.GROUP_5GHZ,
        )
        for ((inputs, expected) in table) {
            val plan = CarLinkPolicy.decide(inputs)
            if (expected is LinkKind) {
                assertEquals("$inputs", expected, plan.kind)
                assertNull("$inputs", plan.reason)
            } else {
                assertEquals("$inputs", LinkPlan(LinkKind.NONE, expected as LinkReason), plan)
            }
        }
    }

    /** Every combination, so that no later change opens a gap. */
    @Test
    fun neverNextToAPossibleWirelessAndroidAutoWithoutTheTest() {
        val flags = listOf(true, false)
        for (mode in ConnectivityMode.entries) for (projection in CarProjection.entries) for (wifi in WifiUse.entries) {
            for (setup in flags) for (testing in flags) for (passed in flags) for (connected in flags) for (forMs in listOf(0L, 20_000L)) {
                val inputs = LinkInputs(
                    mode, configured = true, projection = projection, projectionForMs = forMs, wifi = wifi, setup = setup,
                    approved = true, wirelessTestRunning = testing, wirelessTestPassed = passed, connected = connected,
                )
                val kind = CarLinkPolicy.decide(inputs).kind
                if (kind == LinkKind.NONE) continue
                assertTrue("$inputs", mode.isDirectLink)
                assertTrue("$inputs", projection == CarProjection.RUNNING && forMs > 0 || projection == CarProjection.NONE && setup)
                if (kind == LinkKind.JOIN_COMMA) assertEquals("$inputs", WifiUse.FREE, wifi)
                if (projection == CarProjection.RUNNING && wifi != WifiUse.FREE) {
                    assertEquals("$inputs", LinkKind.GROUP_AUTO_BAND, kind)
                    assertTrue("$inputs", passed || (setup && testing))
                }
            }
        }
    }

    @Test
    fun linksEndWithWhatAllowedThem() {
        val drive = LinkOrigin(ConnectivityMode.WIFI_DIRECT_AP, whileProjecting = true)
        assertTrue(CarLinkPolicy.mayKeep(drive, phone))
        assertTrue("its own interface looks busy", CarLinkPolicy.mayKeep(drive, phone.copy(wifi = WifiUse.BUSY)))
        assertFalse(CarLinkPolicy.mayKeep(drive, phone.copy(projection = CarProjection.NONE, setup = true)))
        assertFalse(CarLinkPolicy.mayKeep(drive, phone.copy(mode = ConnectivityMode.AUTO_LAN)))
        assertFalse(CarLinkPolicy.mayKeep(drive, phone.copy(permissionGranted = false)))

        val setup = LinkOrigin(ConnectivityMode.WIFI_DIRECT_AP, whileProjecting = false)
        assertTrue(CarLinkPolicy.mayKeep(setup, parked))
        assertFalse("screen closed", CarLinkPolicy.mayKeep(setup, parked.copy(setup = false)))
        assertFalse("Android Auto starts", CarLinkPolicy.mayKeep(setup, parked.copy(projection = CarProjection.RUNNING)))

        val test = drive.copy(besideWireless = true)
        assertTrue(CarLinkPolicy.mayKeep(test, phone.copy(setup = true, wirelessTestRunning = true)))
        assertTrue(CarLinkPolicy.mayKeep(test, phone.copy(wirelessTestPassed = true)))
        assertFalse(CarLinkPolicy.mayKeep(test, phone))
    }

    @Test
    fun wifiCountsAsFreeOnlyAfterTenQuietSeconds() {
        assertEquals(WifiUse.BUSY, WifiWatch.classify(listOf("lo", "wlan0", "rmnet_data0")))
        assertEquals(WifiUse.BUSY, WifiWatch.classify(listOf("lo", "p2p0")))
        assertEquals(WifiUse.BUSY, WifiWatch.classify(listOf("lo", "swlan0")))
        assertEquals(WifiUse.BUSY, WifiWatch.classify(listOf("v4-wlan0")))
        assertEquals(WifiUse.UNKNOWN, WifiWatch.classify(listOf("lo", "mystery0")))
        assertEquals(WifiUse.UNKNOWN, WifiWatch.classify(null))
        assertEquals(WifiUse.UNKNOWN, WifiWatch.classify(emptyList()))

        val quiet = listOf("lo", "rmnet_data0", "v4-rmnet_data0", "dummy0", "tun0")
        val watch = WifiWatch()
        assertEquals(WifiUse.CHECKING, watch.update(quiet, 1_000))
        assertEquals(WifiUse.CHECKING, watch.update(quiet, 10_999))
        assertEquals(WifiUse.FREE, watch.update(quiet, 11_000))
        assertEquals(WifiUse.BUSY, watch.update(quiet + "wlan0", 12_000))
        assertEquals(WifiUse.CHECKING, watch.update(quiet, 13_000))
    }
}
