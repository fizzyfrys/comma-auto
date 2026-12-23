package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HiddenDemoModeTest {

    @Test
    fun malformedPairingLinkFromAnotherAppIsHarmless() {
        val link = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("commaauto:x"))
        val activity = Robolectric.buildActivity(MainActivity::class.java, link).create().get()
        assertEquals("", CommaAutoApp.orchestrator(activity).currentSettings().accessKey)
    }

    @Test
    fun sevenTapsOnTitleToggleDemoMode() {
        // create() only: onStart would begin scanning the real network.
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        val orchestrator = CommaAutoApp.orchestrator(activity)
        val title = activity.findViewById<View>(R.id.appTitle)
        val demoSwitch = activity.findViewById<View>(R.id.switchDemoMode)
        assertEquals(View.GONE, demoSwitch.visibility)

        repeat(6) { title.performClick() }
        assertFalse(orchestrator.currentSettings().demoMode)

        title.performClick()
        assertTrue(orchestrator.currentSettings().demoMode)
        assertEquals(View.VISIBLE, demoSwitch.visibility)

        repeat(7) { title.performClick() }
        assertFalse(orchestrator.currentSettings().demoMode)
        assertEquals(View.GONE, demoSwitch.visibility)
    }
}
