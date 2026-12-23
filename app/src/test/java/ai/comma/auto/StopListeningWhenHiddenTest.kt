package ai.comma.auto

import android.app.Activity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StopListeningWhenHiddenTest {

    @Test
    fun firesOnlyWhenTheLastScreenIsGone() {
        var hidden = 0
        val callbacks = CommaAutoApp.StopListeningWhenHidden { hidden++ }
        val first = Robolectric.buildActivity(Activity::class.java).get()
        val second = Robolectric.buildActivity(Activity::class.java).get()

        callbacks.onActivityStarted(first)
        callbacks.onActivityStarted(second) // Android starts the next screen before stopping the old one
        callbacks.onActivityStopped(first)
        assertEquals(0, hidden)
        callbacks.onActivityStopped(second)
        assertEquals(1, hidden)
    }
}
