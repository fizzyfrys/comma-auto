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
    private val answers = AndroidAuto.entries.flatMap { car -> listOf(true, false).flatMap { v -> listOf(true, false).map { h -> Triple(car, v, h) } } }

    @Test
    fun everyCombinationGetsTheRightWay() {
        val withoutHotspot = mapOf(
            (AndroidAuto.CABLE to true) to ConnectWay.COMMA_NETWORK,
            (AndroidAuto.CABLE to false) to ConnectWay.COMMA_NETWORK,
            (AndroidAuto.WIRELESS to true) to ConnectWay.USB_CABLE,
            (AndroidAuto.WIRELESS to false) to ConnectWay.PHONE_LINK,
            (AndroidAuto.NONE to true) to ConnectWay.USB_CABLE,
            (AndroidAuto.NONE to false) to ConnectWay.USB_CABLE,
        )
        for ((car, video, hotspot) in answers) {
            val expected = if (hotspot) ConnectWay.SHARED_WIFI else withoutHotspot.getValue(car to video)
            assertEquals("$car video=$video hotspot=$hotspot", expected, recommend(car, video, hotspot, sdk = 34).way)
            // Android 12 can't join the comma's network
            val older = if (expected == ConnectWay.COMMA_NETWORK) ConnectWay.PHONE_LINK else expected
            assertEquals("$car video=$video hotspot=$hotspot", older, recommend(car, video, hotspot, sdk = 31).way)
        }
    }

    @Test
    fun whatCannotWorkIsNeverRecommended() {
        for ((car, video, hotspot) in answers) for (sdk in listOf(29, 32, 33, 36)) {
            assertNull("$car $sdk", recommend(car, video, hotspot, sdk).way.obstacle(car, sdk))
        }
        assertEquals(R.string.way_port_taken, ConnectWay.USB_CABLE.obstacle(AndroidAuto.CABLE, 34))
        assertEquals(R.string.way_not_wireless, ConnectWay.COMMA_NETWORK.obstacle(AndroidAuto.WIRELESS, 34))
        assertTrue(ConnectWay.entries.all { it.obstacle(null, 34) == null })
    }

    @Test
    fun everySetupStartsWithStreamingAndEndsWithACheck() {
        for (way in ConnectWay.entries) for (car in AndroidAuto.entries + null) {
            val steps = way.steps(car)
            assertEquals(GuideStep.STREAM, steps.first())
            assertEquals(GuideStep.CHECK, steps.last())
            assertEquals("a step twice", steps.size, steps.toSet().size)
            assertTrue(GuideStep.PAIR in steps && GuideStep.CAR_ON in steps)
        }
        val cable = ConnectWay.USB_CABLE.steps(AndroidAuto.NONE)
        assertTrue("the comma's uploads are blocked before the phone shares anything", cable.indexOf(GuideStep.CABLE_ON) < cable.indexOf(GuideStep.TETHER))
        assertFalse(GuideStep.WIRELESS_TEST in ConnectWay.PHONE_LINK.steps(AndroidAuto.CABLE))
        assertTrue(GuideStep.WIRELESS_TEST in ConnectWay.PHONE_LINK.steps(AndroidAuto.WIRELESS))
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
            streams: Boolean = false,
            approved: Boolean = false,
        ) = checkConnection(way, state.snapshot(), statsOnly, problem, link, streams, approved)

        assertEquals(GuideCheck(R.string.check_looking), check())
        assertEquals(R.string.check_key, check(problem = ConnectProblem.ACCESS_KEY).text)
        assertEquals(R.string.check_no_answer, check(problem = ConnectProblem.NO_ANSWER).text)
        assertEquals(R.string.check_not_found_wifi, check(problem = ConnectProblem.NOT_FOUND).text)
        assertEquals(R.string.check_not_found_usb, check(ConnectWay.USB_CABLE, problem = ConnectProblem.NOT_FOUND).text)

        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        assertEquals(GuideCheck(R.string.check_no_picture), check())
        assertEquals(GuideCheck(R.string.check_works_stats, works = true), check(statsOnly = true))
        state.updateFps(telemetryFps = 20, videoFps = 20)
        assertEquals(GuideCheck(R.string.check_works, works = true), check())

        // Connected over home Wi-Fi says nothing about a direct link
        assertFalse(check(ConnectWay.PHONE_LINK).works)
        assertTrue(check(ConnectWay.PHONE_LINK, streams = true).works)
        assertTrue(check(ConnectWay.PHONE_LINK, link = LinkStatus(setupResult = R.string.link_setup_worked)).works)
        assertEquals(GuideCheck(R.string.link_setup_timeout), check(ConnectWay.PHONE_LINK, link = LinkStatus(setupResult = R.string.link_setup_timeout)))
        assertTrue(check(ConnectWay.COMMA_NETWORK, approved = true).works)

        state.setConnectionState(ConnectionPhase.DEMO_SIMULATION, connected = true)
        assertFalse(check().works)
    }
}
