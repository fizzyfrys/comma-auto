package ai.comma.auto.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDirectGroupControllerTest {
    private var now = 0L

    private class FakeP2p : P2pDriver {
        var supported = true
        var group: P2pDriver.Group? = null
        var address: String? = null
        val log = ArrayList<String>()
        var accept: ((LinkEvent.Failed?) -> Unit)? = null

        override fun open() = supported
        override fun create(request: LinkRequest, done: (LinkEvent.Failed?) -> Unit) {
            log += if (request.fiveGhz) "create 5" else "create"
            accept = done
        }

        override fun group(found: (P2pDriver.Group?) -> Unit) = found(group)
        override fun remove(done: () -> Unit) {
            log += "remove"
            group = null
            done()
        }

        override fun ipv4Of(interfaceName: String) = address
        override fun close() {
            log += "close"
        }
    }

    private val p2p = FakeP2p()
    private val controller = WifiDirectGroupController(p2p) { now }
    private val events = ArrayList<LinkEvent>()
    private val request = LinkRequest("DIRECT-CA-car", "password1", fiveGhz = true)
    private val ours = P2pDriver.Group("DIRECT-CA-car", isOwner = true, interfaceName = "p2p-wlan0-0")

    private fun start() = controller.start(request) { events += it }
    private fun wait(seconds: Int) = repeat(seconds) {
        now += 1_000
        controller.tick()
    }

    @Test
    fun readyOnlyWhenTheGroupExistsAndHasAnAddress() {
        start()
        p2p.accept!!(null)
        wait(3)
        assertTrue("accepted is not the same as made", events.isEmpty())
        p2p.group = ours
        wait(1)
        assertTrue(events.isEmpty())
        p2p.address = "192.168.49.1"
        wait(1)
        assertEquals("192.168.49.1", (events.single() as LinkEvent.Ready).link.phoneAddress)
        assertNull((events.single() as LinkEvent.Ready).link.network)

        p2p.group = ours.copy(hasClients = true)
        wait(5)
        assertTrue(controller.occupied)
        p2p.group = null
        wait(5)
        assertEquals(LinkEvent.Lost, events.last())
    }

    @Test
    fun removesItsOwnLeftoverButNobodyElsesGroup() {
        p2p.group = ours
        start()
        assertEquals(listOf("remove", "create 5"), p2p.log)

        for (other in listOf(ours.copy(name = "DIRECT-zz-car"), ours.copy(isOwner = false))) {
            controller.stop()
            wait(10)
            p2p.log.clear()
            p2p.group = other
            start()
            assertEquals(LinkEvent.Failed(LinkReason.OTHER_GROUP), events.last())
            wait(10)
            assertEquals(listOf("close"), p2p.log)
            assertEquals(other, p2p.group)
        }
    }

    @Test
    fun aGroupThatAppearsAfterStoppingIsRemoved() {
        start()
        controller.stop()
        p2p.accept!!(null)
        p2p.group = ours
        assertFalse(controller.idle)
        wait(1)
        assertNull(p2p.group)
        wait(10)
        assertTrue(controller.idle)
        assertEquals("close", p2p.log.last())
        assertTrue(events.isEmpty())
    }

    @Test
    fun givesUpWhenNothingAppears() {
        start()
        p2p.accept!!(null)
        wait(15)
        assertEquals(listOf<LinkEvent>(LinkEvent.Failed(LinkReason.GROUP_FAILED)), events)
        wait(30)
        assertEquals(1, events.size)
        p2p.supported = false
        start()
        assertEquals(LinkEvent.Failed(LinkReason.NOT_SUPPORTED, final = true), events.last())
    }
}
