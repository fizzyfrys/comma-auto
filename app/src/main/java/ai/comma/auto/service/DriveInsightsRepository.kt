package ai.comma.auto.service

import ai.comma.auto.model.KM_TO_MILE
import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar
import java.util.TimeZone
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

/**
 * Tracks weekly and lifetime driving stats locally from live openpilot telemetry.
 * Rolls over weekly counters automatically when the ISO week changes.
 */
class DriveInsightsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("comma_auto_insights", Context.MODE_PRIVATE)
    private val lock = Any()
    private var sessionCountedAsDrive = false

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
        }
    }

    fun markSessionEnded() {
        synchronized(lock) {
            sessionCountedAsDrive = false
        }
    }

    fun clearAll() {
        synchronized(lock) {
            sessionCountedAsDrive = false
            prefs.edit().clear().apply()
        }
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

    companion object {
        private const val MAX_SAMPLE_DT_SEC = 5.0
        private const val MIN_MOVING_SPEED_MS = 0.5

        private const val KEY_WEEK_KEY = "week_key"
        private const val KEY_WEEK_DRIVES = "week_drives"
        private const val KEY_WEEK_DISTANCE_M = "week_distance_m"
        private const val KEY_WEEK_DURATION_S = "week_duration_s"
        private const val KEY_WEEK_ENGAGED_S = "week_engaged_s"
        private const val KEY_LIFETIME_DRIVES = "lifetime_drives"
        private const val KEY_LIFETIME_DISTANCE_M = "lifetime_distance_m"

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
