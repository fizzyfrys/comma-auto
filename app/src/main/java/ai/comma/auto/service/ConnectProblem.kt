package ai.comma.auto.service

/** Why the last try to reach the comma failed. The app keeps trying meanwhile. */
enum class ConnectProblem {
    NOT_FOUND,

    /** This phone has no hotspot, Wi-Fi or cable network on which a comma could be. */
    NO_NETWORK,
    ACCESS_KEY,

    /** Nothing streams at the address, which is normal while the comma is parked. */
    NO_ANSWER,

    /** Like [NO_ANSWER], and the comma was nearly too hot when it was last heard. The script then stops for the drive. */
    HOT,

    /** This phone's Bluetooth is off. The app never turns it on itself. */
    BLUETOOTH_OFF,
    BLUETOOTH_PERMISSION,
}
