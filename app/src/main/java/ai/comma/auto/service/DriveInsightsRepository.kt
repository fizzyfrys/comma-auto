package ai.comma.auto.service

import ai.comma.auto.model.KM_TO_MILE
import ai.comma.auto.model.LiveTripMetrics
import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class DriveInsightsSummary(
    val weekDrives: Int = 0,
    val weekDistanceMeters: Double = 0.0,
    val weekDurationSec: Long = 0L,
    val weekEngagedSec: Long = 0L,
    val lifetimeDrives: Int = 0,
    val lifetimeDistanceMeters: Double = 0.0,
) {
    val weekDistanceKm: Double get() = weekDistanceMeters / 1000.0
    val weekDistanceMiles: Double get() = weekDistanceKm * KM_TO_MILE
    val lifetimeDistanceKm: Double get() = lifetimeDistanceMeters / 1000.0
    val lifetimeDistanceMiles: Double get() = lifetimeDistanceKm * KM_TO_MILE
    val engagementPercent: Int
        get() = if (weekDurationSec > 0L) {
            ((weekEngagedSec.toDouble() / weekDurationSec.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
}

data class TripSessionRecord(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val distanceMeters: Double,
    val durationSec: Long,
    val engagedSec: Long,
    val maxSpeedMs: Double,
    val peakLatG: Double,
    val peakLongG: Double,
    val disengagements: Int,
    val bookmarks: Int,
    val maxTempC: Double,
    val roadName: String,
    val deviceName: String,
    val carBrand: String,
) {
    val distanceKm: Double get() = distanceMeters / 1000.0
    val distanceMiles: Double get() = distanceKm * KM_TO_MILE
    val engagementPercent: Int
        get() = if (durationSec > 0L) {
            ((engagedSec.toDouble() / durationSec.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
    val avgSpeedMs: Double
        get() = if (durationSec > 0L) distanceMeters / durationSec.toDouble() else 0.0
}

/**
 * Tracks weekly, lifetime, and per-session driving stats locally from live openpilot telemetry.
 * Rolls over weekly counters automatically when the ISO week changes.
 */
class DriveInsightsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("comma_auto_insights", Context.MODE_PRIVATE)
    private val lock = Any()
    private var sessionCountedAsDrive = false

    private var tripActive = false
    private var tripStartedAtMs = 0L
    private var tripDistanceMeters = 0.0
    private var tripDurationSec = 0.0
    private var tripEngagedSec = 0.0
    private var tripMaxSpeedMs = 0.0
    private var tripPeakLatG = 0.0
    private var tripPeakLongG = 0.0
    private var tripDisengagements = 0
    private var tripBookmarks = 0
    private var tripMaxTempC = 0.0
    private var tripDeviceName = ""
    private var tripCarBrand = ""
    private val tripRoadCounts = LinkedHashMap<String, Int>()

    fun summary(nowMs: Long = System.currentTimeMillis()): DriveInsightsSummary {
        synchronized(lock) {
            rolloverWeekIfNeededLocked(nowMs)
            return readSummaryLocked()
        }
    }

    fun recordLiveSample(
        vEgoMs: Double,
        engaged: Boolean,
        dtSec: Double,
        nowMs: Long = System.currentTimeMillis(),
        roadName: String = "",
        deviceName: String = "",
        carBrand: String = "",
        latG: Double = 0.0,
        longG: Double = 0.0,
        maxTempC: Double = 0.0,
    ) {
        if (!vEgoMs.isFinite() || !dtSec.isFinite() || dtSec <= 0.0 || dtSec > MAX_SAMPLE_DT_SEC) {
            return
        }
        synchronized(lock) {
            rolloverWeekIfNeededLocked(nowMs)

            var weekDrives = prefs.getInt(KEY_WEEK_DRIVES, 0)
            var lifetimeDrives = prefs.getInt(KEY_LIFETIME_DRIVES, 0)
            if (!sessionCountedAsDrive && vEgoMs >= MIN_MOVING_SPEED_MS) {
                sessionCountedAsDrive = true
                weekDrives++
                lifetimeDrives++
            }

            val distanceDelta = if (vEgoMs > 0.1) vEgoMs * dtSec else 0.0
            val weekDist = getDouble(KEY_WEEK_DISTANCE_M) + distanceDelta
            val lifeDist = getDouble(KEY_LIFETIME_DISTANCE_M) + distanceDelta
            val weekDur = getDouble(KEY_WEEK_DURATION_S) + dtSec
            val weekEng = getDouble(KEY_WEEK_ENGAGED_S) + if (engaged) dtSec else 0.0

            prefs.edit()
                .putInt(KEY_WEEK_DRIVES, weekDrives)
                .putInt(KEY_LIFETIME_DRIVES, lifetimeDrives)
                .putString(KEY_WEEK_DISTANCE_M, weekDist.toString())
                .putString(KEY_LIFETIME_DISTANCE_M, lifeDist.toString())
                .putString(KEY_WEEK_DURATION_S, weekDur.toString())
                .putString(KEY_WEEK_ENGAGED_S, weekEng.toString())
                .apply()

            if (!tripActive) {
                tripActive = true
                tripStartedAtMs = nowMs
            }
            tripDistanceMeters += distanceDelta
            tripDurationSec += dtSec
            if (engaged) tripEngagedSec += dtSec
            if (vEgoMs > tripMaxSpeedMs) tripMaxSpeedMs = vEgoMs
            if (latG.isFinite()) tripPeakLatG = max(tripPeakLatG, abs(latG))
            if (longG.isFinite()) tripPeakLongG = max(tripPeakLongG, abs(longG))
            if (maxTempC.isFinite() && maxTempC > tripMaxTempC) tripMaxTempC = maxTempC
            if (deviceName.isNotBlank()) tripDeviceName = deviceName
            if (carBrand.isNotBlank()) tripCarBrand = carBrand
            if (roadName.isNotBlank()) {
                tripRoadCounts[roadName] = (tripRoadCounts[roadName] ?: 0) + 1
            }
        }
    }

    fun currentTripMetrics(): LiveTripMetrics = synchronized(lock) {
        LiveTripMetrics(
            active = tripActive,
            distanceMeters = tripDistanceMeters,
            durationSec = tripDurationSec.roundToInt().toLong(),
            engagedSec = tripEngagedSec.roundToInt().toLong(),
            maxSpeedMs = tripMaxSpeedMs,
            peakLatG = tripPeakLatG,
            peakLongG = tripPeakLongG,
            disengagements = tripDisengagements,
            bookmarks = tripBookmarks,
        )
    }

    fun recordSessionDisengagement() {
        synchronized(lock) {
            if (tripActive) tripDisengagements++
        }
    }

    fun recordSessionBookmark() {
        synchronized(lock) {
            if (tripActive) tripBookmarks++
        }
    }

    fun markSessionEnded(nowMs: Long = System.currentTimeMillis()): TripSessionRecord? {
        synchronized(lock) {
            sessionCountedAsDrive = false
            val durLong = tripDurationSec.roundToInt().toLong()
            val record = if (tripActive && (tripDistanceMeters >= MIN_TRIP_SAVE_DISTANCE_M || durLong >= MIN_TRIP_SAVE_DURATION_SEC)) {
                val primaryRoad = tripRoadCounts.maxByOrNull { it.value }?.key.orEmpty()
                val created = TripSessionRecord(
                    id = "trip_${tripStartedAtMs}_$nowMs",
                    startedAtMs = tripStartedAtMs,
                    endedAtMs = nowMs.coerceAtLeast(tripStartedAtMs),
                    distanceMeters = tripDistanceMeters,
                    durationSec = durLong.coerceAtLeast(1L),
                    engagedSec = tripEngagedSec.roundToInt().toLong().coerceIn(0L, durLong.coerceAtLeast(1L)),
                    maxSpeedMs = tripMaxSpeedMs,
                    peakLatG = tripPeakLatG,
                    peakLongG = tripPeakLongG,
                    disengagements = tripDisengagements,
                    bookmarks = tripBookmarks,
                    maxTempC = tripMaxTempC,
                    roadName = primaryRoad,
                    deviceName = tripDeviceName,
                    carBrand = tripCarBrand,
                )
                val updated = listOf(created) + loadTripsLocked()
                saveTripsLocked(updated.take(MAX_TRIPS))
                created
            } else {
                null
            }
            resetTripLocked()
            return record
        }
    }

    fun listRecentTrips(limit: Int = MAX_TRIPS): List<TripSessionRecord> = synchronized(lock) {
        loadTripsLocked().take(limit.coerceAtLeast(0))
    }

    fun exportTripsCsv(isMetric: Boolean): String {
        val trips = listRecentTrips()
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        val distUnit = if (isMetric) "km" else "mi"
        val speedUnit = if (isMetric) "km/h" else "mph"
        val speedConv = if (isMetric) MS_TO_KPH else MS_TO_MPH
        val sb = StringBuilder()
        sb.appendLine("id,started,ended,distance_$distUnit,duration_sec,engaged_pct,max_speed_$speedUnit,peak_lat_g,peak_long_g,disengagements,bookmarks,max_temp_c,road,device,car")
        for (t in trips) {
            val dist = if (isMetric) t.distanceKm else t.distanceMiles
            val maxSpd = (t.maxSpeedMs * speedConv).roundToInt()
            sb.append(csvEscape(t.id)).append(',')
                .append(csvEscape(fmt.format(Date(t.startedAtMs)))).append(',')
                .append(csvEscape(fmt.format(Date(t.endedAtMs)))).append(',')
                .append(String.format(Locale.US, "%.2f", dist)).append(',')
                .append(t.durationSec).append(',')
                .append(t.engagementPercent).append(',')
                .append(maxSpd).append(',')
                .append(String.format(Locale.US, "%.2f", t.peakLatG)).append(',')
                .append(String.format(Locale.US, "%.2f", t.peakLongG)).append(',')
                .append(t.disengagements).append(',')
                .append(t.bookmarks).append(',')
                .append(String.format(Locale.US, "%.1f", t.maxTempC)).append(',')
                .append(csvEscape(t.roadName)).append(',')
                .append(csvEscape(t.deviceName)).append(',')
                .append(csvEscape(t.carBrand))
                .append('\n')
        }
        return sb.toString()
    }

    fun clearAll() {
        synchronized(lock) {
            sessionCountedAsDrive = false
            resetTripLocked()
            prefs.edit().clear().apply()
        }
    }

    private fun resetTripLocked() {
        tripActive = false
        tripStartedAtMs = 0L
        tripDistanceMeters = 0.0
        tripDurationSec = 0.0
        tripEngagedSec = 0.0
        tripMaxSpeedMs = 0.0
        tripPeakLatG = 0.0
        tripPeakLongG = 0.0
        tripDisengagements = 0
        tripBookmarks = 0
        tripMaxTempC = 0.0
        tripDeviceName = ""
        tripCarBrand = ""
        tripRoadCounts.clear()
    }

    private fun loadTripsLocked(): List<TripSessionRecord> {
        val raw = prefs.getString(KEY_RECENT_TRIPS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = obj.optString("id", "").trim()
                if (id.isEmpty()) return@mapNotNull null
                TripSessionRecord(
                    id = id,
                    startedAtMs = obj.optLong("startedAtMs", 0L),
                    endedAtMs = obj.optLong("endedAtMs", 0L),
                    distanceMeters = obj.optDouble("distanceMeters", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    durationSec = obj.optLong("durationSec", 0L),
                    engagedSec = obj.optLong("engagedSec", 0L),
                    maxSpeedMs = obj.optDouble("maxSpeedMs", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    peakLatG = obj.optDouble("peakLatG", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    peakLongG = obj.optDouble("peakLongG", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    disengagements = obj.optInt("disengagements", 0),
                    bookmarks = obj.optInt("bookmarks", 0),
                    maxTempC = obj.optDouble("maxTempC", 0.0).takeIf { it.isFinite() } ?: 0.0,
                    roadName = obj.optString("roadName", ""),
                    deviceName = obj.optString("deviceName", ""),
                    carBrand = obj.optString("carBrand", ""),
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun saveTripsLocked(trips: List<TripSessionRecord>) {
        val arr = JSONArray()
        for (t in trips) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("startedAtMs", t.startedAtMs)
                    put("endedAtMs", t.endedAtMs)
                    put("distanceMeters", t.distanceMeters)
                    put("durationSec", t.durationSec)
                    put("engagedSec", t.engagedSec)
                    put("maxSpeedMs", t.maxSpeedMs)
                    put("peakLatG", t.peakLatG)
                    put("peakLongG", t.peakLongG)
                    put("disengagements", t.disengagements)
                    put("bookmarks", t.bookmarks)
                    put("maxTempC", t.maxTempC)
                    put("roadName", t.roadName)
                    put("deviceName", t.deviceName)
                    put("carBrand", t.carBrand)
                },
            )
        }
        prefs.edit().putString(KEY_RECENT_TRIPS, arr.toString()).apply()
    }

    private fun rolloverWeekIfNeededLocked(nowMs: Long) {
        val currentKey = isoWeekKey(nowMs)
        val storedKey = prefs.getInt(KEY_WEEK_KEY, -1)
        if (storedKey != currentKey) {
            sessionCountedAsDrive = false
            prefs.edit()
                .putInt(KEY_WEEK_KEY, currentKey)
                .putInt(KEY_WEEK_DRIVES, 0)
                .putString(KEY_WEEK_DISTANCE_M, "0.0")
                .putString(KEY_WEEK_DURATION_S, "0.0")
                .putString(KEY_WEEK_ENGAGED_S, "0.0")
                .apply()
        }
    }

    private fun readSummaryLocked(): DriveInsightsSummary {
        return DriveInsightsSummary(
            weekDrives = prefs.getInt(KEY_WEEK_DRIVES, 0),
            weekDistanceMeters = getDouble(KEY_WEEK_DISTANCE_M),
            weekDurationSec = getDouble(KEY_WEEK_DURATION_S).toLong(),
            weekEngagedSec = getDouble(KEY_WEEK_ENGAGED_S).toLong(),
            lifetimeDrives = prefs.getInt(KEY_LIFETIME_DRIVES, 0),
            lifetimeDistanceMeters = getDouble(KEY_LIFETIME_DISTANCE_M),
        )
    }

    private fun getDouble(key: String): Double {
        return prefs.getString(key, null)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
    }

    private fun csvEscape(value: String): String {
        val escaped = value.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    companion object {
        private const val MAX_SAMPLE_DT_SEC = 5.0
        private const val MIN_MOVING_SPEED_MS = 0.5
        private const val MIN_TRIP_SAVE_DISTANCE_M = 50.0
        private const val MIN_TRIP_SAVE_DURATION_SEC = 10L
        private const val MAX_TRIPS = 50

        private const val KEY_WEEK_KEY = "week_key"
        private const val KEY_WEEK_DRIVES = "week_drives"
        private const val KEY_WEEK_DISTANCE_M = "week_distance_m"
        private const val KEY_WEEK_DURATION_S = "week_duration_s"
        private const val KEY_WEEK_ENGAGED_S = "week_engaged_s"
        private const val KEY_LIFETIME_DRIVES = "lifetime_drives"
        private const val KEY_LIFETIME_DISTANCE_M = "lifetime_distance_m"
        private const val KEY_RECENT_TRIPS = "recent_trips_json"

        internal fun isoWeekKey(timeMs: Long): Int {
            val cal = Calendar.getInstance(TimeZone.getDefault()).apply {
                firstDayOfWeek = Calendar.MONDAY
                minimalDaysInFirstWeek = 4
                timeInMillis = timeMs
            }
            return cal.get(Calendar.YEAR) * 100 + cal.get(Calendar.WEEK_OF_YEAR)
        }
    }
}
