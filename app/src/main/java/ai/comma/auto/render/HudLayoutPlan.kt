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
    LIMITS,
    NOTICE,
    MESSAGE,
    BLINKER_LEFT,
    BLINKER_RIGHT,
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

/** What there is to show. Only changes that need a different layout belong here. */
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
    val leadRows: Int = 3,
    /** Whether the details of the lead car are worth covering part of the video. */
    val leadOverVideo: Boolean = true,
    val noteCount: Int = 0,
    val navLanes: Boolean = false,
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
 * [SUPPORT_TEXT] is [MIN_SUPPORT_DP] dp high on the real screen. What does not fit at that size is left out.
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

        private const val GAP = 8f
        private const val MARGIN = 12f
        private const val COLUMN_MIN = 184f
        private const val COLUMN_MAX = 340f
        private const val CARD = 88f
        private const val ALERT_TITLE = 34f

        private val ESSENTIALS = setOf(
            HudZone.ALERT, HudZone.SPEED, HudZone.LIMITS, HudZone.NOTICE, HudZone.MESSAGE, HudZone.BLINKER_LEFT,
            HudZone.BLINKER_RIGHT, HudZone.STATUS, HudZone.MONITOR, HudZone.NAVIGATION,
        )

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
            return Builder(surface, area, d, content).build()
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
        internal fun alertHeight(content: HudContent, width: Float, u: Float): Float {
            val inner = (width - 32f * u).coerceAtLeast(u)
            fun lines(length: Int, size: Float) = ceil(length * size * u * 0.62f / inner)
            return (lines(content.alertTitleLength, ALERT_TITLE) * ALERT_TITLE * 1.2f +
                lines(content.alertTextLength, SUPPORT_TEXT) * SUPPORT_TEXT * 1.2f + 28f) * u
        }
    }

    private class Cell(val zone: HudZone, val weight: Float = 1f, val fixed: Float? = null)

    /** One row of a stack. Heights are in pixels. */
    private class Item(val min: Float, val max: Float, val cells: List<Cell>, val spacer: Boolean = false) {
        val rank = cells.minOfOrNull { it.zone.ordinal } ?: -1
    }

    private enum class Align { CENTER, SPREAD }

    private class Builder(
        private val surface: HudRect,
        private val area: HudRect,
        private val density: Float,
        private val content: HudContent,
    ) {
        private val aspect = area.width / area.height
        private val u = run {
            val natural = when {
                aspect >= 1.85f -> area.height / 480f
                aspect >= 1.25f -> min(area.width / 800f, area.height / 480f)
                aspect >= 0.8f -> min(area.width, area.height) / 400f
                else -> min(area.width / 480f, area.height / 800f)
            }
            val floor = density * MIN_SUPPORT_DP / SUPPORT_TEXT
            max(max(natural, floor) * content.size.factor, floor)
        }
        private val shape = when {
            aspect in 0.8f..1.25f || area.width / density < 360f || area.height / density < 220f -> HudShape.TILE
            aspect >= 2.3f -> HudShape.ULTRA_WIDE
            aspect >= 1.85f -> HudShape.WIDE
            aspect > 1.25f -> HudShape.STANDARD
            else -> HudShape.PORTRAIT
        }
        private val gap = GAP * u
        private val inner = area.inset(min(MARGIN * u, min(area.width, area.height) * 0.05f))
        private val wanted = if (shape == HudShape.TILE) content.zones intersect ESSENTIALS else content.zones
        private val zones = LinkedHashMap<HudZone, HudRect>()
        private val alerting = content.alertSize != OpenpilotUiState.ALERT_SIZE_NONE

        private var video = inner
        private var frame = inner
        private var clear = inner

        fun build(): HudLayoutPlan {
            val roomForColumns = inner.width * MAX_COLUMN_SHARE >= COLUMN_MIN * u
            when {
                roomForColumns && (aspect >= 1.85f || !content.hasVideo && aspect >= 1.25f) -> columns()
                aspect >= 1.25f -> overVideo()
                else -> stacked()
            }
            if (content.hasVideo && content.framing == VideoScaleMode.FILL_SCREEN) {
                fitVideo(surface, content.videoAspect, content.framing).let { video = it.first; frame = it.second }
            }
            if (alerting && zones[HudZone.ALERT] == null) alertEverywhere()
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

        /** The alert takes the whole area: nothing else matters, except that simulated data stays marked as such. */
        private fun alertEverywhere() {
            val notice = if (HudZone.NOTICE in wanted) NOTICE_H * u + gap else 0f
            zones.clear()
            zones[HudZone.ALERT] = HudRect(area.left, area.top + notice, area.right, area.bottom)
            if (notice > 0f) {
                zones[HudZone.NOTICE] = HudRect(inner.left, area.top + gap / 2, inner.right, area.top + gap / 2 + NOTICE_H * u)
            }
        }

        /** Cuts a band for the alert off the bottom of [rect]. Leaves the alert for [alertEverywhere] if it would be cramped. */
        private fun takeAlert(rect: HudRect): HudRect {
            if (!alerting || content.alertSize == OpenpilotUiState.ALERT_SIZE_FULL) return rect
            val need = max(alertHeight(content, rect.width, u), 84f * u)
            if (need > rect.height * 0.6f || rect.width < 260f * u) return rect
            zones[HudZone.ALERT] = HudRect(rect.left, rect.bottom - need, rect.right, rect.bottom)
            return HudRect(rect.left, rect.top, rect.right, rect.bottom - need - gap)
        }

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
                HudZone.NAVIGATION -> 180f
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
                HudZone.NAVIGATION -> if (content.navLanes) 122f to 140f else 84f to 104f
                HudZone.LEAD -> (content.leadRows * ROW + 12f).let { it to it * 1.25f }
                HudZone.STEERING -> (3 * ROW + 12f).let { it to it * 1.25f }
                HudZone.NOTES -> 32f to if (content.noteCount > 2) 72f else 32f
                HudZone.G_METER -> 104f to 140f
                HudZone.ROAD -> 34f to 40f
                HudZone.NOTICE -> NOTICE_H to NOTICE_H
                HudZone.TORQUE -> 46f to 46f
                HudZone.TRIP, HudZone.LINK -> 28f to 32f
                else -> 40f to 44f
            }
            return Item(min * u, max * u, listOf(Cell(zone)))
        }

        /** Puts [items] below each other, leaving out the least important ones until the rest fits. */
        private fun stack(rect: HudRect, items: List<Item?>, align: Align = Align.CENTER) {
            var kept = items.filterNotNull()
            fun needed() = kept.sumOf { it.min.toDouble() }.toFloat() + gap * (kept.size - 1)
            while (kept.any { !it.spacer } && needed() > rect.height + 0.5f) {
                val last = kept.filterNot { it.spacer }.maxByOrNull { it.rank } ?: break
                kept = kept - last
            }
            if (kept.isEmpty()) return
            var spare = (rect.height - needed()).coerceAtLeast(0f)
            val heights = kept.map { it.min }.toFloatArray()
            for (i in kept.indices.sortedBy { kept[it].rank }) {
                val grow = min(spare, kept[i].max - kept[i].min).coerceAtLeast(0f)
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

        private fun spacer(min: Float) = Item(min * u, Float.MAX_VALUE, emptyList(), spacer = true)

        private fun messageRow(width: Float): Item? {
            if (HudZone.MESSAGE !in wanted) return null
            val blinker = 40f * u
            if (width < 4 * blinker + 2 * gap) return item(HudZone.MESSAGE, width)
            return Item(
                40f * u, 44f * u,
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
                    if (messages) item(HudZone.NOTICE, middle.width) else null,
                    spacer(24f),
                    item(HudZone.TORQUE, middle.width).takeIf { !alerting && middle.width > 150f * u },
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
            val body = takeBar(inner)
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
            onTheRoad(takeAlert(video.inset(ROAD_INSET * u)), messages = true)
        }

        /** Ordinary screens match the camera's shape, so the information sits on the edges of the video. */
        private fun overVideo() {
            if (content.hasVideo) {
                fitVideo(area, content.videoAspect, content.framing).let { video = it.first; frame = it.second }
            } else {
                video = area
                frame = area
            }
            val body = takeAlert(takeBar(inner))
            val limitsW = (if (content.limitCards < 2) CARD else LIMITS_W) * u
            val speedW = SPEED_W * u
            val hasLimits = HudZone.LIMITS in wanted && content.limitCards > 0
            val nearW = speedW + if (hasLimits) gap + limitsW else 0f
            val farW = min(body.width - nearW - gap, 300f * u)
            val topH = CARD * u * 1.1f
            if (body.height < topH) return
            if (HudZone.SPEED in wanted && speedW <= body.width) zones[HudZone.SPEED] = HudRect(body.left, body.top, body.left + speedW, body.top + topH)
            if (hasLimits && nearW <= body.width) {
                zones[HudZone.LIMITS] = HudRect(body.left + speedW + gap, body.top, body.left + nearW, body.top + topH)
            }
            if (farW >= 150f * u) {
                val far = HudRect(body.right - farW, body.top, body.right, body.top + topH)
                stack(far, listOf(item(HudZone.STATUS, farW), item(HudZone.ROAD, farW)), Align.SPREAD)
            }
            val lower = HudRect(body.left, body.top + topH + gap, body.right, body.bottom)
            clear = lower
            if (lower.height < 24f * u) return
            val rows = listOfNotNull(messageRow(min(lower.width, 460f * u)), item(HudZone.NOTICE, lower.width))
            var y = lower.top
            for (row in rows) {
                if (y + row.min > lower.bottom) break
                val half = min(lower.width, 460f * u) / 2f
                cells(HudRect(lower.centerX - half, y, lower.centerX + half, y + row.min), row.cells)
                y += row.min + gap
            }
            var middle = HudRect(body.left, y, body.right, body.bottom)
            if (HudZone.ACCEL in wanted && middle.height > 80f * u) {
                zones[HudZone.ACCEL] = HudRect(middle.right - 16f * u, middle.top, middle.right, middle.bottom)
                middle = HudRect(middle.left, middle.top, middle.right - 24f * u, middle.bottom)
            }
            clear = middle
            if (middle.height < 30f * u) return
            val leftW = 200f * u
            val rightW = 236f * u
            if (middle.width < leftW + rightW + 160f * u) {
                stack(HudRect(middle.left, middle.top, middle.left + 200f * u, middle.bottom), listOf(spacer(0f), item(HudZone.MONITOR, leftW)))
                clear = HudRect(middle.left + 208f * u, middle.top, middle.right, middle.bottom)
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

        /** Tall and square screens: information, then the video at full width, then the rest. */
        private fun stacked() {
            val body = takeBar(inner)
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
            fun pair(first: HudZone, second: HudZone): List<Item?> {
                val one = item(first, w / 2)
                val two = item(second, w / 2)
                if (one == null || two == null || w < 380f * u) return listOf(one, two)
                return listOf(Item(max(one.min, two.min), max(one.max, two.max), listOf(Cell(first), Cell(second))))
            }
            val cropped = a * (1f - MAX_CROP)
            val videoH = if (content.hasVideo) w / a else w * 0.62f
            val videoMax = when {
                !content.hasVideo -> max(videoH, body.height * 0.45f)
                content.framing == VideoScaleMode.FULL_CAMERA -> videoH
                else -> w / cropped
            }
            val picture = Item(min(videoH, body.height * 0.36f), videoMax, emptyList(), spacer = true)
            stack(
                body,
                header + pair(HudZone.STATUS, HudZone.MONITOR) + item(HudZone.ROAD, w) + picture + item(HudZone.NAVIGATION, w) +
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
            onTheRoad(takeAlert(HudRect(slot.left, video.top, slot.right, video.bottom).inset(ROAD_INSET * u)), messages = true)
        }

        private companion object {
            const val LIMITS_W = 2 * CARD + GAP
            const val NOTICE_H = 30f
            const val BAR_H = 36f
            const val ROW = 30f
            const val ROAD_INSET = 12f
            const val SPEED_W = 132f
            const val MAX_COLUMN_SHARE = 0.45f
        }
    }
}
