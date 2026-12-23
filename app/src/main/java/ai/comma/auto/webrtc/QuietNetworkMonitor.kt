package ai.comma.auto.webrtc

import android.content.Context
import android.net.ConnectivityManager
import org.webrtc.NetworkChangeDetector
import org.webrtc.NetworkMonitorAutoDetect

/**
 * WebRTC's own network monitor, without its request to keep mobile data on. It makes that request whenever the
 * app may change networks, which this app needs only for joining the comma's private network. The app always
 * reaches the comma over a network that is already there, and holding mobile data on would cost battery.
 *
 * WebRTC has no option for this, so the request is withdrawn right after it was made. If a later version of
 * the library names it differently, everything still works and only the battery saving is lost.
 */
internal fun quietNetworkMonitor(observer: NetworkChangeDetector.Observer, context: Context): NetworkChangeDetector {
    val monitor = NetworkMonitorAutoDetect(observer, context)
    try {
        val field = NetworkMonitorAutoDetect::class.java.getDeclaredField("mobileNetworkCallback")
        field.isAccessible = true
        val request = field.get(monitor) as? ConnectivityManager.NetworkCallback ?: return monitor
        field.set(monitor, null) // so that the monitor does not withdraw it a second time
        context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(request)
    } catch (_: ReflectiveOperationException) {
    } catch (_: RuntimeException) {
    }
    return monitor
}
