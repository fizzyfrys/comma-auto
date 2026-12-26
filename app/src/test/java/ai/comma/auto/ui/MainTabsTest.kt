package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.service.CommaSettingsRepository
import ai.comma.auto.service.ConnectProblem
import ai.comma.auto.service.SavedCommaHost
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.CompoundButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.bottomnavigation.BottomNavigationView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/** The activity is only created, never started, because starting it scans the real network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class MainTabsTest {
    private val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
    private val controller = Robolectric.buildActivity(MainActivity::class.java)
    private val activity: MainActivity get() = controller.get()

    private fun Activity.shown(id: Int): Boolean {
        var view: View? = findViewById(id)
        while (view != null) {
            if (view.visibility != View.VISIBLE) return false
            view = view.parent as? View
        }
        return true
    }

    private fun text(id: Int) = activity.findViewById<TextView>(id).text.toString()

    private fun click(id: Int) = activity.findViewById<View>(id).performClick()

    private fun open(tab: Int) {
        activity.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = tab
    }

    @Test
    fun eachTabShowsOnItsOwn() {
        controller.create()
        val tabs = mapOf(
            R.id.nav_drive to R.id.tabDrive,
            R.id.nav_library to R.id.tabLibrary,
            R.id.nav_device to R.id.tabDevice,
            R.id.nav_settings to R.id.tabSettings,
        )
        for ((item, tab) in tabs) {
            open(item)
            for (other in tabs.values) assertEquals(other == tab, activity.shown(other))
            assertEquals(item == R.id.nav_drive, activity.shown(R.id.previewCard))
            assertEquals(item == R.id.nav_drive, activity.shown(R.id.btnDriveMore))
        }
    }

    @Test
    fun demoAndListenStayHiddenUntilAllowed() {
        controller.create()
        open(R.id.nav_device)
        assertFalse(activity.shown(R.id.switchListen))
        open(R.id.nav_settings)
        click(R.id.rowHelp)
        assertTrue(activity.shown(R.id.sectionHelp))
        assertFalse(activity.shown(R.id.switchDemoMode))
        assertFalse(activity.shown(R.id.btnDemoScenario))

        orchestrator.uiState.setCabinAccess(driverCameraAllowed = false, microphoneAllowed = true, microphoneOn = false)
        open(R.id.nav_device)
        assertTrue(activity.shown(R.id.switchListen))

        repeat(7) { click(R.id.appTitle) }
        open(R.id.nav_settings)
        assertTrue(activity.shown(R.id.switchDemoMode))
        assertTrue(activity.shown(R.id.btnDemoScenario))
    }

    @Test
    fun settingsOpenOneSectionAtATimeAndBackCloses() {
        controller.create()
        open(R.id.nav_settings)
        assertTrue(activity.shown(R.id.settingsList))
        for (section in SettingsTab.Section.entries) {
            click(section.row)
            assertFalse(activity.shown(R.id.settingsList))
            for (other in SettingsTab.Section.entries) assertEquals(other == section, activity.shown(other.content))
            assertEquals(section == SettingsTab.Section.DISPLAY, activity.shown(R.id.previewCard))
            assertEquals(activity.getString(section.title), text(R.id.txtSettingsTitle))
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(activity.shown(R.id.settingsList))
        }
        assertFalse(activity.isFinishing)
    }

    @Test
    fun rotationKeepsTheTabAndSection() {
        controller.create()
        open(R.id.nav_settings)
        click(R.id.rowUnits)
        controller.recreate()
        assertTrue(activity.shown(R.id.sectionUnits))
        assertEquals(R.id.nav_settings, activity.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId)
    }

    @Test
    fun switchesFollowAndChangeTheStoredValue() {
        controller.create()
        val metric = activity.findViewById<CompoundButton>(R.id.switchMetric)
        orchestrator.updateSettings { it.copy(isMetric = true) }
        activity.refresh()
        assertTrue(metric.isChecked)
        metric.performClick()
        assertFalse(orchestrator.currentSettings().isMetric)
    }

    @Test
    fun firstRunOffersToConnectAndCanBeSkipped() {
        controller.create()
        assertTrue(activity.shown(R.id.welcomeCard))
        assertFalse(activity.shown(R.id.btnQuickRecord))
        click(R.id.btnWelcomeDismiss)
        assertFalse(activity.shown(R.id.welcomeCard))
        assertTrue(activity.shown(R.id.btnQuickRecord))
    }

    /** Filling the screen was the old default, so whoever still has it is told once about Automatic. */
    @Test
    fun automaticFramingIsOfferedOnce() {
        val repo = orchestrator.settingsRepo
        repo.setWelcomeDismissed()
        controller.create()
        assertFalse(activity.shown(R.id.framingCard))

        // As stored by an older version, not picked by the user.
        val old = repo.update { it.copy(videoScaleMode = VideoScaleMode.FILL_SCREEN) }
        orchestrator.updateSettings { old }
        repo.forgetFramingHint()
        activity.refresh()
        assertTrue(activity.shown(R.id.framingCard))
        click(R.id.btnFramingSwitch)
        assertEquals(VideoScaleMode.AUTOMATIC, orchestrator.currentSettings().videoScaleMode)
        assertFalse(activity.shown(R.id.framingCard))

        orchestrator.updateSettings { it.copy(videoScaleMode = VideoScaleMode.FILL_SCREEN) }
        activity.refresh()
        assertFalse(activity.shown(R.id.framingCard)) // now it was picked

        repo.forgetFramingHint()
        activity.refresh()
        click(R.id.btnFramingDismiss)
        assertFalse(activity.shown(R.id.framingCard))
        assertEquals(VideoScaleMode.FILL_SCREEN, orchestrator.currentSettings().videoScaleMode)
    }

    private fun CommaSettingsRepository.forgetFramingHint() {
        assertTrue(isFramingHintDismissed())
        RuntimeEnvironment.getApplication().getSharedPreferences("comma_auto_prefs", Context.MODE_PRIVATE)
            .edit().remove("framing_hint_dismissed").commit()
    }

    @Test
    fun captureButtonsNeedAPicture() {
        orchestrator.settingsRepo.setWelcomeDismissed()
        controller.create()
        val buttons = listOf(R.id.btnQuickRecord, R.id.btnBookmarkMoment, R.id.btnSaveLoop)
        assertTrue(buttons.none { activity.findViewById<View>(it).isEnabled })

        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        activity.refresh()
        assertTrue(buttons.all { activity.findViewById<View>(it).isEnabled })
        assertFalse(activity.shown(R.id.btnDriveAction))
    }

    @Test
    fun statusLineSaysWhatIsWrongAndWhatToDo() {
        fun snap(phase: ConnectionPhase, connected: Boolean = false) = orchestrator.uiState.run {
            setConnectionState(phase, connected, host = "192.0.2.1")
            snapshot()
        }
        assertEquals(DriveAction.ENTER_ADDRESS, driveStatus(snap(ConnectionPhase.DISCOVERING), null).action)
        assertEquals(DriveAction.TRY_AGAIN, driveStatus(snap(ConnectionPhase.DISCOVERING), ConnectProblem.NOT_FOUND).action)
        assertEquals("192.0.2.1", driveStatus(snap(ConnectionPhase.CONNECTING), null).name)
        assertEquals(DriveAction.ENTER_KEY, driveStatus(snap(ConnectionPhase.CONNECTING), ConnectProblem.ACCESS_KEY).action)
        assertEquals(DriveAction.CHECK_COMMA, driveStatus(snap(ConnectionPhase.CONNECTING), ConnectProblem.NO_ANSWER).action)
        assertEquals(DriveAction.EXIT_DEMO, driveStatus(snap(ConnectionPhase.DEMO_SIMULATION), ConnectProblem.NOT_FOUND).action)
        assertEquals(DriveAction.OPEN_HOTSPOT, driveStatus(snap(ConnectionPhase.DISCOVERING), ConnectProblem.NO_NETWORK).action)
        assertNull(driveStatus(snap(ConnectionPhase.CONNECTING), ConnectProblem.HOT).action)
        // An old problem says nothing about a live picture
        assertNull(driveStatus(snap(ConnectionPhase.CONNECTED, connected = true), ConnectProblem.NO_ANSWER).help)
        orchestrator.uiState.setTelemetryStale(true)
        assertEquals(R.string.drive_paused, driveStatus(orchestrator.uiState.snapshot(), null).text)
        orchestrator.uiState.setTelemetryStale(false)
        orchestrator.uiState.setPreferences(phoneHot = true)
        assertEquals(DriveAction.SHOW_VIDEO, driveStatus(orchestrator.uiState.snapshot(), null).action)
    }

    @Test
    fun knownHostPrefersWhatTheUserTyped() {
        assertNull(orchestrator.knownHost())
        orchestrator.settingsRepo.saveHost(SavedCommaHost("Car", "192.0.2.3"))
        assertEquals("192.0.2.3", orchestrator.knownHost())
        orchestrator.updateSettings { it.copy(manualHost = "192.0.2.2") }
        assertEquals("192.0.2.2", orchestrator.knownHost())
        orchestrator.uiState.setConnectionState(ConnectionPhase.DEMO_SIMULATION, connected = true, host = "demo.comma.local")
        assertEquals("192.0.2.2", orchestrator.knownHost())
    }

    @Test
    fun connectingSavesTheTypedAddressAndKey() {
        controller.create()
        open(R.id.nav_device)
        activity.findViewById<TextView>(R.id.editAccessKey).text = "ABCDEFGHJKMNPQRS"
        // No address, so that nothing is contacted
        activity.findViewById<TextView>(R.id.editPort).text = "5002"
        click(R.id.btnConnect)
        assertEquals("ABCDEFGHJKMNPQRS", orchestrator.currentSettings().accessKey)
        assertEquals(5002, orchestrator.currentSettings().port)
        assertEquals("No address yet. Find your comma or type its address below.", text(R.id.txtDeviceState))
    }

    @Test
    fun pairingLinkAsksFirstAndFillsInTheKey() {
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("commaauto://pair?k=ABCDEFGHJKMNPQRS"))
        val linked = Robolectric.buildActivity(MainActivity::class.java, link).create().get()
        assertEquals("", orchestrator.currentSettings().accessKey)
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("ABCDEFGHJKMNPQRS", orchestrator.currentSettings().accessKey)
        linked.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.nav_device
        assertEquals("ABCDEFGHJKMNPQRS", linked.findViewById<TextView>(R.id.editAccessKey).text.toString())
    }

    private val networkLink = "commaauto://pair?k=ABCDEFGHJKMNPQRS&n=CommaAuto-AB23&p=QRSTUVWXYZ234567"

    @Test
    fun oneScanAlsoAddsThePrivateNetworkAndOpensItsSetup() {
        val first = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(networkLink))).create()
        val state = android.os.Bundle()
        first.saveInstanceState(state)
        first.destroy()
        ShadowDialog.reset()
        controller.create(state) // the phone was turned
        val question = ShadowDialog.getLatestDialog() as AlertDialog
        val message = question.findViewById<TextView>(android.R.id.message)!!.text
        assertTrue(message.contains("private network") && message.contains("How to connect"))
        assertEquals("", orchestrator.currentSettings().commaApSsid)

        question.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        val settings = orchestrator.currentSettings()
        assertEquals(listOf("ABCDEFGHJKMNPQRS", "CommaAuto-AB23", "QRSTUVWXYZ234567"), listOf(settings.accessKey, settings.commaApSsid, settings.commaApPassphrase))
        assertEquals(ConnectivityMode.COMMA_AP_SCOPED, settings.connectivityMode)
        val next = shadowOf(activity).nextStartedActivity
        assertEquals(DirectLinkActivity::class.java.name, next.component?.className)
        assertTrue(next.getBooleanExtra("connect", false))
        assertFalse("other apps could read it", next.extras.toString().contains("QRSTUVWX"))
    }

    @Test
    @Config(sdk = [31])
    fun olderAndroidGetsOnlyTheKey() {
        val linked = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse(networkLink))).create().get()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("ABCDEFGHJKMNPQRS", orchestrator.currentSettings().accessKey)
        assertEquals(ConnectivityMode.AUTO_LAN, orchestrator.currentSettings().connectivityMode)
        assertNull(shadowOf(linked).nextStartedActivity)
    }

    @Test
    fun pairingLinksAreCheckedStrictly() {
        assertNull(PairingLink.parse(Uri.parse("commaauto://pair?k=ABCDEFGHJKMNPQRS"))!!.network)
        assertEquals("CommaAuto-AB23", PairingLink.parse(Uri.parse(networkLink))!!.network!!.name)
        for (bad in listOf(
            "commaauto:x",
            "commaauto://other?k=ABCDEFGHJKMNPQRS",
            "commaauto://pair?k=short",
            "commaauto://pair?n=CommaAuto-AB23&p=QRSTUVWXYZ234567",
            "commaauto://pair?k=ABCDEFGHJKMNPQRS&n=CommaAuto-AB23",
            "commaauto://pair?k=ABCDEFGHJKMNPQRS&p=QRSTUVWXYZ234567",
            "commaauto://pair?k=ABCDEFGHJKMNPQRS&n=&p=",
            "commaauto://pair?k=ABCDEFGHJKMNPQRS&n=weedle-1234&p=QRSTUVWXYZ234567",
            "commaauto://pair?k=ABCDEFGHJKMNPQRS&n=CommaAuto-AB23%0A&p=QRSTUVWXYZ234567",
            "commaauto://pair?k=ABCDEFGHJKMNPQRS&n=CommaAuto-AB23&p=qrstuvwxyz234567",
        )) assertNull(bad, PairingLink.parse(Uri.parse(bad)))
    }

    @Test
    fun libraryOpensSnapshotsDirectly() {
        controller.create()
        open(R.id.nav_library)
        click(R.id.btnSnapshots)
        val intent = shadowOf(activity).nextStartedActivity
        val recordings = Robolectric.buildActivity(RecordingsActivity::class.java, intent).create().start().resume().get()
        assertTrue(recordings.findViewById<CompoundButton>(R.id.btnFilterSnaps).isChecked)
        assertTrue(recordings.findViewById<TextView>(R.id.txtEmptyState).text.startsWith("No snapshots yet."))
    }

    @Test
    fun checkingTheConnectionKeepsTheTypedAddress() {
        controller.create()
        open(R.id.nav_device)
        val host = activity.findViewById<android.widget.EditText>(R.id.editHost)
        host.setText("127.0.0.1")
        activity.findViewById<android.widget.EditText>(R.id.editPort).setText("1")
        activity.findViewById<android.widget.EditText>(R.id.editAccessKey).setText("ABCDEFGHJKMNPQRS")
        click(R.id.btnTestConnection)
        activity.refresh()
        assertEquals("127.0.0.1", host.text.toString())
        assertEquals("ABCDEFGHJKMNPQRS", orchestrator.currentSettings().accessKey)
    }

    @Test
    fun pairingQuestionSurvivesTurningThePhone() {
        val link = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("commaauto://pair?k=ABCDEFGHJKMNPQRS"))
        val first = Robolectric.buildActivity(MainActivity::class.java, link).create()
        val state = android.os.Bundle()
        first.saveInstanceState(state)
        first.destroy()
        ShadowDialog.reset()

        controller.create(state)
        val question = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        assertTrue(question.isShowing)
        assertEquals("", orchestrator.currentSettings().accessKey)
        question.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("ABCDEFGHJKMNPQRS", orchestrator.currentSettings().accessKey)
    }

    @Test
    fun lastDriveIsShownAfterParkingAndOpensTheTrips() {
        controller.create()
        assertEquals("No drive in progress", text(R.id.txtDriveTripSummary))
        val trips = orchestrator.driveInsights
        repeat(2) { trips.recordLiveSample(vEgoMs = 26.8224, engaged = true, dtSec = 4.0, nowMs = 1_735_689_600_000L + it) }
        trips.recordSessionDisengagement()
        trips.markSessionEnded(1_735_689_700_000L)
        activity.refresh()
        assertEquals("Last drive: 0.1 mi · 100% assisted · 1 disengagement", text(R.id.txtDriveTripSummary))
        click(R.id.txtDriveTripSummary)
        assertEquals(TripHistoryActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
    }

    @Test
    fun exitDemoAlsoHidesItsControls() {
        controller.create()
        orchestrator.setDemoUnlocked(true)
        orchestrator.uiState.setConnectionState(ConnectionPhase.DEMO_SIMULATION, connected = true)
        activity.refresh()
        click(R.id.btnDriveAction)
        assertFalse(orchestrator.currentSettings().demoMode)
        assertFalse(orchestrator.demoControlsVisible())
    }
}
