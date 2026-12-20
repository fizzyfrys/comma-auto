package ai.comma.auto.discovery

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages an unprivileged Wi-Fi Direct Group Owner (legacy WPA2 AP on 192.168.49.1)
 * so a stock comma 3 / 3X / 4 can join the phone directly over 5 GHz Wi-Fi with
 * zero carrier Mobile Hotspot entitlement and zero cellular data bridging.
 */
class WifiDirectGroupController(
    context: Context,
    private val onStatus: (String) -> Unit = {},
) {
    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? by lazy {
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    }
    private var channel: WifiP2pManager.Channel? = null
    private val active = AtomicBoolean(false)

    @Volatile
    var statusSummary: String = "Off"
        private set

    fun isActive(): Boolean = active.get()

    @SuppressLint("MissingPermission")
    fun startGroup(
        ssid: String,
        passphrase: String,
        prefer5Ghz: Boolean = true,
    ): Boolean {
        val p2p = manager
        if (p2p == null) {
            updateStatus("Wi-Fi Direct unavailable on this device")
            return false
        }
        val ch = channel ?: runCatching {
            p2p.initialize(appContext, Looper.getMainLooper(), null)
        }.getOrNull().also { channel = it }
        if (ch == null) {
            updateStatus("Wi-Fi Direct initialization failed")
            return false
        }

        val normalizedSsid = normalizeSsid(ssid)
        val normalizedPass = normalizePassphrase(passphrase)
        updateStatus("Starting $normalizedSsid...")

        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                active.set(true)
                updateStatus("Active · $normalizedSsid · $GROUP_OWNER_IP")
            }

            override fun onFailure(reason: Int) {
                active.set(false)
                updateStatus("Wi-Fi Direct failed (${reasonLabel(reason)})")
            }
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val builder = WifiP2pConfig.Builder()
                    .setNetworkName(normalizedSsid)
                    .setPassphrase(normalizedPass)
                    .enablePersistentMode(false)
                if (prefer5Ghz) {
                    builder.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                }
                p2p.createGroup(ch, builder.build(), listener)
            } else {
                p2p.createGroup(ch, listener)
            }
            true
        } catch (se: SecurityException) {
            active.set(false)
            updateStatus("Permission required (Nearby Wi-Fi Devices)")
            false
        } catch (t: Throwable) {
            active.set(false)
            updateStatus("Wi-Fi Direct error: ${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    fun stopGroup() {
        val p2p = manager ?: return
        val ch = channel ?: return
        if (!active.getAndSet(false)) {
            updateStatus("Off")
            return
        }
        try {
            p2p.removeGroup(
                ch,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = updateStatus("Off")
                    override fun onFailure(reason: Int) = updateStatus("Off")
                },
            )
        } catch (_: Throwable) {
            updateStatus("Off")
        }
    }

    private fun updateStatus(message: String) {
        statusSummary = message
        onStatus("Wi-Fi Direct AP: $message")
    }

    companion object {
        const val GROUP_OWNER_IP = "192.168.49.1"
        const val DEFAULT_PREFIX = "DIRECT-CA-"

        internal fun normalizeSsid(raw: String): String {
            val trimmed = raw.trim().ifEmpty { "${DEFAULT_PREFIX}CommaAuto" }
            val prefixed = if (trimmed.startsWith("DIRECT-")) trimmed else "$DEFAULT_PREFIX$trimmed"
            return prefixed.take(32)
        }

        internal fun normalizePassphrase(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed.length in 8..63) trimmed else "commaauto5g"
        }

        internal fun reasonLabel(reason: Int): String = when (reason) {
            WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
            WifiP2pManager.BUSY -> "busy"
            WifiP2pManager.ERROR -> "error"
            else -> "code $reason"
        }
    }
}
