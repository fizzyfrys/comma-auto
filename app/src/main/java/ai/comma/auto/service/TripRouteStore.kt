package ai.comma.auto.service

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class RoutePoint(
    val lat: Double,
    val lon: Double,
    val speedMs: Double,
    val engaged: Boolean,
    val madsOnly: Boolean,
    val timestampMs: Long,
)

data class StoredTripRoute(
    val tripId: String,
    val startedAtMs: Long,
    val roadName: String,
    val modelName: String,
    val points: List<RoutePoint>,
)

/**
 * Privacy-gated GPS breadcrumb recorder & GPX 1.1 exporter.
 * Records only when [vehicleLocationEnabled] is opted in and purges all stored routes
 * immediately on [clearAll].
 */
class TripRouteStore(
    private val storeFile: File,
) {
    constructor(context: Context) : this(File(context.filesDir, "trip_routes.json"))

    private val lock = Any()
    private val activePoints = ArrayList<RoutePoint>(128)

    /** Doubles each time the active trip is thinned, so long drives stay within the point cap. */
    private var spacing = 1

    fun recordPoint(
        lat: Double,
        lon: Double,
        speedMs: Double,
        engaged: Boolean,
        madsOnly: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!lat.isFinite() || !lon.isFinite() || (lat == 0.0 && lon == 0.0)) return false
        synchronized(lock) {
            val last = activePoints.lastOrNull()
            if (last != null) {
                val dt = nowMs - last.timestampMs
                val dist = haversineMeters(last.lat, last.lon, lat, lon)
                val shouldKeep = (dt >= MIN_INTERVAL_MS * spacing && dist >= MIN_DISTANCE_M * spacing) ||
                    (dt >= HEARTBEAT_INTERVAL_MS * spacing && dist >= 3.0)
                if (!shouldKeep) return false
            }
            if (activePoints.size >= MAX_POINTS_PER_TRIP) {
                val thinned = activePoints.filterIndexed { i, _ -> i % 2 == 0 }
                activePoints.clear()
                activePoints.addAll(thinned)
                spacing *= 2
            }
            activePoints.add(
                RoutePoint(
                    lat = lat,
                    lon = lon,
                    speedMs = if (speedMs.isFinite()) speedMs.coerceAtLeast(0.0) else 0.0,
                    engaged = engaged,
                    madsOnly = madsOnly,
                    timestampMs = nowMs,
                ),
            )
            return true
        }
    }

    fun activePointCount(): Int = synchronized(lock) { activePoints.size }

    fun activePointsSnapshot(): List<RoutePoint> = synchronized(lock) { activePoints.toList() }

    /** Drops breadcrumbs of a trip too short to be saved so they cannot leak into the next one. */
    fun discardActive() {
        synchronized(lock) { clearActiveLocked() }
    }

    private fun clearActiveLocked() {
        activePoints.clear()
        spacing = 1
    }

    /** Saves the route, in place of an earlier one of the same trip. With [keepOpen] later points still belong to it. */
    fun finalizeTrip(tripId: String, roadName: String, modelName: String, keepOpen: Boolean = false): StoredTripRoute? {
        synchronized(lock) {
            if (activePoints.size < 2) {
                if (!keepOpen) clearActiveLocked()
                return null
            }
            val pts = activePoints.toList()
            if (!keepOpen) clearActiveLocked()
            val route = StoredTripRoute(
                tripId = tripId,
                startedAtMs = pts.first().timestampMs,
                roadName = roadName,
                modelName = modelName,
                points = pts,
            )
            val updated = (listOf(route) + loadLocked().filter { it.tripId != tripId }).take(MAX_STORED_ROUTES)
            saveLocked(updated)
            return route
        }
    }

    /** Adds routes that are not here yet. The active route is not touched. */
    fun merge(routes: List<StoredTripRoute>) = synchronized(lock) {
        saveLocked((loadLocked() + routes).distinctBy { it.tripId }.sortedByDescending { it.startedAtMs }.take(MAX_STORED_ROUTES))
    }

    /** Only reads the file under the lock: parsing takes long enough to hold up [recordPoint] during a drive. */
    fun listRoutes(): List<StoredTripRoute> = parseRoutes(synchronized(lock) { readLocked() })

    fun clearAll() {
        synchronized(lock) {
            clearActiveLocked()
            runCatching {
                if (storeFile.exists()) storeFile.delete()
            }
        }
    }

    fun exportGpx(tripId: String? = null): String {
        val route = synchronized(lock) {
            val saved = loadLocked()
            when {
                !tripId.isNullOrBlank() -> saved.firstOrNull { it.tripId == tripId }
                activePoints.size >= 2 -> StoredTripRoute(
                    tripId = "active_trip",
                    startedAtMs = activePoints.first().timestampMs,
                    roadName = "Active Drive",
                    modelName = "",
                    points = activePoints.toList(),
                )
                else -> saved.firstOrNull()
            }
        }
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<gpx version="1.1" creator="CommaAuto" xmlns="http://www.topografix.com/GPX/1/1">""")
        if (route != null && route.points.isNotEmpty()) {
            val title = route.roadName.ifBlank { route.tripId }
            sb.appendLine("  <metadata><name>${xmlEscape(title)}</name><time>${isoFmt.format(Date(route.startedAtMs))}</time></metadata>")
            sb.appendLine("  <trk>")
            sb.appendLine("    <name>${xmlEscape(title)}</name>")
            if (route.modelName.isNotBlank()) {
                sb.appendLine("    <desc>${xmlEscape("Model: ${route.modelName}")}</desc>")
            }
            sb.appendLine("    <trkseg>")
            for (pt in route.points) {
                sb.append("      <trkpt lat=\"")
                    .append(String.format(Locale.US, "%.6f", pt.lat))
                    .append("\" lon=\"")
                    .append(String.format(Locale.US, "%.6f", pt.lon))
                    .appendLine("\">")
                sb.appendLine("        <time>${isoFmt.format(Date(pt.timestampMs))}</time>")
                sb.appendLine("        <speed>${String.format(Locale.US, "%.2f", pt.speedMs)}</speed>")
                val stateTag = when {
                    pt.engaged -> "engaged"
                    pt.madsOnly -> "mads"
                    else -> "manual"
                }
                sb.appendLine("        <cmt>$stateTag</cmt>")
                sb.appendLine("      </trkpt>")
            }
            sb.appendLine("    </trkseg>")
            sb.appendLine("  </trk>")
        }
        sb.appendLine("</gpx>")
        return sb.toString()
    }

    fun buildRoutesJson(): String = synchronized(lock) {
        val routesArr = JSONArray()
        if (activePoints.size >= 2) {
            routesArr.put(
                encodeRoute(
                    StoredTripRoute(
                        tripId = "active",
                        startedAtMs = activePoints.first().timestampMs,
                        roadName = "Live Route",
                        modelName = "",
                        points = activePoints.toList(),
                    ),
                ),
            )
        }
        for (r in loadLocked().take(5)) {
            routesArr.put(encodeRoute(r))
        }
        JSONObject().apply {
            put("activeCount", activePoints.size)
            put("routes", routesArr)
        }.toString()
    }

    private fun loadLocked(): List<StoredTripRoute> = parseRoutes(readLocked())

    private fun readLocked(): String = runCatching { storeFile.readText() }.getOrDefault("")

    private fun parseRoutes(raw: String): List<StoredTripRoute> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                decodeRoute(obj)
            }
        }.getOrDefault(emptyList())
    }

    private fun saveLocked(routes: List<StoredTripRoute>) {
        val arr = JSONArray()
        for (r in routes) {
            arr.put(encodeRoute(r))
        }
        storeFile.writeSafely(arr.toString())
    }

    companion object {
        private const val MIN_INTERVAL_MS = 3_000L
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        private const val MIN_DISTANCE_M = 25.0
        internal const val MAX_POINTS_PER_TRIP = 600
        private const val MAX_STORED_ROUTES = 15

        internal fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val a = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(a), sqrt(1 - a))
            return r * c
        }

        private fun xmlEscape(text: String): String = text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

        internal fun encodeRoute(route: StoredTripRoute): JSONObject {
            val ptsArr = JSONArray()
            for (pt in route.points) {
                ptsArr.put(
                    JSONObject().apply {
                        put("lat", pt.lat)
                        put("lon", pt.lon)
                        put("speedMs", pt.speedMs)
                        put("engaged", pt.engaged)
                        put("madsOnly", pt.madsOnly)
                        put("ts", pt.timestampMs)
                    },
                )
            }
            return JSONObject().apply {
                put("tripId", route.tripId)
                put("startedAtMs", route.startedAtMs)
                put("roadName", route.roadName)
                put("modelName", route.modelName)
                put("points", ptsArr)
            }
        }

        internal fun decodeRoute(obj: JSONObject): StoredTripRoute? {
            val tripId = obj.shortText("tripId", "").trim()
            if (tripId.isEmpty()) return null
            val ptsArr = obj.optJSONArray("points") ?: JSONArray()
            val pts = (0 until ptsArr.length()).mapNotNull { pIdx ->
                val p = ptsArr.optJSONObject(pIdx) ?: return@mapNotNull null
                val lat = p.optDouble("lat", Double.NaN)
                val lon = p.optDouble("lon", Double.NaN)
                if (!lat.isFinite() || !lon.isFinite()) return@mapNotNull null
                RoutePoint(
                    lat = lat,
                    lon = lon,
                    speedMs = p.optDouble("speedMs", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    engaged = p.optBoolean("engaged", false),
                    madsOnly = p.optBoolean("madsOnly", false),
                    timestampMs = p.optLong("ts", 0L),
                )
            }
            if (pts.isEmpty()) return null
            return StoredTripRoute(
                tripId = tripId,
                startedAtMs = obj.optLong("startedAtMs", pts.first().timestampMs),
                roadName = obj.shortText("roadName", ""),
                modelName = obj.shortText("modelName", ""),
                points = pts,
            )
        }
    }
}
