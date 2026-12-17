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
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Lightweight local-LAN HTTP + MJPEG server ("Browser View", inspired by CommaView)
 * so any car head-unit browser (e.g., Tesla) on the same LAN/hotspot can view and control Live View.
 */
class BrowserViewServer(
    private val port: Int = DEFAULT_PORT,
    private val snapshotProvider: () -> OpenpilotUiSnapshot,
    private val videoBitmapProvider: () -> Bitmap?,
    private val showBadgesProvider: () -> Boolean,
    private val ipAddressProvider: () -> String?,
    private val onAction: ((String) -> String?)? = null,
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

            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val target = parts.getOrNull(1) ?: "/"
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "")
            val out = socket.getOutputStream()

            when {
                path == "/" -> {
                    writeResponse(out, "200 OK", "text/html; charset=utf-8", buildHtmlPage().toByteArray(StandardCharsets.UTF_8))
                }
                path == "/api/state" -> {
                    val json = buildStateJson(snapshotProvider()).toByteArray(StandardCharsets.UTF_8)
                    writeResponse(out, "200 OK", "application/json; charset=utf-8", json)
                }
                path == "/api/action" && (method == "POST" || method == "GET") -> {
                    val cmd = extractQueryParam(query, "cmd")
                    val result = cmd?.let { onAction?.invoke(it) }
                    val resp = JSONObject().apply {
                        put("ok", result != null)
                        put("cmd", cmd ?: "")
                        put("result", result ?: "unsupported")
                    }.toString()
                    val status = if (result != null) "200 OK" else "400 Bad Request"
                    writeResponse(out, status, "application/json; charset=utf-8", resp.toByteArray(StandardCharsets.UTF_8))
                }
                path == "/stream.mjpg" -> {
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
                    writeResponse(out, "404 Not Found", "text/plain", "Not Found".toByteArray(StandardCharsets.US_ASCII))
                }
            }
        }
    }

    private fun writeResponse(out: OutputStream, status: String, contentType: String, body: ByteArray) {
        val hdr = (
            "HTTP/1.1 $status\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Connection: close\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        out.write(hdr)
        out.write(body)
        out.flush()
    }

    private suspend fun streamMjpegFrames(out: OutputStream) {
        val renderer = OpenpilotCanvasRenderer()
        val frameBmp = Bitmap.createBitmap(STREAM_W, STREAM_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frameBmp)
        val jpegBuf = ByteArrayOutputStream(64 * 1024)
        try {
            while (running.get()) {
                val snap = snapshotProvider()
                val videoBmp = videoBitmapProvider()?.takeUnless { it.isRecycled }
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

        private fun extractQueryParam(query: String, key: String): String? {
            if (query.isEmpty()) return null
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0 && pair.substring(0, eq) == key) {
                    return pair.substring(eq + 1)
                }
            }
            return null
        }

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
                put("rttMs", snapshot.linkStats.rttMs)
                put("bitrateKbps", snapshot.linkStats.videoBitrateKbps)
                put("recording", snapshot.isRecording)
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
                header { display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; align-items: center; padding: 10px 14px; background: #101520; border-bottom: 1px solid #222d40; }
                .title { font-weight: 700; letter-spacing: .3px; font-size: 15px; }
                .pill { background: #192233; border: 1px solid #2c3b57; border-radius: 999px; padding: 4px 12px; font-size: 13px; color: #80d8a6; }
                .actions { display: flex; flex-wrap: wrap; gap: 6px; }
                button { background: #1b2434; color: #f4f7fb; border: 1px solid #2f3e58; border-radius: 999px; padding: 6px 12px; font-weight: 600; cursor: pointer; font-size: 12px; }
                button.primary { background: #00e5ff; color: #07090e; border: 0; font-weight: 700; }
                main { flex: 1; display: flex; align-items: center; justify-content: center; background: #000; position: relative; }
                img { width: 100%; height: 100%; object-fit: contain; }
              </style>
            </head>
            <body>
              <header>
                <span class="title">CommaAuto Browser View</span>
                <span id="telemetry" class="pill">Connecting…</span>
                <div class="actions">
                  <button onclick="sendAction('camera')">Camera</button>
                  <button onclick="sendAction('layout')">Layout</button>
                  <button onclick="sendAction('theme')">Theme</button>
                  <button id="recBtn" onclick="sendAction('record')">Record</button>
                  <button class="primary" onclick="document.documentElement.requestFullscreen?.()">Fullscreen</button>
                </div>
              </header>
              <main>
                <img src="/stream.mjpg" alt="CommaAuto Live View" />
              </main>
              <script>
                async function sendAction(cmd) {
                  try {
                    await fetch('/api/action?cmd=' + encodeURIComponent(cmd), { method: 'POST' });
                    poll();
                  } catch (e) {}
                }
                async function poll() {
                  try {
                    const r = await fetch('/api/state', { cache: 'no-store' });
                    const s = await r.json();
                    const road = s.roadName ? ' · ' + s.roadName : '';
                    const rtt = s.rttMs >= 0 ? ' · ' + s.rttMs + 'ms' : '';
                    document.getElementById('telemetry').textContent =
                      s.status + ' · ' + s.speed + ' ' + s.unit + road + ' (' + s.videoFps + ' fps' + rtt + ')';
                    document.getElementById('recBtn').textContent = s.recording ? 'Stop REC' : 'Record';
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
