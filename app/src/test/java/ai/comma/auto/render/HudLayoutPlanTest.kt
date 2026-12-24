package ai.comma.auto.render

import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.VideoScaleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class HudLayoutPlanTest {
    private val sizes = listOf(
        800 to 480, 1024 to 600, 1280 to 720, 1920 to 1080, 2560 to 1440, 1280 to 480, 1920 to 720, 2560 to 720, 1440 to 720,
        1600 to 860, 3840 to 720, 768 to 1024, 720 to 1280, 1080 to 1920, 1200 to 1920, 640 to 480, 720 to 688, 480 to 480,
        500 to 720, 400 to 240, 360 to 640, 320 to 240, 960 to 300, 1080 to 2400, 2400 to 1080,
    )
    private val densities = listOf(null, 1f, 1.33f, 1.5f, 2f, 3f)
    private val all = HudZone.entries.toSet() - HudZone.ALERT
    private val calm = HudContent(zones = all, noteCount = 4, leadRows = 4, navLanes = true)
    private val contents = listOf(
        calm,
        calm.copy(zones = setOf(HudZone.SPEED, HudZone.STATUS), twoColumns = false),
        calm.copy(zones = all - HudZone.NOTICE, limitCards = 1, navLanes = false, noteCount = 1),
    ) + listOf(
        OpenpilotUiState.ALERT_SIZE_SMALL to 0,
        OpenpilotUiState.ALERT_SIZE_MID to 34,
        OpenpilotUiState.ALERT_SIZE_FULL to 40,
    ).map { (size, text) -> calm.copy(zones = all + HudZone.ALERT, alertSize = size, alertTitleLength = 26, alertTextLength = text) }

    private fun visibleAreas(w: Int, h: Int) = listOf(
        null to null,
        HudRect(0f, h * 0.12f, w * 0.88f, h.toFloat()) to HudRect(0f, h * 0.12f, w * 0.88f, h.toFloat()),
        HudRect(0f, 0f, w.toFloat(), h.toFloat()) to HudRect(w * 0.1f, h * 0.15f, w * 0.9f, h * 0.95f),
        HudRect(w * 0.38f, 0f, w.toFloat(), h.toFloat()) to null,
    )

    private fun everyPlan(check: (HudLayoutPlan, HudContent, HudRect, String) -> Unit) {
        for ((w, h) in sizes) for (density in densities) for ((visible, stable) in visibleAreas(w, h)) for (base in contents) {
            for (size in HudSize.entries) for (side in DriverSide.entries) for (video in listOf(true, false)) {
                val content = base.copy(size = size, driverSide = side, hasVideo = video)
                val plan = HudLayoutPlan.compute(w, h, visible, stable, density, content)
                val shown = visible ?: HudRect(0f, 0f, w.toFloat(), h.toFloat())
                check(plan, content, shown, "$w x $h density=$density visible=$visible stable=$stable $size $side video=$video alert=${base.alertSize} -> $plan")
            }
        }
    }

    @Test
    fun zonesNeverOverlapAndStayWhereAndroidAutoKeepsTheScreenFree() = everyPlan { plan, _, shown, what ->
        val zones = plan.zones.entries.toList()
        for ((i, a) in zones.withIndex()) {
            assertTrue("${a.key} is outside the free area: $what", shown.contains(a.value) && plan.area.contains(a.value))
            assertFalse("${a.key} is empty: $what", a.value.isEmpty)
            for (b in zones.drop(i + 1)) assertFalse("${a.key} overlaps ${b.key}: $what", a.value.overlaps(b.value))
        }
        assertTrue(what, shown.contains(plan.video))
    }

    @Test
    fun videoKeepsItsShapeWithAtMostASmallCrop() = everyPlan { plan, content, _, what ->
        if (!content.hasVideo) return@everyPlan
        assertEquals(what, content.videoAspect, plan.frame.width / plan.frame.height, 0.01f)
        assertTrue(what, plan.frame.contains(plan.video))
        assertEquals(what, plan.frame.centerX, plan.video.centerX, 0.5f)
        assertEquals(what, plan.frame.centerY, plan.video.centerY, 0.5f)
        val shown = min(plan.video.width / plan.frame.width, plan.video.height / plan.frame.height)
        assertTrue("cropped to $shown: $what", shown >= 1f - HudLayoutPlan.MAX_CROP - 0.005f)
    }

    @Test
    fun textStaysReadable() = everyPlan { plan, content, _, what ->
        assertTrue(what, HudLayoutPlan.SUPPORT_TEXT * plan.unit >= HudLayoutPlan.MIN_SUPPORT_DP * plan.density - 0.01f)
        assertTrue(what, HudLayoutPlan.DETAIL_TEXT * plan.unit >= HudLayoutPlan.MIN_DETAIL_DP * plan.density - 0.01f)
        val u = plan.unit
        plan[HudZone.SPEED]?.let { assertTrue(what, it.height >= 87f * u && it.width >= 120f * u) }
        plan[HudZone.LIMITS]?.let {
            val cards = max(it.width, it.height)
            assertTrue(what, min(it.width, it.height) >= 87f * u && cards >= content.limitCards * 87f * u)
        }
        plan[HudZone.STATUS]?.let { assertTrue(what, it.height >= 43f * u && it.width >= 140f * u) }
        plan[HudZone.NAVIGATION]?.let { assertTrue(what, it.height >= 83f * u && it.width >= 180f * u) }
    }

    @Test
    fun alertIsAlwaysShownInFull() = everyPlan { plan, content, _, what ->
        if (content.alertSize == OpenpilotUiState.ALERT_SIZE_NONE) return@everyPlan
        val rect = plan[HudZone.ALERT]
        assertNotNull(what, rect)
        val title = "TAKE CONTROL IMMEDIATELY!!"
        val text = "Steering Temporarily Unavailable Right Now".take(content.alertTextLength)
        val wide = { s: String, size: Float -> s.length * size * 0.62f }
        val maxW = rect!!.width - 24f * plan.unit
        val maxH = rect.height - 16f * plan.unit
        val (a, b) = HudText.fitAlert(title, text, 40f * plan.unit, 30f * plan.unit, maxW, maxH, wide, wide)
        assertEquals(title, a.lines.joinToString(" "))
        assertEquals(text.trim(), b.lines.joinToString(" "))
        assertTrue(what, (a.lines + b.lines).size > 0 && a.lines.all { wide(it, a.size) <= maxW } && b.lines.all { wide(it, b.size) <= maxW })
        assertTrue(what, (a.lines.size * a.size + b.lines.size * b.size) * HudText.LINE_HEIGHT <= maxH + 0.5f)
        // On anything as large as a small car screen the alert also keeps a readable size.
        if (plan.area.width / plan.density >= 380f && plan.area.height / plan.density >= 230f) {
            assertTrue("title ${a.size / plan.density} dp: $what", a.size >= HudLayoutPlan.MIN_SUPPORT_DP * plan.density)
        }
    }

    private fun plan(w: Int, h: Int, content: HudContent = calm, density: Float? = null) =
        HudLayoutPlan.compute(w, h, null, null, density, content)

    @Test
    fun screensGetTheShapeThatSuitsThem() {
        assertEquals(HudShape.ULTRA_WIDE, plan(2560, 720).shape)
        assertEquals(HudShape.WIDE, plan(1440, 720).shape)
        assertEquals(HudShape.STANDARD, plan(800, 480).shape)
        assertEquals(HudShape.STANDARD, plan(1920, 1080).shape)
        assertEquals(HudShape.TILE, plan(720, 688, density = 1.5f).shape)
        assertEquals(HudShape.PORTRAIT, plan(1080, 1920).shape)
    }

    @Test
    fun speedAndLimitsAreAlwaysThereOnRealScreens() {
        for ((w, h) in sizes.filter { it.second >= 480 && it.first >= 640 }) for (side in DriverSide.entries) for (video in listOf(true, false)) {
            val plan = plan(w, h, calm.copy(driverSide = side, hasVideo = video))
            for (zone in listOf(HudZone.SPEED, HudZone.LIMITS, HudZone.STATUS, HudZone.MESSAGE, HudZone.NOTICE)) {
                assertNotNull("$zone at $w x $h video=$video: $plan", plan[zone])
            }
        }
    }

    @Test
    fun wideScreensKeepTheVideoClearAndPutTheDriverSideFirst() {
        for (side in DriverSide.entries) {
            val plan = plan(1920, 720, calm.copy(driverSide = side))
            val speed = plan[HudZone.SPEED]!!
            assertFalse(speed.overlaps(plan.video))
            assertFalse(plan[HudZone.NAVIGATION]!!.overlaps(plan.video))
            assertEquals(side == DriverSide.LEFT, speed.centerX < plan.video.centerX)
            assertTrue(plan[HudZone.BLINKER_LEFT]!!.left < plan[HudZone.BLINKER_RIGHT]!!.left)
        }
    }

    @Test
    fun portraitUsesTheFullWidthForTheVideo() {
        val plan = plan(1080, 1920)
        assertTrue(plan.video.width > 1000f)
        assertTrue(plan[HudZone.SPEED]!!.bottom <= plan.video.top)
        assertTrue(plan[HudZone.NAVIGATION]!!.top >= plan.video.bottom)
    }

    @Test
    fun smallTilesShowOnlyTheEssentials() {
        val plan = plan(720, 688, density = 1.5f)
        assertNotNull(plan[HudZone.SPEED])
        for (zone in listOf(HudZone.STEERING, HudZone.BOTTOM_BAR, HudZone.TRIP, HudZone.LINK)) assertNull(plan[zone])
    }

    @Test
    fun olderFramingChoicesStillWork() {
        val fill = plan(1920, 720, calm.copy(framing = VideoScaleMode.FILL_SCREEN))
        assertEquals(HudRect(0f, 0f, 1920f, 720f), fill.video)
        val whole = plan(1280, 720, calm.copy(framing = VideoScaleMode.FULL_CAMERA))
        assertTrue(abs(whole.video.width - whole.frame.width) < 0.5f && abs(whole.video.height - whole.frame.height) < 0.5f)
    }

    @Test
    fun hudSizeChangesTheScale() {
        val (small, normal, large) = HudSize.entries.map { plan(1280, 720, calm.copy(size = it), density = 1f).unit }
        assertTrue(small < normal && normal < large)
    }
}
