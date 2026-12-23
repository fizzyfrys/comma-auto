package ai.comma.auto.ui

import ai.comma.auto.discovery.PrivateNetwork
import android.net.Uri

/** What the comma's QR code holds: the access key, and its private network when that is used. */
internal class PairingLink private constructor(val key: String, val network: PrivateNetwork?) {
    override fun toString(): String = "PairingLink(hidden)"

    companion object {
        private val KEY = Regex("[A-Z2-9]{16}")

        /** Any app or web page can send such a link, so one odd part makes all of it invalid. */
        fun parse(link: Uri): PairingLink? {
            if (link.scheme != "commaauto" || !link.isHierarchical || link.host != "pair") return null
            val key = link.getQueryParameter("k")?.takeIf(KEY::matches) ?: return null
            val name = link.getQueryParameter("n")
            val password = link.getQueryParameter("p")
            if (name == null && password == null) return PairingLink(key, null)
            return PrivateNetwork.of(name, password)?.let { PairingLink(key, it) }
        }
    }
}
