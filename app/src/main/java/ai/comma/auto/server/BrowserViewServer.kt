package ai.comma.auto.server

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveInsightsSummary
import ai.comma.auto.service.TripSessionRecord
import android.graphics.Bitmap
import android.graphics.Canvas
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Local-LAN HTTP + MJPEG Cockpit server ("Browser View v2")
 * so any car head-unit browser (e.g., Tesla) or laptop on the same LAN/hotspot
 * can stream live HUD video, inspect G-force/trip/link telemetry & events,
 * download snapshots, and remotely control CommaAuto.
 */
class BrowserViewServer(
    private val port: Int = DEFAULT_PORT,
    private val snapshotProvider: () -> OpenpilotUiSnapshot,
    private val videoBitmapProvider: () -> Bitmap?,
    private val showBadgesProvider: () -> Boolean,
    private val ipAddressProvider: () -> String?,
    private val onAction: ((String) -> String?)? = null,
    private val onLog: (String) -> Unit = {},
    private val eventsProvider: () -> List<DriveEvent> = { emptyList() },
    private val tripsProvider: () -> List<TripSessionRecord> = { emptyList() },
    private val insightsProvider: () -> DriveInsightsSummary = { DriveInsightsSummary() },
    private val snapshotJpegProvider: (() -> ByteArray)? = null,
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
                path == "/api/events" -> {
                    val json = buildEventsJson(eventsProvider()).toByteArray(StandardCharsets.UTF_8)
                    writeResponse(out, "200 OK", "application/json; charset=utf-8", json)
                }
                path == "/api/trips" -> {
                    val json = buildTripsJson(insightsProvider(), tripsProvider()).toByteArray(StandardCharsets.UTF_8)
                    writeResponse(out, "200 OK", "application/json; charset=utf-8", json)
                }
                path == "/snapshot.jpg" -> {
                    val jpg = snapshotJpegProvider?.invoke() ?: renderFallbackSnapshotJpeg()
                    writeResponse(out, "200 OK", "image/jpeg", jpg)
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

    private fun renderFallbackSnapshotJpeg(): ByteArray {
        val renderer = OpenpilotCanvasRenderer()
        val bmp = Bitmap.createBitmap(STREAM_W, STREAM_H, Bitmap.Config.ARGB_8888)
        return try {
            renderer.render(
                canvas = Canvas(bmp),
                width = STREAM_W,
                height = STREAM_H,
                visibleArea = null,
                snapshot = snapshotProvider(),
                videoBitmap = videoBitmapProvider()?.takeUnless { it.isRecycled },
                showTelemetryBadges = showBadgesProvider(),
            )
            val baos = ByteArrayOutputStream(64 * 1024)
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, baos)
            baos.toByteArray()
        } finally {
            bmp.recycle()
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
                put("layout", snapshot.hudLayout.displayName)
                put("roadName", snapshot.roadName)
                put("speedLimit", snapshot.activeSpeedLimitMs?.let { (it * snapshot.speedConv).roundToInt() } ?: JSONObject.NULL)
                put("device", snapshot.friendlyDeviceName)
                put("videoFps", snapshot.videoFps)
                put("telemetryFps", snapshot.telemetryFps)
                put("rttMs", snapshot.linkStats.rttMs)
                put("bitrateKbps", snapshot.linkStats.videoBitrateKbps)
                put("linkQuality", snapshot.linkQuality.label)
                put("latG", ((snapshot.lateralG * 100.0).roundToInt() / 100.0))
                put("longG", ((snapshot.longitudinalG * 100.0).roundToInt() / 100.0))
                put("totalG", ((snapshot.totalG * 100.0).roundToInt() / 100.0))
                put("compass", snapshot.compassCardinal)
                put("tripDistanceMi", ((snapshot.liveTrip.distanceMiles * 100.0).roundToInt() / 100.0))
                put("tripDistanceKm", ((snapshot.liveTrip.distanceKm * 100.0).roundToInt() / 100.0))
                put("tripDurationSec", snapshot.liveTrip.durationSec)
                put("tripEngagementPct", snapshot.liveTrip.engagementPercent)
                put("leadGapSec", snapshot.leadTimeGapSec?.let { (it * 10.0).roundToInt() / 10.0 } ?: JSONObject.NULL)
                put("cpuTempC", snapshot.cpuTempC.roundToInt())
                put("leadDeparting", snapshot.leadDeparting)
                put("recording", snapshot.isRecording)
                put("stale", snapshot.telemetryStale)
            }.toString()
        }

        fun buildEventsJson(events: List<DriveEvent>): String {
            val arr = JSONArray()
            for (ev in events.take(25)) {
                arr.put(
                    JSONObject().apply {
                        put("id", ev.id)
                        put("timestampMs", ev.timestampMs)
                        put("type", ev.type.name)
                        put("label", ev.type.label)
                        put("title", ev.title)
                        put("detail", ev.detail)
                        put("roadName", ev.roadName)
                        put("speedMs", ev.speedMs)
                        put("clipId", ev.clipId ?: JSONObject.NULL)
                        put("clipOffsetSec", ev.clipOffsetSec)
                    },
                )
            }
            return arr.toString()
        }

        fun buildTripsJson(insights: DriveInsightsSummary, trips: List<TripSessionRecord>): String {
            val root = JSONObject()
            root.put(
                "weekSummary",
                JSONObject().apply {
                    put("drives", insights.weekDrives)
                    put("distanceMiles", String.format(Locale.US, "%.1f", insights.weekDistanceMiles).toDouble())
                    put("distanceKm", String.format(Locale.US, "%.1f", insights.weekDistanceKm).toDouble())
                    put("durationSec", insights.weekDurationSec)
                    put("engagementPct", insights.engagementPercent)
                },
            )
            val arr = JSONArray()
            for (t in trips.take(20)) {
                arr.put(
                    JSONObject().apply {
                        put("id", t.id)
                        put("startedAtMs", t.startedAtMs)
                        put("endedAtMs", t.endedAtMs)
                        put("distanceMiles", ((t.distanceMiles * 100.0).roundToInt() / 100.0))
                        put("distanceKm", ((t.distanceKm * 100.0).roundToInt() / 100.0))
                        put("durationSec", t.durationSec)
                        put("engagementPct", t.engagementPercent)
                        put("peakLatG", ((t.peakLatG * 100.0).roundToInt() / 100.0))
                        put("peakLongG", ((t.peakLongG * 100.0).roundToInt() / 100.0))
                        put("disengagements", t.disengagements)
                        put("bookmarks", t.bookmarks)
                        put("roadName", t.roadName)
                        put("deviceName", t.deviceName)
                    },
                )
            }
            root.put("trips", arr)
            return root.toString()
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
                .brand { display: flex; align-items: center; gap: 10px; }
                .title { font-weight: 700; letter-spacing: .3px; font-size: 15px; }
                .pill { background: #192233; border: 1px solid #2c3b57; border-radius: 999px; padding: 4px 12px; font-size: 12px; color: #80d8a6; font-weight: 600; }
                .actions { display: flex; flex-wrap: wrap; gap: 6px; }
                button, a.btn { background: #1b2434; color: #f4f7fb; border: 1px solid #2f3e58; border-radius: 999px; padding: 6px 11px; font-weight: 600; cursor: pointer; font-size: 12px; text-decoration: none; }
                button.primary { background: #00e5ff; color: #07090e; border: 0; font-weight: 700; }
                button.mark { border-color: #ffd54f; color: #ffd54f; }
                .workspace { flex: 1; display: flex; min-height: 0; }
                main { flex: 1; display: flex; align-items: center; justify-content: center; background: #000; position: relative; min-width: 0; }
                img { width: 100%; height: 100%; object-fit: contain; }
                aside { width: 300px; background: #0e131d; border-left: 1px solid #222d40; display: flex; flex-direction: column; gap: 10px; padding: 12px; overflow-y: auto; }
                aside.collapsed { display: none; }
                .card { background: #141b29; border: 1px solid #243047; border-radius: 12px; padding: 10px 12px; }
                .card h3 { font-size: 11px; text-transform: uppercase; letter-spacing: .7px; color: #9ba6b8; margin-bottom: 6px; }
                .kv { display: flex; justify-content: space-between; font-size: 12.5px; padding: 2px 0; }
                .kv .v { font-family: ui-monospace, monospace; font-weight: 700; color: #00e5ff; }
                .ev { font-size: 12px; padding: 6px 0; border-bottom: 1px solid #1e283b; }
                .ev:last-child { border-bottom: 0; }
                .ev .tag { color: #ffd54f; font-weight: 700; }
                @media (max-width: 820px) { aside { display: none; } }
              </style>
            </head>
            <body>
              <header>
                <div class="brand">
                  <span class="title">CommaAuto Browser View</span>
                  <span id="telemetry" class="pill">Connecting…</span>
                </div>
                <div class="actions">
                  <button onclick="sendAction('camera')">Camera</button>
                  <button onclick="sendAction('layout')">Layout</button>
                  <button onclick="sendAction('theme')">Theme</button>
                  <button onclick="sendAction('preset')">Preset</button>
                  <button class="mark" onclick="sendAction('bookmark')">★ Mark</button>
                  <a class="btn" href="/snapshot.jpg" target="_blank" onclick="sendAction('snapshot')">Snap</a>
                  <button id="recBtn" onclick="sendAction('record')">Record</button>
                  <button onclick="document.getElementById('cockpit').classList.toggle('collapsed')">Cockpit</button>
                  <button class="primary" onclick="document.documentElement.requestFullscreen?.()">Fullscreen</button>
                </div>
              </header>
              <div class="workspace">
                <main>
                  <img src="/stream.mjpg" alt="CommaAuto Live View" />
                </main>
                <aside id="cockpit">
                  <div class="card">
                    <h3>Live Telemetry</h3>
                    <div class="kv"><span>Status</span><span id="cStatus" class="v">–</span></div>
                    <div class="kv"><span>Road / Heading</span><span id="cRoad" class="v">–</span></div>
                    <div class="kv"><span>Lead Gap</span><span id="cGap" class="v">–</span></div>
                    <div class="kv"><span>G-Force (Lat/Long)</span><span id="cG" class="v">0.00 / 0.00G</span></div>
                  </div>
                  <div class="card">
                    <h3>Active Trip &amp; Link</h3>
                    <div class="kv"><span>Trip Distance</span><span id="cTrip" class="v">–</span></div>
                    <div class="kv"><span>Engaged</span><span id="cEng" class="v">–</span></div>
                    <div class="kv"><span>Link Quality</span><span id="cLink" class="v">–</span></div>
                    <div class="kv"><span>CPU Temp</span><span id="cTemp" class="v">–</span></div>
                  </div>
                  <div class="card">
                    <h3>Recent Events</h3>
                    <div id="cEvents"><div class="ev">Waiting for events…</div></div>
                  </div>
                </aside>
              </div>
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
                    const rtt = s.rttMs >= 0 ? ' · ' + s.rttMs + 'ms ' + s.linkQuality : '';
                    document.getElementById('telemetry').textContent =
                      s.status + ' · ' + s.speed + ' ' + s.unit + road + ' (' + s.videoFps + ' fps' + rtt + ')';
                    document.getElementById('recBtn').textContent = s.recording ? 'Stop REC' : 'Record';
                    document.getElementById('cStatus').textContent = s.status + ' · ' + s.speed + ' ' + s.unit;
                    document.getElementById('cRoad').textContent = (s.compass ? s.compass + ' · ' : '') + (s.roadName || '–');
                    document.getElementById('cGap').textContent = s.leadGapSec !== null ? s.leadGapSec + ' s' : 'Clear';
                    document.getElementById('cG').textContent = Number(s.latG).toFixed(2) + ' / ' + Number(s.longG).toFixed(2) + 'G';
                    const dist = s.unit === 'km/h' ? Number(s.tripDistanceKm).toFixed(1) + ' km' : Number(s.tripDistanceMi).toFixed(1) + ' mi';
                    document.getElementById('cTrip').textContent = dist;
                    document.getElementById('cEng').textContent = s.tripEngagementPct + '%';
                    document.getElementById('cLink').textContent = s.linkQuality + (s.rttMs >= 0 ? ' (' + s.rttMs + 'ms)' : '');
                    document.getElementById('cTemp').textContent = s.cpuTempC + '°C';
                  } catch (e) {}
                }
                async function pollEvents() {
                  try {
                    const r = await fetch('/api/events', { cache: 'no-store' });
                    const list = await r.json();
                    const box = document.getElementById('cEvents');
                    if (!list.length) {
                      box.innerHTML = '<div class="ev">No recorded events yet</div>';
                      return;
                    }
                    box.innerHTML = list.slice(0, 6).map(ev =>
                      '<div class="ev"><span class="tag">' + ev.label + '</span> · ' + ev.title + '<br><small>' + ev.detail + '</small></div>'
                    ).join('');
                  } catch (e) {}
                }
                setInterval(poll, 750);
                setInterval(pollEvents, 2500);
                poll();
                pollEvents();
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
