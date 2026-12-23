package ai.comma.auto.discovery

import ai.comma.auto.R
import ai.comma.auto.model.ConnectivityMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectLinkManagerTest {
    private var now = 1_000_000L
    private val wired = listOf("lo", "rmnet_data0")
    private val wireless = wired + "wlan0"
    private var interfaces = wired

    private inner class FakeMaker(private val mode: ConnectivityMode) : LinkMaker {
        val requests = ArrayList<LinkRequest>()
        var onEvent: ((LinkEvent) -> Unit)? = null
        var stops = 0
        override val idle get() = onEvent == null
        override var occupied = false
        override fun start(request: LinkRequest, onEvent: (LinkEvent) -> Unit) {
            check(idle) { "two links at once" }
            requests += request
            this.onEvent = onEvent
        }

        override fun tick() = Unit
        override fun stop() {
            if (onEvent != null) stops++
            onEvent = null
        }

        fun fail(reason: LinkReason) {
            val answer = onEvent!!
            onEvent = null // a real one tidies up first
            answer(LinkEvent.Failed(reason))
        }

        fun ready() = onEvent!!(LinkEvent.Ready(DirectLink(mode, "192.168.49.1")))
    }

    private val group = FakeMaker(ConnectivityMode.WIFI_DIRECT_AP)
    private val comma = FakeMaker(ConnectivityMode.COMMA_AP_SCOPED)

    private val service = object : LinkService {
        var allowed = true
        var starts = 0
        override var running = false
        override fun start(): Boolean {
            starts++
            running = allowed
            return allowed
        }

        override fun stop() {
            running = false
        }
    }

    private inner class FakeHost : DirectLinkManager.Host {
        var config = DirectLinkManager.Config(ConnectivityMode.WIFI_DIRECT_AP, "DIRECT-CA-x", "password1", permissionGranted = true, sdk = 34)
        var connected = false
        var streaming = false
        var moving = false
        var undone = 0
        val links = ArrayList<DirectLink?>()
        override fun config() = config
        override fun isConnected() = connected
        override fun isStreaming() = streaming
        override fun isMoving() = moving
        override var declinedSessions = 0
        override var wirelessTestPassed = false
        override var approvedNetwork = ""
        override fun onStatus(status: LinkStatus) = Unit
        override fun onLink(link: DirectLink?) {
            links += link
        }

        override fun onUndo() {
            undone++
            config = config.copy(mode = ConnectivityMode.AUTO_LAN)
        }
    }

    private val host = FakeHost()
    private val manager = DirectLinkManager(
        host,
        mapOf(ConnectivityMode.WIFI_DIRECT_AP to group, ConnectivityMode.COMMA_AP_SCOPED to comma),
        service,
    ) { now }

    private fun wait(seconds: Int) = repeat(seconds) {
        now += 1_000
        manager.tick(interfaces)
    }

    private fun drive() {
        manager.start()
        manager.onProjection(true)
        wait(17) // one more than needed, because joining first waits for the service
    }

    @Test
    fun wiredDriveMakesOneLinkAndRemovesItAtTheEnd() {
        manager.start()
        manager.onProjection(false)
        wait(60)
        assertTrue("nothing happens at home", group.requests.isEmpty())
        assertEquals(LinkReason.NO_CAR, manager.status.reason)

        manager.onProjection(true)
        wait(14)
        assertTrue(group.requests.isEmpty())
        wait(2)
        assertTrue(group.requests.single().fiveGhz)
        assertNull("not usable before it has an address", manager.status.link)
        assertTrue(host.links.isEmpty())
        group.ready()
        assertEquals("192.168.49.1", host.links.single()?.phoneAddress)

        interfaces = wired + "p2p-wlan0-0"
        wait(300)
        assertEquals(1, group.requests.size)
        manager.onProjection(false)
        assertEquals(1, group.stops)
        assertNull(host.links.last())
        assertEquals("a long drive is not blamed on the link", 0, host.undone)
    }

    @Test
    fun wirelessOrUnknownStaysUntouched() {
        for (seen in listOf(wireless, wired + "p2p0", wired + "mystery0", emptyList())) {
            interfaces = seen
            manager.onProjection(false)
            drive()
            wait(60)
            assertTrue("$seen", group.requests.isEmpty())
            assertEquals(LinkReason.CAR_MAY_USE_WIFI, manager.status.reason)
            assertTrue(manager.status.canTestWireless)
        }
    }

    @Test
    fun aDropSoonAfterStartingUndoesTheLink() {
        drive()
        group.ready()
        wait(100)
        manager.onProjection(false)
        assertEquals(1, host.undone)
        assertEquals(1, group.stops)
        manager.onProjection(true)
        wait(60)
        assertEquals("it stays off", 1, group.requests.size)
    }

    @Test
    fun aDropWhileTheLinkIsStillStartingCountsToo() {
        drive()
        assertTrue(manager.status.starting)
        manager.onProjection(false)
        assertEquals(1, host.undone)
    }

    @Test
    fun theDropIsNoticedEvenIfTheAppIsClosedFirst() {
        drive()
        group.ready()
        manager.stop()
        assertEquals(1, group.stops)
        assertFalse("keeps watching", manager.idle)
        now += 5_000
        manager.onProjection(false)
        assertEquals(1, host.undone)
        wait(15)
        assertTrue(manager.idle)
    }

    @Test
    fun turningTheLinkOffIsNotADrop() {
        drive()
        group.ready()
        host.config = host.config.copy(mode = ConnectivityMode.AUTO_LAN)
        wait(1)
        assertEquals(1, group.stops)
        manager.onProjection(false)
        assertEquals(0, host.undone)
    }

    @Test
    fun failedTriesWaitLongerAndLeaveTheBandOpen() {
        drive()
        val times = ArrayList<Long>()
        repeat(5) {
            group.onEvent!!(LinkEvent.Failed(LinkReason.GROUP_FAILED)).also { group.onEvent = null }
            val failedAt = now
            assertEquals(LinkReason.GROUP_FAILED, manager.status.reason)
            while (group.idle) wait(1)
            times += (now - failedAt) / 1000
        }
        assertEquals(listOf(15L, 30L, 60L, 120L, 300L), times)
        assertEquals(listOf(true, false, false, false, false, false), group.requests.map { it.fiveGhz })
    }

    @Test
    fun aFinalFailureIsNotRepeatedUntilSomethingChanges() {
        drive()
        group.onEvent!!(LinkEvent.Failed(LinkReason.NOT_SUPPORTED, final = true))
        wait(1_000)
        assertEquals(1, group.requests.size)
        host.config = host.config.copy(name = "DIRECT-CA-y")
        wait(1)
        assertEquals(2, group.requests.size)
    }

    @Test
    fun setupNeedsTheScreenAndEndsWhenAndroidAutoStarts() {
        manager.start()
        manager.onProjection(false)
        manager.setSetup(true)
        wait(11)
        group.ready()
        manager.onProjection(true)
        assertEquals("Android Auto may need the Wi-Fi now", 1, group.stops)
        assertEquals(0, host.undone)
        manager.onProjection(false)
        assertEquals("that link was not made during projection", 0, host.undone)
        wait(11)
        assertEquals(2, group.requests.size)
        manager.setSetup(false)
        assertEquals(2, group.stops)
    }

    @Test
    fun wirelessIsUsedOnlyAfterTwoMinutesAndAYes() {
        interfaces = wireless
        drive()
        manager.startWirelessTest()
        assertTrue("only from the setup screen", group.requests.isEmpty())
        manager.setSetup(true)
        assertTrue(group.requests.isEmpty())
        manager.startWirelessTest()
        assertFalse(group.requests.single().fiveGhz)
        group.ready()
        wait(119)
        assertEquals(WirelessTest.RUNNING, manager.status.test)
        wait(1)
        assertEquals(WirelessTest.ASK, manager.status.test)
        assertFalse(host.wirelessTestPassed)

        manager.finishWirelessTest(smooth = false)
        assertFalse(host.wirelessTestPassed)
        assertEquals(1, group.stops)

        manager.startWirelessTest()
        group.ready()
        wait(120)
        manager.finishWirelessTest(smooth = true)
        assertTrue(host.wirelessTestPassed)
        assertEquals("the link goes on", 1, group.stops)
        manager.setSetup(false)
        assertEquals(1, group.stops)

        host.wirelessTestPassed = false
        wait(1)
        assertEquals("the user changed their mind", 2, group.stops)
    }

    @Test
    fun droppingDuringTheWirelessTestUndoesEverything() {
        interfaces = wireless
        drive()
        manager.setSetup(true)
        manager.startWirelessTest()
        group.ready()
        wait(30)
        manager.onProjection(false)
        assertEquals(1, host.undone)
        assertFalse(host.wirelessTestPassed)
        assertEquals(WirelessTest.NONE, manager.status.test)
    }

    @Test
    fun leavingDuringTheWirelessTestEndsIt() {
        interfaces = wireless
        drive()
        manager.setSetup(true)
        manager.startWirelessTest()
        group.ready()
        wait(30)
        manager.setSetup(false)
        assertEquals(1, group.stops)
        assertFalse(host.wirelessTestPassed)
    }

    @Test
    fun thePrivateNetworkNeedsAnEarlierSetupAndTheService() {
        host.config = host.config.copy(mode = ConnectivityMode.COMMA_AP_SCOPED, name = "CommaAuto-AB23")
        drive()
        wait(60)
        assertTrue(comma.requests.isEmpty())
        assertEquals(LinkReason.NOT_SET_UP, manager.status.reason)

        host.approvedNetwork = "CommaAuto-AB23"
        service.allowed = false
        wait(1)
        assertEquals(LinkReason.OPEN_APP_ONCE, manager.status.reason)
        wait(10)
        assertEquals("not asked again and again", 1, service.starts)

        service.allowed = true
        manager.start() // the user opened the app
        wait(2)
        assertEquals("CommaAuto-AB23", comma.requests.single().name)
        comma.ready()
        manager.stop()
        assertFalse(service.running)
        assertEquals(1, comma.stops)
    }

    private fun useComma(approved: Boolean = true) {
        host.config = host.config.copy(mode = ConnectivityMode.COMMA_AP_SCOPED, name = "CommaAuto-AB23")
        if (approved) host.approvedNetwork = "CommaAuto-AB23"
    }

    private fun park(maker: FakeMaker) {
        manager.start()
        manager.onProjection(false)
        manager.setSetup(true)
        wait(12)
        assertTrue(maker.requests.isNotEmpty())
    }

    @Test
    fun setupEndsAFewSecondsAfterStreamingWorks() {
        useComma(approved = false)
        park(comma)
        comma.ready()
        wait(60)
        host.streaming = true
        wait(2)
        host.streaming = false
        wait(1)
        host.streaming = true
        wait(5)
        assertTrue("a short moment is not enough", manager.status.setup)
        wait(1)
        assertFalse(manager.status.setup)
        assertNull(manager.status.link)
        assertEquals(1, comma.stops)
        assertEquals("CommaAuto-AB23", host.approvedNetwork)
        assertEquals(R.string.link_setup_worked, manager.status.setupResult)
        manager.setSetup(false) // the screen goes dark
        assertEquals("the message stays", R.string.link_setup_worked, manager.status.setupResult)
        manager.setSetup(true)
        assertNull(manager.status.setupResult)
    }

    @Test
    fun setupEndsAsSoonAsTheCarMoves() {
        for (joined in listOf(false, true)) {
            useComma(approved = false)
            host.moving = false
            park(comma)
            if (joined) comma.ready()
            host.moving = true
            wait(1)
            assertTrue(comma.idle)
            assertFalse(manager.status.setup)
            assertEquals(R.string.link_setup_moving, manager.status.setupResult)
        }
        manager.setSetup(true)
        assertFalse("and does not start", manager.status.setup)
    }

    @Test
    fun setupEndsWithoutAPictureTooAndLaterForThePhoneMadeLink() {
        useComma(approved = false)
        park(comma)
        comma.ready()
        wait(179)
        assertTrue(manager.status.setup)
        wait(1)
        assertTrue(comma.idle)
        assertEquals(R.string.link_setup_no_picture, manager.status.setupResult)

        host.config = host.config.copy(mode = ConnectivityMode.WIFI_DIRECT_AP)
        park(group)
        group.ready()
        wait(599)
        assertTrue("typing a password takes a while", manager.status.setup)
        wait(1)
        assertTrue(group.idle)
        assertEquals(R.string.link_setup_no_picture, manager.status.setupResult)
    }

    @Test
    fun setupThatCannotEvenStartEndsToo() {
        useComma(approved = false)
        interfaces = wireless
        manager.start()
        manager.onProjection(false)
        manager.setSetup(true)
        wait(179)
        assertTrue(manager.status.setup)
        wait(1)
        assertFalse(manager.status.setup)
        assertEquals(R.string.link_setup_timeout, manager.status.setupResult)
        interfaces = wired
        wait(60)
        assertTrue("Android's question cannot come up later", comma.requests.isEmpty())
    }

    @Test
    fun aFailedSetupSearchEndsTheSetup() {
        useComma(approved = false)
        park(comma)
        assertEquals(DirectLinkManager.SETUP_SEARCH_MS, comma.requests.single().searchMs)
        comma.fail(LinkReason.NOT_FOUND)
        assertFalse(manager.status.setup)
        wait(600)
        assertEquals(1, comma.requests.size)
        assertEquals(R.string.link_setup_not_joined, manager.status.setupResult)
    }

    @Test
    fun aSetupSearchNextToAndroidAutoEndsWithTheScreen() {
        useComma(approved = false)
        drive()
        manager.setSetup(true)
        wait(1)
        assertEquals(1, comma.requests.size)
        manager.setSetup(false)
        assertTrue("Android's question goes away", comma.idle)
        wait(600)
        assertEquals(1, comma.requests.size)
    }

    @Test
    fun aSetupThatWorkedKeepsTheLinkOfTheDrive() {
        useComma()
        drive()
        comma.ready()
        manager.setSetup(true)
        host.streaming = true
        wait(10)
        assertFalse(manager.status.setup)
        assertEquals(0, comma.stops)
    }

    @Test
    fun aSearchThatFindsNothingIsRepeatedAFewTimesPerSession() {
        useComma()
        drive()
        val times = ArrayList<Long>()
        repeat(3) {
            assertEquals(DirectLinkManager.DRIVE_SEARCH_MS, comma.requests.last().searchMs)
            comma.fail(LinkReason.NOT_FOUND)
            val failedAt = now
            while (comma.idle) wait(1)
            times += (now - failedAt) / 1000
        }
        assertEquals(listOf(16L, 31L, 61L), times)
        comma.fail(LinkReason.NOT_FOUND)
        wait(3_000)
        assertEquals(4, comma.requests.size)
        assertEquals(LinkReason.NOT_FOUND, manager.status.reason)
        assertFalse(service.running)

        manager.stop() // closing and opening the app is not a new session
        wait(20)
        manager.forgetCar()
        drive()
        assertEquals(4, comma.requests.size)

        manager.onProjection(false)
        manager.stop()
        wait(20)
        manager.forgetCar()
        drive()
        assertEquals("the next one is", 5, comma.requests.size)
        assertEquals("CommaAuto-AB23", host.approvedNetwork)
        assertEquals(0, host.undone)
    }

    @Test
    fun aDeclinedQuestionComesBackOnceAndThenSetupIsNeeded() {
        useComma()
        drive()
        comma.fail(LinkReason.NOT_ACCEPTED)
        wait(16)
        assertEquals(2, comma.requests.size)
        comma.fail(LinkReason.NOT_ACCEPTED)
        wait(3_000)
        assertEquals("not again in this session", 2, comma.requests.size)
        assertEquals(LinkReason.NOT_ACCEPTED, manager.status.reason)
        assertEquals("CommaAuto-AB23", host.approvedNetwork)

        manager.onProjection(false)
        drive()
        comma.fail(LinkReason.NOT_ACCEPTED)
        assertEquals("", host.approvedNetwork)
        wait(3_000)
        assertEquals(LinkReason.NOT_SET_UP, manager.status.reason)
        manager.onProjection(false)
        drive()
        wait(600)
        assertEquals(3, comma.requests.size)
    }

    @Test
    fun joiningInBetweenForgetsADeclinedQuestion() {
        useComma()
        drive()
        comma.fail(LinkReason.NOT_ACCEPTED)
        wait(16)
        comma.ready()
        assertEquals(0, host.declinedSessions)
        wait(200)
        manager.onProjection(false)
        drive()
        comma.fail(LinkReason.NOT_ACCEPTED)
        assertEquals("CommaAuto-AB23", host.approvedNetwork)
    }

    @Test
    fun anUnplugLongAfterAFailedTryIsNotBlamedOnTheLink() {
        useComma()
        drive()
        comma.fail(LinkReason.NOT_FOUND)
        wait(14)
        manager.onProjection(false)
        assertEquals("just after it, it may be", 1, host.undone)

        useComma()
        drive()
        repeat(3) {
            comma.fail(LinkReason.NOT_FOUND)
            while (comma.idle) wait(1)
        }
        comma.fail(LinkReason.NOT_FOUND)
        wait(15)
        manager.onProjection(false)
        assertEquals(1, host.undone)
        assertEquals(ConnectivityMode.COMMA_AP_SCOPED, host.config.mode)
    }

    @Test
    fun theWirelessTestIsNotCutShortByAWorkingStream() {
        interfaces = wireless
        host.streaming = true
        drive()
        manager.setSetup(true)
        manager.startWirelessTest()
        group.ready()
        wait(120)
        assertEquals(WirelessTest.ASK, manager.status.test)
        manager.finishWirelessTest(smooth = true)
        wait(1)
        assertFalse(manager.status.setup)
        assertEquals("the link goes on", 0, group.stops)
    }

    @Test
    fun aWorkingSharedNetworkIsLeftAlone() {
        host.connected = true
        drive()
        wait(60)
        assertTrue(group.requests.isEmpty())
        assertEquals(LinkReason.ALREADY_CONNECTED, manager.status.reason)
        host.connected = false
        wait(50)
        assertTrue("a short gap is normal", group.requests.isEmpty())
        wait(10)
        assertEquals(1, group.requests.size)
    }

    @Test
    fun passwordsAreNotPrinted() {
        assertFalse(host.config.toString().contains("password1"))
        assertFalse(LinkRequest("name", "password1").toString().contains("password1"))
    }
}
