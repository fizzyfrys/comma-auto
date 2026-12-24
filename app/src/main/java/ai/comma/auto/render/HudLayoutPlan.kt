package ai.comma.auto.render

import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.VideoScaleMode
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** A rectangle in surface pixels. Free of Android graphics so the layout can be tested on its own. */
data class HudRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val isEmpty: Boolean get() = width <= 0f || height <= 0f

    fun inset(by: Float) = HudRect(left + by, top + by, right - by, bottom - by)

    fun contains(other: HudRect, slack: Float = 0.5f): Boolean = other.left >= left - slack && other.top >= top - slack &&
        other.right <= right + slack && other.bottom <= bottom + slack

    fun overlaps(other: HudRect, slack: Float = 0.5f): Boolean = left < other.right - slack && other.left < right - slack &&
        top < other.bottom - slack && other.top < bottom - slack

    fun intersect(other: HudRect) =
        HudRect(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))

    internal fun mirror(axis: Float) = HudRect(2 * axis - right, top, 2 * axis - left, bottom)
}

enum class HudShape { ULTRA_WIDE, WIDE, STANDARD, TILE, PORTRAIT }

/** Places for information, most important first: when space runs out, the last ones are hidden first. */
enum class HudZone {
    ALERT,
    SPEED,
    MESSAGE,
    BLINKER_LEFT,
    BLINKER_RIGHT,
    NOTICE,
    LIMITS,
    STATUS,
    MONITOR,
    NAVIGATION,
    LEAD,
    NOTES,
    ROAD,
    TORQUE,
    ACCEL,
    BOTTOM_BAR,
    STEERING,
    G_METER,
    TRIP,
    LINK,
}

/**
 * What there is to show. Only changes that need a different layout belong here: a lead car or a note that comes and goes
 * must not move the picture, so their zones are asked for whenever the layout can show them.
 */
data class HudContent(
    val zones: Set<HudZone>,
    /** False when only driving data arrives: the plan then gives the space to a drawn road of any shape. */
    val hasVideo: Boolean = true,
    val videoAspect: Float = DEFAULT_ASPECT,
    val framing: VideoScaleMode = VideoScaleMode.AUTOMATIC,
    val size: HudSize = HudSize.NORMAL,
    val driverSide: DriverSide = DriverSide.LEFT,
    /** Keeps room on both sides of the video on very wide screens. */
    val twoColumns: Boolean = true,
    val limitCards: Int = 2,
    /** Whether the details of the lead car are worth covering part of the video. */
    val leadOverVideo: Boolean = true,
    val navLanes: Boolean = false,
    /** The data has stopped, which [HudZone.MESSAGE] has to say even next to a full alert. */
    val stale: Boolean = false,
    val alertSize: Int = OpenpilotUiState.ALERT_SIZE_NONE,
    val alertTitleLength: Int = 0,
    val alertTextLength: Int = 0,
) {
    companion object {
        const val DEFAULT_ASPECT = 1928f / 1208f
    }
}

/**
 * Decides where the video and every piece of information go, for any screen.
 *
 * Everything is measured in [unit]: a design dp that grows with the screen but never drops below the size at which
 * [SUPPORT_TEXT] is [MIN_SUPPORT_DP] dp high on the real screen. To keep the essentials, details go first, then the
 * picture gets smaller, then everything gets smaller down to that size. What still does not fit is left out.
 */
data class HudLayoutPlan(
    val shape: HudShape,
    /** The part of the surface that Android Auto keeps free; every zone is inside it. */
    val area: HudRect,
    /** Where the picture (or the drawn road) shows. */
    val video: HudRect,
    /** The whole camera frame on screen: same centre as [video] and larger where the picture is cropped. */
    val frame: HudRect,
    /** Part of the video that no other zone uses, for labels that move with the road. */
    val clearView: HudRect,
    val zones: Map<HudZone, HudRect>,
    val unit: Float,
    val density: Float,
) {
    operator fun get(zone: HudZone): HudRect? = zones[zone]

    companion object {
        /** Text sizes in units. Speed itself is drawn as large as its zone allows. */
        const val SUPPORT_TEXT = 28f
        const val DETAIL_TEXT = 18f

        /** Smallest sizes on the real screen: labels of speed, limits and alerts, and everything else. */
        const val MIN_SUPPORT_DP = 24f
        const val MIN_DETAIL_DP = 15f

        /** How much of the picture's width or height "Automatic" may cut off to use the space better. */
        const val MAX_CROP = 0.12f

        /** Height from which navigation has room for its row of lane arrows. */
        const val NAV_LANES_H = 122f

        private const val GAP = 8f
        private const val MARGIN = 12f
        private const val COLUMN_MIN = 184f
        private const val COLUMN_MAX = 340f
        private const val CARD = 88f
        private const val ALERT_TITLE = 34f
        private const val TIGHT_ALERT_TITLE = 30f
        private const val SCALE_STEP = 0.94f
        private const val ALERT_SCALE = 0.8f

        private val ESSENTIALS = HudZone.entries.filter { it <= HudZone.NAVIGATION }.toSet()

        /** What an alert may shrink the text for. The rest stays only if there is room. */
        private val BESIDE_ALERT = HudZone.entries.filter { it <= HudZone.LIMITS }.toSet()

        /**
         * [stable] is preferred over [visible] because it does not change when Android Auto shows or hides its buttons.
         * [density] is pixels per dp, or null when there is no real screen, as in a recording.
         */
        fun compute(
            width: Int,
            height: Int,
            visible: HudRect?,
            stable: HudRect?,
            density: Float?,
            content: HudContent,
        ): HudLayoutPlan {
            val surface = HudRect(0f, 0f, max(1, width).toFloat(), max(1, height).toFloat())
            val area = usableArea(surface, visible, stable)
            val d = density?.takeIf { it.isFinite() && it > 0f } ?: (min(surface.width, surface.height) / 480f)
            val aspect = area.width / area.height
            val natural = when {
                aspect >= 1.85f -> area.height / 480f
                aspect >= 1.25f -> min(area.width / 800f, area.height / 480f)
                aspect >= 0.8f -> min(area.width, area.height) / 400f
                else -> min(area.width / 480f, area.height / 800f)
            }
            val floor = d * MIN_SUPPORT_DP / SUPPORT_TEXT
            val largest = max(max(natural, floor) * content.size.factor, floor)
            fun bare() = Builder(surface, area, d, content, largest).bare()
            if (content.alertSize == OpenpilotUiState.ALERT_SIZE_FULL) return bare()

            val alerting = content.alertSize != OpenpilotUiState.ALERT_SIZE_NONE
            val needed = content.zones intersect ESSENTIALS
            val leastNeeded = if (alerting) needed intersect BESIDE_ALERT else needed
            // Compares plans by the most important zone that only one of them has.
            fun score(plan: HudLayoutPlan) = needed.sumOf { if (it in plan.zones) 1 shl (HudZone.entries.size - it.ordinal) else 0 }
            val gaugeAndBar = setOf(HudZone.ACCEL, HudZone.BOTTOM_BAR)
            val sacrifices = listOfNotNull(emptySet(), gaugeAndBar, (gaugeAndBar + HudZone.NOTICE).takeIf { alerting })
            val scales = generateSequence(largest) { it * SCALE_STEP }.takeWhile { it > floor }.toList() + floor
            var best: HudLayoutPlan? = null
            /** The first plan with every essential, or else the best one so far if that has at least [enough]. */
            fun search(scales: List<Float>, enough: Set<HudZone>, tightAlert: Boolean = false): HudLayoutPlan? {
                for (beside in if (aspect >= 1.25f) listOf(true, false) else listOf(true)) for (u in scales) {
                    for (alertOnRoad in if (alerting) listOf(true, false) else listOf(true)) for (without in sacrifices) {
                        val plan = Builder(surface, area, d, content, u, beside, alertOnRoad, without, tightAlert).build()
                        if (plan.zones.keys.containsAll(needed)) return plan
                        if (best.let { it == null || score(plan) > score(it) }) best = plan
                    }
                }
                return best?.takeIf { it.zones.keys.containsAll(enough) }
            }
            if (!alerting) {
                val usable = search(scales, needed) ?: best!!
                return if (content.stale && HudZone.MESSAGE !in usable.zones) bare() else usable
            }
            // Next to an alert, everything may get a little smaller to keep the status, monitoring and navigation too.
            val (large, small) = scales.partition { it >= largest * ALERT_SCALE }
            val must = needed intersect setOf(HudZone.ALERT, HudZone.MESSAGE, HudZone.SPEED)
            return search(large, leastNeeded) ?: search(small, leastNeeded) ?: best?.takeIf { it.zones.keys.containsAll(must) }
                ?: search(listOf(floor), must, tightAlert = true) ?: bare()
        }

        /** What a plain picture without zones needs, as in picture-in-picture. */
        fun fitVideo(slot: HudRect, aspect: Float, framing: VideoScaleMode): Pair<HudRect, HudRect> {
            val shown = when (framing) {
                VideoScaleMode.FULL_CAMERA -> aspect
                VideoScaleMode.FILL_SCREEN -> slot.width / slot.height
                VideoScaleMode.AUTOMATIC ->
                    (slot.width / slot.height).coerceIn(aspect * (1f - MAX_CROP), aspect / (1f - MAX_CROP))
            }
            val w = min(slot.width, slot.height * shown)
            val h = min(slot.height, slot.width / shown)
            val frameW = max(w, h * aspect)
            return centered(slot, w, h) to centered(slot, frameW, frameW / aspect)
        }

        private fun centered(slot: HudRect, w: Float, h: Float) =
            HudRect(slot.centerX - w / 2f, slot.centerY - h / 2f, slot.centerX + w / 2f, slot.centerY + h / 2f)

        private fun usableArea(surface: HudRect, visible: HudRect?, stable: HudRect?): HudRect {
            fun HudRect.size() = if (isEmpty) 0f else width * height
            // An area left over from another surface size says nothing about this one.
            val shown = visible?.intersect(surface)?.takeIf { it.size() >= surface.size() * 0.1f } ?: surface
            return stable?.intersect(shown)?.takeIf { it.size() >= shown.size() * 0.5f } ?: shown
        }

        /** Room for an alert at a comfortable size, assuming wide letters, so the real text always fits. */
        internal fun alertHeight(content: HudContent, width: Float, u: Float, tight: Boolean = false): Float {
            val titleSize = if (tight) TIGHT_ALERT_TITLE else ALERT_TITLE
            val textSize = if (tight) TIGHT_ALERT_TITLE * 0.75f else SUPPORT_TEXT
            val inner = (width - 32f * u).coerceAtLeast(u)
            fun lines(length: Int, size: Float) = ceil(length * size * u * 0.62f / inner)
            return (lines(content.alertTitleLength, titleSize) * titleSize * 1.2f +
                lines(content.alertTextLength, textSize) * textSize * 1.2f + 28f) * u
        }
    }

    private class Cell(val zone: HudZone, val weight: Float = 1f, val fixed: Float? = null)

    /**
     * One row of a stack. Heights are in pixels. A spacer gives up space down to [floor] before an essential row is left
     * out, and [want] is what a row gets before any other row grows.
     */
    private class Item(
        var min: Float,
        val max: Float,
        val cells: List<Cell>,
        val spacer: Boolean = false,
        val floor: Float = min,
        val want: Float = min,
    ) {
        val rank = cells.minOfOrNull { it.zone.ordinal } ?: -1
        val essential = cells.any { it.zone in ESSENTIALS }
    }

    private enum class Align { CENTER, SPREAD }

    private class Builder(
        private val surface: HudRect,
        private val area: HudRect,
        private val density: Float,
        private val content: HudContent,
        private val u: Float,
        /** Whether information may go next to the picture instead of on top of it. */
        private val beside: Boolean = true,
        /** Whether an alert may cover the picture, or takes its own space from everything. */
        private val alertOnRoad: Boolean = true,
        /** Left out because it would take space from something more important. */
        without: Set<HudZone> = emptySet(),
        /** Whether the alert has to do with its smallest readable text. */
        private val tightAlert: Boolean = false,
    ) {
        private val aspect = area.width / area.height
        private val shape = when {
            aspect in 0.8f..1.25f || area.width / density < 360f || area.height / density < 220f -> HudShape.TILE
            aspect >= 2.3f -> HudShape.ULTRA_WIDE
            aspect >= 1.85f -> HudShape.WIDE
            aspect > 1.25f -> HudShape.STANDARD
            else -> HudShape.PORTRAIT
        }
        private val gap = GAP * u
        private val inner = area.inset(min(MARGIN * u, min(area.width, area.height) * 0.05f))
        private val wanted = when {
            shape == HudShape.TILE -> content.zones intersect ESSENTIALS
            else -> content.zones
        } - without
        private val zones = LinkedHashMap<HudZone, HudRect>()
        private val alerting = content.alertSize != OpenpilotUiState.ALERT_SIZE_NONE

        private var video = inner
        private var frame = inner
        private var clear = inner

        fun build(): HudLayoutPlan {
            val roomForColumns = beside && inner.width * MAX_COLUMN_SHARE >= COLUMN_MIN * u
            when {
                roomForColumns && (aspect >= 1.85f || !content.hasVideo && aspect >= 1.25f) -> columns()
                aspect >= 1.25f -> overVideo()
                else -> stacked()
            }
            if (content.hasVideo && content.framing == VideoScaleMode.FILL_SCREEN) {
                fitVideo(surface, content.videoAspect, content.framing).let { video = it.first; frame = it.second }
            }
            return plan()
        }

        /** Only the alert, if there is one, on the whole area. Old or simulated data stays marked as such. */
        fun bare(): HudLayoutPlan {
            fitVideo(inner, content.videoAspect, VideoScaleMode.AUTOMATIC).let { video = it.first; frame = it.second }
            val label = HudZone.MESSAGE.takeIf { content.stale } ?: HudZone.NOTICE.takeIf { it in wanted }
            val top = area.top + if (label != null) NOTICE_H * u + gap else 0f
            if (alerting) zones[HudZone.ALERT] = HudRect(area.left, top, area.right, area.bottom)
            label?.let { zones[it] = HudRect(inner.left, area.top + gap / 2, inner.right, area.top + gap / 2 + NOTICE_H * u) }
            return plan()
        }

        private fun plan(): HudLayoutPlan {
            val flip = content.driverSide == DriverSide.RIGHT
            fun HudRect.placed() = if (flip) mirror(area.centerX) else this
            fun HudZone.placed() = when {
                flip && this == HudZone.BLINKER_LEFT -> HudZone.BLINKER_RIGHT
                flip && this == HudZone.BLINKER_RIGHT -> HudZone.BLINKER_LEFT
                else -> this
            }
            val filled = content.hasVideo && content.framing == VideoScaleMode.FILL_SCREEN
            return HudLayoutPlan(
                shape = shape,
                area = area,
                video = if (filled) video else video.placed(),
                frame = if (filled) frame else frame.placed(),
                clearView = clear.placed(),
                zones = zones.entries.associate { (zone, rect) -> zone.placed() to rect.placed() },
                unit = u,
                density = density,
            )
        }

        /** Cuts a band for the alert off the bottom of [rect], if at least [keep] is left above it. */
        private fun takeAlert(rect: HudRect, keep: Float): HudRect {
            if (!alerting) return rect
            val need = max(alertHeight(content, rect.width, u, tightAlert), 84f * u)
            // In a narrower place words wrap so often that the estimate no longer holds.
            if (rect.width < 260f * u || need + gap + keep > rect.height + 0.5f) return rect
            zones[HudZone.ALERT] = HudRect(rect.left, rect.bottom - need, rect.right, rect.bottom)
            return HudRect(rect.left, rect.top, rect.right, rect.bottom - need - gap)
        }

        /** What the messages on the road need at least. */
        private val roadRows = (if (HudZone.NOTICE in wanted) MESSAGE_H + NOTICE_H + 2 * GAP else MESSAGE_H + GAP) * u

        private fun roadIn(rect: HudRect) = rect.inset(min(ROAD_INSET * u, (rect.height - roadRows) / 2f).coerceAtLeast(0f))

        private fun takeBar(rect: HudRect): HudRect {
            if (HudZone.BOTTOM_BAR !in wanted || rect.height < 300f * u || rect.width < 400f * u) return rect
            zones[HudZone.BOTTOM_BAR] = HudRect(rect.left, rect.bottom - BAR_H * u, rect.right, rect.bottom)
            return HudRect(rect.left, rect.top, rect.right, rect.bottom - BAR_H * u - gap)
        }

        private fun item(zone: HudZone, width: Float): Item? {
            if (zone !in wanted) return null
            val narrowest = when (zone) {
                HudZone.SPEED -> SPEED_W
                HudZone.STATUS -> 140f
                HudZone.NAVIGATION -> NAV_W
                HudZone.LEAD, HudZone.STEERING -> 150f
                else -> CARD
            }
            if (width < narrowest * u - 0.5f) return null
            val (min, max) = when (zone) {
                HudZone.SPEED -> CARD to 150f
                HudZone.LIMITS -> {
                    val sideBySide = content.limitCards < 2 || width >= LIMITS_W * u
                    if (sideBySide) CARD to 130f else (2 * CARD + GAP) to 240f
                }
                HudZone.STATUS -> 44f to 56f
                HudZone.MONITOR -> 56f to 72f
                HudZone.NAVIGATION -> 84f to 140f
                HudZone.LEAD, HudZone.STEERING -> (3 * ROW + 12f).let { it to it * 1.25f }
                HudZone.NOTES -> 32f to 72f
                HudZone.G_METER -> 104f to 140f
                HudZone.ROAD -> 34f to 40f
                HudZone.NOTICE -> NOTICE_H to NOTICE_H
                HudZone.TORQUE -> 46f to 46f
                HudZone.TRIP, HudZone.LINK -> 28f to 32f
                else -> 40f to 44f
            }
            val want = if (zone == HudZone.NAVIGATION && content.navLanes) NAV_LANES_H else min
            return Item(min * u, max * u, listOf(Cell(zone)), want = want * u)
        }

        /** Puts [items] below each other. Until they fit, details are left out, then spacers shrink, then essentials go. */
        private fun stack(rect: HudRect, items: List<Item?>, align: Align = Align.CENTER) {
            var kept = items.filterNotNull()
            fun needed() = kept.sumOf { it.min.toDouble() }.toFloat() + gap * (kept.size - 1)
            while (needed() > rect.height + 0.5f) {
                val last = kept.filterNot { it.spacer }.maxByOrNull { it.rank } ?: break
                val soft = kept.firstOrNull { it.min > it.floor }
                if (last.essential && soft != null) {
                    soft.min = max(soft.floor, soft.min - (needed() - rect.height))
                } else {
                    kept = kept - last
                }
            }
            if (kept.isEmpty()) return
            var spare = (rect.height - needed()).coerceAtLeast(0f)
            val heights = kept.map { it.min }.toFloatArray()
            val byRank = kept.indices.sortedBy { kept[it].rank }
            for (target in listOf(Item::want, Item::max)) for (i in byRank) {
                val grow = min(spare, target(kept[i]) - heights[i]).coerceAtLeast(0f)
                heights[i] += grow
                spare -= grow
            }
            var step = gap
            var y = rect.top
            if (align == Align.SPREAD && kept.size > 1) step += spare / (kept.size - 1)
            if (align == Align.CENTER && kept.size > 1) {
                val extra = min(spare / (kept.size + 1), 2 * gap)
                step += extra
                y += (spare - extra * (kept.size - 1)) / 2
            } else if (align == Align.CENTER) {
                y += spare / 2
            }
            for ((i, item) in kept.withIndex()) {
                if (item.spacer) clear = HudRect(rect.left, y, rect.right, y + heights[i]).intersect(rect)
                cells(HudRect(rect.left, y, rect.right, y + heights[i]), item.cells)
                y += heights[i] + step
            }
        }

        private fun cells(rect: HudRect, cells: List<Cell>) {
            if (cells.isEmpty()) return
            val fixed = cells.sumOf { (it.fixed ?: 0f).toDouble() }.toFloat()
            val free = rect.width - fixed - gap * (cells.size - 1)
            val weights = cells.filter { it.fixed == null }.sumOf { it.weight.toDouble() }.toFloat()
            var x = rect.left
            for (cell in cells) {
                val w = cell.fixed ?: (free * cell.weight / weights)
                zones[cell.zone] = HudRect(x, rect.top, x + w, rect.bottom)
                x += w + gap
            }
        }

        private fun spacer(min: Float) = Item(min * u, Float.MAX_VALUE, emptyList(), spacer = true, floor = 0f)

        private fun messageRow(width: Float): Item? {
            if (HudZone.MESSAGE !in wanted) return null
            val blinker = 40f * u
            if (width < 4 * blinker + 2 * gap) return item(HudZone.MESSAGE, width)
            return Item(
                MESSAGE_H * u, 44f * u,
                listOf(Cell(HudZone.BLINKER_LEFT, fixed = blinker), Cell(HudZone.MESSAGE), Cell(HudZone.BLINKER_RIGHT, fixed = blinker)),
            )
        }

        /** What belongs on the road itself: messages on top, steering and speed-up gauges at the edges. */
        private fun onTheRoad(rect: HudRect, messages: Boolean) {
            val half = min(rect.width, 460f * u) / 2f
            val middle = HudRect(rect.centerX - half, rect.top, rect.centerX + half, rect.bottom)
            stack(
                middle,
                listOf(
                    if (messages) messageRow(middle.width) else null,
                    spacer(24f),
                    item(HudZone.TORQUE, middle.width).takeIf { !alerting && middle.width > 150f * u },
                    // At the bottom, because the lead car is drawn around the middle.
                    if (messages) item(HudZone.NOTICE, middle.width) else null,
                ),
                Align.SPREAD,
            )
            clear = HudRect(rect.left, clear.top, rect.right, clear.bottom)
            val gaugeW = 16f * u
            if (messages && HudZone.ACCEL in wanted && clear.height > 80f * u && rect.width > 240f * u) {
                val gauge = HudRect(rect.right - gaugeW, clear.top, rect.right, min(clear.bottom, clear.top + 180f * u))
                zones[HudZone.ACCEL] = gauge
                clear = HudRect(clear.left, clear.top, gauge.left - gap, clear.bottom)
            }
        }

        /** Wide screens: the video keeps its shape and the information uses the space beside it. */
        private fun columns() {
            val body = takeBar(inner).let { if (alertOnRoad) it else takeAlert(it, 0f) }
            val side = 12f * u
            val a = content.videoAspect
            val natural = if (content.hasVideo) body.height * a else body.width * 0.46f
            val each = (body.width - natural) / 2f - side
            val two = content.twoColumns && each >= COLUMN_MIN * u
            val columnW = (if (two) each else body.width - natural - side).coerceIn(COLUMN_MIN * u, COLUMN_MAX * u)
                .coerceAtMost(body.width * MAX_COLUMN_SHARE)
            val slotW = body.width - (columnW + side) * (if (two) 2 else 1)
            val slot = HudRect(0f, body.top, slotW, body.bottom)
            if (content.hasVideo) {
                val framing = content.framing.takeUnless { it == VideoScaleMode.FILL_SCREEN } ?: VideoScaleMode.AUTOMATIC
                fitVideo(slot, a, framing).let { video = it.first; frame = it.second }
            } else {
                video = centered(slot, min(slotW, body.height * 2.2f), body.height)
            }
            // The columns stay next to the video instead of moving to the far corners.
            val total = video.width + (columnW + side) * (if (two) 2 else 1)
            val start = body.centerX - total / 2f
            val shift = start + columnW + side - video.left
            video = HudRect(video.left + shift, video.top, video.right + shift, video.bottom)
            frame = if (content.hasVideo) HudRect(frame.left + shift, frame.top, frame.right + shift, frame.bottom) else video

            val near = HudRect(start, body.top, start + columnW, body.bottom)
            val nearZones = listOf(HudZone.SPEED, HudZone.LIMITS, HudZone.STATUS, HudZone.NOTES, HudZone.MONITOR)
            val farZones = listOf(
                HudZone.ROAD, HudZone.NAVIGATION, HudZone.LEAD, HudZone.STEERING, HudZone.G_METER, HudZone.TRIP, HudZone.LINK,
            )
            stack(near, (if (two) nearZones else nearZones + farZones).map { item(it, columnW) })
            if (two) {
                val far = HudRect(video.right + side, body.top, video.right + side + columnW, body.bottom)
                stack(far, farZones.map { item(it, columnW) })
            }
            onTheRoad(roadIn(video).let { if (alertOnRoad) takeAlert(it, roadRows) else it }, messages = true)
        }

        /** Ordinary screens match the camera's shape, so the information sits on the edges of the video. */
        private fun overVideo() {
            if (content.hasVideo) {
                fitVideo(area, content.videoAspect, content.framing).let { video = it.first; frame = it.second }
            } else {
                video = area
                frame = area
            }
            val free = takeBar(inner)
            val topH = CARD * u * if (free.height < 300f * u) 1f else 1.1f
            val body = takeAlert(free, topH + (GAP + MESSAGE_H) * u)
            val limitsW = (if (content.limitCards < 2) CARD else LIMITS_W) * u
            val speedW = SPEED_W * u
            val hasLimits = HudZone.LIMITS in wanted && content.limitCards > 0
            val nearW = speedW + if (hasLimits) gap + limitsW else 0f
            val farW = min(body.width - nearW - gap, 300f * u)
            if (body.height < topH) return
            if (HudZone.SPEED in wanted && speedW <= body.width) zones[HudZone.SPEED] = HudRect(body.left, body.top, body.left + speedW, body.top + topH)
            if (hasLimits && nearW <= body.width) {
                zones[HudZone.LIMITS] = HudRect(body.left + speedW + gap, body.top, body.left + nearW, body.top + topH)
            }
            if (farW >= 150f * u) {
                val far = HudRect(body.right - farW, body.top, body.right, body.top + topH)
                stack(far, listOf(item(HudZone.STATUS, farW), item(HudZone.ROAD, farW)), Align.SPREAD)
            }
            var middle = HudRect(body.left, body.top + topH + gap, body.right, body.bottom)
            clear = middle
            val half = min(middle.width, 460f * u) / 2f
            messageRow(2 * half)?.takeIf { it.min <= middle.height + 0.5f }?.let { row ->
                cells(HudRect(middle.centerX - half, middle.top, middle.centerX + half, middle.top + row.min), row.cells)
                middle = middle.copy(top = middle.top + row.min + gap)
            }
            // At the bottom, because the lead car is drawn around the middle.
            item(HudZone.NOTICE, 2 * half)?.takeIf { it.min <= middle.height }?.let { row ->
                zones[HudZone.NOTICE] = HudRect(middle.centerX - half, middle.bottom - row.min, middle.centerX + half, middle.bottom)
                middle = middle.copy(bottom = middle.bottom - row.min - gap)
            }
            val leftW = 200f * u
            val rightW = 236f * u
            val threeParts = leftW + rightW + 160f * u
            val gauge = 24f * u
            val roomForGauge = if (middle.width >= threeParts) middle.width - gauge >= threeParts else HudZone.NAVIGATION !in wanted
            if (HudZone.ACCEL in wanted && roomForGauge && middle.height > 80f * u) {
                zones[HudZone.ACCEL] = HudRect(middle.right - 16f * u, middle.top, middle.right, middle.bottom)
                middle = middle.copy(right = middle.right - gauge)
            }
            clear = middle
            if (middle.height < 30f * u) return
            if (middle.width < threeParts) {
                narrowMiddle(middle, leftW, min(rightW, middle.width - leftW - gap))
                return
            }
            stack(
                HudRect(middle.left, middle.top, middle.left + leftW, middle.bottom),
                listOf(spacer(0f), item(HudZone.NOTES, leftW), item(HudZone.STEERING, leftW), item(HudZone.MONITOR, leftW)),
            )
            stack(
                HudRect(middle.right - rightW, middle.top, middle.right, middle.bottom),
                listOf(
                    item(HudZone.NAVIGATION, rightW), spacer(0f),
                    item(HudZone.LEAD, rightW).takeIf { content.leadOverVideo },
                    item(HudZone.TRIP, rightW), item(HudZone.LINK, rightW),
                ),
            )
            onTheRoad(HudRect(middle.left + leftW + gap, middle.top, middle.right - rightW - gap, middle.bottom), messages = false)
        }

        /** Not enough room to keep the road free between two groups, so only the essentials cover it. */
        private fun narrowMiddle(middle: HudRect, leftW: Float, navW: Float) {
            fun low(width: Float) = listOf(item(HudZone.STATUS, width).takeIf { HudZone.STATUS !in zones }, item(HudZone.MONITOR, width))
            val navigating = HudZone.NAVIGATION in wanted
            if (navigating && navW < NAV_W * u) {
                val w = min(middle.width, 300f * u)
                stack(middle.copy(right = middle.left + w), listOf(item(HudZone.NAVIGATION, w), spacer(0f)) + low(w))
                clear = HudRect(middle.left, clear.top, middle.right, clear.bottom)
                return
            }
            stack(middle.copy(right = middle.left + leftW), listOf(spacer(0f)) + low(leftW))
            val below = clear.bottom
            if (navigating) stack(middle.copy(left = middle.right - navW), listOf(item(HudZone.NAVIGATION, navW), spacer(0f)))
            clear = when {
                !navigating -> middle.copy(left = middle.left + leftW + gap)
                middle.width - leftW - navW - 2 * gap >= 100f * u ->
                    middle.copy(left = middle.left + leftW + gap, right = middle.right - navW - gap)
                else -> HudRect(middle.left, clear.top, middle.right, max(clear.top, below))
            }
        }

        /** Tall and square screens: information, then the video at full width, then the rest. */
        private fun stacked() {
            val body = takeBar(inner).let { if (alertOnRoad) it else takeAlert(it, 0f) }
            val w = body.width
            val a = content.videoAspect
            val slim = w < (SPEED_W + GAP + LIMITS_W) * u
            val header = if (!slim && HudZone.SPEED in wanted && HudZone.LIMITS in wanted) {
                listOf(
                    Item(CARD * u, 150f * u, listOf(Cell(HudZone.SPEED), Cell(HudZone.LIMITS, fixed = max(LIMITS_W * u, w * 0.5f)))),
                )
            } else {
                listOf(item(HudZone.SPEED, w), item(HudZone.LIMITS, w))
            }
            fun pair(first: HudZone, second: HudZone, secondW: Float? = null): List<Item?> {
                val one = item(first, w - (secondW ?: (w / 2)) - gap)
                val two = item(second, secondW ?: (w / 2))
                if (one == null || two == null || secondW == null && w < 380f * u) return listOf(item(first, w), item(second, w))
                return listOf(Item(max(one.min, two.min), max(one.max, two.max), listOf(Cell(first), Cell(second, fixed = secondW))))
            }
            val cropped = a * (1f - MAX_CROP)
            val videoH = if (content.hasVideo) w / a else w * 0.62f
            val videoMax = when {
                !content.hasVideo -> max(videoH, body.height * 0.45f)
                content.framing == VideoScaleMode.FULL_CAMERA -> videoH
                else -> w / cropped
            }
            val comfortable = max(min(videoH, body.height * 0.36f), roadRows)
            val picture = Item(comfortable, max(videoMax, comfortable), emptyList(), spacer = true, floor = roadRows)
            // Lane arrows come and go, so here they only get what the picture leaves.
            val navigation = item(HudZone.NAVIGATION, w)?.let { Item(it.min, it.max, it.cells) }
            stack(
                body,
                header + pair(HudZone.STATUS, HudZone.MONITOR, (122f * u).takeIf { w < 380f * u }) + item(HudZone.ROAD, w) + picture + navigation +
                    item(HudZone.NOTES, w) + pair(HudZone.LEAD, HudZone.STEERING) + pair(HudZone.G_METER, HudZone.TRIP) +
                    item(HudZone.LINK, w),
            )
            val slot = clear
            if (content.hasVideo) {
                val framing = content.framing.takeUnless { it == VideoScaleMode.FILL_SCREEN } ?: VideoScaleMode.AUTOMATIC
                fitVideo(slot, a, framing).let { video = it.first; frame = it.second }
            } else {
                video = slot
                frame = slot
            }
            val road = roadIn(HudRect(slot.left, video.top, slot.right, video.bottom))
            onTheRoad(if (alertOnRoad) takeAlert(road, roadRows) else road, messages = true)
        }

        private companion object {
            const val LIMITS_W = 2 * CARD + GAP
            const val NOTICE_H = 30f
            const val MESSAGE_H = 40f
            const val BAR_H = 36f
            const val ROW = 30f
            const val ROAD_INSET = 12f
            const val SPEED_W = 132f
            const val NAV_W = 180f
            const val MAX_COLUMN_SHARE = 0.45f
        }
    }
}
