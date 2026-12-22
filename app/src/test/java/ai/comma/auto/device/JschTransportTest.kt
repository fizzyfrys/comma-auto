package ai.comma.auto.device

import android.content.Context
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException

/** Uses a real OpenSSH server on this machine where one is installed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class JschTransportTest {
    @get:Rule
    val temp = TemporaryFolder()

    private var server: Process? = null
    private val ownKey = JschTransport.generateKeyPair("CommaAuto")
    private val user = System.getProperty("user.name").orEmpty()
    private val port = ServerSocket(0).use { it.localPort }
    private val transport = JschTransport(port, user)

    private fun startServer(hostKeyType: String = "ecdsa") {
        val sshd = File("/usr/sbin/sshd")
        assumeTrue(sshd.canExecute() && File("/usr/bin/ssh-keygen").canExecute() && user != "root")
        val hostKey = File(temp.root, "host_$hostKeyType")
        ProcessBuilder("ssh-keygen", "-q", "-t", hostKeyType, "-N", "", "-f", hostKey.path).start().waitFor()
        val authorized = File(temp.root, "authorized").apply { writeText(ownKey.publicLine + "\n") }
        val config = File(temp.root, "sshd_config").apply {
            writeText(
                """
                ListenAddress 127.0.0.1
                Port $port
                HostKey $hostKey
                AuthorizedKeysFile $authorized
                PasswordAuthentication no
                KbdInteractiveAuthentication no
                StrictModes no
                UsePAM no
                PidFile none
                """.trimIndent() + "\n",
            )
        }
        server = ProcessBuilder(sshd.path, "-D", "-e", "-f", config.path)
            .redirectErrorStream(true).redirectOutput(File(temp.root, "sshd.log")).start()
        repeat(100) {
            if (runCatching { Socket("127.0.0.1", port).close() }.isSuccess) return
            Thread.sleep(50)
        }
        throw AssertionError(File(temp.root, "sshd.log").readText())
    }

    @After
    fun stopServer() {
        server?.destroy()
        server?.waitFor()
    }

    private fun problem(key: SshKeyPair = ownKey, pinned: HostKey?): SshException =
        assertThrows(SshException::class.java) { transport.connect("127.0.0.1", key.privateKey, pinned) }

    @Test
    fun logsInOnlyAfterTheHostKeyIsPinned() {
        startServer()
        val unknown = problem(pinned = null)
        assertEquals(SshException.Problem.HOST_UNKNOWN, unknown.problem)
        val hostKey = unknown.hostKey!!
        val shown = ProcessBuilder("ssh-keygen", "-l", "-f", "${temp.root}/host_ecdsa.pub").start().inputStream.bufferedReader().readText()
        assertTrue(shown, shown.contains(hostKey.fingerprint))
        assertEquals("ecdsa-sha2-nistp256", hostKey.type)

        transport.connect("127.0.0.1", ownKey.privateKey, hostKey).use { session ->
            val result = session.run("cat; echo \"it's\"; echo err >&2; exit 7", "input\n".toByteArray(), 10_000)
            assertEquals(7, result.exitCode)
            assertTrue(result.text, result.text.contains("input\nit's\n") && result.text.contains("err"))
            val big = ByteArray(200_000) { 'a'.code.toByte() }
            assertEquals("200000", session.run("wc -c", big, 10_000).text.trim())
            assertEquals(
                SshException.Problem.TIMEOUT,
                assertThrows(SshException::class.java) { session.run("sleep 5", timeoutMs = 300) }.problem,
            )
        }

        assertEquals(SshException.Problem.HOST_CHANGED, problem(pinned = HostKey(hostKey.type, hostKey.blob.reversedArray())).problem)
        assertEquals(SshException.Problem.LOGIN_REFUSED, problem(JschTransport.generateKeyPair("other"), hostKey).problem)
    }

    @Test
    fun alsoWorksWithAnRsaHostKey() {
        startServer("rsa")
        val hostKey = problem(pinned = null).hostKey!!
        assertEquals("ssh-rsa", hostKey.type)
        transport.connect("127.0.0.1", ownKey.privateKey, hostKey).use {
            assertEquals("ok", it.run("printf ok", timeoutMs = 10_000).text)
        }
    }

    @Test
    fun aClosedPortIsJustUnreachable() {
        assertEquals(SshException.Problem.UNREACHABLE, problem(pinned = HostKey("t", byteArrayOf(1))).problem)
    }

    @Test
    fun theStoredKeyIsSealedAndLosingTheSealMeansNoKey() {
        val context = RuntimeEnvironment.getApplication() as Context
        var broken = false
        val cipher = object : KeyCipher {
            override fun encrypt(plain: ByteArray) = plain.map { (it + 1).toByte() }.toByteArray()
            override fun decrypt(sealed: ByteArray) =
                if (broken) throw GeneralSecurityException() else sealed.map { (it - 1).toByte() }.toByteArray()
        }
        val expected = ownKey.privateKey.copyOf()
        val store = SshKeyStore(context, cipher) { ownKey }
        assertNull(store.publicKey)
        val line = store.createKey()
        assertTrue(line, line.startsWith("ecdsa-sha2-nistp256 ") && line.endsWith(" CommaAuto") && '\n' !in line)
        assertArrayEquals(expected, SshKeyStore(context, cipher).privateKey())
        assertTrue("wiped from memory", ownKey.privateKey.all { it == 0.toByte() })
        val saved = context.getSharedPreferences("comma_ssh", Context.MODE_PRIVATE).all.values.joinToString()
        assertFalse(saved.contains("PRIVATE KEY") || saved.contains(java.util.Base64.getEncoder().encodeToString(expected).take(40)))
        broken = true
        assertNull(store.publicKey)
    }
}
