package ai.comma.auto.webrtc

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Fake webrtcd that behaves like openpilot release3 / sunnypilot 0.11 (aiohttp). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LegacyWebrtcdCompatTest {

    private val known = setOf("carState", "liveCalibration", "carControlSP")
    private val acceptedBodies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())

    @Test
    fun probeAndStreamWorkAgainstOlderReleases() {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching { while (true) server.accept().use { handle(it) } }
        }
        try {
            val api = WebrtcdApiClient()
            assertTrue(api.probeWebrtcd("127.0.0.1", server.localPort))

            val answer = api.postStream(
                host = "127.0.0.1",
                port = server.localPort,
                offerSdp = "offer",
                servicesOut = listOf("carState", "extrinsicsCalibration", "carControlSP", "modelManagerSP"),
            )
            assertEquals("v=0", answer.sdp)
            assertFalse(api.canSwitchCamera)
            val services = acceptedBodies.single().getJSONArray("bridge_services_out")
            assertEquals(listOf("carState", "liveCalibration", "carControlSP"), List(services.length()) { services.getString(it) })
            assertFalse(acceptedBodies.single().has("enabled"))
        } finally {
            server.close()
        }
    }

    private fun handle(socket: Socket) {
        val input = socket.getInputStream().bufferedReader()
        val target = input.readLine()?.split(" ")?.getOrNull(1) ?: return
        var length = 0
        while (true) {
            val line = input.readLine()
            if (line.isNullOrEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
        }
        val body = CharArray(length).also { var n = 0; while (n < length) n += input.read(it, n, length - n) }.concatToString()

        val reply = if (target.startsWith("/schema")) {
            val query = target.substringAfter("services=", "missing")
            if (query != "missing" && query.split(",").filter { it.isNotEmpty() }.all { it in known }) "{}" else null
        } else {
            val json = JSONObject(body)
            val services = json.getJSONArray("bridge_services_out")
            val ok = !json.has("enabled") && (0 until services.length()).all { services.getString(it) in known }
            if (ok) """{"sdp":"v=0","type":"answer"}""".also { acceptedBodies += json } else null
        }
        val payload = reply ?: "500 Internal Server Error\n\nServer got itself in trouble"
        val status = if (reply != null) "200 OK" else "500 Internal Server Error"
        socket.getOutputStream().write(
            "HTTP/1.1 $status\r\nContent-Length: ${payload.length}\r\nConnection: close\r\n\r\n$payload".toByteArray(),
        )
        socket.getOutputStream().flush()
    }
}
