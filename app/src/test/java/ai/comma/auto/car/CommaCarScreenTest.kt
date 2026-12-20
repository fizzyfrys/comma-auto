package ai.comma.auto.car

import ai.comma.auto.CommaAutoApp
import androidx.car.app.model.ListTemplate
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.testing.TestCarContext
import androidx.car.app.validation.HostValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CommaCarScreenTest {

    @Test
    fun serviceAllowsHostsAndTemplatesPassCarAppValidation() {
        val service = CommaCarAppService()
        assertEquals(HostValidator.ALLOW_ALL_HOSTS_VALIDATOR, service.createHostValidator())

        val appContext = RuntimeEnvironment.getApplication()
        val testCarContext = TestCarContext.createCarContext(appContext)
        val orchestrator = CommaAutoApp.orchestrator(appContext)

        val mainScreen = CommaCarScreen(testCarContext, orchestrator)
        val navTemplate = mainScreen.onGetTemplate()
        assertTrue(navTemplate is NavigationTemplate)
        val nav = navTemplate as NavigationTemplate
        assertNotNull(nav.actionStrip)
        assertEquals(4, nav.actionStrip!!.actions.size)
        assertNotNull(nav.mapActionStrip)
        assertEquals(4, nav.mapActionStrip!!.actions.size)

        val settingsScreen = CommaCarSettingsScreen(testCarContext, orchestrator)
        val listTemplate = settingsScreen.onGetTemplate()
        assertTrue(listTemplate is ListTemplate)
        val list = listTemplate as ListTemplate
        assertEquals(6, list.singleList!!.items.size)

        val displaySettingsScreen = CommaCarDisplaySettingsScreen(testCarContext, orchestrator)
        val displayTemplate = displaySettingsScreen.onGetTemplate()
        assertTrue(displayTemplate is ListTemplate)
        val displayList = displayTemplate as ListTemplate
        assertEquals(6, displayList.singleList!!.items.size)

        val moreSettingsScreen = CommaCarMoreSettingsScreen(testCarContext, orchestrator)
        val moreTemplate = moreSettingsScreen.onGetTemplate()
        assertTrue(moreTemplate is ListTemplate)
        val moreList = moreTemplate as ListTemplate
        assertEquals(6, moreList.singleList!!.items.size)

        val sunnypilotScreen = CommaCarSunnypilotScreen(testCarContext, orchestrator)
        val sunnypilotTemplate = sunnypilotScreen.onGetTemplate()
        assertTrue(sunnypilotTemplate is ListTemplate)
        val sunnypilotList = sunnypilotTemplate as ListTemplate
        assertEquals(6, sunnypilotList.singleList!!.items.size)
    }
}
