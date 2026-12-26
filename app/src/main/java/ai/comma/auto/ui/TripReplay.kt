package ai.comma.auto.ui

import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.RoutePoint
import ai.comma.auto.service.TripRouteStore
import ai.comma.auto.service.TripSessionRecord
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

internal enum class WhoDrove { OPENPILOT, STEERING_ONLY, DRIVER, OPENPILOT_JUST_STOPPED }

internal val RoutePoint.whoDrove: WhoDrove
    get() = when {
        engaged -> WhoDrove.OPENPILOT
        madsOnly -> WhoDrove.STEERING_ONLY
        else -> WhoDrove.DRIVER
    }

internal data class ReplaySpot(val lat: Double, val lon: Double)

internal data class ReplayMoment(val spot: ReplaySpot, val speedMs: Double, val who: WhoDrove)

internal data class ClipMoment(val clip: RecordedClip, val offsetSec: Int)

/** One trip with everything saved about it. Events and clips carry no trip id, so they are matched by time. */
internal class TripReplay(
    trip: TripSessionRecord,
    route: List<RoutePoint>,
    allEvents: List<DriveEvent>,
    allClips: List<RecordedClip>,
) {
    // An event can fall just outside the trip's first and last sample.
    private val tripTime = (trip.startedAtMs - EDGE_MS)..(trip.endedAtMs + EDGE_MS)

    /** Empty unless there is enough to draw. */
    val points: List<RoutePoint> = route.filter { it.timestampMs in tripTime }.sortedBy { it.timestampMs }
        .takeIf { it.size >= 2 }.orEmpty()
    val events: List<DriveEvent> = allEvents.filter { it.timestampMs in tripTime }.sortedBy { it.timestampMs }

    private val times = points.map { it.timestampMs } + events.map { it.timestampMs }
    val startMs: Long = minOf(trip.startedAtMs, times.minOrNull() ?: Long.MAX_VALUE)
    val endMs: Long = maxOf(trip.endedAtMs, times.maxOrNull() ?: Long.MIN_VALUE, startMs + 1_000L)

    val clips: List<RecordedClip> = allClips.filter { clip ->
        (clip.createdAtMs <= endMs && clip.endMs > startMs) || events.any { it.clipId == clip.id }
    }

    /** The store keeps a point every 3 to 15 s. Only a full route is thinned, which spreads its points out. */
    private val gapMs: Long = if (points.size < TripRouteStore.MAX_POINTS_PER_TRIP / 2) {
        MIN_GAP_MS
    } else {
        val usual = points.zipWithNext { a, b -> b.timestampMs - a.timestampMs }.sorted()[(points.size - 1) / 2]
        (usual * 6).coerceAtLeast(MIN_GAP_MS)
    }

    /** True if too much time passed after point [index] to say where the car was. */
    fun isGapAfter(index: Int): Boolean = points[index + 1].timestampMs - points[index].timestampMs > gapMs

    /** Null when nothing was saved around [timeMs]. */
    fun at(timeMs: Long): ReplayMoment? {
        val i = indexBefore(timeMs)
        val from = points.getOrNull(i) ?: return null
        val stopped = from.engaged && events.any {
            it.type == DriveEventType.DISENGAGEMENT && it.timestampMs > from.timestampMs && it.timestampMs <= timeMs
        }
        val who = if (stopped) WhoDrove.OPENPILOT_JUST_STOPPED else from.whoDrove
        if (from.timestampMs == timeMs) return ReplayMoment(ReplaySpot(from.lat, from.lon), from.speedMs, who)
        val to = points.getOrNull(i + 1) ?: return null
        if (isGapAfter(i)) return null
        val part = (timeMs - from.timestampMs).toDouble() / (to.timestampMs - from.timestampMs)
        fun between(a: Double, b: Double) = a + (b - a) * part
        return ReplayMoment(ReplaySpot(between(from.lat, to.lat), between(from.lon, to.lon)), between(from.speedMs, to.speedMs), who)
    }

    fun lastSpotBefore(timeMs: Long): ReplaySpot? = points.getOrNull(indexBefore(timeMs))?.let { ReplaySpot(it.lat, it.lon) }

    fun spotOf(event: DriveEvent): ReplaySpot? =
        if (event.latitude != null && event.longitude != null) {
            ReplaySpot(event.latitude, event.longitude)
        } else {
            at(event.timestampMs)?.spot
        }

    /** The route's place at [timeMs], or that of an event at that moment. */
    fun spotAt(timeMs: Long): ReplaySpot? = at(timeMs)?.spot ?: eventsAt(timeMs).firstNotNullOfOrNull { spotOf(it) }

    fun clipAt(timeMs: Long): ClipMoment? {
        for (event in eventsAt(timeMs)) {
            val clip = clips.firstOrNull { it.id == event.clipId } ?: continue
            return ClipMoment(clip, event.clipOffsetSec)
        }
        return clips.filter { timeMs >= it.createdAtMs && timeMs < it.endMs }.maxByOrNull { it.createdAtMs }
            ?.let { ClipMoment(it, ((timeMs - it.createdAtMs) / 1_000L).toInt()) }
    }

    private fun eventsAt(timeMs: Long) =
        events.filter { abs(it.timestampMs - timeMs) < 1_000L }.sortedBy { abs(it.timestampMs - timeMs) }

    private fun indexBefore(timeMs: Long): Int {
        val found = points.binarySearch { it.timestampMs.compareTo(timeMs) }
        return if (found >= 0) found else -found - 2
    }

    private companion object {
        const val EDGE_MS = 5_000L
        const val MIN_GAP_MS = 30_000L
    }
}

private val RecordedClip.endMs: Long get() = createdAtMs + durationSec * 1_000L

internal data class ScaleBar(val meters: Double, val value: Double, val large: Boolean)

/** The longest round distance within [maxMeters]: km or mi when [ScaleBar.large], else m or ft. */
internal fun scaleBar(maxMeters: Double, isMetric: Boolean): ScaleBar {
    val largeUnit = if (isMetric) 1_000.0 else 1_609.344
    val large = maxMeters >= largeUnit * (if (isMetric) 1.0 else 0.1)
    val unit = if (large) largeUnit else if (isMetric) 1.0 else 0.3048
    val max = maxMeters / unit
    val power = 10.0.pow(floor(log10(max)))
    val value = listOf(5, 2, 1).first { it * power <= max || it == 1 } * power
    return ScaleBar(value * unit, value, large)
}
