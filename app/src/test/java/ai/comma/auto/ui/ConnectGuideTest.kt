package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.discovery.LinkStatus
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.ConnectProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectGuideTest {
    private val answers = AndroidAuto.entries.flatMap { car -> listOf(true, false).map { hotspot -> car to hotspot } }

    @Test
    fun everyCombinationGetsTheRightWay() {
        val withoutHotspot = mapOf(
            AndroidAuto.CABLE to ConnectWay.COMMA_NETWORK,
            AndroidAuto.WIRELESS to ConnectWay.USB_CABLE, // the only way that leaves the Wi-Fi to Android Auto
            AndroidAuto.NONE to ConnectWay.USB_CABLE,
        )
        for ((car, hotspot) in answers) {
            val expected = if (hotspot) ConnectWay.SHARED_WIFI else withoutHotspot.getValue(car)
            assertEquals("$car hotspot=$hotspot", expected, recommend(car, hotspot, sdk = 34).way)
            // Android 12 can't join the comma's network
            val older = if (expected == ConnectWay.COMMA_NETWORK) ConnectWay.PHONE_LINK else expected
            assertEquals("$car hotspot=$hotspot", older, recommend(car, hotspot, sdk = 31).way)
        }
    }

    @Test
    fun whatCannotWorkIsNeverRecommended() {
        for ((car, hotspot) in answers) for (sdk in listOf(29, 32, 33, 36)) {
            assertNull("$car $sdk", recommend(car, hotspot, sdk).way.obstacle(car, sdk))
        }
        assertEquals(R.string.way_port_taken, ConnectWay.USB_CABLE.obstacle(AndroidAuto.CABLE, 34))
        assertEquals(R.string.way_not_wireless, ConnectWay.COMMA_NETWORK.obstacle(AndroidAuto.WIRELESS, 34))
        assertTrue(ConnectWay.entries.all { it.obstacle(null, 34) == null })
    }

    @Test
    fun bluetoothIsOfferedNextToTheBestWayButNeverAsTheBest() {
        for ((car, hotspot) in answers) {
            assertTrue(recommend(car, hotspot, sdk = 34).way != ConnectWay.BLUETOOTH)
            assertNull("$car", ConnectWay.BLUETOOTH.obstacle(car, sdk = 31))
            assertEquals(R.string.way_bt_android, ConnectWay.BLUETOOTH.obstacle(car, sdk = 30))
        }
        val steps = listOf(GuideStep.STREAM, GuideStep.PAIR, GuideStep.BT_ON, GuideStep.CAR_ON, GuideStep.BT_ALLOW, GuideStep.CHECK)
        for (car in AndroidAuto.entries + null) assertEquals(steps, ConnectWay.BLUETOOTH.steps(car))
        val state = GuideState(GuidePage.STEPS, AndroidAuto.CABLE, video = false, hotspot = false, way = ConnectWay.BLUETOOTH, step = 4)
        assertEquals(state, GuideState.load(state.save()))
    }

    @Test
    fun everySetupStartsWithStreamingAndEndsWithACheck() {
        for (way in ConnectWay.entries) for (car in AndroidAuto.entries + null) {
            val steps = way.steps(car)
            assertEquals(GuideStep.STREAM, steps.first())
            assertEquals(GuideStep.CHECK, steps.last())
            assertEquals("a step twice", steps.size, steps.toSet().size)
            val pair = if (way == ConnectWay.COMMA_NETWORK) GuideStep.PAIR_NETWORK else GuideStep.PAIR
            assertTrue(pair in steps && GuideStep.CAR_ON in steps)
        }
        val cable = ConnectWay.USB_CABLE.steps(AndroidAuto.NONE)
        assertTrue("the comma's uploads are blocked before the phone shares anything", cable.indexOf(GuideStep.CABLE_ON) < cable.indexOf(GuideStep.TETHER))
        assertFalse(GuideStep.WIRELESS_TEST in ConnectWay.PHONE_LINK.steps(AndroidAuto.CABLE))
        val wireless = ConnectWay.PHONE_LINK.steps(AndroidAuto.WIRELESS)
        assertTrue("told to stop Android Auto first", GuideStep.PHONE_LINK_WIRELESS in wireless && GuideStep.PHONE_LINK !in wireless)
        assertTrue(wireless.indexOf(GuideStep.PHONE_LINK_WIRELESS) < wireless.indexOf(GuideStep.WIRELESS_TEST))
    }

    @Test
    fun progressIsSavedAndAnythingOddStartsAfresh() {
        val state = GuideState(GuidePage.STEPS, AndroidAuto.WIRELESS, video = false, hotspot = false, way = ConnectWay.PHONE_LINK, step = 4)
        assertEquals(state, GuideState.load(state.save()))
        assertEquals(GuideState(), GuideState.load(GuideState().save()))
        for (odd in listOf("", "x", "STEPS", ",,,,,", "NEW,,,,,")) assertEquals(odd, GuideState(), GuideState.load(odd))
        assertEquals(GuidePage.WAYS, GuideState.load("STEPS,CABLE,true,true,,3").page)
        assertEquals(ConnectWay.SHARED_WIFI.steps(null).lastIndex, GuideState.load("STEPS,,,,SHARED_WIFI,99").step)
    }

    @Test
    fun theWayInUseFollowsTheRealSetting() {
        val wifi = CommaSettings()
        assertEquals(ConnectWay.SHARED_WIFI, ConnectWay.inUse(wifi, null))
        assertEquals(ConnectWay.USB_CABLE, ConnectWay.inUse(wifi, ConnectWay.USB_CABLE))
        assertEquals("turned off to protect Android Auto", ConnectWay.SHARED_WIFI, ConnectWay.inUse(wifi, ConnectWay.PHONE_LINK))
        assertEquals(ConnectWay.COMMA_NETWORK, ConnectWay.inUse(wifi.copy(connectivityMode = ConnectivityMode.COMMA_AP_SCOPED), ConnectWay.USB_CABLE))
    }

    @Test
    fun theLastStepSaysWhatWorksOrWhatToDo() {
        val state = OpenpilotUiState()
        fun check(
            way: ConnectWay = ConnectWay.SHARED_WIFI,
            statsOnly: Boolean = false,
            problem: ConnectProblem? = null,
            link: LinkStatus = LinkStatus(),
            over: ConnectWay? = null,
            car: AndroidAuto? = if (way.mode.isDirectLink) AndroidAuto.CABLE else AndroidAuto.NONE,
            tested: Boolean = false,
            mode: ConnectivityMode = way.mode,
        ) = checkConnection(way, car, mode, state.snapshot(), statsOnly, problem, link, over, tested, sdk = 34)

        assertEquals(GuideCheck(R.string.check_looking), check())
        assertEquals(R.string.check_key, check(problem = ConnectProblem.ACCESS_KEY).text)
        assertEquals(R.string.check_no_answer, check(problem = ConnectProblem.NO_ANSWER).text)
        assertEquals(R.string.check_not_found_wifi, check(problem = ConnectProblem.NOT_FOUND).text)
        assertEquals(R.string.check_not_found_wifi, check(problem = ConnectProblem.NO_NETWORK).text)
        assertEquals(R.string.check_not_found_usb, check(ConnectWay.USB_CABLE, problem = ConnectProblem.NO_NETWORK).text)
        assertEquals(R.string.drive_hot_help, check(problem = ConnectProblem.HOT).text)
        assertEquals(R.string.check_not_found_usb, check(ConnectWay.USB_CABLE, problem = ConnectProblem.NOT_FOUND).text)

        val bluetooth = ConnectWay.BLUETOOTH
        assertEquals(R.string.check_not_found_bt, check(bluetooth, problem = ConnectProblem.NOT_FOUND).text)
        assertEquals(R.string.check_key, check(bluetooth, problem = ConnectProblem.ACCESS_KEY).text)
        assertEquals(R.string.bt_off, check(bluetooth, problem = ConnectProblem.BLUETOOTH_OFF).text)
        assertEquals(R.string.bt_permission, check(bluetooth, problem = ConnectProblem.BLUETOOTH_PERMISSION).text)

        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        for (car in AndroidAuto.entries + null) {
            assertEquals(GuideCheck(R.string.check_works_bt, works = true), check(bluetooth, statsOnly = true, over = bluetooth, car = car))
        }
        assertFalse(check(bluetooth, statsOnly = true, over = ConnectWay.SHARED_WIFI).works)
        val wifi = ConnectWay.SHARED_WIFI
        val cable = ConnectWay.USB_CABLE
        val phone = ConnectWay.PHONE_LINK
        assertEquals(GuideCheck(R.string.check_no_picture), check(over = wifi))
        assertEquals(GuideCheck(R.string.check_works_stats, works = true), check(statsOnly = true, over = wifi))
        state.updateFps(telemetryFps = 20, videoFps = 20)
        assertEquals(GuideCheck(R.string.check_works, works = true), check(over = wifi))
        assertEquals(GuideCheck(R.string.check_works, works = true), check(cable, over = cable))

        // Data that takes another way proves nothing about the chosen one
        for (statsOnly in listOf(true, false)) {
            assertEquals(GuideCheck(R.string.check_not_over_cable), check(cable, statsOnly, over = wifi))
            assertEquals(GuideCheck(R.string.check_not_over_cable), check(cable, statsOnly, over = null))
            assertEquals(GuideCheck(R.string.check_not_over_wifi), check(wifi, statsOnly, over = cable))
            assertEquals(GuideCheck(R.string.check_not_over_wifi), check(wifi, statsOnly, over = null))
        }
        assertEquals(GuideCheck(R.string.check_other_way), check(over = wifi, mode = ConnectivityMode.COMMA_AP_SCOPED))
        assertEquals(GuideCheck(R.string.way_port_taken), check(cable, over = cable, car = AndroidAuto.CABLE))

        // Connected over home Wi-Fi says nothing about a direct link
        val worked = LinkStatus(setupResult = R.string.link_setup_worked)
        assertEquals(GuideCheck(R.string.check_link_not_yet), check(phone, over = wifi))
        assertTrue(check(phone, over = phone).works)
        assertTrue(check(phone, link = worked).works)

        // Next to wireless Android Auto the link never starts without the test
        for (over in listOf(phone, wifi)) {
            assertEquals(GuideCheck(R.string.check_wireless_test), check(phone, link = worked, over = over, car = AndroidAuto.WIRELESS))
            assertEquals(GuideCheck(R.string.check_wireless_test_or_cable), check(phone, link = worked, over = over, car = null))
        }
        assertEquals(GuideCheck(R.string.check_link_ready, works = true), check(phone, link = worked, car = AndroidAuto.WIRELESS, tested = true))
        assertFalse("the test alone does not prove the link", check(phone, car = AndroidAuto.WIRELESS, tested = true).works)
        assertEquals(GuideCheck(R.string.link_setup_timeout), check(ConnectWay.PHONE_LINK, link = LinkStatus(setupResult = R.string.link_setup_timeout)))
        assertTrue(check(ConnectWay.COMMA_NETWORK, link = worked).works)
        assertEquals(GuideCheck(R.string.check_link_ready_cable, works = true), check(ConnectWay.COMMA_NETWORK, link = worked, car = null))
        assertFalse(check(ConnectWay.COMMA_NETWORK, link = worked, car = AndroidAuto.WIRELESS).works)
        assertEquals(
            GuideCheck(R.string.link_setup_no_picture),
            check(ConnectWay.COMMA_NETWORK, link = LinkStatus(setupResult = R.string.link_setup_no_picture)),
        )

        state.setConnectionState(ConnectionPhase.DEMO_SIMULATION, connected = true)
        assertFalse(check().works)
    }
}
