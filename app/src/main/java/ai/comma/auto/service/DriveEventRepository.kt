package ai.comma.auto.service

import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.roundToInt

enum class DriveEventType(val label: String, val badgeColor: Int) {
    MANUAL_BOOKMARK("Bookmark", 0xFFFFD54F.toInt()),
    DISENGAGEMENT("Disengage", 0xFFFF9A3C.toInt()),
    CRITICAL_ALERT("Critical Alert", 0xFFFF5252.toInt()),
    BLINDSPOT_CONFLICT("Blind-Spot", 0xFFFF7043.toInt()),
    ROAD_EDGE_BLOCK("Edge Block", 0xFFFF7043.toInt()),
    CLOSING_FAST("Closing Fast", 0xFFFF5252.toInt()),
    HARD_BRAKE("Hard Brake", 0xFFE53935.toInt()),
    STEER_SATURATED("Steer Sat", 0xFFFFB74D.toInt()),
    THERMAL_WARNING("Thermal", 0xFFFF6E40.toInt()),
    LEAD_DEPARTED("Lead Moved", 0xFF0DF87A.toInt()),
}

data class DriveEvent(
    val id: String,
    val timestampMs: Long,
    val type: DriveEventType,
    val title: String,
    val detail: String,
    val speedMs: Double,
    val roadName: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val clipId: String? = null,
    val clipOffsetSec: Int = 0,
)

/**
 * Persists a rolling timeline of driving bookmarks and automated openpilot/safety events
 * locally as JSON and supports CSV/JSON export with optional location redaction.
 */
class DriveEventRepository(
    private val storeFile: File,
    private val writer: Executor = Executor { it.run() },
) {
    /** Events come from the main thread and from the stream, and neither may wait for the disk. */
    constructor(context: Context) : this(File(context.filesDir, "drive_events.json"), Executors.newSingleThreadExecutor())

    /** Taken before [lock] and only to write, so that nobody who reads waits for the disk. */
    private val fileLock = Any()
    private val lock = Any()
    private var cachedEvents: List<DriveEvent>? = null

    fun addEvent(event: DriveEvent): DriveEvent {
        synchronized(lock) { cachedEvents = kept(listOf(event) + getOrLoadLocked()) }
        saveLater()
        return event
    }

    /** Writes what is newest by then, so an older list can never replace a newer one. */
    private fun saveLater() = writer.execute {
        synchronized(fileLock) {
            val newest = synchronized(lock) { cachedEvents } ?: return@execute
            runCatching { save(newest) }.onFailure { Log.w("DriveEvents", "Could not save the events", it) }
        }
    }

    /** Adds what is not here yet. What is already here stays as it is. */
    fun merge(events: List<DriveEvent>) = synchronized(fileLock) {
        synchronized(lock) {
            val merged = kept((getOrLoadLocked() + events).distinctBy { it.id })
            save(merged)
            cachedEvents = merged
        }
    }

    /** The newest of each kind, newest first, so that warnings cannot push out marks or what the weekly summary needs. */
    private fun kept(events: List<DriveEvent>): List<DriveEvent> {
        val sorted = events.sortedByDescending { it.timestampMs }
        val recentMs = (sorted.firstOrNull() ?: return emptyList()).timestampMs - 2 * WeekSummary.WEEK_MS
        return sorted.groupBy {
            when {
                it.type == DriveEventType.MANUAL_BOOKMARK -> MAX_MARKS
                it.type == DriveEventType.DISENGAGEMENT && it.timestampMs >= recentMs -> MAX_RECENT_DISENGAGEMENTS
                else -> MAX_OTHER_EVENTS
            }
        }.flatMap { (limit, group) -> group.take(limit) }.sortedByDescending { it.timestampMs }
    }

    fun listEvents(typeFilter: Set<DriveEventType>? = null): List<DriveEvent> = synchronized(lock) {
        val all = getOrLoadLocked()
        if (typeFilter.isNullOrEmpty()) all else all.filter { it.type in typeFilter }
    }

    fun eventsForClip(clipId: String): List<DriveEvent> = synchronized(lock) {
        if (clipId.isBlank()) return emptyList()
        getOrLoadLocked().filter { it.clipId == clipId }.sortedBy { it.clipOffsetSec }
    }

    fun deleteEvent(id: String): Boolean {
        synchronized(lock) {
            val current = getOrLoadLocked()
            val filtered = current.filterNot { it.id == id }
            if (filtered.size == current.size) return false
            cachedEvents = filtered
        }
        saveLater()
        return true
    }

    fun clearAll() {
        synchronized(lock) { cachedEvents = emptyList() }
        saveLater()
    }

    fun exportCsv(isMetric: Boolean, includeLocation: Boolean = false): String {
        val events = listEvents()
        val speedUnit = if (isMetric) "km/h" else "mph"
        val conv = if (isMetric) MS_TO_KPH else MS_TO_MPH
        val sb = StringBuilder()
        sb.appendLine("id,timestamp,type,title,detail,speed_$speedUnit,road,latitude,longitude,clip_id,clip_offset_sec")
        for (ev in events) {
            val speed = (ev.speedMs * conv).roundToInt()
            val latStr = if (includeLocation && ev.latitude != null) String.format(Locale.US, "%.6f", ev.latitude) else ""
            val lonStr = if (includeLocation && ev.longitude != null) String.format(Locale.US, "%.6f", ev.longitude) else ""
            sb.append(csvEscape(ev.id)).append(',')
                .append(csvEscape(CSV_UTC_FMT.format(Instant.ofEpochMilli(ev.timestampMs)))).append(',')
                .append(csvEscape(ev.type.name)).append(',')
                .append(csvEscape(ev.title)).append(',')
                .append(csvEscape(ev.detail)).append(',')
                .append(speed).append(',')
                .append(csvEscape(ev.roadName)).append(',')
                .append(latStr).append(',')
                .append(lonStr).append(',')
                .append(csvEscape(ev.clipId.orEmpty())).append(',')
                .append(ev.clipOffsetSec)
                .append('\n')
        }
        return sb.toString()
    }

    fun exportJson(includeLocation: Boolean = false): String {
        val arr = JSONArray()
        for (ev in listEvents()) {
            arr.put(encodeEvent(ev, includeLocation))
        }
        return arr.toString(2)
    }

    private fun getOrLoadLocked(): List<DriveEvent> {
        return cachedEvents ?: loadLocked().sortedByDescending { it.timestampMs }.also {
            cachedEvents = it
        }
    }

    private fun loadLocked(): List<DriveEvent> {
        if (!storeFile.exists()) return emptyList()
        return runCatching {
            val raw = storeFile.readText()
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                decodeEvent(obj)
            }
        }.getOrDefault(emptyList())
    }

    private fun save(events: List<DriveEvent>) {
        val arr = JSONArray()
        for (ev in events) {
            arr.put(encodeEvent(ev, includeLocation = true))
        }
        storeFile.writeSafely(arr.toString())
    }

    private fun csvEscape(value: String): String {
        val escaped = value.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    companion object {
        const val MAX_MARKS = 1000
        const val MAX_RECENT_DISENGAGEMENTS = 400
        const val MAX_OTHER_EVENTS = 200
        private val CSV_UTC_FMT: DateTimeFormatter = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .withZone(ZoneOffset.UTC)

        internal fun encodeEvent(ev: DriveEvent, includeLocation: Boolean): JSONObject {
            return JSONObject().apply {
                put("id", ev.id)
                put("timestampMs", ev.timestampMs)
                put("type", ev.type.name)
                put("title", ev.title)
                put("detail", ev.detail)
                put("speedMs", ev.speedMs)
                put("roadName", ev.roadName)
                if (includeLocation && ev.latitude != null && ev.longitude != null) {
                    put("latitude", ev.latitude)
                    put("longitude", ev.longitude)
                }
                if (!ev.clipId.isNullOrEmpty()) {
                    put("clipId", ev.clipId)
                    put("clipOffsetSec", ev.clipOffsetSec)
                }
            }
        }

        internal fun decodeEvent(obj: JSONObject): DriveEvent? {
            val id = obj.shortText("id", "").trim()
            val typeStr = obj.optString("type", "")
            val type = runCatching { DriveEventType.valueOf(typeStr) }.getOrNull() ?: return null
            if (id.isEmpty()) return null
            val hasLat = obj.has("latitude") && !obj.isNull("latitude")
            val hasLon = obj.has("longitude") && !obj.isNull("longitude")
            val clipId = obj.shortText("clipId", "").takeIf { it.isNotEmpty() }
            return DriveEvent(
                id = id,
                timestampMs = obj.optLong("timestampMs", 0L),
                type = type,
                title = obj.shortText("title", type.label),
                detail = obj.shortText("detail", ""),
                speedMs = obj.optDouble("speedMs", 0.0).takeIf { it.isFinite() } ?: 0.0,
                roadName = obj.shortText("roadName", ""),
                latitude = if (hasLat) obj.optDouble("latitude").takeIf { it.isFinite() } else null,
                longitude = if (hasLon) obj.optDouble("longitude").takeIf { it.isFinite() } else null,
                clipId = clipId,
                clipOffsetSec = obj.optInt("clipOffsetSec", 0),
            )
        }
    }
}
