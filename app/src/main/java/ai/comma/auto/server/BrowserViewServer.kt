package ai.comma.auto.server

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import android.graphics.Bitmap
import android.graphics.Canvas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Lightweight local-LAN HTTP + MJPEG server ("Browser View", inspired by CommaView)
 * so any car head-unit browser (e.g., Tesla) on the same LAN/hotspot can display Live View.
 */
class BrowserViewServer(
    private val port: Int = DEFAULT_PORT,
    private val snapshotProvider: () -> OpenpilotUiSnapshot,
    private val videoBitmapProvider: () -> Bitmap?,
    private val showBadgesProvider: () -> Boolean,
    private val ipAddressProvider: () -> String?,
    private val onLog: (String) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    var actualPort: Int = port
        private set

    fun isRunning(): Boolean = running.get()

    fun currentUrl(): String? {
        if (!running.get()) return null
        val ip = ipAddressProvider() ?: "127.0.0.1"
        return "http://$ip:$actualPort"
    }

    fun start(scope: CoroutineScope): String? {
        if (running.get()) return currentUrl()
        return try {
            val socket = ServerSocket(port).apply {
                reuseAddress = true
            }
            serverSocket = socket
            actualPort = socket.localPort
            running.set(true)

            acceptJob = scope.launch(Dispatchers.IO) {
                while (isActive && running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    launch(Dispatchers.IO) {
                        handleClient(client)
                    }
                }
            }
            val url = currentUrl()
            onLog("Browser View started at $url")
            url
        } catch (e: Throwable) {
            onLog("Browser View failed to start: ${e.message ?: e.javaClass.simpleName}")
            stop()
            null
        }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        if (wasRunning) {
            onLog("Browser View stopped")
        }
    }

    private suspend fun handleClient(client: Socket) {
        client.use { socket ->
            socket.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            while (true) {
                val header = reader.readLine() ?: break
                if (header.isEmpty()) break
            }

            val path = requestLine.split(" ").getOrNull(1)?.substringBefore('?') ?: "/"
            val out = socket.getOutputStream()

            when (path) {
                "/" -> {
                    val html = buildHtmlPage().toByteArray(StandardCharsets.UTF_8)
                    val hdr = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: text/html; charset=utf-8\r\n" +
                            "Content-Length: ${html.size}\r\n" +
                            "Cache-Control: no-store\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    out.write(hdr)
                    out.write(html)
                    out.flush()
                }
                "/api/state" -> {
                    val json = buildStateJson(snapshotProvider()).toByteArray(StandardCharsets.UTF_8)
                    val hdr = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${json.size}\r\n" +
                            "Cache-Control: no-store\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    out.write(hdr)
                    out.write(json)
                    out.flush()
                }
                "/stream.mjpg" -> {
                    val hdr = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                            "Cache-Control: no-store, no-cache\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    out.write(hdr)
                    out.flush()
                    streamMjpegFrames(out)
                }
                else -> {
                    val body = "Not Found".toByteArray(StandardCharsets.US_ASCII)
                    val hdr = (
                        "HTTP/1.1 404 Not Found\r\n" +
                            "Content-Type: text/plain\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(StandardCharsets.US_ASCII)
                    out.write(hdr)
                    out.write(body)
                    out.flush()
                }
            }
        }
    }

    private suspend fun streamMjpegFrames(out: java.io.OutputStream) {
        val renderer = OpenpilotCanvasRenderer()
        val frameBmp = Bitmap.createBitmap(STREAM_W, STREAM_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frameBmp)
        val jpegBuf = ByteArrayOutputStream(64 * 1024)
        try {
            while (running.get()) {
                val snap = snapshotProvider()
                val videoBmp = videoBitmapProvider()
                val badges = showBadgesProvider()
                renderer.render(
                    canvas = canvas,
                    width = STREAM_W,
                    height = STREAM_H,
                    visibleArea = null,
                    snapshot = snap,
                    videoBitmap = videoBmp,
                    showTelemetryBadges = badges,
                )
                jpegBuf.reset()
                frameBmp.compress(Bitmap.CompressFormat.JPEG, 78, jpegBuf)
                val bytes = jpegBuf.toByteArray()
                val partHdr = (
                    "--frame\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${bytes.size}\r\n\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
                out.write(partHdr)
                out.write(bytes)
                out.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                out.flush()
                delay(STREAM_FRAME_MS)
            }
        } catch (_: Throwable) {
            // Client disconnected or server stopped
        } finally {
            frameBmp.recycle()
        }
    }

    companion object {
        const val DEFAULT_PORT = 8088
        private const val STREAM_W = 960
        private const val STREAM_H = 540
        private const val STREAM_FRAME_MS = 83L

        fun buildStateJson(snapshot: OpenpilotUiSnapshot): String {
            return JSONObject().apply {
                put("phase", snapshot.phase.label)
                put("status", snapshot.status.name)
                put("speed", snapshot.displaySpeed.roundToInt())
                put("unit", if (snapshot.isMetric) "km/h" else "mph")
                put("setSpeed", if (snapshot.isCruiseSet) snapshot.setSpeed.roundToInt() else JSONObject.NULL)
                put("camera", snapshot.streamType.wireName)
                put("roadName", snapshot.roadName)
                put("speedLimit", snapshot.activeSpeedLimitMs?.let { (it * snapshot.speedConv).roundToInt() } ?: JSONObject.NULL)
                put("device", snapshot.friendlyDeviceName)
                put("videoFps", snapshot.videoFps)
                put("telemetryFps", snapshot.telemetryFps)
                put("stale", snapshot.telemetryStale)
            }.toString()
        }

        fun buildHtmlPage(): String = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>CommaAuto Browser View</title>
              <style>
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body { background: #07090e; color: #f4f7fb; font-family: system-ui, -apple-system, sans-serif; display: flex; flex-direction: column; height: 100vh; overflow: hidden; }
                header { display: flex; justify-content: space-between; align-items: center; padding: 10px 16px; background: #101520; border-bottom: 1px solid #222d40; }
                .title { font-weight: 700; letter-spacing: .3px; font-size: 15px; }
                .pill { background: #192233; border: 1px solid #2c3b57; border-radius: 999px; padding: 4px 12px; font-size: 13px; color: #80d8a6; }
                button { background: #00e5ff; color: #07090e; border: 0; border-radius: 999px; padding: 6px 14px; font-weight: 700; cursor: pointer; font-size: 13px; }
                main { flex: 1; display: flex; align-items: center; justify-content: center; background: #000; position: relative; }
                img { width: 100%; height: 100%; object-fit: contain; }
              </style>
            </head>
            <body>
              <header>
                <span class="title">CommaAuto Browser View</span>
                <span id="telemetry" class="pill">Connecting…</span>
                <button onclick="document.documentElement.requestFullscreen?.()">Fullscreen</button>
              </header>
              <main>
                <img src="/stream.mjpg" alt="CommaAuto Live View" />
              </main>
              <script>
                async function poll() {
                  try {
                    const r = await fetch('/api/state', { cache: 'no-store' });
                    const s = await r.json();
                    const road = s.roadName ? ' · ' + s.roadName : '';
                    document.getElementById('telemetry').textContent =
                      s.status + ' · ' + s.speed + ' ' + s.unit + road + ' (' + s.videoFps + ' fps)';
                  } catch (e) {}
                }
                setInterval(poll, 750);
                poll();
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
