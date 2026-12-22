package ai.comma.auto.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraModeTest {

    private fun cycle(driverAllowed: Boolean) =
        generateSequence(CameraMode.AUTO) { it.next(driverAllowed) }.take(8).toList()

    @Test
    fun driverCameraIsOfferedOnlyWhenTheCommaAllowsIt() {
        assertFalse(CameraMode.DRIVER in cycle(driverAllowed = false))
        assertTrue(CameraMode.DRIVER in cycle(driverAllowed = true))
        assertEquals(CameraMode.AUTO, CameraMode.DRIVER.next())
        assertEquals(CameraMode.AUTO, CameraMode.DRIVER.withoutDriver())
    }
}
