package ai.comma.auto.webrtc

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CameraSwitchPayloadTest {

    @Test
    fun nestsCameraNameTheWayWebrtcdReadsIt() {
        val json = JSONObject(cameraSwitchPayload("wideRoad"))
        assertEquals("livestreamCameraSwitch", json.getString("type"))
        assertEquals("wideRoad", json.getJSONObject("data").getString("camera"))
    }
}
