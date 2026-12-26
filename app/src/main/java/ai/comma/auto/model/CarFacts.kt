package ai.comma.auto.model

import org.json.JSONObject

/**
 * What openpilot says about the car it is in, from its carParams message. Null means it did not say:
 * Bluetooth carries only the brand, the flags and who controls the car. Stored under the same names, so one reader does both.
 */
data class CarFacts(
    val brand: String,
    /** openpilot's own name for the model, such as HONDA_CIVIC_2022. */
    val fingerprint: String = "",
    val flags: Int? = null,
    val radarUnavailable: Boolean? = null,
    val openpilotLongitudinalControl: Boolean? = null,
    val alphaLongitudinalAvailable: Boolean? = null,
    val pcmCruise: Boolean? = null,
    val minSteerSpeed: Double? = null,
    val minEnableSpeed: Double? = null,
    val fuzzyFingerprint: Boolean? = null,
    /** openpilot only watches: its main switch is off or it does not support driving this car. */
    val passive: Boolean? = null,
    val seenAtMs: Long = 0,
) {
    val isComplete: Boolean
        get() = fingerprint.isNotEmpty() && radarUnavailable != null && openpilotLongitudinalControl != null

    val isHonda: Boolean get() = brand.equals("honda", ignoreCase = true)

    /** HONDA_CIVIC_2022 becomes Honda Civic 2022, and short names such as CRV stay in capitals. */
    val model: String
        get() = fingerprint.ifEmpty { brand.uppercase() }.split('_', ' ').filter { it.isNotEmpty() }
            .mapIndexed { index, word ->
                if (index > 0 && (word.length <= 3 || word.any(Char::isDigit))) word else word.take(1) + word.drop(1).lowercase()
            }
            .joinToString(" ")

    fun hasHondaFlag(flag: Int): Boolean = isHonda && flags != null && flags and flag != 0

    fun toJson(): JSONObject = JSONObject()
        .put("brand", brand)
        .put("carFingerprint", fingerprint)
        .putOpt("flags", flags)
        .putOpt("radarUnavailable", radarUnavailable)
        .putOpt("openpilotLongitudinalControl", openpilotLongitudinalControl)
        .putOpt("alphaLongitudinalAvailable", alphaLongitudinalAvailable)
        .putOpt("pcmCruise", pcmCruise)
        .putOpt("minSteerSpeed", minSteerSpeed)
        .putOpt("minEnableSpeed", minEnableSpeed)
        .putOpt("fuzzyFingerprint", fuzzyFingerprint)
        .putOpt("passive", passive)

    companion object {
        // HondaFlags in opendbc/car/honda/values.py, the same in openpilot, sunnypilot and MVL
        const val HONDA_BOSCH = 4
        const val HONDA_BOSCH_RADARLESS = 8
        const val HONDA_NIDEC = 16

        /** Null when openpilot did not recognise the car, which it calls "mock". Never reads the VIN. */
        fun from(json: JSONObject, seenAtMs: Long): CarFacts? {
            val brand = json.optString("brand")
            if (brand.isEmpty() || brand == "mock") return null
            fun flag(name: String) = json.opt(name) as? Boolean
            fun number(name: String) = (json.opt(name) as? Number)?.toDouble()?.takeIf { it.isFinite() }
            val passive = listOfNotNull(flag("passive"), flag("dashcamOnly"))
            return CarFacts(
                brand = brand,
                fingerprint = json.optString("carFingerprint"),
                flags = (json.opt("flags") as? Number)?.toInt(),
                radarUnavailable = flag("radarUnavailable"),
                openpilotLongitudinalControl = flag("openpilotLongitudinalControl"),
                alphaLongitudinalAvailable = flag("alphaLongitudinalAvailable"),
                pcmCruise = flag("pcmCruise"),
                minSteerSpeed = number("minSteerSpeed"),
                minEnableSpeed = number("minEnableSpeed"),
                fuzzyFingerprint = flag("fuzzyFingerprint"),
                passive = if (passive.isEmpty()) null else true in passive,
                seenAtMs = seenAtMs,
            )
        }
    }
}
