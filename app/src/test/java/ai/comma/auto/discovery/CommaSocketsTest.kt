package ai.comma.auto.discovery

import ai.comma.auto.device.CopypartyClient
import ai.comma.auto.device.DeviceProbe
import ai.comma.auto.device.JschTransport
import ai.comma.auto.device.SshException
import ai.comma.auto.webrtc.WebrtcdApiClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/** Whatever talks to the comma must be able to go through the comma's private network, and nothing else may. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommaSocketsTest {
    private class Counting : SocketFactory() {
        private val count = AtomicInteger() // the checks run at the same time
        val made get() = count.get()
        override fun createSocket(): Socket = getDefault().createSocket().also { count.incrementAndGet() }
        override fun createSocket(host: String, port: Int): Socket = throw AssertionError("not bound first")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = throw AssertionError()
        override fun createSocket(host: InetAddress, port: Int): Socket = throw AssertionError()
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = throw AssertionError()
    }

    private val sockets = Counting()
    private val closed = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun used(action: () -> Unit): Int {
        val before = sockets.made
        action()
        return sockets.made - before
    }

    @Test
    fun everyCommaClientUsesTheGivenSockets() {
        assertEquals(1, used { WebrtcdApiClient(WebrtcdApiClient.httpClient(sockets)).probeWebrtcd("127.0.0.1", closed) })
        assertEquals(1, used { assertFalse(runBlocking { CopypartyClient(closed, sockets = sockets).isOpen("127.0.0.1") }) })
        val probe = DeviceProbe({ "" }, closed, closed, closed, sockets = sockets)
        assertEquals(3, used { runBlocking { probe.check("127.0.0.1") } })
        assertEquals(
            1,
            used {
                val key = JschTransport.generateKeyPair("test").privateKey
                val e = assertThrows(SshException::class.java) { JschTransport(closed, sockets = sockets).connect("127.0.0.1", key, null) }
                assertEquals(SshException.Problem.UNREACHABLE, e.problem)
            },
        )
    }

    @Test
    fun theWholeProcessIsNeverBound() {
        val sources = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/java") }.first { it.isDirectory }
        val callers = sources.walkTopDown().filter { it.extension == "kt" && "bindProcessToNetwork" in it.readText() }
        assertEquals(emptyList<File>(), callers.toList())
    }
}
