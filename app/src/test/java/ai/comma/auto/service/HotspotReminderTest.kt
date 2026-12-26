package ai.comma.auto.service

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.car.CommaCarSession
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.ui.MainActivity
import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.car.app.testing.SessionController
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HotspotReminderTest {
    private val app = RuntimeEnvironment.getApplication()
    private val orchestrator = CommaAutoApp.orchestrator(app)
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val reminder = HotspotReminder(app, orchestrator) { it == HOST }

    @Before
    fun setUp() = shadowOf(manager).setNotificationsEnabled(true)

    private fun shown(): List<Notification> = shadowOf(manager).allNotifications

    private fun drive(host: String?) {
        reminder.onSessionStarted()
        if (host != null) orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = host)
        // Gone before Android Auto says so
        orchestrator.uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, host = "")
        reminder.onSessionEnded()
    }

    @Test
    fun remindsOnceAfterADriveOverTheHotspotAndTheNextDriveClearsIt() {
        drive(HOST)
        val reminded = shown().single()
        assertEquals("Your hotspot is still on", reminded.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(30 * 60_000L, reminded.timeoutAfter)
        assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(reminded.channelId).importance)

        val tap = shadowOf(reminded.contentIntent).savedIntent
        Robolectric.buildActivity(MainActivity::class.java, tap).create()
        assertEquals("android.settings.TETHER_SETTINGS", shadowOf(app).nextStartedActivity.action)
        tap.setAction(MainActivity.ACTION_OPEN_HOTSPOT).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        Robolectric.buildActivity(MainActivity::class.java, tap).create()
        assertNull("not again from the recent apps", shadowOf(app).nextStartedActivity)

        reminder.onSessionStarted()
        assertTrue(shown().isEmpty())
        reminder.onSessionEnded()
    }

    @Test
    fun everyCarSessionClearsTheLastReminder() {
        orchestrator.updateSettings { it.copy(demoMode = true) }
        manager.notify(4103, Notification.Builder(app, "x").setSmallIcon(android.R.drawable.ic_menu_info_details).build())
        val session = CommaCarSession()
        val controller = SessionController(session, TestCarContext.createCarContext(app), Intent())
        controller.moveToState(Lifecycle.State.CREATED)
        assertTrue(shown().isEmpty())
        controller.moveToState(Lifecycle.State.DESTROYED)
        assertTrue(shown().isEmpty())
    }

    @Test
    fun staysSilentWhenItIsNotTheHotspot() {
        drive(null)
        drive("192.168.1.5")
        val changes: List<(CommaSettings) -> CommaSettings> = listOf(
            { it.copy(demoMode = true) },
            { it.copy(connectivityMode = ConnectivityMode.BLUETOOTH) },
            { it.copy(connectivityMode = ConnectivityMode.WIFI_DIRECT_AP) },
            { it.copy(connectivityMode = ConnectivityMode.COMMA_AP_SCOPED) },
        )
        val plain = orchestrator.currentSettings()
        for (change in changes) {
            orchestrator.updateSettings { change(plain) }
            drive(HOST)
        }
        assertTrue(shown().isEmpty())
        assertFalse(orchestrator.settingsRepo.hotspotReminderMissed)
    }

    @Test
    fun withoutPermissionOnlyThePhoneScreenAsksAndOnlyOnce() {
        shadowOf(manager).setNotificationsEnabled(false)
        drive(HOST)
        assertTrue(shown().isEmpty())
        assertNull("the car never asks", shadowOf(app).nextStartedActivity)
        assertTrue(orchestrator.settingsRepo.hotspotReminderMissed)

        val screen = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(screen.get()).lastRequestedPermission.requestedPermissions.toList())
        assertFalse(orchestrator.settingsRepo.hotspotReminderMissed)
        screen.pause().stop().destroy()

        drive(HOST)
        val again = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        assertNull(shadowOf(again.get()).lastRequestedPermission)
        again.pause().stop().destroy()
    }

    private companion object {
        const val HOST = "192.168.43.50"
    }
}
