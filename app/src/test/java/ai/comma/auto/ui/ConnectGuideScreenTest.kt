package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.service.ConnectProblem
import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.NetworkInterface

/** Activities are only created, never started, because starting one scans the real network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class ConnectGuideScreenTest {
    private val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())

    private fun open(state: GuideState? = null): ConnectGuideActivity {
        state?.let { orchestrator.settingsRepo.connectGuide = it.save() }
        return Robolectric.buildActivity(ConnectGuideActivity::class.java).create().get()
    }

    private fun Activity.view(id: Int): View = findViewById(id)
    private fun Activity.text(id: Int) = findViewById<TextView>(id).text.toString()
    private fun Activity.click(id: Int) = view(id).performClick()
    private fun Activity.answer(position: Int) = findViewById<RadioGroup>(R.id.guideAnswers).getChildAt(position).performClick()

    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) view.children.flatMap { descendants(it) }.toList() else emptyList()

    private fun Activity.shown() = descendants(view(android.R.id.content)).filter { view ->
        generateSequence(view) { it.parent as? View }.all { it.isVisible }
    }

    private fun Activity.filledButtons() = shown().filterIsInstance<MaterialButton>().filter {
        it.strokeWidth == 0 && Color.alpha(it.backgroundTintList!!.getColorForState(intArrayOf(android.R.attr.state_enabled), 0)) == 255
    }

    private fun Activity.choose(way: ConnectWay) {
        val card = (view(R.id.guideWays) as ViewGroup).children
            .single { it.findViewById<TextView>(R.id.txtWayName)?.text == getString(way.label) }
        descendants(card).single { it.isVisible && (it.id == R.id.btnWayBest || it.id == R.id.btnWayChoose) }.performClick()
    }

    @Test
    fun threeAnswersLeadToASetup() {
        val first = open()
        assertFalse(first.view(R.id.btnGuideNext).isEnabled)
        first.answer(1)
        first.click(R.id.btnGuideNext)
        assertEquals("Question 2 of 3", first.text(R.id.txtGuideProgress))
        assertEquals("What do you want to see?", ViewCompat.getAccessibilityPaneTitle(first.view(R.id.guideScroll)))

        val second = open() // the app was closed
        second.answer(1)
        second.click(R.id.btnGuideNext)
        second.answer(1)
        second.click(R.id.btnGuideNext)
        assertEquals("Best for you", second.text(R.id.txtGuideTitle))
        assertEquals("the way is not changed by answering", ConnectivityMode.AUTO_LAN, orchestrator.currentSettings().connectivityMode)
        assertTrue(orchestrator.currentSettings().telemetryOnly)
        assertEquals("USB cable (experimental)", second.text(R.id.txtWayName))
        val names = second.shown().filter { it.id == R.id.txtWayName }.map { (it as TextView).text.toString() }
        assertEquals(ConnectWay.entries.size, names.toSet().size)
        assertEquals("what can't work comes last", "Connect straight to the comma (experimental)", names.last())
        assertEquals("Set this up: USB cable (experimental)", second.view(R.id.btnWayBest).contentDescription)

        second.choose(ConnectWay.PHONE_LINK)
        assertEquals(ConnectivityMode.WIFI_DIRECT_AP, orchestrator.currentSettings().connectivityMode)
        assertEquals("Start streaming on the comma", second.text(R.id.txtGuideTitle))
        repeat(3) { second.click(R.id.btnGuideNext) }

        val third = open()
        assertEquals("Turn on the link once", third.text(R.id.txtGuideTitle))
        assertTrue(third.text(R.id.txtGuideText).startsWith("Wireless Android Auto must not run during this step"))
        third.click(R.id.btnGuideAction)
        assertEquals(DirectLinkActivity::class.java.name, shadowOf(third).nextStartedActivity.component?.className)
        third.onBackPressedDispatcher.onBackPressed()
        assertEquals("Turn the car on", third.text(R.id.txtGuideTitle))
        assertFalse(third.isFinishing)
    }

    @Test
    fun choosingWithoutQuestionsKeepsTheVideoSetting() {
        orchestrator.setStatsOnly(true)
        val activity = open(GuideState(page = GuidePage.WAYS))
        assertEquals("All ways to connect", activity.text(R.id.txtGuideTitle))
        assertTrue(activity.text(R.id.txtGuideBluetooth).startsWith("Bluetooth carries stats, never video."))
        val wifi = activity.view(R.id.guideWays) as ViewGroup
        assertEquals("In use now", wifi.getChildAt(0).findViewById<TextView>(R.id.txtWayInUse).text.toString())
        wifi.getChildAt(0).findViewById<View>(R.id.btnWayChoose).performClick()
        assertTrue(orchestrator.currentSettings().telemetryOnly)
        assertEquals(ConnectivityMode.AUTO_LAN, orchestrator.currentSettings().connectivityMode)
    }

    @Test
    fun anOldAnswerNeverChangesTheVideoSetting() {
        // Answered "video" once, then turned on stats only in the car
        orchestrator.setStatsOnly(true)
        val old = GuideState(GuidePage.WAYS, AndroidAuto.NONE, video = true, hotspot = false, way = ConnectWay.USB_CABLE, step = 2)
        for (way in listOf(ConnectWay.USB_CABLE, ConnectWay.SHARED_WIFI)) {
            open(old).choose(way)
            assertTrue("$way", orchestrator.currentSettings().telemetryOnly)
        }
        // The question starts from the setting, and only "Next" changes it
        val asked = open(old.copy(page = GuidePage.PICTURE))
        val answers = asked.findViewById<RadioGroup>(R.id.guideAnswers)
        assertTrue((answers.getChildAt(1) as CompoundButton).isChecked)
        asked.answer(0)
        assertTrue(orchestrator.currentSettings().telemetryOnly)
        asked.click(R.id.btnGuideNext)
        assertFalse(orchestrator.currentSettings().telemetryOnly)
        // Leaving the question for the list keeps the answer too
        val left = open(old.copy(page = GuidePage.PICTURE))
        left.answer(1)
        left.click(R.id.btnGuideOther)
        assertTrue(orchestrator.currentSettings().telemetryOnly)
    }

    private fun Activity.names() = shown().filter { it.id == R.id.txtWayName }.map { (it as TextView).text.toString() }

    @Test
    fun bluetoothComesSecondOnlyForStatsWithoutAHotspot() {
        val name = "Bluetooth, stats only (experimental)"
        for (car in AndroidAuto.entries) {
            val fits = open(GuideState(GuidePage.WAYS, car, video = false, hotspot = false))
            assertEquals("$car", 1, fits.names().indexOf(name))
            assertEquals(ConnectWay.entries.size, fits.names().size)
            assertEquals(1, fits.filledButtons().size)
            val card = (fits.view(R.id.guideWays) as ViewGroup).getChildAt(1)
            assertTrue(card.findViewById<TextView>(R.id.txtWayReason).text.startsWith("This also fits you, but only if"))
            for (other in listOf(true to false, false to true, true to true)) {
                val ways = open(GuideState(GuidePage.WAYS, car, video = other.first, hotspot = other.second)).view(R.id.guideWays) as ViewGroup
                val plain = ways.children.single { it.findViewById<TextView>(R.id.txtWayName)?.text == name }
                assertFalse(plain.findViewById<View>(R.id.txtWayReason).isVisible)
            }
        }
    }

    @Test
    fun bluetoothAsksForItsPermissionOnlyInItsOwnStep() {
        val app = RuntimeEnvironment.getApplication()
        app.getSystemService(BluetoothManager::class.java).adapter.let { shadowOf(it).setEnabled(true) }
        val activity = open(GuideState(GuidePage.WAYS))
        activity.choose(ConnectWay.BLUETOOTH)
        assertEquals(ConnectivityMode.BLUETOOTH, orchestrator.currentSettings().connectivityMode)
        assertFalse("the user's own choice stays", orchestrator.currentSettings().telemetryOnly)
        repeat(4) {
            assertNull(shadowOf(activity).lastRequestedPermission)
            activity.click(R.id.btnGuideNext)
        }
        assertEquals("Allow Bluetooth", activity.text(R.id.txtGuideTitle))
        assertFalse(activity.view(R.id.txtGuideCheck).isVisible)
        activity.click(R.id.btnGuideAction)
        val request = shadowOf(activity).lastRequestedPermission
        assertEquals(
            setOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT), request.requestedPermissions.toSet(),
        )
        fun answer(result: Int) =
            activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, IntArray(2) { result })
        answer(PackageManager.PERMISSION_DENIED)
        assertTrue(activity.text(R.id.txtGuideCheck).startsWith("Android did not allow Bluetooth."))

        shadowOf(app).grantPermissions(*request.requestedPermissions)
        val allowed = open()
        assertEquals("This phone's Bluetooth is on and allowed.", allowed.text(R.id.txtGuideCheck))
        app.getSystemService(BluetoothManager::class.java).adapter.let { shadowOf(it).setEnabled(false) }
        assertEquals("This phone's Bluetooth is off.", open().text(R.id.txtGuideCheck))

        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "")
        allowed.click(R.id.btnGuideNext)
        assertEquals("It works! Stats arrive from your comma over Bluetooth.", allowed.text(R.id.txtGuideCheck))
        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        assertEquals("Look again", open().text(R.id.btnGuideNext))
    }

    @Test
    fun overBluetoothTheScreensPromiseNoVideoAndShowNoAddress() {
        orchestrator.updateSettings { it.copy(manualHost = "192.0.2.1", connectivityMode = ConnectivityMode.BLUETOOTH) }
        val main = Robolectric.buildActivity(MainActivity::class.java).create().get()
        main.findViewById<View>(R.id.nav_device).performClick()
        val switch = main.view(R.id.switchStatsOnly) as CompoundButton
        assertTrue(switch.isChecked && !switch.isEnabled)
        assertFalse(main.view(R.id.btnLinkSetup).isVisible)
        assertEquals("How to connect: Bluetooth, stats only (experimental)", main.text(R.id.btnConnectBy))
        val snap = orchestrator.uiState.snapshot()
        assertTrue(main.diagnosticsLine(snap).contains("Bluetooth"))
        assertEquals(R.string.check_not_found_bt, driveStatus(snap, ConnectProblem.NOT_FOUND).help)

        orchestrator.updateSettings { it.copy(connectivityMode = ConnectivityMode.AUTO_LAN) }
        main.refresh()
        assertTrue(switch.isEnabled && !switch.isChecked)
    }

    @Test
    fun anotherAnswerAboutTheCarKeepsThePlaceInTheSetup() {
        val activity = open(GuideState(GuidePage.WAYS, AndroidAuto.WIRELESS, true, false, ConnectWay.PHONE_LINK, step = 5))
        activity.click(R.id.btnGuideOther)
        activity.answer(0) // with a cable there is no wireless test
        repeat(2) { activity.click(R.id.btnGuideNext) }
        activity.answer(1)
        activity.click(R.id.btnGuideNext)
        activity.choose(ConnectWay.PHONE_LINK)
        assertEquals("Check the connection", activity.text(R.id.txtGuideTitle))
    }

    @Test
    fun pairingForTheCommasNetworkNeedsTheNetworkToo() {
        orchestrator.updateSettings { it.copy(accessKey = "ABCDEFGHJKMNPQRS") }
        val step = ConnectWay.COMMA_NETWORK.steps(AndroidAuto.CABLE).indexOf(GuideStep.PAIR_NETWORK)
        val state = GuideState(GuidePage.STEPS, AndroidAuto.CABLE, true, false, ConnectWay.COMMA_NETWORK, step)
        assertTrue(open(state).text(R.id.txtGuideCheck).contains("Scan the code again"))
        orchestrator.updateSettings { it.copy(commaApSsid = "CommaAuto-AB23", commaApPassphrase = "QRSTUVWXYZ234567") }
        val done = open(state).text(R.id.txtGuideCheck)
        assertTrue(done, done.contains("name and password"))
        assertEquals("This phone already has an access key.", open(state.copy(way = ConnectWay.USB_CABLE, step = 1)).text(R.id.txtGuideCheck))
    }

    @Test
    fun theExplanationComesBackAfterTheLastStep() {
        val activity = open(GuideState(GuidePage.STEPS, AndroidAuto.NONE, true, false, ConnectWay.USB_CABLE, 6))
        assertFalse(activity.view(R.id.txtGuideText).isVisible)
        activity.click(R.id.btnGuideOther)
        assertTrue(activity.view(R.id.txtGuideText).isVisible)
    }

    @Test
    fun theCheckFinishesTheGuide() {
        val last = GuideState(GuidePage.STEPS, AndroidAuto.NONE, true, false, ConnectWay.SHARED_WIFI, 5)
        val waiting = open(last)
        assertEquals("Look again", waiting.text(R.id.btnGuideNext))
        // Found through a saved address that is on no network of this phone, such as a VPN
        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        orchestrator.uiState.updateFps(telemetryFps = 20, videoFps = 20)
        assertTrue(open(last).text(R.id.txtGuideCheck).startsWith("Your comma answers, but"))
        val near = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }.mapNotNull { it.hostAddress }.firstOrNull(orchestrator::isOnSharedNetwork)
        assumeTrue("this computer has no network", near != null)
        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = near)
        val cable = open(last.copy(way = ConnectWay.USB_CABLE, step = 6))
        assertTrue(cable.text(R.id.txtGuideCheck), cable.text(R.id.txtGuideCheck).startsWith("Your comma answers, but not over the cable"))
        assertEquals("Look again", cable.text(R.id.btnGuideNext))
        val activity = open(last)
        assertTrue(activity.text(R.id.txtGuideCheck).startsWith("It works!"))
        activity.click(R.id.btnGuideNext)
        assertTrue(activity.isFinishing)
        assertEquals(GuidePage.WAYS, GuideState.load(orchestrator.settingsRepo.connectGuide).page)
        assertTrue(orchestrator.settingsRepo.isWelcomeDismissed())

        val main = Robolectric.buildActivity(MainActivity::class.java).create().get()
        main.findViewById<View>(R.id.nav_device).performClick()
        assertEquals("How to connect: " + main.getString(ConnectWay.SHARED_WIFI.label), main.text(R.id.btnConnectBy))
    }

    @Test
    @Config(sdk = [31])
    fun olderAndroidIsToldAndNothingChanges() {
        val activity = open(GuideState(page = GuidePage.WAYS))
        val cards = (activity.view(R.id.guideWays) as ViewGroup).children.toList()
        val comma = cards.last()
        assertEquals("Connecting straight to the comma needs Android 13 or newer.", comma.findViewById<TextView>(R.id.txtWayObstacle).text.toString())
        comma.findViewById<View>(R.id.btnWayChoose).performClick()
        assertEquals(ConnectivityMode.AUTO_LAN, orchestrator.currentSettings().connectivityMode)
        assertEquals(GuidePage.WAYS, GuideState.load(orchestrator.settingsRepo.connectGuide).page)
    }

    @Test
    fun everyPageHasOneMainButtonAndFitsSmallPhonesWithLargeText() {
        val pages = GuidePage.entries.filter { it < GuidePage.STEPS }.map { GuideState(it, AndroidAuto.WIRELESS, true, false) } +
            GuideState(GuidePage.WAYS) +
            ConnectWay.entries.flatMap { way -> way.steps(null).indices.map { GuideState(GuidePage.STEPS, way = way, step = it) } }
        for (scale in listOf(1f, 2f)) {
            RuntimeEnvironment.setQualifiers("w320dp-h480dp")
            RuntimeEnvironment.setFontScale(scale)
            for (page in pages) {
                val activity = open(page)
                val content = activity.view(android.R.id.content)
                content.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
                content.layout(0, 0, 320, 480)
                assertEquals("$page", 1, activity.filledButtons().size)
                for (view in activity.shown()) {
                    if (view.isClickable) assertTrue("$page ${view.javaClass.simpleName} ${view.height}", view.height >= 48)
                    if (view !is TextView || view.layout == null) continue
                    assertTrue("$page cuts off ${view.text}", view.height >= view.layout.height)
                    assertTrue("$page cuts off ${view.text}", view.layout.width <= view.width)
                }
            }
        }
    }

    @Test
    fun theGuideOpensFromTheFirstCardTheDeviceTabAndAFailure() {
        val main = Robolectric.buildActivity(MainActivity::class.java).create().get()
        fun next() = shadowOf(main).nextStartedActivity?.component?.className
        main.click(R.id.btnWelcomeGuide)
        assertEquals(ConnectGuideActivity::class.java.name, next())
        orchestrator.settingsRepo.setWelcomeDismissed()
        main.refresh()
        assertFalse("nothing has failed yet", main.view(R.id.btnDriveGuide).isVisible)
        for (problem in ConnectProblem.entries) assertTrue(driveStatus(orchestrator.uiState.snapshot(), problem).help != null)
        main.click(R.id.btnDriveGuide)
        assertEquals(ConnectGuideActivity::class.java.name, next())
        main.findViewById<View>(R.id.nav_device).performClick()
        main.click(R.id.btnConnectBy)
        assertEquals(ConnectGuideActivity::class.java.name, next())
        assertNull(next())
    }

    @Test
    fun statsOnlyIsASwitchAndAClearState() {
        val main = Robolectric.buildActivity(MainActivity::class.java).create().get()
        main.findViewById<View>(R.id.nav_device).performClick()
        val switch = main.view(R.id.switchStatsOnly) as CompoundButton
        assertFalse(switch.isChecked)
        switch.performClick()
        assertTrue(orchestrator.currentSettings().telemetryOnly)

        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        main.findViewById<View>(R.id.nav_drive).performClick()
        assertTrue(main.text(R.id.txtDriveStatus).endsWith(" · stats only"))
        assertTrue("the dashboard picture can still be recorded", main.view(R.id.btnQuickRecord).isEnabled && main.view(R.id.btnSaveLoop).isEnabled)
        val live = Robolectric.buildActivity(LiveViewActivity::class.java).create().get()
        assertTrue(live.text(R.id.txtLiveStatusPill), live.text(R.id.txtLiveStatusPill).contains("Stats only"))
    }
}
