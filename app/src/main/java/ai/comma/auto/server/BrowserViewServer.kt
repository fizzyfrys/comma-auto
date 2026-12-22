package ai.comma.auto.server

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveInsightsSummary
import ai.comma.auto.service.TripSessionRecord
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Local-LAN HTTP + MJPEG Cockpit server ("Browser View v3")
 * so any car head-unit browser (e.g., Tesla) or laptop on the same LAN/hotspot
 * can stream live HUD video, inspect sunnypilot/comfort/G-force/trip/link telemetry,
 * view Model Showdown and offline GPS route traces, download GPX/snapshots, and control CommaAuto.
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
    private val modelsJsonProvider: () -> String = { "[]" },
    private val routesJsonProvider: () -> String = { """{"activeCount":0,"routes":[]}""" },
    private val gpxProvider: () -> String = { "" },
    /** When set, every request must carry this key (`?k=` once, then a cookie). */
    private val accessKey: String? = null,
) {
    private val running = AtomicBoolean(false)
    private val startLock = Any()
    private val mjpegClients = AtomicInteger(0)
    private val activeClients = ConcurrentHashMap.newKeySet<Socket>()
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    var actualPort: Int = port
        private set

    fun isRunning(): Boolean = running.get()

    fun currentUrl(): String? {
        if (!running.get()) return null
        return baseUrl() + if (accessKey != null) "/?k=$accessKey" else ""
    }

    private fun baseUrl(): String = "http://${ipAddressProvider() ?: "127.0.0.1"}:$actualPort"

    private fun isAuthorized(query: String, cookies: String): Boolean {
        val expected = accessKey ?: return true
        val fromCookie = cookies.split(';').map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE_NAME=") }?.substringAfter('=')
        return listOfNotNull(extractQueryParam(query, "k")?.trim()?.uppercase(Locale.US), fromCookie)
            .any { MessageDigest.isEqual(it.toByteArray(), expected.toByteArray()) }
    }

    fun start(scope: CoroutineScope): String? = synchronized(startLock) {
        if (!running.compareAndSet(false, true)) return@synchronized currentUrl()
        return@synchronized try {
            val socket = ServerSocket(port).apply {
                reuseAddress = true
            }
            serverSocket = socket
            actualPort = socket.localPort

            acceptJob = scope.launch(Dispatchers.IO) {
                while (isActive && running.get()) {
                    val client = try {
                        socket.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    launch(Dispatchers.IO) {
                        // One bad client must never cancel the accept loop or crash the app.
                        try {
                            handleClient(client)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IOException) {
                            // Idle preconnect timed out, or the browser went away mid-response.
                        } catch (e: Exception) {
                            onLog("Browser View request failed: ${e.message ?: e.javaClass.simpleName}")
                        }
                    }
                }
            }
            val url = currentUrl()
            onLog("Browser View started at ${baseUrl()}") // without the key: this log is shared in support reports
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
        val snapshot = activeClients.toList()
        activeClients.clear()
        for (client in snapshot) {
            runCatching { client.close() }
        }
        if (wasRunning) {
            onLog("Browser View stopped")
        }
    }

    private suspend fun handleClient(client: Socket) {
        activeClients.add(client)
        try {
            client.use { socket ->
                socket.soTimeout = 10_000
                val input = BufferedInputStream(socket.getInputStream(), 4096)
                val out = socket.getOutputStream()
                val requestLine = try {
                    readBoundedLine(input, MAX_REQUEST_LINE_LEN) ?: return
                } catch (_: IllegalArgumentException) {
                    writeResponse(out, "414 URI Too Long", "text/plain", "Request Line Too Long".toByteArray(StandardCharsets.US_ASCII))
                    return
                }
                var headerCount = 0
                var cookies = ""
                while (true) {
                    val header = try {
                        readBoundedLine(input, MAX_REQUEST_LINE_LEN) ?: break
                    } catch (_: IllegalArgumentException) {
                        writeResponse(out, "431 Request Header Fields Too Large", "text/plain", "Header Too Large".toByteArray(StandardCharsets.US_ASCII))
                        return
                    }
                    if (header.isEmpty()) break
                    if (header.startsWith("Cookie:", ignoreCase = true)) cookies = header.substringAfter(':')
                    headerCount++
                    if (headerCount > MAX_HEADERS) {
                        writeResponse(out, "431 Request Header Fields Too Large", "text/plain", "Too Many Headers".toByteArray(StandardCharsets.US_ASCII))
                        return
                    }
                }

                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0).orEmpty()
                val target = parts.getOrNull(1) ?: "/"
                val path = target.substringBefore('?')
                val query = target.substringAfter('?', "")

                if (!isAuthorized(query, cookies)) {
                    writeResponse(out, "401 Unauthorized", "text/html; charset=utf-8", KEY_PAGE.toByteArray(StandardCharsets.UTF_8))
                    return
                }

                when {
                    path == "/" -> {
                        writeResponse(
                            out, "200 OK", "text/html; charset=utf-8", buildHtmlPage().toByteArray(StandardCharsets.UTF_8),
                            extraHeaders = accessKey?.let {
                                "Set-Cookie: $COOKIE_NAME=$it; Path=/; Max-Age=31536000; HttpOnly; SameSite=Strict\r\n"
                            }.orEmpty(),
                        )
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
                    path == "/api/models" -> {
                        val json = modelsJsonProvider().toByteArray(StandardCharsets.UTF_8)
                        writeResponse(out, "200 OK", "application/json; charset=utf-8", json)
                    }
                    path == "/api/routes" -> {
                        val json = routesJsonProvider().toByteArray(StandardCharsets.UTF_8)
                        writeResponse(out, "200 OK", "application/json; charset=utf-8", json)
                    }
                    path == "/api/trip.gpx" -> {
                        val gpx = gpxProvider().ifBlank {
                            """<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="CommaAuto"></gpx>"""
                        }.toByteArray(StandardCharsets.UTF_8)
                        writeResponse(out, "200 OK", "application/gpx+xml; charset=utf-8", gpx)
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
                        if (mjpegClients.incrementAndGet() > MAX_MJPEG_CLIENTS) {
                            mjpegClients.decrementAndGet()
                            writeResponse(out, "503 Service Unavailable", "text/plain", "Too many streams".toByteArray(StandardCharsets.US_ASCII))
                            return
                        }
                        try {
                            val hdr = (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                                    "Cache-Control: no-store, no-cache\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(StandardCharsets.US_ASCII)
                            out.write(hdr)
                            out.flush()
                            streamMjpegFrames(out)
                        } finally {
                            mjpegClients.decrementAndGet()
                        }
                    }
                    else -> {
                        writeResponse(out, "404 Not Found", "text/plain", "Not Found".toByteArray(StandardCharsets.US_ASCII))
                    }
                }
            }
        } finally {
            activeClients.remove(client)
        }
    }

    private fun readBoundedLine(input: InputStream, maxLen: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') {
                    sb.setLength(sb.length - 1)
                }
                return sb.toString()
            }
            if (sb.length >= maxLen) {
                throw IllegalArgumentException("HTTP line exceeds $maxLen characters")
            }
            sb.append(b.toChar())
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

    private fun writeResponse(
        out: OutputStream,
        status: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: String = "",
    ) {
        val hdr = (
            "HTTP/1.1 $status\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                extraHeaders +
                "Connection: close\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        out.write(hdr)
        out.write(body)
        out.flush()
    }

    private class ExposedByteArrayOutputStream(size: Int) : ByteArrayOutputStream(size) {
        val rawBuffer: ByteArray get() = buf
        val length: Int get() = count
    }

    private suspend fun streamMjpegFrames(out: OutputStream) {
        val renderer = OpenpilotCanvasRenderer()
        val frameBmp = Bitmap.createBitmap(STREAM_W, STREAM_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frameBmp)
        val jpegBuf = ExposedByteArrayOutputStream(64 * 1024)
        val crlfBytes = "\r\n".toByteArray(StandardCharsets.US_ASCII)
        try {
            while (running.get()) {
                val frameStartMs = SystemClock.elapsedRealtime()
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
                val size = jpegBuf.length
                val partHdr = (
                    "--frame\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: $size\r\n\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
                out.write(partHdr)
                out.write(jpegBuf.rawBuffer, 0, size)
                out.write(crlfBytes)
                out.flush()
                val elapsedMs = SystemClock.elapsedRealtime() - frameStartMs
                delay((STREAM_FRAME_MS - elapsedMs).coerceAtLeast(1L))
            }
        } catch (_: Throwable) {
            // Client disconnected or server stopped
        } finally {
            frameBmp.recycle()
        }
    }

    companion object {
        private const val COOKIE_NAME = "commaauto"
        private val KEY_PAGE = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>CommaAuto</title>
              <style>
                body { background: #0b0f14; color: #fff; font: 18px system-ui, sans-serif; display: grid; place-items: center; min-height: 100vh; margin: 0; }
                input, button { font: inherit; padding: 12px; border-radius: 8px; border: 1px solid #3a4654; }
              </style>
            </head>
            <body>
              <form action="/">
                <p><label for="k">Enter the key shown in CommaAuto on the phone</label></p>
                <input id="k" name="k" autocomplete="off" autocapitalize="characters" required autofocus />
                <button>Open</button>
              </form>
            </body>
            </html>
        """.trimIndent()

        const val DEFAULT_PORT = 8088
        private const val STREAM_W = 960
        private const val STREAM_H = 540
        private const val STREAM_FRAME_MS = 83L
        private const val MAX_REQUEST_LINE_LEN = 4096
        private const val MAX_HEADERS = 64
        private const val MAX_MJPEG_CLIENTS = 4

        private fun extractQueryParam(query: String, key: String): String? {
            if (query.isEmpty()) return null
            for (pair in query.split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0 && pair.substring(0, eq) == key) {
                    val raw = pair.substring(eq + 1)
                    return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrElse { raw }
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
                put("leadTtcSec", snapshot.leadTtcSec?.let { (it * 10.0).roundToInt() / 10.0 } ?: JSONObject.NULL)
                put("standstillSec", snapshot.standstillDurationSec)
                put("comfortScore", snapshot.comfortScore)
                put("comfortLabel", snapshot.comfortLabel)
                put("dashcamBufferSec", snapshot.dashcamBufferSec)
                put("tripMadsPct", snapshot.liveTrip.let { if (it.durationSec > 0L) ((it.madsLatSec.toDouble() / it.durationSec.toDouble()) * 100.0).roundToInt() else 0 })
                put("tripAssistedPct", snapshot.liveTrip.assistedPercent)
                put("cpuTempC", snapshot.cpuTempC.roundToInt())
                put("leadDeparting", snapshot.leadDeparting)
                put("recording", snapshot.isRecording)
                put("stale", snapshot.telemetryStale)
                put(
                    "sunnypilot",
                    JSONObject().apply {
                        put("detected", snapshot.sunnypilotDetected)
                        put("madsEnabled", snapshot.madsEnabled)
                        put("madsActive", snapshot.madsActive)
                        put("madsState", snapshot.madsState)
                        put("sccVActive", snapshot.scc.visionActive)
                        put("sccVTargetKph", snapshot.scc.visionTargetKph ?: JSONObject.NULL)
                        put("sccMActive", snapshot.scc.mapActive)
                        put("sccMTargetKph", snapshot.scc.mapTargetKph ?: JSONObject.NULL)
                        put("icbmState", snapshot.icbm.state)
                        put("blendfulTrust", (snapshot.blendful.trust * 100.0).roundToInt())
                        put("edgeBlock", snapshot.isRoadEdgeBlockedLeft || snapshot.isRoadEdgeBlockedRight)
                        put("greenLightAlert", snapshot.greenLightAlert)
                        put("modelName", snapshot.activeDrivingModelLabel)
                        put("runner", snapshot.spModel.runner)
                        put("nnlcModel", snapshot.spModel.nnlcModelName)
                    },
                )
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
                        put("madsPct", t.madsPercent)
                        put("comfortScore", t.comfortScore)
                        put("drivingModel", t.drivingModel)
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
              <title>CommaAuto Cockpit v3</title>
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
                button.sunny { border-color: #00c8ff; color: #00e5ff; }
                .workspace { flex: 1; display: flex; min-height: 0; }
                main { flex: 1; display: flex; align-items: center; justify-content: center; background: #000; position: relative; min-width: 0; }
                img { width: 100%; height: 100%; object-fit: contain; }
                aside { width: 320px; background: #0e131d; border-left: 1px solid #222d40; display: flex; flex-direction: column; gap: 10px; padding: 12px; overflow-y: auto; }
                aside.collapsed { display: none; }
                .card { background: #141b29; border: 1px solid #243047; border-radius: 12px; padding: 10px 12px; }
                .card h3 { font-size: 11px; text-transform: uppercase; letter-spacing: .7px; color: #9ba6b8; margin-bottom: 6px; }
                .kv { display: flex; justify-content: space-between; font-size: 12.5px; padding: 2px 0; gap: 8px; }
                .kv .v { font-family: ui-monospace, monospace; font-weight: 700; color: #00e5ff; text-align: right; }
                .ev { font-size: 12px; padding: 6px 0; border-bottom: 1px solid #1e283b; }
                .ev:last-child { border-bottom: 0; }
                .ev .tag { color: #ffd54f; font-weight: 700; }
                #routeCanvas { width: 100%; height: 120px; background: #090d14; border: 1px solid #1e283b; border-radius: 8px; margin-top: 4px; display: block; }
                @media (max-width: 820px) { aside { display: none; } }
              </style>
            </head>
            <body>
              <header>
                <div class="brand">
                  <span class="title">CommaAuto Cockpit v3</span>
                  <span id="telemetry" class="pill">Connecting…</span>
                </div>
                <div class="actions">
                  <button onclick="sendAction('camera')">Camera</button>
                  <button onclick="sendAction('layout')">Layout</button>
                  <button onclick="sendAction('theme')">Theme</button>
                  <button onclick="sendAction('preset')">Preset</button>
                  <button class="sunny" onclick="sendAction('preset_sunny')">Sunny</button>
                  <button onclick="sendAction('scenario')">Scenario</button>
                  <button class="mark" onclick="sendAction('bookmark')">★ Mark</button>
                  <a class="btn" href="/snapshot.jpg" target="_blank" onclick="sendAction('snapshot')">Snap</a>
                  <button id="loopBtn" class="sunny" onclick="sendAction('save_loop')">Save 20s</button>
                  <a class="btn" href="/api/trip.gpx" download="comma-trip.gpx">GPX</a>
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
                    <div class="kv"><span>Lead Gap / TTC</span><span id="cGap" class="v">–</span></div>
                    <div class="kv"><span>Ride Comfort</span><span id="cComfort" class="v">100 SMOOTH</span></div>
                    <div class="kv"><span>G-Force (Lat/Long)</span><span id="cG" class="v">0.00 / 0.00G</span></div>
                  </div>
                  <div class="card">
                    <h3>sunnypilot &amp; Model</h3>
                    <div class="kv"><span>Fork / Model</span><span id="cSpModel" class="v">–</span></div>
                    <div class="kv"><span>MADS / ICBM</span><span id="cSpMads" class="v">–</span></div>
                    <div class="kv"><span>SCC-V / SCC-M</span><span id="cSpScc" class="v">–</span></div>
                    <div class="kv"><span>Blendful / NNLC</span><span id="cSpBlend" class="v">–</span></div>
                  </div>
                  <div class="card">
                    <h3>Active Trip &amp; Link</h3>
                    <div class="kv"><span>Trip Distance</span><span id="cTrip" class="v">–</span></div>
                    <div class="kv"><span>Assisted / Engaged</span><span id="cEng" class="v">–</span></div>
                    <div class="kv"><span>Link / Temp</span><span id="cLink" class="v">–</span></div>
                  </div>
                  <div class="card">
                    <h3>Model Showdown</h3>
                    <div id="cModels"><div class="ev">Collecting model stats…</div></div>
                  </div>
                  <div class="card">
                    <h3>Route Trace (Opt-In GPS)</h3>
                    <canvas id="routeCanvas" width="290" height="120"></canvas>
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
                    document.getElementById('loopBtn').textContent = s.dashcamBufferSec > 0 ? ('Save ' + s.dashcamBufferSec + 's') : 'Save 20s';
                    document.getElementById('cStatus').textContent = s.status + ' · ' + s.speed + ' ' + s.unit;
                    document.getElementById('cRoad').textContent = (s.compass ? s.compass + ' · ' : '') + (s.roadName || '–');
                    const gapStr = s.leadGapSec !== null ? s.leadGapSec + 's' : 'Clear';
                    const ttcStr = s.leadTtcSec !== null ? (' / TTC ' + s.leadTtcSec + 's') : '';
                    document.getElementById('cGap').textContent = gapStr + ttcStr;
                    document.getElementById('cComfort').textContent = s.comfortScore + '/100 ' + s.comfortLabel;
                    document.getElementById('cG').textContent = Number(s.latG).toFixed(2) + ' / ' + Number(s.longG).toFixed(2) + 'G';
                    const sp = s.sunnypilot || {};
                    const fork = sp.detected ? 'sunnypilot' : 'openpilot';
                    document.getElementById('cSpModel').textContent = fork + ' · ' + (sp.modelName || '–');
                    const madsTxt = sp.madsActive ? 'MADS ACTIVE' : (sp.madsEnabled ? sp.madsState : 'Off');
                    document.getElementById('cSpMads').textContent = madsTxt + (sp.icbmState && sp.icbmState !== 'inactive' ? (' · ICBM ' + sp.icbmState) : '');
                    const sccTxt = sp.sccVActive ? 'SCC-V On' : (sp.sccMActive ? 'SCC-M On' : 'Standby');
                    document.getElementById('cSpScc').textContent = sccTxt + (sp.greenLightAlert ? ' · GREEN' : '');
                    document.getElementById('cSpBlend').textContent = (sp.blendfulTrust || 0) + '%' + (sp.nnlcModel ? (' · ' + sp.nnlcModel) : '');
                    const dist = s.unit === 'km/h' ? Number(s.tripDistanceKm).toFixed(1) + ' km' : Number(s.tripDistanceMi).toFixed(1) + ' mi';
                    document.getElementById('cTrip').textContent = dist;
                    document.getElementById('cEng').textContent = s.tripAssistedPct + '% (' + s.tripEngagementPct + '% ENG)';
                    document.getElementById('cLink').textContent = s.linkQuality + (s.rttMs >= 0 ? (' ' + s.rttMs + 'ms') : '') + ' · ' + s.cpuTempC + '°C';
                  } catch (e) {}
                }
                async function pollModels() {
                  try {
                    const r = await fetch('/api/models', { cache: 'no-store' });
                    const list = await r.json();
                    const box = document.getElementById('cModels');
                    box.textContent = '';
                    if (!list.length) {
                      const empty = document.createElement('div');
                      empty.className = 'ev';
                      empty.textContent = 'No completed model drives yet';
                      box.appendChild(empty);
                      return;
                    }
                    list.slice(0, 4).forEach(m => {
                      const row = document.createElement('div');
                      row.className = 'ev';
                      const tag = document.createElement('span');
                      tag.className = 'tag';
                      tag.textContent = String(m.modelName || '');
                      row.appendChild(tag);
                      row.appendChild(document.createTextNode(' · ' + m.distanceMiles + ' mi'));
                      row.appendChild(document.createElement('br'));
                      const sm = document.createElement('small');
                      sm.textContent = m.assistedPct + '% ast · C' + m.avgComfortScore + ' · ' + m.disengagementsPer100Mi + ' dis/100mi';
                      row.appendChild(sm);
                      box.appendChild(row);
                    });
                  } catch (e) {}
                }
                async function pollRoutes() {
                  try {
                    const r = await fetch('/api/routes', { cache: 'no-store' });
                    const data = await r.json();
                    const canvas = document.getElementById('routeCanvas');
                    const ctx = canvas.getContext('2d');
                    ctx.clearRect(0, 0, canvas.width, canvas.height);
                    const routes = data.routes || [];
                    if (!routes.length || !routes[0].points || routes[0].points.length < 2) {
                      ctx.fillStyle = '#6f7c91';
                      ctx.font = '11px system-ui';
                      ctx.fillText('GPS trace idle (enable opt-in)', 14, 62);
                      return;
                    }
                    const pts = routes[0].points;
                    let minLat = 90, maxLat = -90, minLon = 180, maxLon = -180;
                    for (const p of pts) {
                      minLat = Math.min(minLat, p.lat); maxLat = Math.max(maxLat, p.lat);
                      minLon = Math.min(minLon, p.lon); maxLon = Math.max(maxLon, p.lon);
                    }
                    const dLat = Math.max(0.0005, maxLat - minLat);
                    const dLon = Math.max(0.0005, maxLon - minLon);
                    const pad = 12, w = canvas.width - pad * 2, h = canvas.height - pad * 2;
                    ctx.lineWidth = 2.5;
                    for (let i = 1; i < pts.length; i++) {
                      const p0 = pts[i - 1], p1 = pts[i];
                      const x0 = pad + ((p0.lon - minLon) / dLon) * w;
                      const y0 = canvas.height - pad - ((p0.lat - minLat) / dLat) * h;
                      const x1 = pad + ((p1.lon - minLon) / dLon) * w;
                      const y1 = canvas.height - pad - ((p1.lat - minLat) / dLat) * h;
                      ctx.strokeStyle = p1.engaged ? '#80d8a6' : (p1.madsOnly ? '#00e5ff' : '#7b8798');
                      ctx.beginPath(); ctx.moveTo(x0, y0); ctx.lineTo(x1, y1); ctx.stroke();
                    }
                  } catch (e) {}
                }
                async function pollEvents() {
                  try {
                    const r = await fetch('/api/events', { cache: 'no-store' });
                    const list = await r.json();
                    const box = document.getElementById('cEvents');
                    box.textContent = '';
                    if (!list.length) {
                      const empty = document.createElement('div');
                      empty.className = 'ev';
                      empty.textContent = 'No recorded events yet';
                      box.appendChild(empty);
                      return;
                    }
                    list.slice(0, 6).forEach(ev => {
                      const row = document.createElement('div');
                      row.className = 'ev';
                      const tag = document.createElement('span');
                      tag.className = 'tag';
                      tag.textContent = String(ev.label ?? '');
                      row.appendChild(tag);
                      row.appendChild(document.createTextNode(' · ' + String(ev.title ?? '')));
                      row.appendChild(document.createElement('br'));
                      const detail = document.createElement('small');
                      detail.textContent = String(ev.detail ?? '');
                      row.appendChild(detail);
                      box.appendChild(row);
                    });
                  } catch (e) {}
                }
                setInterval(poll, 750);
                setInterval(pollEvents, 2500);
                setInterval(pollModels, 5000);
                setInterval(pollRoutes, 3000);
                poll(); pollEvents(); pollModels(); pollRoutes();
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
