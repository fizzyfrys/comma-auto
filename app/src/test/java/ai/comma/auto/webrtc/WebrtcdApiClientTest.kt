package ai.comma.auto.webrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WebrtcdApiClientTest {

    @Test
    fun extractUnknownServiceParsesPythonKeyError() {
        assertEquals("carControlSP", WebrtcdApiClient.extractUnknownService("KeyError: 'carControlSP'"))
        assertEquals("extrinsicsCalibration", WebrtcdApiClient.extractUnknownService("Traceback... KeyError: 'extrinsicsCalibration' in msg"))
        assertNull(WebrtcdApiClient.extractUnknownService("Connection reset"))
    }

    @Test
    fun servicesWithoutSubstitutesLegacyServicesAndDropsForkOnlyServices() {
        val base = WebrtcdApiClient.BRIDGE_SERVICES_OUT

        val afterExtrinsics = WebrtcdApiClient.servicesWithout(base, "extrinsicsCalibration")!!
        assertFalse(afterExtrinsics.contains("extrinsicsCalibration"))
        assertTrue(afterExtrinsics.contains("liveCalibration"))

        val afterNarrow = WebrtcdApiClient.servicesWithout(afterExtrinsics, "narrowRoadCameraState")!!
        assertFalse(afterNarrow.contains("narrowRoadCameraState"))
        assertTrue(afterNarrow.contains("roadCameraState"))

        val afterVeh = WebrtcdApiClient.servicesWithout(afterNarrow, "vehicleParameters")!!
        assertFalse(afterVeh.contains("vehicleParameters"))
        assertTrue(afterVeh.contains("liveParameters"))

        val afterFork = WebrtcdApiClient.servicesWithout(afterVeh, "carControlSP")!!
        assertFalse(afterFork.contains("carControlSP"))

        assertNull(WebrtcdApiClient.servicesWithout(afterFork, "nonExistentService"))
    }

    @Test
    fun parseStreamResponseHandlesSuccessBusyAndKeyError() {
        val ok = WebrtcdApiClient.parseStreamResponse(200, """{"type":"answer","sdp":"v=0"}""")
        assertEquals("v=0", ok.sdp)
        assertEquals("answer", ok.type)

        val busy = runCatching {
            WebrtcdApiClient.parseStreamResponse(409, """{"error":"busy","message":"busy"}""")
        }.exceptionOrNull() as WebrtcdException
        assertTrue(busy.isBusy)
        assertFalse(busy.isUnknownService)

        val unknown = runCatching {
            WebrtcdApiClient.parseStreamResponse(500, """KeyError: 'liveMapDataSP'""")
        }.exceptionOrNull() as WebrtcdException
        assertTrue(unknown.isUnknownService)
        assertEquals("liveMapDataSP", unknown.unknownService)
    }

    @Test
    fun postStreamRetriesAutomaticallyAcrossLegacyFallbacks() {
        val requestBodies = mutableListOf<String>()
        val attemptCounter = AtomicInteger(0)
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val worker = thread(isDaemon = true) {
            for (i in 0 until 3) {
                val client = server.accept()
                client.use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    val buf = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    requestBodies += String(buf, 0, read)

                    val step = attemptCounter.getAndIncrement()
                    val (status, body) = when (step) {
                        0 -> "500 Internal Server Error" to "KeyError: 'extrinsicsCalibration'"
                        1 -> "500 Internal Server Error" to "KeyError: 'carControlSP'"
                        else -> "200 OK" to """{"type":"answer","sdp":"v=0-ok"}"""
                    }
                    val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                    val out = socket.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 $status\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bodyBytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(StandardCharsets.US_ASCII),
                    )
                    out.write(bodyBytes)
                    out.flush()
                }
            }
        }

        try {
            val logs = mutableListOf<String>()
            val api = WebrtcdApiClient()
            val answer = api.postStream(
                host = "127.0.0.1",
                port = server.localPort,
                offerSdp = "offer-sdp",
                camera = "road",
                includeVideo = false,
                onServiceFallback = { logs += it },
            )
            assertEquals("v=0-ok", answer.sdp)
            assertEquals(3, requestBodies.size)
            assertTrue("stats only never asks for a camera", requestBodies.all { it.contains("\"cameras\":[]") && it.contains("modelV2") })
            assertTrue(requestBodies[1].contains("liveCalibration"))
            assertFalse(requestBodies[2].contains("carControlSP"))
            assertNotNull(logs.firstOrNull { it.contains("extrinsicsCalibration -> liveCalibration") })
            assertNotNull(logs.firstOrNull { it.contains("dropped unsupported service: carControlSP") })
        } finally {
            server.close()
            worker.join(1000)
        }
    }

    @Test
    fun formatHostForUrlValidatesAndBracketsIpv6Hosts() {
        assertEquals("192.168.43.1", WebrtcdApiClient.formatHostForUrl(" 192.168.43.1 "))
        assertEquals("comma-1234.local", WebrtcdApiClient.formatHostForUrl("comma-1234.local"))
        assertEquals("[fe80::1]", WebrtcdApiClient.formatHostForUrl("fe80::1"))
        assertEquals("[::1]", WebrtcdApiClient.formatHostForUrl("[::1]"))

        for (bad in listOf("", "   ", "host/path", "host?x=1", "user@host", "host name", "host#frag")) {
            val threw = try {
                WebrtcdApiClient.formatHostForUrl(bad)
                false
            } catch (_: IllegalArgumentException) {
                true
            }
            assertTrue("Expected IllegalArgumentException for '$bad'", threw)
        }
    }

    @Test
    fun onlyAClosedPortCountsAsRefused() = kotlinx.coroutines.runBlocking {
        val client = WebrtcdApiClient()
        val open = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = open.localPort
        assertFalse(client.isRefused("127.0.0.1", port))
        open.close()
        assertTrue(client.isRefused("127.0.0.1", port))
        assertFalse("an address that never answers", client.isRefused("192.0.2.1", port))
        assertFalse("not an address", client.isRefused("", 70_000))
    }
}
