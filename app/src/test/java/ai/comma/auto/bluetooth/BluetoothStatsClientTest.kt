package ai.comma.auto.bluetooth

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.protocol.CerealJsonAdapter
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.ConnectProblem
import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FakeGatt::class])
class BluetoothStatsClientTest {
    private val app = RuntimeEnvironment.getApplication()
    private val received = mutableListOf<String>()

    private fun TestScope.client() = BluetoothStatsClient(app) { currentTime }
    private fun TestScope.start(client: BluetoothStatsClient, key: String = KEY) =
        async { client.run(key, onFound = {}, onMessage = { received += it }) }.also { runCurrent() }

    @Test
    fun statsArriveAndNothingButTheHandshakeIsWritten() = runTest {
        val comma = FakeBluetoothComma()
        val run = start(client(), "abcd-efgh-jkmn-pqrs")
        val scan = comma.scans.single()
        assertEquals(BluetoothStatsClient.SERVICE, scan.scanFilters().single().serviceUuid!!.uuid)
        assertEquals(ScanSettings.SCAN_MODE_BALANCED, scan.scanSettings()!!.scanMode)
        comma.appear()
        runCurrent()
        assertTrue("no scan next to a connection", comma.scans.isEmpty())
        comma.connect()
        runCurrent()
        comma.send(comma.frames.data("second", sentAt = 0))
        runCurrent()
        assertEquals(listOf(comma.first, "second"), received)
        assertEquals(listOf("mtu 517", "subscribe", "write 1", "write 3"), comma.steps)

        advanceTimeBy(5_000)
        comma.send(comma.frames.data("late", sentAt = 3_000))
        comma.send(comma.frames.data("fresh", sentAt = 4_900))
        runCurrent()
        assertEquals("fresh", received.last())
        assertEquals("late data is dropped", 3, received.size)

        comma.change(BluetoothProfile.STATE_DISCONNECTED)
        assertEquals(null, run.await())
        assertTrue(comma.shadow.isClosed)
        assertEquals(BluetoothDevice.BOND_NONE, comma.device.bondState)
    }

    @Test
    fun anAlteredFrameEndsTheConnectionAndTheNextTryStartsAfresh() = runTest {
        val comma = FakeBluetoothComma()
        val client = client()
        for (round in 1..2) {
            val run = start(client)
            advanceTimeBy(BluetoothStatsClient.SCAN_GAP_MS + 1)
            comma.appear()
            runCurrent()
            comma.connect()
            runCurrent()
            assertEquals(round, received.size)
            comma.send(comma.frames.data("faked").also { it[7] = (it[7] + 1).toByte() })
            comma.send(comma.frames.data("after it"))
            assertEquals(null, run.await())
            assertEquals(round, received.size)
        }
        assertEquals(2, comma.gatts.size)
    }

    @Test
    fun aCommaWithAnotherKeyIsReportedAndPassedOver() = runTest {
        val comma = FakeBluetoothComma(key = "ZZZZZZZZZZZZZZZZ")
        val client = client()
        val first = start(client)
        comma.appear()
        runCurrent()
        comma.connect()
        assertEquals(ConnectProblem.ACCESS_KEY, first.await())
        assertEquals("it got no proof", listOf("mtu 517", "subscribe", "write 1"), comma.steps)
        assertTrue(comma.shadow.isClosed)

        val second = start(client)
        advanceTimeBy(BluetoothStatsClient.SCAN_GAP_MS)
        runCurrent()
        comma.appear()
        runCurrent()
        assertEquals("not connected again", 1, comma.gatts.size)
        assertEquals(ConnectProblem.ACCESS_KEY, second.await())

        val newKey = start(client, "ZZZZZZZZZZZZZZZZ")
        comma.appear()
        runCurrent()
        assertEquals(2, comma.gatts.size)
        newKey.cancelAndJoin()
    }

    @Test
    fun anotherPhonesAnswerDoesNotMeanAWrongKey() = runTest {
        val comma = FakeBluetoothComma(key = "ZZZZZZZZZZZZZZZZ") // the answer meant for another phone looks like this
        val client = client()
        val first = start(client)
        comma.appear()
        runCurrent()
        comma.connect()
        runCurrent()
        comma.change(BluetoothProfile.STATE_DISCONNECTED) // the comma turns the second phone away
        assertEquals(ConnectProblem.NOT_FOUND, first.await())

        val second = start(client)
        advanceTimeBy(BluetoothStatsClient.SCAN_GAP_MS)
        runCurrent()
        comma.appear()
        runCurrent()
        assertEquals("the comma is not passed over", 2, comma.gatts.size)
        second.cancelAndJoin()
    }

    @Test
    fun searchingAndConnectingAreLimited() = runTest {
        val comma = FakeBluetoothComma()
        val client = client()
        val search = start(client)
        advanceTimeBy(BluetoothStatsClient.SCAN_MS + 1)
        assertTrue(comma.scans.isEmpty())
        assertEquals(ConnectProblem.NOT_FOUND, search.await())

        val stopped = start(client)
        assertEquals(1, comma.scans.size)
        stopped.cancelAndJoin()
        assertTrue("cancelling stops the scan", comma.scans.isEmpty())

        val soon = start(client)
        assertTrue("not two scans right after each other", comma.scans.isEmpty())
        advanceTimeBy(BluetoothStatsClient.SCAN_GAP_MS + 1)
        comma.appear()
        runCurrent()
        val since = currentTime
        assertEquals("a comma that never answers", ConnectProblem.NOT_FOUND, soon.await())
        assertEquals(BluetoothStatsClient.SETUP_MS, currentTime - since)
        assertTrue(comma.shadow.isClosed)

        val leaving = start(client)
        runCurrent()
        comma.appear()
        runCurrent()
        comma.connect()
        runCurrent()
        assertFalse(comma.shadow.isClosed)
        leaving.cancelAndJoin()
        assertTrue(comma.shadow.isClosed)
    }

    @Test
    fun nothingStartsWithoutPermissionBluetoothOrKey() = runTest {
        val comma = FakeBluetoothComma()
        assertEquals(ConnectProblem.ACCESS_KEY, start(client(), "").await())
        comma.adapterShadow.setEnabled(false)
        assertEquals(ConnectProblem.BLUETOOTH_OFF, start(client()).await())
        assertFalse("never turned on by the app", BluetoothStatsClient.isOn(app))
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertEquals(ConnectProblem.BLUETOOTH_PERMISSION, start(client()).await())
        comma.adapterShadow.setEnabled(true)
        assertTrue(comma.scans.isEmpty())
    }

    /** The comma leaves out everything that is off, zero or empty, so a short message has to clear what was shown. */
    @Test
    fun whatTheCommaLeavesOutIsCleared() {
        val state = OpenpilotUiState()
        val adapter = CerealJsonAdapter()
        fun apply(vararg messages: Pair<String, String>) =
            adapter.apply(state, messages.joinToString("") { (type, data) -> """{"type":"$type","data":$data}""" })
        apply(
            "selfdriveState" to """{"enabled":true,"alertText1":"Take Control","alertSize":"full","alertStatus":"critical","state":"enabled","personality":"relaxed"}""",
            "carState" to """{"vEgo":12.5,"vEgoCluster":13.0,"leftBlinker":true,"leftBlindspot":true,"gearShifter":"drive","cruiseState":{"enabled":true}}""",
            "radarState" to """{"leadOne":{"status":true,"dRel":30.5,"vRel":-2.0,"radar":true},"leadTwo":{}}""",
            "longitudinalPlanSP" to """{"e2eAlerts":{"greenLightAlert":true},"speedLimit":{"resolver":{"speedLimit":22.35,"speedLimitValid":true},"assist":{"state":"active"}}}""",
            "onroadEvents" to """[{"overrideLongitudinal":true}]""",
        )
        val before = state.snapshot()
        assertTrue(before.enabled && before.leftBlindspot && before.leadOne!!.status && before.greenLightAlert && before.speedLimitValid)
        assertEquals("Take Control", before.alertText1)

        apply(
            "selfdriveState" to """{"personality":"standard"}""",
            "carState" to """{"cruiseState":{}}""",
            "radarState" to """{"leadOne":{},"leadTwo":{}}""",
            "longitudinalPlanSP" to """{"e2eAlerts":{},"speedLimit":{"resolver":{},"assist":{}}}""",
            "onroadEvents" to "[]",
        )
        val after = state.snapshot()
        assertFalse(after.enabled || after.leftBlinker || after.leftBlindspot || after.cruiseEnabled || after.overrideLongitudinal)
        assertFalse(after.leadOne?.status == true || after.greenLightAlert || after.speedLimitValid)
        assertEquals("" to 0, after.alertText1 to after.alertSize)
        assertEquals(0.0, after.vEgo + after.vEgoCluster + after.speedLimitMs, 0.0)
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!check()) {
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    /** The whole way through the app, in real time. */
    @Test
    fun theAppShowsStatsNoticesSilenceAndLetsGo() {
        val comma = FakeBluetoothComma()
        val orchestrator = CommaConnectionOrchestrator(app)
        orchestrator.updateSettings { it.copy(accessKey = KEY, connectivityMode = ConnectivityMode.BLUETOOTH) }
        CerealJsonAdapter().apply(orchestrator.uiState, """{"type":"liveMapDataSP","data":{"roadName":"Old road"}}""")
        assertEquals("Old road", orchestrator.uiState.snapshot().roadName)
        orchestrator.acquireClient()
        fun snap() = orchestrator.uiState.snapshot()
        waitFor("scan") { comma.scans.isNotEmpty() }
        assertTrue(orchestrator.needsLinkService)
        assertTrue("old values are gone", snap().roadName.isEmpty())
        comma.appear()
        waitFor("connection") { comma.gatt != null }
        comma.connect()
        waitFor("stats") { snap().phase == ConnectionPhase.CONNECTED }
        assertEquals(12.5, snap().vEgo, 0.0)
        assertTrue(snap().statsOnly && snap().overBluetooth && !snap().driverCameraAllowed && !snap().microphoneAllowed)
        assertFalse("the user's own choice stays", orchestrator.currentSettings().telemetryOnly)
        // Turning the phone closes the last screen for a moment
        orchestrator.releaseClient()
        orchestrator.acquireClient()
        assertTrue("same session", snap().isConnected && !comma.shadow.isClosed)
        waitFor("paused") { snap().telemetryStale }
        comma.send(comma.frames.data("""{"type":"carState","data":{"vEgo":13.5}}"""))
        waitFor("resumed") { !snap().telemetryStale && snap().vEgo == 13.5 }
        waitFor("given up") { !snap().isConnected }
        waitFor("closed") { comma.shadow.isClosed }

        orchestrator.releaseClient()
        waitFor("let go") { !orchestrator.needsLinkService }
        Thread.sleep(300)
        assertTrue(comma.scans.isEmpty())
        orchestrator.updateSettings { it.copy(connectivityMode = ConnectivityMode.AUTO_LAN) }
        assertFalse("video comes back with Wi-Fi", snap().statsOnly)
    }
}
