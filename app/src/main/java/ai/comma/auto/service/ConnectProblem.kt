package ai.comma.auto.service

/** Why the last try to reach the comma failed. The app keeps trying meanwhile. */
enum class ConnectProblem {
    NOT_FOUND,
    ACCESS_KEY,

    /** Nothing streams at the address, which is normal while the comma is parked. */
    NO_ANSWER,

    /** This phone's Bluetooth is off. The app never turns it on itself. */
    BLUETOOTH_OFF,
    BLUETOOTH_PERMISSION,
}
