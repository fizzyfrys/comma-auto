package ai.comma.auto.server

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.WebRtcLinkStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserViewServerTest {

    @Test
    fun servesHtmlStateJsonActionsAnd404OverLocalHttp() {
        val state = OpenpilotUiState()
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.applyDeviceState("mici", 52.0)
        state.applyCarState(vEgo = 29.0, vEgoCluster = 29.0, vCruiseCluster = 112.0)
        state.applyLiveMapDataSP(false, 0.0, 0.0, roadName = "US-101")
        state.applyLinkStats(WebRtcLinkStats(rttMs = 11, videoBitrateKbps = 3800, packetsLost = 0L, jitterMs = 1))
        state.setRecordingState(true, 9)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = BrowserViewServer(
            port = 0,
            snapshotProvider = { state.snapshot() },
            videoBitmapProvider = { null },
            showBadgesProvider = { true },
            ipAddressProvider = { "127.0.0.1" },
            onAction = { cmd ->
                when (cmd) {
                    "layout" -> "Detailed"
                    else -> null
                }
            },
        )

        val url = server.start(scope)
        assertNotNull(url)
        assertTrue(server.isRunning())
        val baseUrl = "http://127.0.0.1:${server.actualPort}"

        try {
            val htmlConn = (URL("$baseUrl/").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, htmlConn.responseCode)
            val html = htmlConn.inputStream.bufferedReader().readText()
            assertTrue(html.contains("CommaAuto Browser View"))
            assertTrue(html.contains("/stream.mjpg"))
            assertTrue(html.contains("/api/action?cmd="))
            htmlConn.disconnect()

            val stateConn = (URL("$baseUrl/api/state").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, stateConn.responseCode)
            val json = JSONObject(stateConn.inputStream.bufferedReader().readText())
            assertEquals("comma 4", json.getString("device"))
            assertEquals("US-101", json.getString("roadName"))
            assertEquals("mph", json.getString("unit"))
            assertEquals(11, json.getInt("rttMs"))
            assertEquals(3800, json.getInt("bitrateKbps"))
            assertTrue(json.getBoolean("recording"))
            stateConn.disconnect()

            val actionConn = (URL("$baseUrl/api/action?cmd=layout").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, actionConn.responseCode)
            val actionJson = JSONObject(actionConn.inputStream.bufferedReader().readText())
            assertTrue(actionJson.getBoolean("ok"))
            assertEquals("layout", actionJson.getString("cmd"))
            assertEquals("Detailed", actionJson.getString("result"))
            actionConn.disconnect()

            val badActionConn = (URL("$baseUrl/api/action?cmd=unknown").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(400, badActionConn.responseCode)
            val badJson = JSONObject(badActionConn.errorStream.bufferedReader().readText())
            assertFalse(badJson.getBoolean("ok"))
            badActionConn.disconnect()

            val notFoundConn = (URL("$baseUrl/unknown-path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(404, notFoundConn.responseCode)
            notFoundConn.disconnect()
        } finally {
            server.stop()
            scope.cancel()
        }
        assertNull(server.currentUrl())
    }
}
