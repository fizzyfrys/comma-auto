package ai.comma.auto.car

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import androidx.car.app.Screen
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.testing.TestCarContext
import androidx.car.app.validation.HostValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommaCarScreenTest {

    @Test
    fun serviceAllowsHostsAndTemplatesPassCarAppValidation() {
        val service = org.robolectric.Robolectric.buildService(CommaCarAppService::class.java).get()
        val validator = service.createHostValidator()
        assertFalse(validator == HostValidator.ALLOW_ALL_HOSTS_VALIDATOR)
        assertTrue(validator.allowedHosts.containsKey("com.google.android.projection.gearhead"))

        val appContext = RuntimeEnvironment.getApplication()
        val testCarContext = TestCarContext.createCarContext(appContext)
        val orchestrator = CommaAutoApp.orchestrator(appContext)

        orchestrator.settingsRepo.setDemoUnlocked(true) // fullest templates: every row and action present

        orchestrator.updateSettings { it.copy(dashcamLoopBuffer = true) }

        val nav = CommaCarScreen(testCarContext, orchestrator).onGetTemplate() as NavigationTemplate
        assertEquals(4, nav.actionStrip!!.actions.size)
        assertEquals(3, nav.mapActionStrip!!.actions.size)

        assertEquals(6, rows(CommaCarSettingsScreen(testCarContext, orchestrator)).size)
        for (screen in listOf(
            CommaCarDisplaySettingsScreen(testCarContext, orchestrator),
            CommaCarMoreSettingsScreen(testCarContext, orchestrator),
            CommaCarSunnypilotScreen(testCarContext, orchestrator),
            CommaCarSoundScreen(testCarContext, orchestrator),
        )) {
            assertTrue("${screen.javaClass.simpleName} has too many rows", rows(screen).size in 1..6)
        }
        val status = CommaCarStatusScreen(testCarContext, orchestrator).onGetTemplate() as PaneTemplate
        assertEquals(listOf("Reconnect", "Stats only"), status.pane.actions.map { it.title.toString() })
        assertFalse(orchestrator.currentSettings().telemetryOnly)
        orchestrator.setStatsOnly(true)
        val withoutVideo = CommaCarStatusScreen(testCarContext, orchestrator).onGetTemplate() as PaneTemplate
        assertEquals(listOf("Reconnect", "Show video"), withoutVideo.pane.actions.map { it.title.toString() })
        orchestrator.updateSettings { it.copy(telemetryOnly = false, connectivityMode = ConnectivityMode.BLUETOOTH) }
        val bluetooth = CommaCarStatusScreen(testCarContext, orchestrator).onGetTemplate() as PaneTemplate
        assertEquals("there is no video to show", listOf("Reconnect"), bluetooth.pane.actions.map { it.title.toString() })
        assertEquals("the same screen to Android Auto", status.pane.rows.map { it.title.toString() }, withoutVideo.pane.rows.map { it.title.toString() })
    }

    private fun rows(screen: Screen): List<Row> =
        (screen.onGetTemplate() as ListTemplate).singleList!!.items.map { it as Row }

    @Test
    fun saveClipAndReconnectAppearOnlyWhenTheyCanWork() {
        val carContext = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
        val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
        val screen = CommaCarScreen(carContext, orchestrator)
        fun template() = screen.onGetTemplate() as NavigationTemplate
        fun buttons() = template().actionStrip!!.actions.size to template().mapActionStrip!!.actions.size
        fun titles() = template().actionStrip!!.actions.mapNotNull { it.title?.toString() }

        assertEquals(3 to 3, buttons())
        assertEquals(listOf("Camera", "Setup"), titles())

        orchestrator.updateSettings { it.copy(dashcamLoopBuffer = true) }
        assertEquals(4 to 3, buttons())

        orchestrator.uiState.setConnectionState(ConnectionPhase.CONNECTED, connected = true, host = "192.0.2.1")
        assertEquals(4 to 2, buttons())
        orchestrator.cycleCameraMode()
        assertEquals(listOf("Camera", "Setup"), titles())
    }

    @Test
    fun rareSettingsNeedAParkedCar() {
        val carContext = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
        val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
        assertTrue(rows(CommaCarMoreSettingsScreen(carContext, orchestrator)).all { it.onClickDelegate!!.isParkedOnly })
        assertTrue(rows(CommaCarSoundScreen(carContext, orchestrator)).last().onClickDelegate!!.isParkedOnly)
    }

    /** Looking after the comma belongs on the phone. */
    @Test
    fun carScreensCannotManageTheComma() {
        val source = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/java/ai/comma/auto/car") }.first { it.isDirectory }
        val offenders = source.walkTopDown().filter { it.isFile }.filter { "ai.comma.auto.device" in it.readText() || "deviceTools" in it.readText() }
        assertEquals(emptyList<String>(), offenders.map { it.name }.toList())
    }

    /** Android Auto counts a changed row title as a new screen and allows only five, so titles must not hold values. */
    @Test
    fun changingSettingsKeepsRowTitles() {
        val carContext = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
        val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
        fun titles() = listOf(
            CommaCarSettingsScreen(carContext, orchestrator),
            CommaCarDisplaySettingsScreen(carContext, orchestrator),
            CommaCarMoreSettingsScreen(carContext, orchestrator),
            CommaCarSunnypilotScreen(carContext, orchestrator),
            CommaCarSoundScreen(carContext, orchestrator),
        ).map { screen -> rows(screen).map { it.title.toString() } }
        val before = titles()
        orchestrator.cyclePreset()
        orchestrator.cycleCameraMode()
        orchestrator.cyclePathTheme()
        orchestrator.cycleNightMode()
        orchestrator.cycleSpeedLimitStyle()
        orchestrator.cycleAudioCopilotMode()
        assertEquals(before, titles())
    }

    @Test
    fun demoControlsAreHiddenUntilUnlocked() {
        val carContext = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
        val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
        fun actions() = (CommaCarScreen(carContext, orchestrator).onGetTemplate() as NavigationTemplate).actionStrip!!.actions.size
        fun rows() = rows(CommaCarSettingsScreen(carContext, orchestrator)).size

        orchestrator.setDemoUnlocked(false)
        assertEquals(3, actions())
        assertEquals(4, rows())

        orchestrator.setDemoUnlocked(true)
        assertTrue(orchestrator.currentSettings().demoMode)
        assertEquals(3, actions())
        assertEquals(6, rows())

        orchestrator.setDemoUnlocked(false)
        assertFalse(orchestrator.currentSettings().demoMode)
        assertEquals(4, rows())
    }
}
