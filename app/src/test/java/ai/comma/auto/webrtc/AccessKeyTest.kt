package ai.comma.auto.webrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccessKeyTest {

    private val nonce = "0".repeat(32)

    /** Expected values produced by sign() in tools/comma/commaauto_stream.py. */
    @Test
    fun signaturesMatchTheScriptOnTheComma() {
        val key = RequestSigner.normalizeKey(" abcd-efgh-jkmn-pqrs ")
        assertEquals("ABCDEFGHJKMNPQRS", key)
        assertEquals(
            "0e900fa4c9380660a61f34fc3ff7b3720527cda81ef38ce9f9c37b00b82d1ceb",
            RequestSigner.signRequest(key, "drive1", nonce, "POST", "/stream", """{"sdp":"x"}""".toByteArray()),
        )
        val answer = "e00839c09b9707383997a9aa690615f2c70595c3a81e6b38930aaa894eaea023"
        assertTrue(RequestSigner.isResponseValid(key, nonce, 200, "ok".toByteArray(), answer))
        assertFalse(RequestSigner.isResponseValid(key, nonce, 200, "tampered".toByteArray(), answer))
        assertFalse(RequestSigner.isResponseValid(key, nonce, 200, "ok".toByteArray(), null))
    }

    @Test
    fun findsLockedCommaAndExplainsWhatIsMissing() = withServer(
        "HTTP/1.1 401 Unauthorized\r\nX-CommaAuto-Auth: required:drive1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
    ) { port ->
        val api = WebrtcdApiClient()
        assertTrue(api.probeWebrtcd("127.0.0.1", port))
        val error = runCatching { api.postStream("127.0.0.1", port, "offer") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("needs an access key"))
    }

    @Test
    fun refusesDeviceThatCannotProveItHasTheKey() = withServer(
        "HTTP/1.1 200 OK\r\nContent-Length: 29\r\nConnection: close\r\n\r\n{\"sdp\":\"v=0\",\"type\":\"answer\"}",
    ) { port ->
        assertEquals("v=0", WebrtcdApiClient().postStream("127.0.0.1", port, "offer").sdp)

        val paired = WebrtcdApiClient(accessKey = { "ABCDEFGHJKMNPQRS" })
        assertFalse(paired.probeWebrtcd("127.0.0.1", port))
        val error = runCatching { paired.postStream("127.0.0.1", port, "offer") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("did not prove"))
    }

    @Test
    fun unreachableCommaIsNotMistakenForOneThatForbids() {
        val closed = ServerSocket(0).use { it.localPort }
        assertEquals(null, WebrtcdApiClient(accessKey = { "ABCDEFGHJKMNPQRS" }).fetchPermissions("127.0.0.1", closed))
    }

    /** The real script and the real client, including a new session after the comma's service restarts. */
    @Test
    fun worksWithTheScriptOnTheComma() {
        val script = generateSequence(java.io.File("").absoluteFile) { it.parentFile }
            .map { java.io.File(it, "tools/comma") }.first { it.isDirectory }
        val port = ServerSocket(0).use { it.localPort }
        fun startGate() = ProcessBuilder(
            "python3", "-B", "-c",
            """
            import sys, time; sys.path.insert(0, sys.argv[1]); import commaauto_stream as c
            c.start_gate("ABCDEFGHJKMNPQRS", {"microphone"}); print("up", flush=True); time.sleep(30)
            """.trimIndent(),
            script.path,
        ).apply { environment()["COMMAAUTO_PORT"] = port.toString() }.start().also { it.inputStream.bufferedReader().readLine() }

        val api = WebrtcdApiClient(accessKey = { "ABCD-EFGH-JKMN-PQRS" })
        repeat(2) {
            val gate = startGate()
            try {
                // Nothing runs behind the gate here, so a paired phone gets its signed "starting" answer.
                val error = runCatching { api.postStream("127.0.0.1", port, "offer") }.exceptionOrNull()
                assertTrue(error?.message, error?.message.orEmpty().contains("still starting"))
                val permissions = api.fetchPermissions("127.0.0.1", port)
                assertTrue(permissions!!.microphone)
                assertFalse(permissions.driverCamera)
                assertEquals(WebrtcdApiClient.DevicePermissions(), WebrtcdApiClient().fetchPermissions("127.0.0.1", port))
                val stranger = WebrtcdApiClient(accessKey = { "WRONGWRONGWRONGW" })
                assertTrue(
                    runCatching { stranger.postStream("127.0.0.1", port, "offer") }
                        .exceptionOrNull()?.message.orEmpty().contains("access key is wrong"),
                )
            } finally {
                gate.destroyForcibly().waitFor()
            }
        }
    }

    private fun withServer(reply: String, block: (Int) -> Unit) {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    server.accept().use { socket ->
                        val input = socket.getInputStream().bufferedReader()
                        var length = 0
                        while (true) {
                            val line = input.readLine()
                            if (line.isNullOrEmpty()) break
                            if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                        }
                        repeat(length) { input.read() }
                        socket.getOutputStream().write(reply.toByteArray())
                        socket.getOutputStream().flush()
                    }
                }
            }
        }
        try {
            block(server.localPort)
        } finally {
            server.close()
        }
    }
}
