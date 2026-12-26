package ai.comma.auto.service

import ai.comma.auto.model.KM_TO_MILE
import ai.comma.auto.model.LiveTripMetrics
import ai.comma.auto.model.MS_TO_KPH
import ai.comma.auto.model.MS_TO_MPH
import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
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
    val madsLatSec: Long = 0L,
    val comfortScore: Int = 100,
    val drivingModel: String = "",
    val forkName: String = "",
) {
    val distanceKm: Double get() = distanceMeters / 1000.0
    val distanceMiles: Double get() = distanceKm * KM_TO_MILE
    val engagementPercent: Int
        get() = if (durationSec > 0L) {
            ((engagedSec.toDouble() / durationSec.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
    val madsPercent: Int
        get() = if (durationSec > 0L) {
            ((madsLatSec.toDouble() / durationSec.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
        } else {
            0
        }
    val assistedPercent: Int
        get() = if (durationSec > 0L) {
            (((engagedSec + madsLatSec).toDouble() / durationSec.toDouble()) * 100.0)
                .roundToInt()
                .coerceIn(0, 100)
        } else {
            0
        }
    val avgSpeedMs: Double
        get() = if (durationSec > 0L) distanceMeters / durationSec.toDouble() else 0.0
}

data class ModelShowdownEntry(
    val modelName: String,
    val forkName: String,
    val tripCount: Int,
    val totalDistanceMeters: Double,
    val avgEngagementPct: Int,
    val avgMadsPct: Int,
    val avgComfortScore: Int,
    val disengagementsPer100Mi: Double,
    val peakG: Double,
) {
    val totalDistanceKm: Double get() = totalDistanceMeters / 1000.0
    val totalDistanceMiles: Double get() = totalDistanceKm * KM_TO_MILE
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

    private var countersLoaded = false
    private var storedWeekKey: Int = -1
    private var storedWeekDrives: Int = 0
    private var storedLifetimeDrives: Int = 0
    private var storedWeekDist: Double = 0.0
    private var storedLifeDist: Double = 0.0
    private var storedWeekDur: Double = 0.0
    private var storedWeekEng: Double = 0.0
    private var lastPrefsFlushMs: Long = 0L
    private var dirtyPrefs: Boolean = false
    private var cachedTrips: List<TripSessionRecord>? = null

    private var cachedWeekKey: Int = -1
    private var cachedWeekStartMs: Long = 0L
    private var cachedWeekEndMs: Long = 0L

    private var tripActive = false
    private var tripStartedAtMs = 0L
    private var tripLastSampleMs = 0L

    /** Set once the open trip has been saved, so that saving it again replaces it. */
    private var tripSavedId: String? = null
    private var tripDistanceMeters = 0.0
    private var tripDurationSec = 0.0
    private var tripEngagedSec = 0.0
    private var tripMadsLatSec = 0.0
    private var tripComfortSum = 0.0
    private var tripComfortCount = 0
    private var tripMaxSpeedMs = 0.0
    private var tripPeakLatG = 0.0
    private var tripPeakLongG = 0.0
    private var tripDisengagements = 0
    private var tripBookmarks = 0
    private var tripMaxTempC = 0.0
    private var tripDeviceName = ""
    private var tripCarBrand = ""
    private var tripForkName = ""
    private val tripRoadCounts = LinkedHashMap<String, Int>()
    private val tripModelCounts = LinkedHashMap<String, Int>()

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
        madsLatOnly: Boolean = false,
        comfortScore: Int = 100,
        drivingModel: String = "",
        forkName: String = "",
    ) {
        if (!vEgoMs.isFinite() || !dtSec.isFinite() || dtSec <= 0.0 || dtSec > MAX_SAMPLE_DT_SEC) {
            return
        }
        synchronized(lock) {
            rolloverWeekIfNeededLocked(nowMs)

            var forceFlush = false
            if (!sessionCountedAsDrive && vEgoMs >= MIN_MOVING_SPEED_MS) {
                sessionCountedAsDrive = true
                storedWeekDrives++
                storedLifetimeDrives++
                forceFlush = true
            }

            val distanceDelta = if (vEgoMs > 0.1) vEgoMs * dtSec else 0.0
            storedWeekDist += distanceDelta
            storedLifeDist += distanceDelta
            storedWeekDur += dtSec
            if (engaged) storedWeekEng += dtSec
            dirtyPrefs = true
            flushCountersLocked(nowMs, force = forceFlush)

            if (!tripActive) {
                tripActive = true
                tripStartedAtMs = nowMs
            }
            tripLastSampleMs = nowMs
            tripDistanceMeters += distanceDelta
            tripDurationSec += dtSec
            if (engaged) {
                tripEngagedSec += dtSec
            } else if (madsLatOnly) {
                tripMadsLatSec += dtSec
            }
            tripComfortSum += comfortScore.coerceIn(0, 100)
            tripComfortCount++
            if (vEgoMs > tripMaxSpeedMs) tripMaxSpeedMs = vEgoMs
            if (latG.isFinite()) tripPeakLatG = max(tripPeakLatG, abs(latG))
            if (longG.isFinite()) tripPeakLongG = max(tripPeakLongG, abs(longG))
            if (maxTempC.isFinite() && maxTempC > tripMaxTempC) tripMaxTempC = maxTempC
            if (deviceName.isNotBlank()) tripDeviceName = deviceName
            if (carBrand.isNotBlank()) tripCarBrand = carBrand
            if (forkName.isNotBlank()) tripForkName = forkName
            if (roadName.isNotBlank()) {
                tripRoadCounts[roadName] = (tripRoadCounts[roadName] ?: 0) + 1
            }
            if (drivingModel.isNotBlank()) {
                tripModelCounts[drivingModel] = (tripModelCounts[drivingModel] ?: 0) + 1
            }
        }
    }

    fun currentTripMetrics(): LiveTripMetrics = synchronized(lock) {
        val avgComfort = if (tripComfortCount > 0) {
            (tripComfortSum / tripComfortCount.toDouble()).roundToInt().coerceIn(0, 100)
        } else {
            100
        }
        val primaryModel = tripModelCounts.maxByOrNull { it.value }?.key.orEmpty()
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
            madsLatSec = tripMadsLatSec.roundToInt().toLong(),
            comfortScore = avgComfort,
            drivingModel = primaryModel,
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

    /** Saves the trip. With [keepOpen] it is only saved in case the app is killed: new samples still belong to it. */
    fun markSessionEnded(nowMs: Long = System.currentTimeMillis(), keepOpen: Boolean = false): TripSessionRecord? {
        synchronized(lock) {
            ensureLoadedLocked()
            flushCountersLocked(nowMs, force = true)
            val durLong = tripDurationSec.roundToInt().toLong()
            val record = if (tripActive && (tripDistanceMeters >= MIN_TRIP_SAVE_DISTANCE_M || durLong >= MIN_TRIP_SAVE_DURATION_SEC)) {
                val primaryRoad = tripRoadCounts.maxByOrNull { it.value }?.key.orEmpty()
                val primaryModel = tripModelCounts.maxByOrNull { it.value }?.key.orEmpty()
                val avgComfort = if (tripComfortCount > 0) {
                    (tripComfortSum / tripComfortCount.toDouble()).roundToInt().coerceIn(0, 100)
                } else {
                    100
                }
                val safeDur = durLong.coerceAtLeast(1L)
                val engagedClamped = tripEngagedSec.roundToInt().toLong().coerceIn(0L, safeDur)
                val madsClamped = tripMadsLatSec.roundToInt().toLong().coerceIn(0L, (safeDur - engagedClamped).coerceAtLeast(0L))
                val created = TripSessionRecord(
                    id = tripSavedId ?: "trip_${tripStartedAtMs}_$nowMs",
                    startedAtMs = tripStartedAtMs,
                    endedAtMs = tripLastSampleMs.coerceAtLeast(tripStartedAtMs),
                    distanceMeters = tripDistanceMeters,
                    durationSec = safeDur,
                    engagedSec = engagedClamped,
                    maxSpeedMs = tripMaxSpeedMs,
                    peakLatG = tripPeakLatG,
                    peakLongG = tripPeakLongG,
                    disengagements = tripDisengagements,
                    bookmarks = tripBookmarks,
                    maxTempC = tripMaxTempC,
                    roadName = primaryRoad,
                    deviceName = tripDeviceName,
                    carBrand = tripCarBrand,
                    madsLatSec = madsClamped,
                    comfortScore = avgComfort,
                    drivingModel = primaryModel,
                    forkName = tripForkName,
                )
                val existing = cachedTrips ?: loadTripsLocked()
                val updated = (listOf(created) + existing.filter { it.id != created.id }).take(MAX_TRIPS)
                cachedTrips = updated
                saveTripsLocked(updated)
                tripSavedId = created.id
                created
            } else {
                null
            }
            if (!keepOpen) {
                sessionCountedAsDrive = false
                resetTripLocked()
            }
            return record
        }
    }

    /**
     * Adds trips from a backup that are not here yet. The lifetime totals become the larger of both, so restoring
     * twice changes nothing. An open trip goes on as before.
     */
    fun merge(trips: List<TripSessionRecord>, lifetimeDrives: Int, lifetimeDistanceMeters: Double) {
        synchronized(lock) {
            ensureLoadedLocked()
            val existing = cachedTrips ?: loadTripsLocked()
            val merged = (existing + trips).distinctBy { it.id }.sortedByDescending { it.startedAtMs }.take(MAX_TRIPS)
            cachedTrips = merged
            saveTripsLocked(merged)
            storedLifetimeDrives = max(storedLifetimeDrives, lifetimeDrives)
            storedLifeDist = max(storedLifeDist, lifetimeDistanceMeters)
            dirtyPrefs = true
            flushCountersLocked(System.currentTimeMillis(), force = true)
        }
    }

    fun listRecentTrips(limit: Int = MAX_TRIPS): List<TripSessionRecord> = synchronized(lock) {
        val list = cachedTrips ?: loadTripsLocked().also { cachedTrips = it }
        list.take(limit.coerceAtLeast(0))
    }

    fun computeModelLeaderboard(trips: List<TripSessionRecord> = listRecentTrips()): List<ModelShowdownEntry> {
        if (trips.isEmpty()) return emptyList()
        val grouped = trips.groupBy { t ->
            t.drivingModel.ifBlank { t.forkName.ifBlank { "openpilot" } }
        }
        return grouped.map { (modelName, items) ->
            val fork = items.firstOrNull { it.forkName.isNotBlank() }?.forkName ?: "openpilot"
            val totalDist = items.sumOf { it.distanceMeters }
            val totalDur = items.sumOf { it.durationSec }.coerceAtLeast(1L)
            val totalEng = items.sumOf { it.engagedSec }
            val totalMads = items.sumOf { it.madsLatSec }
            val avgEng = ((totalEng.toDouble() / totalDur.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
            val avgMads = ((totalMads.toDouble() / totalDur.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
            val weightedComfort = items.sumOf { it.comfortScore * it.durationSec.coerceAtLeast(1L) }.toDouble() / totalDur.toDouble()
            val totalDisengage = items.sumOf { it.disengagements }
            val totalMiles = (totalDist / 1000.0) * KM_TO_MILE
            val disPer100Mi = if (totalMiles >= 0.05) (totalDisengage.toDouble() / totalMiles) * 100.0 else 0.0
            val peakG = items.maxOfOrNull { max(it.peakLatG, it.peakLongG) } ?: 0.0
            ModelShowdownEntry(
                modelName = modelName,
                forkName = fork,
                tripCount = items.size,
                totalDistanceMeters = totalDist,
                avgEngagementPct = avgEng,
                avgMadsPct = avgMads,
                avgComfortScore = weightedComfort.roundToInt().coerceIn(0, 100),
                disengagementsPer100Mi = disPer100Mi,
                peakG = peakG,
            )
        }.sortedWith(
            compareByDescending<ModelShowdownEntry> { it.totalDistanceMeters }
                .thenByDescending { it.tripCount }
                .thenByDescending { it.avgComfortScore },
        )
    }

    fun exportTripsCsv(isMetric: Boolean): String {
        val trips = listRecentTrips()
        val distUnit = if (isMetric) "km" else "mi"
        val speedUnit = if (isMetric) "km/h" else "mph"
        val speedConv = if (isMetric) MS_TO_KPH else MS_TO_MPH
        val sb = StringBuilder()
        sb.appendLine("id,started,ended,distance_$distUnit,duration_sec,engaged_pct,max_speed_$speedUnit,peak_lat_g,peak_long_g,disengagements,bookmarks,max_temp_c,road,device,car,mads_sec,comfort_score,model,fork")
        for (t in trips) {
            val dist = if (isMetric) t.distanceKm else t.distanceMiles
            val maxSpd = (t.maxSpeedMs * speedConv).roundToInt()
            sb.append(csvEscape(t.id)).append(',')
                .append(csvEscape(CSV_UTC_FMT.format(Instant.ofEpochMilli(t.startedAtMs)))).append(',')
                .append(csvEscape(CSV_UTC_FMT.format(Instant.ofEpochMilli(t.endedAtMs)))).append(',')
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
                .append(csvEscape(t.carBrand)).append(',')
                .append(t.madsLatSec).append(',')
                .append(t.comfortScore).append(',')
                .append(csvEscape(t.drivingModel)).append(',')
                .append(csvEscape(t.forkName))
                .append('\n')
        }
        return sb.toString()
    }

    fun clearAll() {
        synchronized(lock) {
            sessionCountedAsDrive = false
            resetTripLocked()
            countersLoaded = true
            storedWeekKey = -1
            storedWeekDrives = 0
            storedLifetimeDrives = 0
            storedWeekDist = 0.0
            storedLifeDist = 0.0
            storedWeekDur = 0.0
            storedWeekEng = 0.0
            lastPrefsFlushMs = 0L
            dirtyPrefs = false
            cachedTrips = emptyList()
            prefs.edit().clear().apply()
        }
    }

    private fun ensureLoadedLocked() {
        if (countersLoaded) return
        storedWeekKey = prefs.getInt(KEY_WEEK_KEY, -1)
        storedWeekDrives = prefs.getInt(KEY_WEEK_DRIVES, 0)
        storedLifetimeDrives = prefs.getInt(KEY_LIFETIME_DRIVES, 0)
        storedWeekDist = getDouble(KEY_WEEK_DISTANCE_M)
        storedLifeDist = getDouble(KEY_LIFETIME_DISTANCE_M)
        storedWeekDur = getDouble(KEY_WEEK_DURATION_S)
        storedWeekEng = getDouble(KEY_WEEK_ENGAGED_S)
        countersLoaded = true
    }

    private fun flushCountersLocked(nowMs: Long, force: Boolean) {
        if (!dirtyPrefs) return
        if (!force && lastPrefsFlushMs != 0L && nowMs - lastPrefsFlushMs < PREFS_FLUSH_INTERVAL_MS) return
        lastPrefsFlushMs = nowMs
        dirtyPrefs = false
        prefs.edit()
            .putInt(KEY_WEEK_KEY, storedWeekKey)
            .putInt(KEY_WEEK_DRIVES, storedWeekDrives)
            .putInt(KEY_LIFETIME_DRIVES, storedLifetimeDrives)
            .putString(KEY_WEEK_DISTANCE_M, storedWeekDist.toString())
            .putString(KEY_LIFETIME_DISTANCE_M, storedLifeDist.toString())
            .putString(KEY_WEEK_DURATION_S, storedWeekDur.toString())
            .putString(KEY_WEEK_ENGAGED_S, storedWeekEng.toString())
            .apply()
    }

    private fun fastIsoWeekKeyLocked(nowMs: Long): Int {
        if (cachedWeekKey != -1 && nowMs in cachedWeekStartMs until cachedWeekEndMs) {
            return cachedWeekKey
        }
        val zdt = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault())
        val key = zdt.get(WeekFields.ISO.weekBasedYear()) * 100 + zdt.get(WeekFields.ISO.weekOfWeekBasedYear())
        val weekStart = zdt.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            .toLocalDate()
            .atStartOfDay(zdt.zone)
        val weekEnd = weekStart.plusWeeks(1)
        cachedWeekStartMs = weekStart.toInstant().toEpochMilli()
        cachedWeekEndMs = weekEnd.toInstant().toEpochMilli()
        cachedWeekKey = key
        return key
    }

    private fun resetTripLocked() {
        tripActive = false
        tripStartedAtMs = 0L
        tripLastSampleMs = 0L
        tripSavedId = null
        tripDistanceMeters = 0.0
        tripDurationSec = 0.0
        tripEngagedSec = 0.0
        tripMadsLatSec = 0.0
        tripComfortSum = 0.0
        tripComfortCount = 0
        tripMaxSpeedMs = 0.0
        tripPeakLatG = 0.0
        tripPeakLongG = 0.0
        tripDisengagements = 0
        tripBookmarks = 0
        tripMaxTempC = 0.0
        tripDeviceName = ""
        tripCarBrand = ""
        tripForkName = ""
        tripRoadCounts.clear()
        tripModelCounts.clear()
    }

    private fun loadTripsLocked(): List<TripSessionRecord> {
        val raw = prefs.getString(KEY_RECENT_TRIPS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                decodeTrip(obj)
            }
        }.getOrDefault(emptyList())
    }

    private fun saveTripsLocked(trips: List<TripSessionRecord>) {
        val arr = JSONArray()
        for (t in trips) {
            arr.put(encodeTrip(t))
        }
        prefs.edit().putString(KEY_RECENT_TRIPS, arr.toString()).apply()
    }

    private fun rolloverWeekIfNeededLocked(nowMs: Long) {
        ensureLoadedLocked()
        val currentKey = fastIsoWeekKeyLocked(nowMs)
        if (storedWeekKey != currentKey) {
            sessionCountedAsDrive = false
            storedWeekKey = currentKey
            storedWeekDrives = 0
            storedWeekDist = 0.0
            storedWeekDur = 0.0
            storedWeekEng = 0.0
            dirtyPrefs = true
            flushCountersLocked(nowMs, force = true)
        }
    }

    private fun readSummaryLocked(): DriveInsightsSummary {
        return DriveInsightsSummary(
            weekDrives = storedWeekDrives,
            weekDistanceMeters = storedWeekDist,
            weekDurationSec = storedWeekDur.toLong(),
            weekEngagedSec = storedWeekEng.toLong(),
            lifetimeDrives = storedLifetimeDrives,
            lifetimeDistanceMeters = storedLifeDist,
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
        private const val PREFS_FLUSH_INTERVAL_MS = 5_000L
        internal const val MAX_TRIPS = 50

        private const val KEY_WEEK_KEY = "week_key"
        private const val KEY_WEEK_DRIVES = "week_drives"
        private const val KEY_WEEK_DISTANCE_M = "week_distance_m"
        private const val KEY_WEEK_DURATION_S = "week_duration_s"
        private const val KEY_WEEK_ENGAGED_S = "week_engaged_s"
        private const val KEY_LIFETIME_DRIVES = "lifetime_drives"
        private const val KEY_LIFETIME_DISTANCE_M = "lifetime_distance_m"
        private const val KEY_RECENT_TRIPS = "recent_trips_json"

        private val CSV_UTC_FMT: DateTimeFormatter = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .withZone(ZoneOffset.UTC)

        internal fun isoWeekKey(timeMs: Long): Int {
            val zdt = Instant.ofEpochMilli(timeMs).atZone(ZoneId.systemDefault())
            return zdt.get(WeekFields.ISO.weekBasedYear()) * 100 + zdt.get(WeekFields.ISO.weekOfWeekBasedYear())
        }

        internal fun encodeTrip(t: TripSessionRecord): JSONObject = JSONObject().apply {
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
            put("madsLatSec", t.madsLatSec)
            put("comfortScore", t.comfortScore)
            put("drivingModel", t.drivingModel)
            put("forkName", t.forkName)
        }

        internal fun decodeTrip(obj: JSONObject): TripSessionRecord? {
            val id = obj.shortText("id", "").trim()
            if (id.isEmpty()) return null
            return TripSessionRecord(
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
                roadName = obj.shortText("roadName", ""),
                deviceName = obj.shortText("deviceName", ""),
                carBrand = obj.shortText("carBrand", ""),
                madsLatSec = obj.optLong("madsLatSec", 0L),
                comfortScore = obj.optInt("comfortScore", 100).coerceIn(0, 100),
                drivingModel = obj.shortText("drivingModel", ""),
                forkName = obj.shortText("forkName", ""),
            )
        }
    }
}
