package ai.comma.auto.device

import java.io.Closeable
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Answers each request with raw bytes, so tests can also send broken replies. */
class FakeHttpServer(private val answer: (Request, OutputStream) -> Unit) : Closeable {
    class Request(val method: String, val target: String, val headers: Map<String, String>)

    val requests = CopyOnWriteArrayList<Request>()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: SocketException) {
                    return@thread
                }
                thread(isDaemon = true) {
                    socket.use {
                        runCatching {
                            val reader = it.getInputStream().bufferedReader()
                            val (method, target) = (reader.readLine() ?: return@use).split(' ')
                            val headers = generateSequence { reader.readLine()?.ifEmpty { null } }
                                .associate { line -> line.substringBefore(':').lowercase() to line.substringAfter(':').trim() }
                            val request = Request(method, target, headers).also(requests::add)
                            answer(request, it.getOutputStream())
                            it.getOutputStream().flush()
                        }
                    }
                }
            }
        }
    }

    override fun close() = server.close()

    companion object {
        fun OutputStream.reply(status: String, body: ByteArray = ByteArray(0), vararg headers: String, length: Int = body.size) {
            val head = listOf("HTTP/1.1 $status", "Content-Length: $length", "Connection: close", *headers)
            write((head.joinToString("\r\n") + "\r\n\r\n").toByteArray())
            write(body)
        }
    }
}
