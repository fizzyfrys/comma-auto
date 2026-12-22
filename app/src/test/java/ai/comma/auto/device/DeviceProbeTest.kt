package ai.comma.auto.device

import ai.comma.auto.device.FakeHttpServer.Companion.reply
import ai.comma.auto.webrtc.RequestSigner
import kotlinx.coroutines.runBlocking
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
class DeviceProbeTest {
    private val closedPort = ServerSocket(0).use { it.localPort }

    private fun check(key: String = "", stream: Int = closedPort, files: Int = closedPort, ssh: Int = closedPort, host: String = "127.0.0.1") =
        runBlocking { DeviceProbe({ key }, stream, files, ssh, timeoutMs = 1000).check(host) }

    private fun banner(text: String) = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).also { server ->
        thread(isDaemon = true) {
            runCatching { while (true) server.accept().use { it.getOutputStream().write(text.toByteArray()) } }
        }
    }

    @Test
    fun tellsKeyProblemsApart() {
        FakeHttpServer { _, out ->
            out.reply("401 Unauthorized", ByteArray(0), "${RequestSigner.HEADER}: ${RequestSigner.KEY_REQUIRED}drive1")
        }.use {
            assertEquals(StreamState.KEY_NEEDED, check(stream = it.port).stream)
            assertEquals(StreamState.WRONG_KEY, check(key = "ABCDEFGHJKMNPQRS", stream = it.port).stream)
        }
    }

    @Test
    fun aPairedPhoneOnlyTrustsASignedReply() {
        FakeHttpServer { _, out -> out.reply("200 OK", "{}".toByteArray()) }.use {
            assertEquals(StreamState.STREAMING, check(stream = it.port).stream)
            assertEquals(StreamState.UNVERIFIED, check(key = "ABCDEFGHJKMNPQRS", stream = it.port).stream)
        }
    }

    @Test
    fun parkedCommaWithOpenFilesAndSsh() {
        val listing = """{"dirs":[],"files":[]}""".toByteArray()
        FakeHttpServer { _, out -> out.reply("200 OK", listing) }.use { files ->
            banner("SSH-2.0-OpenSSH_9.6\r\n").use { ssh ->
                assertEquals(
                    DeviceStatus("127.0.0.1", StreamState.NOT_STREAMING, filesOpenToNetwork = true, sshOn = true),
                    check(files = files.port, ssh = ssh.localPort),
                )
            }
        }
    }

    @Test
    fun otherServicesAreNotMistakenForACommas() {
        FakeHttpServer { _, out -> out.reply("200 OK", "<html>".toByteArray()) }.use { files ->
            banner("220 ftp ready\r\n").use { ssh ->
                val status = check(files = files.port, ssh = ssh.localPort)
                assertFalse(status.filesOpenToNetwork)
                assertFalse(status.sshOn)
            }
        }
    }

    @Test
    fun closedPortsStillMeanTheDeviceIsThere() {
        assertEquals(StreamState.NOT_STREAMING, check().stream)
        val bad = check(host = "not a host")
        assertEquals(StreamState.UNREACHABLE, bad.stream)
        assertFalse(bad.reachable)
        assertTrue(check().reachable)
    }
}
