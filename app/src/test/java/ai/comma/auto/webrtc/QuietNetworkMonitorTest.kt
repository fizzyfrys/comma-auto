package ai.comma.auto.webrtc

import android.net.ConnectivityManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.webrtc.NetworkChangeDetector
import org.webrtc.NetworkMonitorAutoDetect

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QuietNetworkMonitorTest {
    private val app = RuntimeEnvironment.getApplication()
    private val callbacks get() = shadowOf(app.getSystemService(ConnectivityManager::class.java)).networkCallbacks.size

    private val observer = object : NetworkChangeDetector.Observer() {
        override fun onConnectionTypeChanged(newConnectionType: NetworkChangeDetector.ConnectionType) = Unit
        override fun onNetworkConnect(networkInfo: NetworkChangeDetector.NetworkInformation) = Unit
        override fun onNetworkDisconnect(networkHandle: Long) = Unit
        override fun onNetworkPreference(types: List<NetworkChangeDetector.ConnectionType>, preference: Int) = Unit
        override fun getFieldTrialsString() = ""
    }

    @Test
    fun watchesTheNetworksWithoutAskingForMobileData() {
        val usual = NetworkMonitorAutoDetect(observer, app)
        assertEquals("WebRTC changed: check whether the request is still withdrawn", 2, callbacks)
        usual.destroy()
        assertEquals(0, callbacks)

        val quiet = quietNetworkMonitor(observer, app)
        assertEquals(1, callbacks)
        quiet.destroy()
        assertEquals(0, callbacks)
    }
}
