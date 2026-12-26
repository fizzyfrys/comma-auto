package ai.comma.auto.service

import ai.comma.auto.model.KM_TO_MILE
import kotlin.math.roundToInt

/** Totals over some trips. The demo is never saved as a trip, so it never counts. */
data class WeekStats(
    val drives: Int,
    val distanceMeters: Double,
    val assistedPercent: Int,
    val disengagements: Int,
) {
    val enoughForRate: Boolean get() = distanceMeters >= MIN_RATE_DISTANCE_M

    fun distance(metric: Boolean): Double = distanceMeters / 1000.0 * (if (metric) 1.0 else KM_TO_MILE)

    /** Null after so little driving that one disengagement would decide the result. */
    fun disengagementsPer100(metric: Boolean): Double? =
        if (enoughForRate) disengagements * 100.0 / distance(metric) else null

    companion object {
        const val MIN_RATE_DISTANCE_M = 50_000.0
    }
}

/** A road when [roadName] is known, otherwise a spot around [latitude] and [longitude]. */
data class StopPlace(
    val roadName: String,
    val latitude: Double?,
    val longitude: Double?,
    val times: Int,
    val stoppedItself: Int,
)

data class WeekSummary(
    val week: WeekStats,
    /** Null when the kept trips do not reach back that far. */
    val before: WeekStats?,
    /** False when trips from these 7 days may already have been deleted to make room. */
    val tripsComplete: Boolean,
    /** False when events from these 7 days are missing, so [places] may be too. */
    val eventsComplete: Boolean,
    val places: List<StopPlace>,
    /** Disengagements without a road name or a place this app may use. */
    val unplaced: Int,
) {
    companion object {
        const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
        private const val SPOT_RADIUS_M = 200.0
        private const val MAX_PLACES = 3
        private const val MIN_TIMES = 2
        private const val MIN_DRIVE_M = 50.0

        /** [trips] and [events] are everything kept, newest first. */
        fun of(trips: List<TripSessionRecord>, events: List<DriveEvent>, locationOn: Boolean, nowMs: Long): WeekSummary {
            val weekStart = nowMs - WEEK_MS
            val beforeStart = weekStart - WEEK_MS
            fun tripsReachBackTo(ms: Long) = trips.size < DriveInsightsRepository.MAX_TRIPS || trips.last().startedAtMs < ms
            val week = stats(trips.filter { it.startedAtMs in weekStart..nowMs })
            val stops = events.filter { it.type == DriveEventType.DISENGAGEMENT && it.timestampMs in weekStart..nowMs }
            val eventsReachBack = events.size < DriveEventRepository.MAX_EVENTS || events.last().timestampMs < weekStart
            return WeekSummary(
                week = week,
                before = if (tripsReachBackTo(beforeStart)) stats(trips.filter { it.startedAtMs in beforeStart until weekStart }) else null,
                tripsComplete = tripsReachBackTo(weekStart),
                // Trips keep their own count, so fewer events than that also means that some were cleared
                eventsComplete = eventsReachBack && stops.size >= week.disengagements,
                places = places(stops, locationOn),
                unplaced = stops.count { it.roadName.isBlank() && !(locationOn && it.latitude != null && it.longitude != null) },
            )
        }

        private fun stats(trips: List<TripSessionRecord>): WeekStats {
            val drives = trips.filter { it.distanceMeters >= MIN_DRIVE_M } // the car can also be on without going anywhere
            val seconds = drives.sumOf { it.durationSec }
            val assisted = drives.sumOf { it.engagedSec + it.madsLatSec }
            return WeekStats(
                drives = drives.size,
                distanceMeters = drives.sumOf { it.distanceMeters },
                assistedPercent = if (seconds > 0) (assisted * 100.0 / seconds).roundToInt().coerceIn(0, 100) else 0,
                disengagements = drives.sumOf { it.disengagements },
            )
        }

        private fun places(stops: List<DriveEvent>, locationOn: Boolean): List<StopPlace> {
            val (named, unnamed) = stops.partition { it.roadName.isNotBlank() }
            val roads = named.groupBy { it.roadName.trim() }.map { (road, group) -> place(road, null, group) }
            val spots = ArrayList<StopPlace>()
            var left = if (locationOn) unnamed.filter { it.latitude != null && it.longitude != null } else emptyList()
            while (left.isNotEmpty() && spots.size < MAX_PLACES) {
                val (center, group) = left.map { c -> c to left.filter { near(c, it) } }.maxBy { it.second.size }
                spots += place("", center, group)
                left = left - group.toSet()
            }
            return (roads + spots).filter { it.times >= MIN_TIMES }.sortedByDescending { it.times }.take(MAX_PLACES)
        }

        private fun place(road: String, center: DriveEvent?, group: List<DriveEvent>) =
            StopPlace(road, center?.latitude, center?.longitude, group.size, group.count { it.openpilotStoppedItself })

        private fun near(a: DriveEvent, b: DriveEvent): Boolean =
            TripRouteStore.haversineMeters(a.latitude!!, a.longitude!!, b.latitude!!, b.longitude!!) <= SPOT_RADIUS_M
    }
}
