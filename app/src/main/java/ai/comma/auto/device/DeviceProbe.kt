package ai.comma.auto.device

import ai.comma.auto.webrtc.RequestSigner
import ai.comma.auto.webrtc.WebrtcdApiClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory

/** Checks the one address it is given. It never searches the network and changes nothing on the comma. */
class DeviceProbe(
    private val accessKey: () -> String,
    private val streamPort: Int = WebrtcdApiClient.DEFAULT_PORT,
    private val filesPort: Int = CopypartyClient.DEFAULT_PORT,
    private val sshPort: Int = SshTransport.DEFAULT_PORT,
    private val timeoutMs: Int = 1500,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val sockets: SocketFactory = SocketFactory.getDefault(),
) {
    private enum class Port { OPEN, REFUSED, SILENT }

    suspend fun check(host: String): DeviceStatus = coroutineScope {
        val address = host.trim()
        if (runCatching { WebrtcdApiClient.formatHostForUrl(address) }.isFailure) {
            return@coroutineScope DeviceStatus(address, StreamState.UNREACHABLE)
        }
        val stream = async { checkStream(address) }
        val files = async { checkFiles(address) }
        val ssh = async { checkSsh(address) }
        val (streamPortState, streamState) = stream.await()
        val (filesPortState, filesOpen) = files.await()
        val (sshPortState, sshOn) = ssh.await()
        val answered = listOf(streamPortState, filesPortState, sshPortState).any { it != Port.SILENT }
        DeviceStatus(
            host = address,
            stream = streamState ?: if (answered) StreamState.NOT_STREAMING else StreamState.UNREACHABLE,
            filesOpenToNetwork = filesOpen,
            sshOn = sshOn,
        )
    }

    private suspend fun checkStream(host: String): Pair<Port, StreamState?> {
        val port = connect(host, streamPort) {}
        if (port != Port.OPEN) return port to null
        // A client of its own, so that lockedHost can only be about this check
        val api = WebrtcdApiClient(WebrtcdApiClient.httpClient(sockets), accessKey)
        val accepted = api.probeWebrtcdAsync(host, streamPort, timeoutMs)
        val keyMissing = RequestSigner.normalizeKey(accessKey()).isEmpty()
        return port to when {
            api.lockedHost != null -> if (keyMissing) StreamState.KEY_NEEDED else StreamState.WRONG_KEY
            accepted -> StreamState.STREAMING
            else -> StreamState.UNVERIFIED
        }
    }

    private suspend fun checkFiles(host: String): Pair<Port, Boolean> {
        val port = connect(host, filesPort) {}
        val open = port == Port.OPEN && CopypartyClient(filesPort, timeoutMs, io, sockets).isOpen(host)
        return port to open
    }

    private suspend fun checkSsh(host: String): Pair<Port, Boolean> {
        var sshOn = false
        val port = connect(host, sshPort) { socket ->
            val banner = ByteArray(SSH_BANNER.length)
            var read = 0
            while (read < banner.size) {
                val n = socket.getInputStream().read(banner, read, banner.size - read)
                if (n < 0) break
                read += n
            }
            sshOn = String(banner, 0, read, Charsets.US_ASCII) == SSH_BANNER
        }
        return port to sshOn
    }

    private suspend fun connect(host: String, port: Int, use: (Socket) -> Unit): Port = runInterruptible(io) {
        sockets.createSocket().use { socket ->
            try {
                socket.connect(InetSocketAddress(host.removeSurrounding("[", "]"), port), timeoutMs)
            } catch (e: IOException) {
                // A refusal is still an answer: the device is there and the port is closed
                val refused = generateSequence<Throwable>(e) { it.cause }.any { it.message.orEmpty().contains("refused", ignoreCase = true) }
                return@runInterruptible if (refused) Port.REFUSED else Port.SILENT
            }
            socket.soTimeout = timeoutMs
            runCatching { use(socket) }
            Port.OPEN
        }
    }

    private companion object {
        const val SSH_BANNER = "SSH-"
    }
}
