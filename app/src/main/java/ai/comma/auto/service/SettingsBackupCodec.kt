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
    val customStyle: CommaSettings? = null,
    val drives: DriveData = DriveData(),
)

/** What the app has kept about past drives. */
data class DriveData(
    val trips: List<TripSessionRecord> = emptyList(),
    val events: List<DriveEvent> = emptyList(),
    val routes: List<StoredTripRoute> = emptyList(),
    val lifetimeDrives: Int = 0,
    val lifetimeDistanceMeters: Double = 0.0,
)

/**
 * Pure JSON export/import codec for CommaAuto settings, saved hosts, navigation places, and past drives.
 */
object SettingsBackupCodec {

    private const val SCHEMA_VERSION = 1

    // Far more than anyone reaches. A backup comes from outside, so it may hold anything.
    private const val MAX_HOSTS = 10
    private const val MAX_PLACES = 200
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val MAX_TRIP_SEC = 7L * 24 * 60 * 60
    private const val MAX_TRIP_M = 20_000_000.0
    private const val MAX_SPEED_MS = 150.0
    private const val MAX_COUNT = 100_000
    private const val MAX_LIFETIME_DRIVES = 1_000_000
    private const val MAX_LIFETIME_M = 1e10

    fun exportJson(
        settings: CommaSettings,
        hosts: List<SavedCommaHost>,
        home: SavedPlace?,
        work: SavedPlace?,
        savedPlaces: List<SavedPlace>,
        customStyle: CommaSettings? = null,
        drives: DriveData? = null,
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
            if (customStyle != null) put("customStyle", JSONObject(exportJson(customStyle, emptyList(), null, null, emptyList())))
            if (drives != null) {
                val withLocation = settings.vehicleLocationEnabled
                put("trips", JSONArray(drives.trips.map(DriveInsightsRepository::encodeTrip)))
                put("events", JSONArray(drives.events.map { DriveEventRepository.encodeEvent(it, withLocation) }))
                if (withLocation) put("routes", JSONArray(drives.routes.map(TripRouteStore::encodeRoute)))
                put("lifetimeDrives", drives.lifetimeDrives)
                put("lifetimeDistanceMeters", drives.lifetimeDistanceMeters)
            }
        }
        return root.toString(2)
    }

    /** [current] supplies values the backup does not carry (older backups, Wi-Fi passphrases). */
    fun importJson(
        rawJson: String,
        current: CommaSettings = CommaSettings(),
        nowMs: Long = System.currentTimeMillis(),
    ): RestoredBackup? {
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
                enumOrDefault(sObj.shortText("audioCopilotMode"), AudioCopilotMode.OFF)
            } else {
                if (legacyChimes) AudioCopilotMode.CHIMES else AudioCopilotMode.OFF
            }
            val effectiveChimes = legacyChimes || copilotMode != AudioCopilotMode.OFF

            val settings = CommaSettings(
                manualHost = sObj.shortText("manualHost", ""),
                lastKnownHost = sObj.shortText("lastKnownHost", ""),
                port = sObj.optInt("port", WebrtcdApiClient.DEFAULT_PORT).coerceIn(1, 65535),
                autoDiscover = sObj.optBoolean("autoDiscover", true),
                demoMode = false,
                isMetric = sObj.optBoolean("isMetric", false),
                cameraMode = enumOrDefault(sObj.shortText("cameraMode"), CameraMode.AUTO).withoutDriver(),
                pathTheme = enumOrDefault(sObj.shortText("pathTheme"), PathColorTheme.AUTOSPEED),
                showTelemetryBadges = sObj.optBoolean("showTelemetryBadges", true),
                displayProfile = sObj.shortText("displayProfile", CommaSettings.DISPLAY_STANDARD_800X480)
                    .ifBlank { CommaSettings.DISPLAY_STANDARD_800X480 },
                hudLayout = enumOrDefault(sObj.shortText("hudLayout"), HudLayout.FULL),
                nightMode = enumOrDefault(sObj.shortText("nightMode"), NightMode.AUTO),
                generation = enumOrDefault(sObj.shortText("generation"), OpenpilotGeneration.V1_AUTOSPEED),
                videoScaleMode = enumOrDefault(sObj.shortText("videoScaleMode"), VideoScaleMode.FILL_SCREEN),
                hudSize = enumOrDefault(sObj.shortText("hudSize"), current.hudSize),
                driverSide = enumOrDefault(sObj.shortText("driverSide"), current.driverSide),
                speedLimitStyle = enumOrDefault(sObj.shortText("speedLimitStyle"), SpeedLimitStyle.AUTO),
                leadIndicatorStyle = enumOrDefault(sObj.shortText("leadIndicatorStyle"), LeadIndicatorStyle.CHEVRON),
                clockMode = enumOrDefault(sObj.shortText("clockMode"), ClockMode.HOUR_12),
                hudSections = sections,
                autoOpenLiveView = sObj.optBoolean("autoOpenLiveView", false),
                autoRecordOnDrive = sObj.optBoolean("autoRecordOnDrive", false),
                // Never turned off: that deletes the parked spot and all routes. On a new phone the routes need it on.
                vehicleLocationEnabled = current.vehicleLocationEnabled || sObj.optBoolean("vehicleLocationEnabled", false),
                spokenNavGuidance = sObj.optBoolean("spokenNavGuidance", false),
                recordingStorageLimitGb = sObj.optInt("recordingStorageLimitGb", 4).coerceIn(1, 64),
                activePreset = enumOrDefault(sObj.shortText("activePreset"), HudPreset.HIGHWAY),
                audioSafetyChimes = effectiveChimes,
                audioCopilotMode = copilotMode,
                overspeedTolerance = sObj.optInt("overspeedTolerance", 0).coerceIn(0, 30),
                autoStarOnEvent = sObj.optBoolean("autoStarOnEvent", true),
                fallbackToSavedHosts = sObj.optBoolean("fallbackToSavedHosts", true),
                dashcamLoopBuffer = sObj.optBoolean("dashcamLoopBuffer", false),
                demoScenario = enumOrDefault(sObj.shortText("demoScenario"), DemoScenario.HIGHWAY_AUTO),
                connectivityMode = enumOrDefault(sObj.shortText("connectivityMode"), current.connectivityMode),
                telemetryOnly = sObj.optBoolean("telemetryOnly", current.telemetryOnly),
                wifiDirectSsid = sObj.shortText("wifiDirectSsid", current.wifiDirectSsid),
                wifiDirectPassphrase = current.wifiDirectPassphrase,
                commaApSsid = sObj.shortText("commaApSsid", current.commaApSsid),
                commaApPassphrase = current.commaApPassphrase,
                accessKey = current.accessKey,
            )

            val hostsArr = root.optJSONArray("hosts")
            val hosts = if (hostsArr != null) {
                (0 until hostsArr.length()).mapNotNull { i ->
                    val o = hostsArr.optJSONObject(i) ?: return@mapNotNull null
                    val h = o.shortText("host", "").trim()
                    if (h.isEmpty()) return@mapNotNull null
                    SavedCommaHost(
                        name = o.shortText("name", h).ifBlank { h },
                        host = h,
                        port = o.optInt("port", WebrtcdApiClient.DEFAULT_PORT).coerceIn(1, 65535),
                    )
                }.take(MAX_HOSTS)
            } else {
                emptyList()
            }

            val home = root.optJSONObject("home")?.let { decodePlace(it) }
            val work = root.optJSONObject("work")?.let { decodePlace(it) }
            val placesArr = root.optJSONArray("savedPlaces")
            val savedPlaces = if (placesArr != null) {
                (0 until placesArr.length()).mapNotNull { i ->
                    placesArr.optJSONObject(i)?.let { decodePlace(it) }
                }.take(MAX_PLACES)
            } else {
                emptyList()
            }

            RestoredBackup(
                settings = settings,
                hosts = hosts,
                home = home,
                work = work,
                savedPlaces = savedPlaces,
                customStyle = root.optJSONObject("customStyle")?.let { importJson(it.toString())?.settings },
                drives = decodeDrives(root, settings.vehicleLocationEnabled, nowMs),
            )
        }.getOrNull()
    }

    /** Skips single entries that are damaged or impossible. One dated in the future would push out real ones. */
    private fun decodeDrives(root: JSONObject, withLocation: Boolean, nowMs: Long): DriveData {
        val times = 1L..nowMs + DAY_MS
        return DriveData(
            trips = root.entries("trips", DriveInsightsRepository::decodeTrip).filter {
                it.startedAtMs in times && it.endedAtMs in it.startedAtMs..it.startedAtMs + WeekSummary.WEEK_MS &&
                    it.durationSec in 0..MAX_TRIP_SEC && it.engagedSec in 0..MAX_TRIP_SEC && it.madsLatSec in 0..MAX_TRIP_SEC &&
                    it.distanceMeters in 0.0..MAX_TRIP_M && it.maxSpeedMs in 0.0..MAX_SPEED_MS &&
                    it.disengagements in 0..MAX_COUNT && it.bookmarks in 0..MAX_COUNT
            },
            events = root.entries("events", DriveEventRepository::decodeEvent)
                .filter { it.timestampMs in times && it.speedMs in -MAX_SPEED_MS..MAX_SPEED_MS }
                .map { if (withLocation && isPlace(it.latitude, it.longitude)) it else it.copy(latitude = null, longitude = null) },
            routes = if (!withLocation) emptyList() else root.entries("routes", TripRouteStore::decodeRoute).filter { route ->
                route.startedAtMs in times && route.points.size <= TripRouteStore.MAX_POINTS_PER_TRIP &&
                    route.points.all { isPlace(it.lat, it.lon) && it.timestampMs in times && it.speedMs in 0.0..MAX_SPEED_MS }
            },
            lifetimeDrives = root.optInt("lifetimeDrives", 0).takeIf { it in 0..MAX_LIFETIME_DRIVES } ?: 0,
            lifetimeDistanceMeters = root.optDouble("lifetimeDistanceMeters", 0.0).takeIf { it in 0.0..MAX_LIFETIME_M } ?: 0.0,
        )
    }

    private fun <T> JSONObject.entries(name: String, decode: (JSONObject) -> T?): List<T> {
        val arr = optJSONArray(name) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(decode) }
    }

    private fun isPlace(lat: Double?, lon: Double?): Boolean =
        lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0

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
        if (!isPlace(lat, lon)) return null
        return SavedPlace(
            name = obj.shortText("name", "Saved Place"),
            address = obj.shortText("address", ""),
            latitude = lat,
            longitude = lon,
            tag = obj.shortText("tag", ""),
        )
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String, fallback: T): T {
        if (raw.isBlank()) return fallback
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(fallback)
    }
}
