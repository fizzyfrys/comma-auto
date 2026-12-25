package ai.comma.auto.discovery

import java.util.Locale

/**
 * Name and password of the Wi-Fi network that commaauto_stream.py makes on the comma. Only what that script
 * makes is accepted, so the app can never end up on another network, such as the comma's built-in hotspot.
 */
class PrivateNetwork private constructor(val name: String, val password: String) {
    override fun toString(): String = "PrivateNetwork(hidden)"
    override fun equals(other: Any?): Boolean = other is PrivateNetwork && other.name == name && other.password == password
    override fun hashCode(): Int = 31 * name.hashCode() + password.hashCode()

    companion object {
        /** Fixed in the script. */
        const val COMMA_ADDRESS = "192.168.43.1"
        private const val PREFIX = "CommaAuto-"
        private val NAME = Regex("CommaAuto-[A-Z2-9]{4}")
        private val PASSWORD = Regex("[A-Z2-9]{16}")

        fun of(name: String?, password: String?): PrivateNetwork? =
            if (name != null && password != null && NAME.matches(name) && PASSWORD.matches(password)) PrivateNetwork(name, password) else null

        /** Forgives small letters and spaces, which the script never uses. */
        fun typed(name: String, password: String): PrivateNetwork? {
            val code = name.trim().takeIf { it.startsWith(PREFIX, ignoreCase = true) }?.drop(PREFIX.length) ?: return null
            return of(PREFIX + code.uppercase(Locale.US), password.filterNot { it.isWhitespace() }.uppercase(Locale.US))
        }
    }
}
