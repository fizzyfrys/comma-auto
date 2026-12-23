package ai.comma.auto.server

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.LiveTripMetrics
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.WebRtcLinkStats
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.DriveInsightsSummary
import ai.comma.auto.service.TripSessionRecord
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.json.JSONArray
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowserViewServerTest {

    @Test
    fun servesHtmlStateJsonActionsAnd404OverLocalHttp() {
        val state = OpenpilotUiState()
        state.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.168.43.1", port = 5001)
        state.applyDeviceState("mici", 52.0)
        state.applyGps(hasFix = true, latitude = 37.44, longitude = -122.14, speedMs = 29.0, bearingDeg = 315.0)
        state.applyCarState(vEgo = 29.0, vEgoCluster = 29.0, vCruiseCluster = 112.0, aEgo = 0.5)
        state.applyLiveMapDataSP(false, 0.0, 0.0, roadName = "US-101")
        state.applyLinkStats(WebRtcLinkStats(rttMs = 11, videoBitrateKbps = 3800, packetsLost = 0L, jitterMs = 1))
        state.updateFps(telemetryFps = 20, videoFps = 30)
        state.updateLiveTrip(LiveTripMetrics(active = true, distanceMeters = 3218.68, durationSec = 120, engagedSec = 108, bookmarks = 1))
        state.setRecordingState(true, 9)

        val eventSample = DriveEvent(
            id = "ev_1",
            timestampMs = 1_700_000_000_000L,
            type = DriveEventType.MANUAL_BOOKMARK,
            title = "Drive Bookmark",
            detail = "65 mph · US-101",
            speedMs = 29.0,
            roadName = "US-101",
        )
        val tripSample = TripSessionRecord(
            id = "trip_1",
            startedAtMs = 1_700_000_000_000L,
            endedAtMs = 1_700_000_120_000L,
            distanceMeters = 3218.68,
            durationSec = 120,
            engagedSec = 108,
            maxSpeedMs = 31.0,
            peakLatG = 0.25,
            peakLongG = 0.18,
            disengagements = 0,
            bookmarks = 1,
            maxTempC = 54.0,
            roadName = "US-101",
            deviceName = "comma 4",
            carBrand = "RIVIAN",
        )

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
                    "bookmark" -> "Drive Bookmark"
                    else -> null
                }
            },
            eventsProvider = { listOf(eventSample) },
            tripsProvider = { listOf(tripSample) },
            insightsProvider = {
                DriveInsightsSummary(
                    weekDrives = 3,
                    weekDistanceMeters = 32_186.8,
                    weekDurationSec = 1800,
                    weekEngagedSec = 1620,
                )
            },
            snapshotJpegProvider = { byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()) },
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
            assertTrue(html.contains("CommaAuto"))
            assertTrue(html.contains("/stream.mjpg"))
            assertTrue(html.contains("/snapshot.jpg"))
            assertTrue(html.contains("/api/events"))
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
            assertEquals("EXCELLENT", json.getString("linkQuality"))
            assertEquals("NW", json.getString("compass"))
            assertTrue(json.has("latG"))
            assertTrue(json.has("longG"))
            assertEquals(90, json.getInt("tripEngagementPct"))
            assertEquals(11, json.getInt("rttMs"))
            assertEquals(3800, json.getInt("bitrateKbps"))
            assertTrue(json.getBoolean("recording"))
            stateConn.disconnect()

            val eventsConn = (URL("$baseUrl/api/events").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, eventsConn.responseCode)
            val eventsArr = JSONArray(eventsConn.inputStream.bufferedReader().readText())
            assertEquals(1, eventsArr.length())
            assertEquals("MANUAL_BOOKMARK", eventsArr.getJSONObject(0).getString("type"))
            eventsConn.disconnect()

            val tripsConn = (URL("$baseUrl/api/trips").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, tripsConn.responseCode)
            val tripsObj = JSONObject(tripsConn.inputStream.bufferedReader().readText())
            assertEquals(3, tripsObj.getJSONObject("weekSummary").getInt("drives"))
            assertEquals(1, tripsObj.getJSONArray("trips").length())
            tripsConn.disconnect()

            val snapConn = (URL("$baseUrl/snapshot.jpg").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, snapConn.responseCode)
            assertEquals("image/jpeg", snapConn.contentType)
            val jpegBytes = snapConn.inputStream.readBytes()
            assertEquals(4, jpegBytes.size)
            snapConn.disconnect()

            val actionConn = (URL("$baseUrl/api/action?cmd=bookmark").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, actionConn.responseCode)
            val actionJson = JSONObject(actionConn.inputStream.bufferedReader().readText())
            assertTrue(actionJson.getBoolean("ok"))
            assertEquals("bookmark", actionJson.getString("cmd"))
            assertEquals("Drive Bookmark", actionJson.getString("result"))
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

    @Test
    fun enforcesHtmlEscapingHttpLimitsAndQueryDecoding() {
        val received = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = OpenpilotUiState()
        val server = BrowserViewServer(
            port = 0,
            snapshotProvider = { state.snapshot() },
            videoBitmapProvider = { null },
            showBadgesProvider = { false },
            ipAddressProvider = { "127.0.0.1" },
            onAction = { cmd ->
                received += cmd
                "ok:$cmd"
            },
        )
        assertNotNull(server.start(scope))
        val baseUrl = "http://127.0.0.1:${server.actualPort}"
        try {
            // 1. Event list rendering uses textContent rather than innerHTML concatenation
            val html = URL("$baseUrl/").readText()
            assertFalse(html.contains("box.innerHTML"))
            assertTrue(html.contains("textContent"))

            // 2. Query parameter URL-decoding
            val actionConn = (URL("$baseUrl/api/action?cmd=hello%20world").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, actionConn.responseCode)
            val json = JSONObject(actionConn.inputStream.bufferedReader().readText())
            assertEquals("hello world", json.getString("cmd"))
            assertEquals(listOf("hello world"), received)
            actionConn.disconnect()

            // 3. Oversized request line -> 414
            java.net.Socket("127.0.0.1", server.actualPort).use { sock ->
                sock.soTimeout = 2000
                val out = sock.getOutputStream()
                val longPath = "/" + "a".repeat(4200)
                out.write("GET $longPath HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                out.flush()
                val resp = sock.getInputStream().bufferedReader().readLine().orEmpty()
                assertTrue("Expected 414 response, got: $resp", resp.contains("414"))
            }

            // 4. Excessive headers -> 431
            java.net.Socket("127.0.0.1", server.actualPort).use { sock ->
                sock.soTimeout = 2000
                val sb = StringBuilder("GET / HTTP/1.1\r\nHost: localhost\r\n")
                for (i in 0 until 70) {
                    sb.append("X-Test-").append(i).append(": v\r\n")
                }
                sb.append("\r\n")
                val out = sock.getOutputStream()
                out.write(sb.toString().toByteArray())
                out.flush()
                val resp = sock.getInputStream().bufferedReader().readLine().orEmpty()
                assertTrue("Expected 431 response, got: $resp", resp.contains("431"))
            }
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun abruptClientDisconnectDoesNotStopServer() {
        val uncaught = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val handler = kotlinx.coroutines.CoroutineExceptionHandler { _, e -> uncaught.set(e) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + handler)
        val state = OpenpilotUiState()
        val server = BrowserViewServer(
            port = 0,
            snapshotProvider = { state.snapshot() },
            videoBitmapProvider = { null },
            showBadgesProvider = { false },
            ipAddressProvider = { "127.0.0.1" },
        )
        assertNotNull(server.start(scope))
        try {
            java.net.Socket("127.0.0.1", server.actualPort).apply {
                getOutputStream().write("GET / HT".toByteArray())
                Thread.sleep(200)
                setSoLinger(true, 0) // close() now sends RST, so the server's read throws
                close()
            }
            Thread.sleep(300)

            val conn = (URL("http://127.0.0.1:${server.actualPort}/api/state").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
            }
            assertEquals(200, conn.responseCode)
            conn.disconnect()
            assertNull("Client failure escaped the server", uncaught.get())
        } finally {
            server.stop()
            scope.cancel()
        }
    }

    @Test
    fun requiresAccessKeyWhenSet() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = OpenpilotUiState()
        val logs = java.util.Collections.synchronizedList(mutableListOf<String>())
        val actions = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = BrowserViewServer(
            port = 0,
            snapshotProvider = { state.snapshot() },
            videoBitmapProvider = { null },
            showBadgesProvider = { false },
            ipAddressProvider = { "127.0.0.1" },
            onAction = { it.also { cmd -> actions += cmd } },
            onLog = { logs += it },
            accessKey = "ABCD2345",
        )
        fun open(path: String, cookie: String? = null) =
            (URL("http://127.0.0.1:${server.actualPort}$path").openConnection() as HttpURLConnection).apply {
                connectTimeout = 2000
                readTimeout = 2000
                cookie?.let { setRequestProperty("Cookie", it) }
            }
        try {
            assertTrue(server.start(scope)!!.endsWith("/?k=ABCD2345"))
            for (path in listOf("/", "/api/state", "/stream.mjpg", "/snapshot.jpg", "/api/action?cmd=record", "/?k=WRONG")) {
                assertEquals(path, 401, open(path).responseCode)
            }
            assertTrue(actions.isEmpty())

            val page = open("/?k=abcd2345")
            assertEquals(200, page.responseCode)
            val cookie = page.getHeaderField("Set-Cookie")
            assertTrue(cookie.contains("HttpOnly") && cookie.contains("SameSite=Strict"))
            assertEquals(200, open("/api/state", cookie.substringBefore(';')).responseCode)
            assertFalse(logs.any { it.contains("ABCD2345") })
        } finally {
            server.stop()
            scope.cancel()
        }
    }
}
