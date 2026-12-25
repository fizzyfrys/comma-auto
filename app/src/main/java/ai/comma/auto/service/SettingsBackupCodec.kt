package ai.comma.auto.service

import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.DemoScenario
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.HudSectionVisibility
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.webrtc.WebrtcdApiClient
import org.json.JSONArray
import org.json.JSONObject

data class RestoredBackup(
    val settings: CommaSettings,
    val hosts: List<SavedCommaHost>,
    val home: SavedPlace?,
    val work: SavedPlace?,
    val savedPlaces: List<SavedPlace>,
)

/**
 * Pure JSON export/import codec for CommaAuto settings, saved hosts, and navigation places.
 */
object SettingsBackupCodec {

    private const val SCHEMA_VERSION = 1

    fun exportJson(
        settings: CommaSettings,
        hosts: List<SavedCommaHost>,
        home: SavedPlace?,
        work: SavedPlace?,
        savedPlaces: List<SavedPlace>,
    ): String {
        val root = JSONObject().apply {
            put("schemaVersion", SCHEMA_VERSION)
            put("settings", encodeSettings(settings))
            put(
                "hosts",
                JSONArray().apply {
                    for (h in hosts) {
                        put(
                            JSONObject().apply {
                                put("name", h.name)
                                put("host", h.host)
                                put("port", h.port)
                            },
                        )
                    }
                },
            )
            if (home != null) put("home", encodePlace(home))
            if (work != null) put("work", encodePlace(work))
            put(
                "savedPlaces",
                JSONArray().apply {
                    for (p in savedPlaces) {
                        put(encodePlace(p))
                    }
                },
            )
        }
        return root.toString(2)
    }

    /** [current] supplies values the backup does not carry (older backups, Wi-Fi passphrases). */
    fun importJson(rawJson: String, current: CommaSettings = CommaSettings()): RestoredBackup? {
        if (rawJson.isBlank()) return null
        return runCatching {
            val root = JSONObject(rawJson)
            if (!root.has("settings")) return null
            val sObj = root.getJSONObject("settings")
            val secObj = sObj.optJSONObject("hudSections") ?: JSONObject()

            val sections = HudSectionVisibility(
                showRoadName = secObj.optBoolean("showRoadName", true),
                showSpeedLimit = secObj.optBoolean("showSpeedLimit", true),
                showTorqueBar = secObj.optBoolean("showTorqueBar", true),
                showConfidenceBall = secObj.optBoolean("showConfidenceBall", true),
                showNavGuidance = secObj.optBoolean("showNavGuidance", true),
                showStatusBar = secObj.optBoolean("showStatusBar", true),
                showGForceMeter = secObj.optBoolean("showGForceMeter", true),
                showCompass = secObj.optBoolean("showCompass", true),
                showTripStrip = secObj.optBoolean("showTripStrip", true),
                showSunnypilotHud = secObj.optBoolean("showSunnypilotHud", true),
                showBlendfulRibbon = secObj.optBoolean("showBlendfulRibbon", true),
                showClosingTtc = secObj.optBoolean("showClosingTtc", true),
            )

            val legacyChimes = sObj.optBoolean("audioSafetyChimes", false)
            val copilotMode = if (sObj.has("audioCopilotMode")) {
                enumOrDefault(sObj.optString("audioCopilotMode"), AudioCopilotMode.OFF)
            } else {
                if (legacyChimes) AudioCopilotMode.CHIMES else AudioCopilotMode.OFF
            }
            val effectiveChimes = legacyChimes || copilotMode != AudioCopilotMode.OFF

            val settings = CommaSettings(
                manualHost = sObj.optString("manualHost", ""),
                lastKnownHost = sObj.optString("lastKnownHost", ""),
                port = sObj.optInt("port", WebrtcdApiClient.DEFAULT_PORT).coerceIn(1, 65535),
                autoDiscover = sObj.optBoolean("autoDiscover", true),
                demoMode = false,
                isMetric = sObj.optBoolean("isMetric", false),
                cameraMode = enumOrDefault(sObj.optString("cameraMode"), CameraMode.AUTO).withoutDriver(),
                pathTheme = enumOrDefault(sObj.optString("pathTheme"), PathColorTheme.AUTOSPEED),
                showTelemetryBadges = sObj.optBoolean("showTelemetryBadges", true),
                displayProfile = sObj.optString("displayProfile", CommaSettings.DISPLAY_STANDARD_800X480)
                    .ifBlank { CommaSettings.DISPLAY_STANDARD_800X480 },
                hudLayout = enumOrDefault(sObj.optString("hudLayout"), HudLayout.FULL),
                nightMode = enumOrDefault(sObj.optString("nightMode"), NightMode.AUTO),
                generation = enumOrDefault(sObj.optString("generation"), OpenpilotGeneration.V1_AUTOSPEED),
                videoScaleMode = enumOrDefault(sObj.optString("videoScaleMode"), VideoScaleMode.FILL_SCREEN),
                hudSize = enumOrDefault(sObj.optString("hudSize"), current.hudSize),
                driverSide = enumOrDefault(sObj.optString("driverSide"), current.driverSide),
                speedLimitStyle = enumOrDefault(sObj.optString("speedLimitStyle"), SpeedLimitStyle.AUTO),
                leadIndicatorStyle = enumOrDefault(sObj.optString("leadIndicatorStyle"), LeadIndicatorStyle.CHEVRON),
                clockMode = enumOrDefault(sObj.optString("clockMode"), ClockMode.HOUR_12),
                hudSections = sections,
                autoOpenLiveView = sObj.optBoolean("autoOpenLiveView", false),
                autoRecordOnDrive = sObj.optBoolean("autoRecordOnDrive", false),
                // Turning this off deletes the parked spot and all routes, which a backup does not hold
                vehicleLocationEnabled = current.vehicleLocationEnabled,
                spokenNavGuidance = sObj.optBoolean("spokenNavGuidance", false),
                recordingStorageLimitGb = sObj.optInt("recordingStorageLimitGb", 4).coerceIn(1, 64),
                activePreset = enumOrDefault(sObj.optString("activePreset"), HudPreset.HIGHWAY),
                audioSafetyChimes = effectiveChimes,
                audioCopilotMode = copilotMode,
                overspeedTolerance = sObj.optInt("overspeedTolerance", 0).coerceIn(0, 30),
                autoStarOnEvent = sObj.optBoolean("autoStarOnEvent", true),
                fallbackToSavedHosts = sObj.optBoolean("fallbackToSavedHosts", true),
                dashcamLoopBuffer = sObj.optBoolean("dashcamLoopBuffer", false),
                demoScenario = enumOrDefault(sObj.optString("demoScenario"), DemoScenario.HIGHWAY_AUTO),
                connectivityMode = enumOrDefault(sObj.optString("connectivityMode"), current.connectivityMode),
                telemetryOnly = sObj.optBoolean("telemetryOnly", current.telemetryOnly),
                wifiDirectSsid = sObj.optString("wifiDirectSsid", current.wifiDirectSsid),
                wifiDirectPassphrase = current.wifiDirectPassphrase,
                commaApSsid = sObj.optString("commaApSsid", current.commaApSsid),
                commaApPassphrase = current.commaApPassphrase,
                accessKey = current.accessKey,
            )

            val hostsArr = root.optJSONArray("hosts")
            val hosts = if (hostsArr != null) {
                (0 until hostsArr.length()).mapNotNull { i ->
                    val o = hostsArr.optJSONObject(i) ?: return@mapNotNull null
                    val h = o.optString("host", "").trim()
                    if (h.isEmpty()) return@mapNotNull null
                    SavedCommaHost(
                        name = o.optString("name", h).ifBlank { h },
                        host = h,
                        port = o.optInt("port", WebrtcdApiClient.DEFAULT_PORT).coerceIn(1, 65535),
                    )
                }
            } else {
                emptyList()
            }

            val home = root.optJSONObject("home")?.let { decodePlace(it) }
            val work = root.optJSONObject("work")?.let { decodePlace(it) }
            val placesArr = root.optJSONArray("savedPlaces")
            val savedPlaces = if (placesArr != null) {
                (0 until placesArr.length()).mapNotNull { i ->
                    placesArr.optJSONObject(i)?.let { decodePlace(it) }
                }
            } else {
                emptyList()
            }

            RestoredBackup(
                settings = settings,
                hosts = hosts,
                home = home,
                work = work,
                savedPlaces = savedPlaces,
            )
        }.getOrNull()
    }

    private fun encodeSettings(s: CommaSettings): JSONObject {
        return JSONObject().apply {
            put("manualHost", s.manualHost)
            put("lastKnownHost", s.lastKnownHost)
            put("port", s.port)
            put("autoDiscover", s.autoDiscover)
            put("demoMode", s.demoMode)
            put("isMetric", s.isMetric)
            put("cameraMode", s.cameraMode.name)
            put("pathTheme", s.pathTheme.name)
            put("showTelemetryBadges", s.showTelemetryBadges)
            put("displayProfile", s.displayProfile)
            put("hudLayout", s.hudLayout.name)
            put("nightMode", s.nightMode.name)
            put("generation", s.generation.name)
            put("videoScaleMode", s.videoScaleMode.name)
            put("hudSize", s.hudSize.name)
            put("driverSide", s.driverSide.name)
            put("speedLimitStyle", s.speedLimitStyle.name)
            put("leadIndicatorStyle", s.leadIndicatorStyle.name)
            put("clockMode", s.clockMode.name)
            put("autoOpenLiveView", s.autoOpenLiveView)
            put("autoRecordOnDrive", s.autoRecordOnDrive)
            put("vehicleLocationEnabled", s.vehicleLocationEnabled)
            put("spokenNavGuidance", s.spokenNavGuidance)
            put("recordingStorageLimitGb", s.recordingStorageLimitGb)
            put("activePreset", s.activePreset.name)
            put("audioSafetyChimes", s.audioSafetyChimes)
            put("audioCopilotMode", s.audioCopilotMode.name)
            put("overspeedTolerance", s.overspeedTolerance)
            put("autoStarOnEvent", s.autoStarOnEvent)
            put("fallbackToSavedHosts", s.fallbackToSavedHosts)
            put("dashcamLoopBuffer", s.dashcamLoopBuffer)
            put("demoScenario", s.demoScenario.name)
            put("connectivityMode", s.connectivityMode.name)
            put("telemetryOnly", s.telemetryOnly)
            // The access key and passphrases are deliberately left out: backups are shared as plain text.
            put("wifiDirectSsid", s.wifiDirectSsid)
            put("commaApSsid", s.commaApSsid)
            put(
                "hudSections",
                JSONObject().apply {
                    put("showRoadName", s.hudSections.showRoadName)
                    put("showSpeedLimit", s.hudSections.showSpeedLimit)
                    put("showTorqueBar", s.hudSections.showTorqueBar)
                    put("showConfidenceBall", s.hudSections.showConfidenceBall)
                    put("showNavGuidance", s.hudSections.showNavGuidance)
                    put("showStatusBar", s.hudSections.showStatusBar)
                    put("showGForceMeter", s.hudSections.showGForceMeter)
                    put("showCompass", s.hudSections.showCompass)
                    put("showTripStrip", s.hudSections.showTripStrip)
                    put("showSunnypilotHud", s.hudSections.showSunnypilotHud)
                    put("showBlendfulRibbon", s.hudSections.showBlendfulRibbon)
                    put("showClosingTtc", s.hudSections.showClosingTtc)
                },
            )
        }
    }

    private fun encodePlace(p: SavedPlace): JSONObject {
        return JSONObject().apply {
            put("name", p.name)
            put("address", p.address)
            put("latitude", p.latitude)
            put("longitude", p.longitude)
            put("tag", p.tag)
        }
    }

    private fun decodePlace(obj: JSONObject): SavedPlace? {
        val lat = obj.optDouble("latitude", Double.NaN)
        val lon = obj.optDouble("longitude", Double.NaN)
        if (!lat.isFinite() || !lon.isFinite()) return null
        return SavedPlace(
            name = obj.optString("name", "Saved Place"),
            address = obj.optString("address", ""),
            latitude = lat,
            longitude = lon,
            tag = obj.optString("tag", ""),
        )
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String, fallback: T): T {
        if (raw.isBlank()) return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
    }
}
