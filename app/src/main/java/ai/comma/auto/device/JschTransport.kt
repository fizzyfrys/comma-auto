package ai.comma.auto.device

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import javax.net.SocketFactory

/** SSH through JSch, limited to algorithms every Android version since 10 has built in. */
class JschTransport(
    private val port: Int = SshTransport.DEFAULT_PORT,
    private val user: String = "comma",
    private val connectTimeoutMs: Int = 8000,
    private val sockets: SocketFactory = SocketFactory.getDefault(),
) : SshTransport {

    override fun connect(host: String, privateKey: ByteArray, pinned: HostKey?): SshSession {
        val jsch = JSch()
        val hostKeys = PinnedHostKey(pinned)
        jsch.hostKeyRepository = hostKeys
        var session: Session? = null
        try {
            jsch.addIdentity("commaauto", privateKey, null, null)
            val opened = jsch.getSession(user, host.trim().removeSurrounding("[", "]"), port)
            session = opened
            for ((name, value) in CONFIG) opened.setConfig(name, value)
            opened.setSocketFactory(Sockets())
            opened.setDaemonThread(true)
            opened.serverAliveInterval = KEEP_ALIVE_MS
            opened.connect(connectTimeoutMs)
            return JschSession(opened)
        } catch (e: JSchException) {
            session?.disconnect()
            throw SshException(problemOf(e, hostKeys), e.message, hostKeys.presented, e)
        }
    }

    /** JSch leaves the timeout to whoever opens the socket. */
    private inner class Sockets : com.jcraft.jsch.SocketFactory {
        override fun createSocket(host: String, port: Int): Socket {
            val socket = sockets.createSocket()
            try {
                socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            } catch (e: IOException) {
                socket.close()
                throw e
            }
            return socket
        }

        override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
        override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
    }

    private fun problemOf(e: JSchException, hostKeys: PinnedHostKey): SshException.Problem = when {
        hostKeys.verdict == HostKeyRepository.CHANGED -> SshException.Problem.HOST_CHANGED
        hostKeys.verdict == HostKeyRepository.NOT_INCLUDED -> SshException.Problem.HOST_UNKNOWN
        hostKeys.verdict == HostKeyRepository.OK && e.message.orEmpty().startsWith("Auth ") -> SshException.Problem.LOGIN_REFUSED
        else -> SshException.Problem.UNREACHABLE
    }

    /** Remembers what the device presented and accepts exactly one key. */
    private class PinnedHostKey(private val pinned: HostKey?) : HostKeyRepository {
        var presented: HostKey? = null
        var verdict: Int? = null

        override fun check(host: String?, key: ByteArray): Int {
            val seen = HostKey(typeOf(key), key)
            presented = seen
            return when (pinned) {
                null -> HostKeyRepository.NOT_INCLUDED
                seen -> HostKeyRepository.OK
                else -> HostKeyRepository.CHANGED
            }.also { verdict = it }
        }

        /** The key starts with its own type, as a length and a name. */
        private fun typeOf(key: ByteArray): String = runCatching {
            val buffer = ByteBuffer.wrap(key)
            String(ByteArray(buffer.int.also { require(it in 1..64) }).also { buffer.get(it) }, Charsets.US_ASCII)
        }.getOrDefault("unknown")

        override fun add(hostkey: com.jcraft.jsch.HostKey?, ui: UserInfo?) = Unit
        override fun remove(host: String?, type: String?) = Unit
        override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        override fun getKnownHostsRepositoryID(): String = "commaauto"
        override fun getHostKey(): Array<com.jcraft.jsch.HostKey> = emptyArray()
        override fun getHostKey(host: String?, type: String?): Array<com.jcraft.jsch.HostKey> = emptyArray()
    }

    private class JschSession(private val session: Session) : SshSession {
        override fun run(command: String, input: ByteArray, timeoutMs: Int): SshOutput {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            val output = CappedOutput()
            var channel: ChannelExec? = null
            try {
                channel = session.openChannel("exec") as ChannelExec
                channel.setCommand(command)
                channel.setInputStream(ByteArrayInputStream(input))
                channel.setOutputStream(output)
                channel.setErrStream(output)
                channel.connect(timeoutMs)
                while (!channel.isClosed) {
                    if (!session.isConnected) throw SshException(SshException.Problem.CONNECTION_LOST)
                    if (System.nanoTime() > deadline) throw SshException(SshException.Problem.TIMEOUT)
                    Thread.sleep(POLL_MS)
                }
                return SshOutput(channel.exitStatus, output.text())
            } catch (e: JSchException) {
                throw SshException(SshException.Problem.CONNECTION_LOST, e.message, cause = e)
            } finally {
                channel?.disconnect()
            }
        }

        override fun close() = session.disconnect()
    }

    /** Keeps the beginning of a reply; nothing this app asks for comes close to the limit. */
    private class CappedOutput : OutputStream() {
        private val bytes = ByteArrayOutputStream()

        @Synchronized
        override fun write(b: Int) {
            if (bytes.size() < MAX_OUTPUT_BYTES) bytes.write(b)
        }

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) =
            bytes.write(b, off, minOf(len, MAX_OUTPUT_BYTES - bytes.size()))

        @Synchronized
        fun text(): String = bytes.toByteArray().toString(Charsets.UTF_8)
    }

    companion object {
        private const val KEEP_ALIVE_MS = 10_000
        private const val POLL_MS = 20L
        private const val MAX_OUTPUT_BYTES = 256 * 1024

        // X25519 and Ed25519 need Android 13+ or another library, so they are left out rather than failing on some phones
        private val CONFIG = mapOf(
            "StrictHostKeyChecking" to "yes",
            "PreferredAuthentications" to "publickey",
            "kex" to "ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group14-sha256",
            "server_host_key" to "ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256",
            "cipher.c2s" to CIPHERS,
            "cipher.s2c" to CIPHERS,
            "mac.c2s" to MACS,
            "mac.s2c" to MACS,
        )
        private const val CIPHERS = "aes256-gcm@openssh.com,aes128-gcm@openssh.com,aes256-ctr,aes128-ctr"
        private const val MACS = "hmac-sha2-256-etm@openssh.com,hmac-sha2-512-etm@openssh.com,hmac-sha2-256"

        /** ECDSA P-256: accepted by GitHub and by every SSH server, and built into Android. */
        fun generateKeyPair(comment: String): SshKeyPair {
            val pair = KeyPair.genKeyPair(JSch(), KeyPair.ECDSA, 256)
            try {
                val private = ByteArrayOutputStream().also { pair.writePrivateKey(it) }.toByteArray()
                val public = ByteArrayOutputStream().also { pair.writePublicKey(it, comment) }.toString("UTF-8").trim()
                return SshKeyPair(public, private)
            } finally {
                pair.dispose()
            }
        }
    }
}
