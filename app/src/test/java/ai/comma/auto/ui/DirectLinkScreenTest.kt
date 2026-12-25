package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.discovery.LinkReason
import ai.comma.auto.discovery.LinkStatus
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.service.CommaSettings
import android.Manifest
import android.app.Activity
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/** Activities are only created, never started, because starting one scans the real network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class DirectLinkScreenTest {
    private val app = RuntimeEnvironment.getApplication()
    private val orchestrator = CommaAutoApp.orchestrator(app)

    private fun Activity.view(id: Int): View = findViewById(id)
    private fun Activity.text(id: Int): String = findViewById<TextView>(id).text.toString()

    private fun openSetup() = Robolectric.buildActivity(DirectLinkActivity::class.java).create().get()

    private fun choose(position: Int): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.findViewById<View>(R.id.nav_device).performClick()
        activity.view(R.id.btnConnectBy).performClick()
        val list = (ShadowDialog.getLatestDialog() as AlertDialog).listView
        list.performItemClick(list.adapter.getView(position, null, list), position, position.toLong())
        ShadowLooper.idleMainLooper()
        return activity
    }

    @Test
    fun theDefaultIsSameWifiAndAsksForNothing() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        activity.findViewById<View>(R.id.nav_device).performClick()
        assertEquals("How to connect: Same Wi-Fi", activity.text(R.id.btnConnectBy))
        assertEquals(View.GONE, activity.view(R.id.btnLinkSetup).visibility)
        assertEquals("", orchestrator.currentSettings().wifiDirectPassphrase)
        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun choosingThePhoneLinkMakesAPasswordAndOpensTheSetup() {
        val main = choose(2)
        assertEquals(DirectLinkActivity::class.java.name, shadowOf(main).nextStartedActivity.component?.className)
        val first = orchestrator.currentSettings()
        assertEquals(ConnectivityMode.WIFI_DIRECT_AP, first.connectivityMode)
        assertTrue(Regex("[a-z2-9]{12}").matches(first.wifiDirectPassphrase))
        assertTrue(Regex("DIRECT-CA-CommaAuto-[a-z2-9]{4}").matches(first.wifiDirectSsid))

        orchestrator.chooseConnection(ConnectivityMode.AUTO_LAN)
        orchestrator.chooseConnection(ConnectivityMode.WIFI_DIRECT_AP)
        assertEquals("the comma remembers it, so it must not change", first.wifiDirectPassphrase, orchestrator.currentSettings().wifiDirectPassphrase)
        assertFalse(orchestrator.exportSettingsBackup().contains(first.wifiDirectPassphrase))
        assertFalse(orchestrator.buildDiagnosticsBundle().contains(first.wifiDirectPassphrase))
    }

    @Test
    fun howTheSetupEndedStaysOnTheScreen() {
        val worked = LinkStatus(reason = LinkReason.NO_CAR, setupResult = R.string.link_setup_worked)
        assertTrue(worked.setupText(app).startsWith("It works!"))
        assertEquals("Starting…", worked.copy(starting = true).setupText(app))
        assertEquals(app.getString(R.string.link_no_car), LinkStatus(reason = LinkReason.NO_CAR).setupText(app))
    }

    @Test
    fun theOldPublicPasswordIsReplaced() {
        app.getSharedPreferences("comma_auto_prefs", Context.MODE_PRIVATE).edit()
            .putString("wifi_direct_passphrase", CommaSettings.PUBLIC_WIFI_DIRECT_PASS).commit()
        assertEquals("", orchestrator.settingsRepo.load().wifiDirectPassphrase)
        orchestrator.chooseConnection(ConnectivityMode.WIFI_DIRECT_AP)
        assertNotEquals(CommaSettings.PUBLIC_WIFI_DIRECT_PASS, orchestrator.currentSettings().wifiDirectPassphrase)
    }

    @Test
    fun phoneSetupAsksForThePermissionAndHidesThePassword() {
        orchestrator.chooseConnection(ConnectivityMode.WIFI_DIRECT_AP)
        val activity = openSetup()
        assertEquals(listOf(Manifest.permission.NEARBY_WIFI_DEVICES), shadowOf(activity).lastRequestedPermission.requestedPermissions.toList())
        assertTrue(activity.view(R.id.btnLinkAllow).isVisible)
        assertFalse(activity.view(R.id.btnLinkToggle).isEnabled)

        val password = orchestrator.currentSettings().wifiDirectPassphrase
        assertFalse(activity.text(R.id.txtLinkPassword).contains(password))
        activity.view(R.id.btnLinkPassword).performClick()
        assertEquals("Password: $password", activity.text(R.id.txtLinkPassword))
        activity.view(R.id.btnLinkCopy).performClick()
        val clip = app.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(password, clip.getItemAt(0).text)
        assertTrue(clip.description.extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        assertFalse(activity.view(R.id.groupCommaLink).isVisible)
    }

    @Test
    @Config(sdk = [31])
    fun olderAndroidAsksForLocationAndCannotJoinTheComma() {
        choose(1)
        assertEquals(ConnectivityMode.AUTO_LAN, orchestrator.currentSettings().connectivityMode)
        orchestrator.chooseConnection(ConnectivityMode.WIFI_DIRECT_AP)
        assertEquals(
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            shadowOf(openSetup()).lastRequestedPermission.requestedPermissions.toList(),
        )
    }

    @Test
    fun onlyThePrivateNetworkIsAccepted() {
        orchestrator.chooseConnection(ConnectivityMode.COMMA_AP_SCOPED)
        val activity = openSetup()
        assertNull("Android asks by itself when joining", shadowOf(activity).lastRequestedPermission)
        assertEquals(View.GONE, activity.view(R.id.cardWireless).visibility)
        fun type(name: String, password: String) {
            activity.findViewById<EditText>(R.id.editNetworkName).setText(name)
            activity.findViewById<EditText>(R.id.editNetworkPassword).setText(password)
            activity.view(R.id.btnLinkToggle).performClick()
        }
        type("CommaAuto-AB23", "short")
        type("weedle-1234", "QRSTUVWXYZ234567") // the built-in hotspot is never used
        assertEquals("", orchestrator.currentSettings().commaApPassphrase)
        type(" commaauto-ab23 ", "qrst uvwx yz23 4567")
        assertEquals("CommaAuto-AB23", orchestrator.currentSettings().commaApSsid)
        assertEquals("QRSTUVWXYZ234567", orchestrator.currentSettings().commaApPassphrase)
        assertFalse(orchestrator.exportSettingsBackup().contains("QRSTUVWXYZ234567"))
        assertFalse(orchestrator.buildDiagnosticsBundle().contains("QRSTUVWXYZ234567"))
    }
}
