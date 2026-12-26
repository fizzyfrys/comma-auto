package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.service.CommaSettings
import android.Manifest
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowPopupMenu
import org.robolectric.util.ReflectionHelpers

/** Activities are only created, never started, because starting one scans the real network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class PhoneScreensTest {

    private fun <T : Activity> create(type: Class<T>): T = Robolectric.buildActivity(type).create().get()

    private fun Activity.view(id: Int): View = findViewById(id)

    private fun dialog(): AlertDialog = ShadowDialog.getLatestDialog() as AlertDialog

    private fun AlertDialog.choose(position: Int) {
        listView.performItemClick(listView.adapter.getView(position, null, listView), position, position.toLong())
        ShadowLooper.idleMainLooper()
    }

    private fun AlertDialog.confirm() {
        getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun choiceDialogShowsCurrentValueAndAppliesThePick() {
        val activity = create(MainActivity::class.java)
        val orchestrator = CommaAutoApp.orchestrator(activity)
        val button = activity.view(R.id.btnPathTheme) as TextView
        assertEquals("Path colour: openpilot 1.0", button.text.toString())

        button.performClick()
        assertEquals(PathColorTheme.entries.size, dialog().listView.count)
        assertEquals(0, dialog().listView.checkedItemPosition)
        dialog().choose(1)

        assertEquals(PathColorTheme.STOCK_GREEN, orchestrator.currentSettings().pathTheme)
        assertEquals("Path colour: Green", button.text.toString())
        assertEquals("Style: Custom", (activity.view(R.id.btnStyle) as TextView).text.toString())
    }

    @Test
    fun framingSizeAndDriverSideExplainEachChoice() {
        val activity = create(MainActivity::class.java)
        val orchestrator = CommaAutoApp.orchestrator(activity)
        for (id in listOf(R.id.btnVideoScale, R.id.btnHudSize, R.id.btnDriverSide)) {
            activity.view(id).performClick()
            val list = dialog().listView
            for (i in 0 until list.count) assertEquals(2, list.adapter.getItem(i).toString().lines().size)
            dialog().dismiss()
        }
        activity.view(R.id.btnDriverSide).performClick()
        dialog().choose(1)
        assertEquals("Driver side: Right", (activity.view(R.id.btnDriverSide) as TextView).text.toString())
        assertEquals(DriverSide.RIGHT, orchestrator.uiState.snapshot().driverSide)
    }

    @Test
    fun cameraChoicesLeaveOutTheDriverCameraUnlessTheCommaAllowsIt() {
        val activity = create(MainActivity::class.java)
        val orchestrator = CommaAutoApp.orchestrator(activity)
        activity.view(R.id.btnCameraMode).performClick()
        assertEquals(3, dialog().listView.count)

        // The list can be out of date, so the choice itself is checked too.
        orchestrator.setCameraMode(CameraMode.DRIVER)
        assertEquals(CameraMode.AUTO, orchestrator.currentSettings().cameraMode)
    }

    @Test
    fun presetIsReportedOnlyWhileUnchanged() {
        val settings = CommaSettings().applyPreset(HudPreset.CITY_WIDE)
        assertEquals(HudPreset.CITY_WIDE, settings.matchingPreset())
        assertNull(settings.copy(showTelemetryBadges = false).matchingPreset())
        assertEquals(HudPreset.CITY_WIDE, settings.copy(isMetric = true, cameraMode = CameraMode.ROAD).matchingPreset())
    }

    @Test
    fun listsKeepAValueThatIsNotOneOfTheUsualChoices() {
        assertEquals(listOf(2, 4, 8, 16), listOf(2, 4, 8, 16).including(4))
        assertEquals(listOf(2, 4, 6, 8, 16), listOf(2, 4, 8, 16).including(6))
    }

    @Test
    fun savingTheLastSecondsOffersToTurnTheBufferOn() {
        val activity = create(MainActivity::class.java)
        val orchestrator = CommaAutoApp.orchestrator(activity)
        activity.view(R.id.btnSaveLoop).performClick()
        assertFalse(orchestrator.currentSettings().dashcamLoopBuffer)
        dialog().confirm()
        assertTrue(orchestrator.currentSettings().dashcamLoopBuffer)
        assertTrue((activity.view(R.id.switchDashcamLoop) as CompoundButton).isChecked)
    }

    @Test
    fun deletingAClipNeedsConfirmation() {
        val activity = Robolectric.buildActivity(RecordingsActivity::class.java)
        val store = CommaAutoApp.orchestrator(activity.get()).clipStore
        val file = store.allocateClipFile("clip_1").apply { writeBytes(ByteArray(10)) }
        store.saveMetadata(RecordedClip("clip_1", file.absolutePath, "one.mp4", 1_000L, 10, 10L, 1280, 720, "comma 4"))
        activity.create().start().resume()

        val more = descendants(activity.get().view(R.id.clipsContainer))
            .filterIsInstance<TextView>().first { it.text.toString() == "More" }
        more.performClick()
        val delete = ShadowPopupMenu.getLatestPopupMenu().menu.getItem(1)
        assertEquals("Delete", delete.title.toString())
        ReflectionHelpers.callInstanceMethod<Boolean>(delete, "invoke")
        assertTrue("deleted without asking", file.exists())
        dialog().confirm()
        assertFalse(file.exists())
    }

    @Test
    fun storageLimitIsChosenFromAList() {
        val activity = Robolectric.buildActivity(RecordingsActivity::class.java).create().start().resume().get()
        activity.view(R.id.btnStorageLimit).performClick()
        assertEquals(1, dialog().listView.checkedItemPosition)
        dialog().choose(3)
        assertEquals(16, CommaAutoApp.orchestrator(activity).currentSettings().recordingStorageLimitGb)
        assertEquals("Storage limit: 16 GB", (activity.view(R.id.btnStorageLimit) as TextView).text.toString())
    }

    @Test
    fun notificationPermissionIsAskedOnceWhenBrowserViewStarts() {
        val activity = create(MainActivity::class.java)
        val orchestrator = CommaAutoApp.orchestrator(activity)
        assertNull(shadowOf(activity).lastRequestedPermission)
        try {
            activity.chooseFromDriveMenu(BROWSER_VIEW)
            val asked = shadowOf(activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), asked.requestedPermissions.toList())

            activity.chooseFromDriveMenu(BROWSER_VIEW)
            activity.chooseFromDriveMenu(BROWSER_VIEW)
            assertTrue(asked === shadowOf(activity).lastRequestedPermission)
        } finally {
            orchestrator.stopBrowserView()
        }
    }

    @Test
    fun mainScreenStaysClearOfBarsAndKeyboard() {
        val activity = create(MainActivity::class.java)
        val root = activity.view(R.id.mainRoot)
        val nav = activity.view(R.id.bottomNav)
        dispatch(root, bars = Insets.of(10, 60, 0, 48), keyboard = 0)
        assertEquals(listOf(10, 60, 0, 0), root.paddings())
        assertEquals(48, nav.paddingBottom)
        assertEquals(View.VISIBLE, nav.visibility)

        dispatch(root, bars = Insets.of(0, 60, 0, 48), keyboard = 700)
        assertEquals(listOf(0, 60, 0, 700), root.paddings())
        assertEquals(View.GONE, nav.visibility)

        dispatch(root, bars = Insets.of(0, 60, 0, 48), keyboard = 0)
        assertEquals(listOf(0, 60, 0, 0), root.paddings())
        assertEquals(View.VISIBLE, nav.visibility)
    }

    @Test
    fun listScreensAddBarsToTheirOwnPadding() {
        for ((type, id) in listOf(RecordingsActivity::class.java to R.id.recordingsRoot, TripHistoryActivity::class.java to R.id.tripHistoryRoot)) {
            val root = create(type).view(id)
            val before = root.paddings()
            repeat(2) { dispatch(root, bars = Insets.of(0, 60, 0, 48), keyboard = 0) }
            assertEquals(listOf(before[0], before[1] + 60, before[2], before[3] + 48), root.paddings())
        }
    }

    @Test
    fun liveViewMovesOnlyItsControls() {
        val activity = create(LiveViewActivity::class.java)
        dispatch(activity.view(R.id.liveViewRoot), bars = Insets.of(80, 0, 0, 0), keyboard = 0)
        assertEquals(80, activity.view(R.id.liveOverlays).paddingLeft)
        assertEquals(0, activity.view(R.id.liveViewRoot).paddingLeft)
    }

    @Test
    fun controlsAreLargeEnoughAndTextIsReadable() {
        val activities = listOf(
            MainActivity::class.java, LiveViewActivity::class.java, RecordingsActivity::class.java, TripHistoryActivity::class.java, TripReplayActivity::class.java,
            CommaControlActivity::class.java, CommaDrivesActivity::class.java, ConnectGuideActivity::class.java,
        )
        for (type in activities) {
            val activity = create(type)
            val content = activity.view(android.R.id.content) as ViewGroup
            val all = descendants(content)
            all.forEach { if (it.id in HIDDEN_AT_FIRST || it.id == R.id.btnDemoScenario || it.id == R.id.switchDemoMode) it.visibility = View.VISIBLE }
            val density = activity.resources.displayMetrics.density
            content.measure(exactly(360 * density), exactly(800 * density))
            content.layout(0, 0, content.measuredWidth, content.measuredHeight)
            for (view in all.filter { it.isShown || it.id != View.NO_ID }) {
                val unnamed = view.id == View.NO_ID || view.id ushr 24 == 0 // made while the app runs
                val name = if (unnamed) view.javaClass.simpleName else activity.resources.getResourceName(view.id)
                if (view is TextView && view.text.isNotEmpty() && name.startsWith("ai.comma")) {
                    assertTrue("$name text is ${view.textSize / density}", view.textSize / density >= 12f)
                }
                if (view.isClickable && view.height > 0 && name.startsWith("ai.comma") && view.id != R.id.appTitle) {
                    assertTrue("$name is ${view.height / density} dp high", view.height / density >= 48f)
                }
            }
        }
    }

    @Test
    fun drawnViewsAndIconsAreDescribed() {
        val main = create(MainActivity::class.java)
        val live = create(LiveViewActivity::class.java)
        val trips = Robolectric.buildActivity(TripHistoryActivity::class.java).create().start().resume().get()
        assertEquals("Car screen preview. Not connected.", main.view(R.id.hudPreview).contentDescription)
        assertEquals("Road view. Not connected.", live.view(R.id.liveHudView).contentDescription)
        assertEquals("Driving details. Not connected.", live.view(R.id.detailsDashboardView).contentDescription)
        assertEquals("Close Live view", live.view(R.id.btnLiveExit).contentDescription)
        assertTrue(trips.view(R.id.driveSummaryChart).contentDescription.startsWith("Drive summary."))
    }

    private fun Activity.chooseFromDriveMenu(position: Int) {
        view(R.id.btnDriveMore).performClick()
        ReflectionHelpers.callInstanceMethod<Boolean>(ShadowPopupMenu.getLatestPopupMenu().menu.getItem(position), "invoke")
    }

    private fun exactly(px: Float) = View.MeasureSpec.makeMeasureSpec(px.toInt(), View.MeasureSpec.EXACTLY)

    private fun View.paddings() = listOf(paddingLeft, paddingTop, paddingRight, paddingBottom)

    private fun dispatch(root: View, bars: Insets, keyboard: Int) {
        ViewCompat.dispatchApplyWindowInsets(
            root,
            WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), bars)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                .build(),
        )
    }

    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) view.children.flatMap { descendants(it) }.toList() else emptyList()

    private companion object {
        const val BROWSER_VIEW = 3
        val HIDDEN_AT_FIRST = listOf(
            R.id.tabDrive, R.id.tabLibrary, R.id.tabDevice, R.id.tabSettings, R.id.welcomeCard, R.id.framingCard, R.id.connectionMore, R.id.settingsSection,
            R.id.sectionDisplay, R.id.sectionSounds, R.id.sectionRecording, R.id.sectionUnits, R.id.sectionPrivacy, R.id.sectionBackup,
            R.id.sectionHelp, R.id.previewToolbar, R.id.rowKey,)
    }

    @Test
    fun ownStyleIsOfferedAgainAfterABuiltInOne() {
        val activity = create(MainActivity::class.java)
        val orchestrator = CommaAutoApp.orchestrator(activity)
        val button = activity.view(R.id.btnStyle)
        button.performClick()
        assertEquals("no own style yet", HudPreset.entries.size, dialog().listView.count)
        dialog().dismiss()

        orchestrator.updateSettings { it.copy(pathTheme = PathColorTheme.STOCK_GREEN) }
        button.performClick()
        assertEquals(HudPreset.entries.size, dialog().listView.checkedItemPosition)
        dialog().choose(0)
        assertEquals(HudPreset.HIGHWAY, orchestrator.currentSettings().matchingPreset())
        button.performClick()
        dialog().choose(HudPreset.entries.size)
        assertEquals(PathColorTheme.STOCK_GREEN, orchestrator.currentSettings().pathTheme)
    }
}
