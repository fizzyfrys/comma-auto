package ai.comma.auto.service

import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CarFacts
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
import android.content.Context
import android.content.SharedPreferences
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

data class SavedCommaHost(
    val name: String,
    val host: String,
    val port: Int = WebrtcdApiClient.DEFAULT_PORT,
)

data class SavedPlace(
    val name: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val tag: String = "",
) {
    fun sameSpot(other: SavedPlace): Boolean {
        return abs(latitude - other.latitude) < 0.0004 && abs(longitude - other.longitude) < 0.0004
    }
}

data class ParkedLocation(
    val latitude: Double,
    val longitude: Double,
    val timestampMs: Long,
    /** The connection ended on the road, so this is only where the car was last seen. */
    val moving: Boolean = false,
)

data class CommaSettings(
    val manualHost: String = "",
    val lastKnownHost: String = "",
    val port: Int = WebrtcdApiClient.DEFAULT_PORT,
    val autoDiscover: Boolean = true,
    val demoMode: Boolean = false,
    val isMetric: Boolean = false,
    val cameraMode: CameraMode = CameraMode.AUTO,
    val pathTheme: PathColorTheme = PathColorTheme.AUTOSPEED,
    val showTelemetryBadges: Boolean = true,
    val displayProfile: String = DISPLAY_STANDARD_800X480,
    val hudLayout: HudLayout = HudLayout.FULL,
    val nightMode: NightMode = NightMode.AUTO,
    val generation: OpenpilotGeneration = OpenpilotGeneration.V1_AUTOSPEED,
    val videoScaleMode: VideoScaleMode = VideoScaleMode.AUTOMATIC,
    val hudSize: HudSize = HudSize.NORMAL,
    val driverSide: DriverSide = DriverSide.LEFT,
    val speedLimitStyle: SpeedLimitStyle = SpeedLimitStyle.AUTO,
    val leadIndicatorStyle: LeadIndicatorStyle = LeadIndicatorStyle.CHEVRON,
    val clockMode: ClockMode = ClockMode.HOUR_12,
    val hudSections: HudSectionVisibility = HudSectionVisibility(),
    val autoOpenLiveView: Boolean = false,
    val autoRecordOnDrive: Boolean = false,
    val vehicleLocationEnabled: Boolean = false,
    val spokenNavGuidance: Boolean = false,
    val recordingStorageLimitGb: Int = 4,
    val activePreset: HudPreset = HudPreset.HIGHWAY,
    val audioSafetyChimes: Boolean = false,
    val audioCopilotMode: AudioCopilotMode = AudioCopilotMode.OFF,
    val overspeedTolerance: Int = 0,
    val autoStarOnEvent: Boolean = true,
    val fallbackToSavedHosts: Boolean = true,
    val dashcamLoopBuffer: Boolean = false,
    val demoScenario: DemoScenario = DemoScenario.HIGHWAY_AUTO,
    val connectivityMode: ConnectivityMode = ConnectivityMode.AUTO_LAN,
    val telemetryOnly: Boolean = false,
    val wifiDirectSsid: String = DEFAULT_WIFI_DIRECT_SSID,
    /** Blank until the user chooses the phone-made link, which gives this phone a random one. */
    val wifiDirectPassphrase: String = "",
    val commaApSsid: String = "",
    val commaApPassphrase: String = "",
    val accessKey: String = "",
) {
    val overBluetooth: Boolean get() = connectivityMode == ConnectivityMode.BLUETOOTH

    /** What applies now. [telemetryOnly] is the user's own choice, which comes back after Bluetooth. */
    val statsOnly: Boolean get() = telemetryOnly || overBluetooth

    /** Leaves the camera alone: changing it reconnects the live stream. */
    fun applyPreset(preset: HudPreset): CommaSettings = when (preset) {
        HudPreset.HIGHWAY -> copy(
            activePreset = preset,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.AUTO,
            pathTheme = PathColorTheme.AUTOSPEED,
            videoScaleMode = VideoScaleMode.AUTOMATIC,
            leadIndicatorStyle = LeadIndicatorStyle.CHEVRON,
            showTelemetryBadges = true,
            hudSections = HudSectionVisibility(),
        )
        HudPreset.TELEMETRY_PRO -> copy(
            activePreset = preset,
            hudLayout = HudLayout.DETAILED,
            nightMode = NightMode.OFF,
            pathTheme = PathColorTheme.SUNNY_CYAN,
            videoScaleMode = VideoScaleMode.AUTOMATIC,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            showTelemetryBadges = true,
            hudSections = HudSectionVisibility(),
        )
        HudPreset.SUNNYPILOT -> copy(
            activePreset = preset,
            hudLayout = HudLayout.DETAILED,
            nightMode = NightMode.AUTO,
            pathTheme = PathColorTheme.SUNNY_CYAN,
            videoScaleMode = VideoScaleMode.AUTOMATIC,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            showTelemetryBadges = true,
            hudSections = HudSectionVisibility(),
        )
        HudPreset.NIGHT_STEALTH -> copy(
            activePreset = preset,
            hudLayout = HudLayout.MINIMAL,
            nightMode = NightMode.ALWAYS,
            pathTheme = PathColorTheme.STOCK_GREEN,
            videoScaleMode = VideoScaleMode.AUTOMATIC,
            leadIndicatorStyle = LeadIndicatorStyle.CHEVRON,
            showTelemetryBadges = false,
            hudSections = HudSectionVisibility(
                showRoadName = false,
                showSpeedLimit = true,
                showTorqueBar = false,
                showConfidenceBall = false,
                showNavGuidance = true,
                showStatusBar = false,
                showGForceMeter = false,
                showCompass = false,
                showTripStrip = false,
                showSunnypilotHud = false,
                showBlendfulRibbon = false,
                showClosingTtc = true,
            ),
        )
        HudPreset.CITY_WIDE -> copy(
            activePreset = preset,
            hudLayout = HudLayout.FULL,
            nightMode = NightMode.AUTO,
            pathTheme = PathColorTheme.DRAGON_RAINBOW,
            videoScaleMode = VideoScaleMode.AUTOMATIC,
            leadIndicatorStyle = LeadIndicatorStyle.BOX,
            showTelemetryBadges = true,
            hudSections = HudSectionVisibility(),
        )
    }

    /** The chosen style, or null once any setting it controls was changed by hand. */
    fun matchingPreset(): HudPreset? = activePreset.takeIf { applyPreset(it) == this }

    /** Everything [applyPreset] sets, taken from [other]. */
    fun withStyleOf(other: CommaSettings): CommaSettings = copy(
        activePreset = other.activePreset,
        hudLayout = other.hudLayout,
        nightMode = other.nightMode,
        pathTheme = other.pathTheme,
        videoScaleMode = other.videoScaleMode,
        leadIndicatorStyle = other.leadIndicatorStyle,
        showTelemetryBadges = other.showTelemetryBadges,
        hudSections = other.hudSections,
    )

    companion object {
        const val DISPLAY_STANDARD_800X480 = "800x480 Standard"
        const val DISPLAY_WIDESCREEN_1280X720 = "1280x720 Widescreen"
        const val DISPLAY_COOLWALK_TILE = "720x688 Coolwalk Tile"
        const val DEFAULT_WIFI_DIRECT_SSID = "DIRECT-CA-CommaAuto"

        /** Used by earlier versions on every phone, so it counts as no password. */
        internal const val PUBLIC_WIFI_DIRECT_PASS = "commaauto5g"
    }
}

/** Reuses the last parsed value while the stored text is unchanged, because screens read it several times a second. */
private class ParsedPref<T>(private val parse: (String?) -> T) {
    @Volatile
    private var last: Pair<String?, T>? = null

    fun get(raw: String?): T =
        last?.takeIf { it.first == raw }?.second ?: parse(raw).also { last = raw to it }
}

class CommaSettingsRepository(context: Context) {
    private val lock = Any()
    private val savedHosts = ParsedPref(::decodeHosts)
    private val homePlace = ParsedPref(::decodePlace)
    private val workPlace = ParsedPref(::decodePlace)
    private val parkedLocation = ParsedPref(::decodeParkedLocation)
    private val lastCar = ParsedPref(::decodeCar)
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("comma_auto_prefs", Context.MODE_PRIVATE)

    fun load(): CommaSettings {
        val camStr = prefs.getString(KEY_CAMERA_MODE, CameraMode.AUTO.name)
        val themeStr = prefs.getString(KEY_PATH_THEME, PathColorTheme.AUTOSPEED.name)
        val hudSections = HudSectionVisibility(
            showRoadName = prefs.getBoolean(KEY_SEC_ROAD_NAME, true),
            showSpeedLimit = prefs.getBoolean(KEY_SEC_SPEED_LIMIT, true),
            showTorqueBar = prefs.getBoolean(KEY_SEC_TORQUE_BAR, true),
            showConfidenceBall = prefs.getBoolean(KEY_SEC_CONFIDENCE_BALL, true),
            showNavGuidance = prefs.getBoolean(KEY_SEC_NAV_GUIDANCE, true),
            showStatusBar = prefs.getBoolean(KEY_SEC_STATUS_BAR, true),
            showGForceMeter = prefs.getBoolean(KEY_SEC_GFORCE_METER, true),
            showCompass = prefs.getBoolean(KEY_SEC_COMPASS, true),
            showTripStrip = prefs.getBoolean(KEY_SEC_TRIP_STRIP, true),
            showSunnypilotHud = prefs.getBoolean(KEY_SEC_SUNNYPILOT_HUD, true),
            showBlendfulRibbon = prefs.getBoolean(KEY_SEC_BLENDFUL_RIBBON, true),
            showClosingTtc = prefs.getBoolean(KEY_SEC_CLOSING_TTC, true),
        )
        return CommaSettings(
            manualHost = prefs.getString(KEY_MANUAL_HOST, "").orEmpty(),
            lastKnownHost = prefs.getString(KEY_LAST_HOST, "").orEmpty(),
            port = prefs.getInt(KEY_PORT, WebrtcdApiClient.DEFAULT_PORT).coerceIn(1, 65535),
            autoDiscover = prefs.getBoolean(KEY_AUTO_DISCOVER, true),
            demoMode = prefs.getBoolean(KEY_DEMO_MODE, false),
            isMetric = prefs.getBoolean(KEY_IS_METRIC, false),
            cameraMode = runCatching { CameraMode.valueOf(camStr!!) }.getOrDefault(CameraMode.AUTO),
            pathTheme = runCatching { PathColorTheme.valueOf(themeStr!!) }.getOrDefault(PathColorTheme.AUTOSPEED),
            showTelemetryBadges = prefs.getBoolean(KEY_SHOW_BADGES, true),
            displayProfile = prefs.getString(KEY_DISPLAY_PROFILE, CommaSettings.DISPLAY_STANDARD_800X480)
                ?: CommaSettings.DISPLAY_STANDARD_800X480,
            hudLayout = runCatching { HudLayout.valueOf(prefs.getString(KEY_HUD_LAYOUT, "")!!) }
                .getOrDefault(HudLayout.FULL),
            nightMode = runCatching { NightMode.valueOf(prefs.getString(KEY_NIGHT_MODE, "")!!) }
                .getOrDefault(NightMode.AUTO),
            generation = runCatching { OpenpilotGeneration.valueOf(prefs.getString(KEY_GENERATION, "")!!) }
                .getOrDefault(OpenpilotGeneration.V1_AUTOSPEED),
            videoScaleMode = runCatching { VideoScaleMode.valueOf(prefs.getString(KEY_VIDEO_SCALE, "")!!) }
                .getOrDefault(
                    // Settings saved before framing could be chosen always filled the screen.
                    if (prefs.contains(KEY_CAMERA_MODE)) VideoScaleMode.FILL_SCREEN else VideoScaleMode.AUTOMATIC,
                ),
            hudSize = runCatching { HudSize.valueOf(prefs.getString(KEY_HUD_SIZE, "")!!) }
                .getOrDefault(HudSize.NORMAL),
            driverSide = runCatching { DriverSide.valueOf(prefs.getString(KEY_DRIVER_SIDE, "")!!) }
                .getOrDefault(DriverSide.LEFT),
            speedLimitStyle = runCatching { SpeedLimitStyle.valueOf(prefs.getString(KEY_SPEED_LIMIT_STYLE, "")!!) }
                .getOrDefault(SpeedLimitStyle.AUTO),
            leadIndicatorStyle = runCatching { LeadIndicatorStyle.valueOf(prefs.getString(KEY_LEAD_STYLE, "")!!) }
                .getOrDefault(LeadIndicatorStyle.CHEVRON),
            clockMode = runCatching { ClockMode.valueOf(prefs.getString(KEY_CLOCK_MODE, "")!!) }
                .getOrDefault(ClockMode.HOUR_12),
            hudSections = hudSections,
            autoOpenLiveView = prefs.getBoolean(KEY_AUTO_OPEN_LIVE, false),
            autoRecordOnDrive = prefs.getBoolean(KEY_AUTO_RECORD_DRIVE, false),
            vehicleLocationEnabled = prefs.getBoolean(KEY_VEHICLE_LOCATION, false),
            spokenNavGuidance = prefs.getBoolean(KEY_SPOKEN_NAV, false),
            recordingStorageLimitGb = prefs.getInt(KEY_RECORD_STORAGE_GB, 4).coerceIn(1, 64),
            activePreset = runCatching { HudPreset.valueOf(prefs.getString(KEY_ACTIVE_PRESET, "")!!) }
                .getOrDefault(HudPreset.HIGHWAY),
            audioSafetyChimes = prefs.getBoolean(KEY_AUDIO_CHIMES, false) ||
                runCatching { AudioCopilotMode.valueOf(prefs.getString(KEY_AUDIO_COPILOT_MODE, "")!!) }
                    .getOrDefault(AudioCopilotMode.OFF) != AudioCopilotMode.OFF,
            audioCopilotMode = if (prefs.contains(KEY_AUDIO_COPILOT_MODE)) {
                runCatching { AudioCopilotMode.valueOf(prefs.getString(KEY_AUDIO_COPILOT_MODE, "")!!) }
                    .getOrDefault(AudioCopilotMode.OFF)
            } else {
                if (prefs.getBoolean(KEY_AUDIO_CHIMES, false)) AudioCopilotMode.CHIMES else AudioCopilotMode.OFF
            },
            overspeedTolerance = prefs.getInt(KEY_OVERSPEED_TOLERANCE, 0).coerceIn(0, 30),
            autoStarOnEvent = prefs.getBoolean(KEY_AUTO_STAR_EVENT, true),
            fallbackToSavedHosts = prefs.getBoolean(KEY_FALLBACK_SAVED_HOSTS, true),
            dashcamLoopBuffer = prefs.getBoolean(KEY_DASHCAM_LOOP_BUFFER, false),
            demoScenario = runCatching { DemoScenario.valueOf(prefs.getString(KEY_DEMO_SCENARIO, "")!!) }
                .getOrDefault(DemoScenario.HIGHWAY_AUTO),
            connectivityMode = runCatching { ConnectivityMode.valueOf(prefs.getString(KEY_CONNECTIVITY_MODE, "")!!) }
                .getOrDefault(ConnectivityMode.AUTO_LAN),
            telemetryOnly = prefs.getBoolean(KEY_TELEMETRY_ONLY, false),
            wifiDirectSsid = prefs.getString(KEY_WIFI_DIRECT_SSID, CommaSettings.DEFAULT_WIFI_DIRECT_SSID)
                ?.ifBlank { CommaSettings.DEFAULT_WIFI_DIRECT_SSID } ?: CommaSettings.DEFAULT_WIFI_DIRECT_SSID,
            wifiDirectPassphrase = prefs.getString(KEY_WIFI_DIRECT_PASS, "").orEmpty()
                .takeUnless { it == CommaSettings.PUBLIC_WIFI_DIRECT_PASS }.orEmpty(),
            commaApSsid = prefs.getString(KEY_COMMA_AP_SSID, "").orEmpty(),
            commaApPassphrase = prefs.getString(KEY_COMMA_AP_PASS, "").orEmpty(),
            accessKey = prefs.getString(KEY_ACCESS_KEY, "").orEmpty(),
        )
    }

    fun update(transform: (CommaSettings) -> CommaSettings): CommaSettings = synchronized(lock) {
        val prev = load()
        val rawNext = transform(prev)
        val normalizedAudioMode: AudioCopilotMode
        val normalizedChimes: Boolean
        when {
            rawNext.audioCopilotMode != prev.audioCopilotMode -> {
                normalizedAudioMode = rawNext.audioCopilotMode
                normalizedChimes = rawNext.audioCopilotMode != AudioCopilotMode.OFF
            }
            rawNext.audioSafetyChimes != prev.audioSafetyChimes -> {
                normalizedChimes = rawNext.audioSafetyChimes
                normalizedAudioMode = if (rawNext.audioSafetyChimes) AudioCopilotMode.CHIMES else AudioCopilotMode.OFF
            }
            else -> {
                normalizedAudioMode = rawNext.audioCopilotMode
                normalizedChimes = rawNext.audioSafetyChimes || rawNext.audioCopilotMode != AudioCopilotMode.OFF
            }
        }
        val next = rawNext.copy(
            manualHost = rawNext.manualHost.trim(),
            lastKnownHost = rawNext.lastKnownHost.trim(),
            port = rawNext.port.coerceIn(1, 65535),
            recordingStorageLimitGb = rawNext.recordingStorageLimitGb.coerceIn(1, 64),
            overspeedTolerance = rawNext.overspeedTolerance.coerceIn(0, 30),
            audioSafetyChimes = normalizedChimes,
            audioCopilotMode = normalizedAudioMode,
        )
        val editor = prefs.edit()
            .putString(KEY_MANUAL_HOST, next.manualHost)
            .putString(KEY_LAST_HOST, next.lastKnownHost)
            .putInt(KEY_PORT, next.port)
            .putBoolean(KEY_AUTO_DISCOVER, next.autoDiscover)
            .putBoolean(KEY_DEMO_MODE, next.demoMode)
            .putBoolean(KEY_IS_METRIC, next.isMetric)
            .putString(KEY_CAMERA_MODE, next.cameraMode.name)
            .putString(KEY_PATH_THEME, next.pathTheme.name)
            .putBoolean(KEY_SHOW_BADGES, next.showTelemetryBadges)
            .putString(KEY_DISPLAY_PROFILE, next.displayProfile)
            .putString(KEY_HUD_LAYOUT, next.hudLayout.name)
            .putString(KEY_NIGHT_MODE, next.nightMode.name)
            .putString(KEY_GENERATION, next.generation.name)
            .putString(KEY_VIDEO_SCALE, next.videoScaleMode.name)
            .putString(KEY_HUD_SIZE, next.hudSize.name)
            .putString(KEY_DRIVER_SIDE, next.driverSide.name)
            .putString(KEY_SPEED_LIMIT_STYLE, next.speedLimitStyle.name)
            .putString(KEY_LEAD_STYLE, next.leadIndicatorStyle.name)
            .putString(KEY_CLOCK_MODE, next.clockMode.name)
            .putBoolean(KEY_SEC_ROAD_NAME, next.hudSections.showRoadName)
            .putBoolean(KEY_SEC_SPEED_LIMIT, next.hudSections.showSpeedLimit)
            .putBoolean(KEY_SEC_TORQUE_BAR, next.hudSections.showTorqueBar)
            .putBoolean(KEY_SEC_CONFIDENCE_BALL, next.hudSections.showConfidenceBall)
            .putBoolean(KEY_SEC_NAV_GUIDANCE, next.hudSections.showNavGuidance)
            .putBoolean(KEY_SEC_STATUS_BAR, next.hudSections.showStatusBar)
            .putBoolean(KEY_SEC_GFORCE_METER, next.hudSections.showGForceMeter)
            .putBoolean(KEY_SEC_COMPASS, next.hudSections.showCompass)
            .putBoolean(KEY_SEC_TRIP_STRIP, next.hudSections.showTripStrip)
            .putBoolean(KEY_SEC_SUNNYPILOT_HUD, next.hudSections.showSunnypilotHud)
            .putBoolean(KEY_SEC_BLENDFUL_RIBBON, next.hudSections.showBlendfulRibbon)
            .putBoolean(KEY_SEC_CLOSING_TTC, next.hudSections.showClosingTtc)
            .putBoolean(KEY_AUTO_OPEN_LIVE, next.autoOpenLiveView)
            .putBoolean(KEY_AUTO_RECORD_DRIVE, next.autoRecordOnDrive)
            .putBoolean(KEY_VEHICLE_LOCATION, next.vehicleLocationEnabled)
            .putBoolean(KEY_SPOKEN_NAV, next.spokenNavGuidance)
            .putInt(KEY_RECORD_STORAGE_GB, next.recordingStorageLimitGb)
            .putString(KEY_ACTIVE_PRESET, next.activePreset.name)
            .putBoolean(KEY_AUDIO_CHIMES, next.audioSafetyChimes)
            .putString(KEY_AUDIO_COPILOT_MODE, next.audioCopilotMode.name)
            .putInt(KEY_OVERSPEED_TOLERANCE, next.overspeedTolerance)
            .putBoolean(KEY_AUTO_STAR_EVENT, next.autoStarOnEvent)
            .putBoolean(KEY_FALLBACK_SAVED_HOSTS, next.fallbackToSavedHosts)
            .putBoolean(KEY_DASHCAM_LOOP_BUFFER, next.dashcamLoopBuffer)
            .putString(KEY_DEMO_SCENARIO, next.demoScenario.name)
            .putString(KEY_CONNECTIVITY_MODE, next.connectivityMode.name)
            .putBoolean(KEY_TELEMETRY_ONLY, next.telemetryOnly)
            .putString(KEY_WIFI_DIRECT_SSID, next.wifiDirectSsid.trim().ifEmpty { CommaSettings.DEFAULT_WIFI_DIRECT_SSID })
            .putString(KEY_WIFI_DIRECT_PASS, next.wifiDirectPassphrase.trim())
            .putString(KEY_COMMA_AP_SSID, next.commaApSsid.trim())
            .putString(KEY_COMMA_AP_PASS, next.commaApPassphrase)
            .putString(KEY_ACCESS_KEY, next.accessKey)

        if (!next.vehicleLocationEnabled) {
            editor.remove(KEY_PARKED_LOCATION)
        }
        editor.apply()
        next
    }

    // --- Hidden demo tools (this device only, so not part of settings backups) ---

    fun isDemoUnlocked(): Boolean = prefs.getBoolean(KEY_DEMO_UNLOCKED, false)

    fun setDemoUnlocked(unlocked: Boolean) {
        prefs.edit().putBoolean(KEY_DEMO_UNLOCKED, unlocked).apply()
    }

    fun isWelcomeDismissed(): Boolean = prefs.getBoolean(KEY_WELCOME_DISMISSED, false)

    fun setWelcomeDismissed() {
        prefs.edit().putBoolean(KEY_WELCOME_DISMISSED, true).apply()
    }

    fun isFramingHintDismissed(): Boolean = prefs.getBoolean(KEY_FRAMING_HINT_DISMISSED, false)

    fun setFramingHintDismissed() {
        prefs.edit().putBoolean(KEY_FRAMING_HINT_DISMISSED, true).apply()
    }

    // --- The user's own style, kept while a built-in one is used (this phone only, so not part of settings backups) ---

    fun customStyle(): CommaSettings? =
        prefs.getString(KEY_CUSTOM_STYLE, null)?.let { SettingsBackupCodec.importJson(it)?.settings }

    fun saveCustomStyle(settings: CommaSettings) {
        val style = CommaSettings().withStyleOf(settings)
        prefs.edit().putString(KEY_CUSTOM_STYLE, SettingsBackupCodec.exportJson(style, emptyList(), null, null, emptyList())).apply()
    }

    fun wasNotificationPermissionAsked(): Boolean = prefs.getBoolean(KEY_NOTIFICATIONS_ASKED, false)

    fun setNotificationPermissionAsked() {
        prefs.edit().putBoolean(KEY_NOTIFICATIONS_ASKED, true).apply()
    }

    // --- Direct link (this phone only, so not part of settings backups) ---

    /** The user found wireless Android Auto smooth next to the phone-made link. */
    var wirelessLinkTestPassed: Boolean
        get() = prefs.getBoolean(KEY_WIRELESS_LINK_PASSED, false)
        set(value) = prefs.edit().putBoolean(KEY_WIRELESS_LINK_PASSED, value).apply()

    /** Name of the comma's private network that this phone has joined before. */
    var approvedCommaAp: String
        get() = prefs.getString(KEY_COMMA_AP_APPROVED, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_COMMA_AP_APPROVED, value).apply()

    /** How often in a row Android or the user may have declined joining that network during a drive. */
    var commaApDeclines: Int
        get() = prefs.getInt(KEY_COMMA_AP_DECLINES, 0)
        set(value) = prefs.edit().putInt(KEY_COMMA_AP_DECLINES, value).apply()

    /** The direct link was turned off to protect Android Auto and the user has not been told yet. */
    var linkUndoPending: Boolean
        get() = prefs.getBoolean(KEY_LINK_UNDO_PENDING, false)
        set(value) = prefs.edit().putBoolean(KEY_LINK_UNDO_PENDING, value).apply()

    /** Autostart was on when this phone last looked at the comma, and was not turned off from here. */
    var autostartWanted: Boolean
        get() = prefs.getBoolean(KEY_AUTOSTART_WANTED, false)
        set(value) = prefs.edit().putBoolean(KEY_AUTOSTART_WANTED, value).apply()

    /** The hotspot reminder could not be shown, because notifications are off. The phone screen then asks once. */
    var hotspotReminderMissed: Boolean
        get() = prefs.getBoolean(KEY_HOTSPOT_REMINDER_MISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_HOTSPOT_REMINDER_MISSED, value).apply()

    /** Answers and progress of the connection guide, in its own format. */
    var connectGuide: String
        get() = prefs.getString(KEY_CONNECT_GUIDE, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_CONNECT_GUIDE, value).apply()

    // --- The car the comma was last in (this phone only, so not part of settings backups) ---

    fun lastCar(): CarFacts? = lastCar.get(prefs.getString(KEY_LAST_CAR, null))

    private fun decodeCar(raw: String?): CarFacts? =
        raw?.let { runCatching { JSONObject(it).run { CarFacts.from(this, getLong("seenAtMs")) } }.getOrNull() }

    fun rememberCar(car: CarFacts) = synchronized(lock) {
        val old = lastCar()
        if (old != null) {
            // Bluetooth knows less about the same car, so what Wi-Fi told before stays, with its date
            val same = old.brand == car.brand && old.flags == car.flags && old.passive == car.passive &&
                old.openpilotLongitudinalControl == car.openpilotLongitudinalControl
            if (old.isComplete && !car.isComplete && same) return
            if (old.copy(seenAtMs = car.seenAtMs) == car && car.seenAtMs - old.seenAtMs in 0 until CAR_RESAVE_MS) return
        }
        prefs.edit().putString(KEY_LAST_CAR, car.toJson().put("seenAtMs", car.seenAtMs).toString()).apply()
    }

    /** Key a browser must present to open Browser View; created once so bookmarks keep working. */
    fun browserViewKey(): String = synchronized(lock) {
        prefs.getString(KEY_BROWSER_KEY, null) ?: run {
            val random = java.security.SecureRandom()
            String(CharArray(8) { BROWSER_KEY_ALPHABET[random.nextInt(BROWSER_KEY_ALPHABET.length)] })
                .also { prefs.edit().putString(KEY_BROWSER_KEY, it).apply() }
        }
    }

    // --- Saved Comma Hosts ---

    fun getSavedHosts(): List<SavedCommaHost> = savedHosts.get(prefs.getString(KEY_SAVED_HOSTS, null))

    private fun decodeHosts(raw: String?): List<SavedCommaHost> {
        if (raw == null) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                val host = obj.optString("host", "").trim()
                if (host.isEmpty()) return@mapNotNull null
                SavedCommaHost(
                    name = obj.optString("name", host).ifBlank { host },
                    host = host,
                    port = obj.optInt("port", WebrtcdApiClient.DEFAULT_PORT).coerceIn(1, 65535),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveHost(entry: SavedCommaHost) = synchronized(lock) {
        val cleanHost = entry.host.trim()
        if (cleanHost.isEmpty()) return
        val updated = getSavedHosts().filterNot { it.host.equals(cleanHost, ignoreCase = true) }.toMutableList()
        updated.add(
            0,
            entry.copy(
                host = cleanHost,
                name = entry.name.trim().ifEmpty { cleanHost },
                port = entry.port.coerceIn(1, 65535),
            ),
        )
        val arr = JSONArray()
        updated.take(10).forEach { h ->
            arr.put(
                JSONObject().apply {
                    put("name", h.name)
                    put("host", h.host)
                    put("port", h.port)
                },
            )
        }
        prefs.edit().putString(KEY_SAVED_HOSTS, arr.toString()).apply()
    }

    fun removeHost(host: String) = synchronized(lock) {
        val updated = getSavedHosts().filterNot { it.host.equals(host.trim(), ignoreCase = true) }
        val arr = JSONArray()
        updated.forEach { h ->
            arr.put(
                JSONObject().apply {
                    put("name", h.name)
                    put("host", h.host)
                    put("port", h.port)
                },
            )
        }
        prefs.edit().putString(KEY_SAVED_HOSTS, arr.toString()).apply()
    }

    // --- Saved & Recent Navigation Places ---

    fun getHomePlace(): SavedPlace? = homePlace.get(prefs.getString(KEY_NAV_HOME, null))

    fun setHomePlace(place: SavedPlace?) = synchronized(lock) {
        val editor = prefs.edit()
        if (place == null) editor.remove(KEY_NAV_HOME) else editor.putString(KEY_NAV_HOME, encodePlace(place.copy(tag = "home")))
        editor.apply()
    }

    fun getWorkPlace(): SavedPlace? = workPlace.get(prefs.getString(KEY_NAV_WORK, null))

    fun setWorkPlace(place: SavedPlace?) = synchronized(lock) {
        val editor = prefs.edit()
        if (place == null) editor.remove(KEY_NAV_WORK) else editor.putString(KEY_NAV_WORK, encodePlace(place.copy(tag = "work")))
        editor.apply()
    }

    fun getSavedPlaces(): List<SavedPlace> = decodePlaceList(prefs.getString(KEY_NAV_SAVED, null))

    fun addSavedPlace(place: SavedPlace) = synchronized(lock) {
        val current = getSavedPlaces().toMutableList()
        val idx = current.indexOfFirst { it.sameSpot(place) }
        if (idx >= 0) {
            current[idx] = place
        } else {
            current.add(0, place)
        }
        prefs.edit().putString(KEY_NAV_SAVED, encodePlaceList(current)).apply()
    }

    fun removeSavedPlace(index: Int) = synchronized(lock) {
        val current = getSavedPlaces().toMutableList()
        if (index !in current.indices) return
        current.removeAt(index)
        prefs.edit().putString(KEY_NAV_SAVED, encodePlaceList(current)).apply()
    }

    // --- Parked Vehicle Location ---

    fun getParkedLocation(): ParkedLocation? {
        if (!prefs.getBoolean(KEY_VEHICLE_LOCATION, false)) return null
        return parkedLocation.get(prefs.getString(KEY_PARKED_LOCATION, null))
    }

    private fun decodeParkedLocation(raw: String?): ParkedLocation? {
        if (raw == null) return null
        return runCatching {
            val obj = JSONObject(raw)
            ParkedLocation(
                latitude = obj.getDouble("lat"),
                longitude = obj.getDouble("lon"),
                timestampMs = obj.getLong("ts"),
                moving = obj.optBoolean("moving"),
            )
        }.getOrNull()
    }

    fun saveParkedLocation(location: ParkedLocation) = synchronized(lock) {
        if (!prefs.getBoolean(KEY_VEHICLE_LOCATION, false)) return
        val json = JSONObject().apply {
            put("lat", location.latitude)
            put("lon", location.longitude)
            put("ts", location.timestampMs)
            put("moving", location.moving)
        }.toString()
        prefs.edit().putString(KEY_PARKED_LOCATION, json).apply()
    }

    fun clearParkedLocation() = synchronized(lock) {
        prefs.edit().remove(KEY_PARKED_LOCATION).apply()
    }

    private fun encodePlaceObj(place: SavedPlace): JSONObject {
        return JSONObject().apply {
            put("name", place.name)
            put("address", place.address)
            put("lat", place.latitude)
            put("lon", place.longitude)
            put("tag", place.tag)
        }
    }

    private fun encodePlace(place: SavedPlace): String = encodePlaceObj(place).toString()

    private fun decodePlaceObj(obj: JSONObject): SavedPlace? {
        val lat = obj.optDouble("lat", Double.NaN)
        val lon = obj.optDouble("lon", Double.NaN)
        if (!lat.isFinite() || !lon.isFinite()) return null
        return SavedPlace(
            name = obj.optString("name", "Saved Place"),
            address = obj.optString("address", ""),
            latitude = lat,
            longitude = lon,
            tag = obj.optString("tag", ""),
        )
    }

    private fun decodePlace(raw: String?): SavedPlace? {
        if (raw.isNullOrBlank()) return null
        return runCatching { decodePlaceObj(JSONObject(raw)) }.getOrNull()
    }

    private fun encodePlaceList(list: List<SavedPlace>): String {
        val arr = JSONArray()
        list.forEach { p -> arr.put(encodePlaceObj(p)) }
        return arr.toString()
    }

    private fun decodePlaceList(raw: String?): List<SavedPlace> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                decodePlaceObj(obj)
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        /** For the name and password of the phone-made link. */
        fun randomText(length: Int): String {
            val random = java.security.SecureRandom()
            return String(CharArray(length) { LINK_ALPHABET[random.nextInt(LINK_ALPHABET.length)] })
        }


        private const val KEY_MANUAL_HOST = "manual_host"
        private const val KEY_LAST_HOST = "last_known_host"
        private const val KEY_PORT = "webrtcd_port"
        private const val KEY_AUTO_DISCOVER = "auto_discover"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val KEY_DEMO_UNLOCKED = "demo_unlocked"
        private const val KEY_NOTIFICATIONS_ASKED = "notification_permission_asked"
        private const val KEY_WELCOME_DISMISSED = "welcome_dismissed"
        private const val KEY_FRAMING_HINT_DISMISSED = "framing_hint_dismissed"
        private const val KEY_IS_METRIC = "is_metric"
        private const val KEY_CAMERA_MODE = "camera_mode"
        private const val KEY_PATH_THEME = "path_theme"
        private const val KEY_SHOW_BADGES = "show_telemetry_badges"
        private const val KEY_DISPLAY_PROFILE = "display_profile"
        private const val KEY_HUD_LAYOUT = "hud_layout"
        private const val KEY_NIGHT_MODE = "night_mode"
        private const val KEY_GENERATION = "openpilot_generation"
        private const val KEY_VIDEO_SCALE = "video_scale_mode"
        private const val KEY_HUD_SIZE = "hud_size"
        private const val KEY_DRIVER_SIDE = "driver_side"
        private const val KEY_SPEED_LIMIT_STYLE = "speed_limit_style"
        private const val KEY_LEAD_STYLE = "lead_indicator_style"
        private const val KEY_CLOCK_MODE = "clock_mode"
        private const val KEY_SEC_ROAD_NAME = "sec_road_name"
        private const val KEY_SEC_SPEED_LIMIT = "sec_speed_limit"
        private const val KEY_SEC_TORQUE_BAR = "sec_torque_bar"
        private const val KEY_SEC_CONFIDENCE_BALL = "sec_confidence_ball"
        private const val KEY_SEC_NAV_GUIDANCE = "sec_nav_guidance"
        private const val KEY_SEC_STATUS_BAR = "sec_status_bar"
        private const val KEY_SEC_GFORCE_METER = "sec_gforce_meter"
        private const val KEY_SEC_COMPASS = "sec_compass"
        private const val KEY_SEC_TRIP_STRIP = "sec_trip_strip"
        private const val KEY_SEC_SUNNYPILOT_HUD = "sec_sunnypilot_hud"
        private const val KEY_SEC_BLENDFUL_RIBBON = "sec_blendful_ribbon"
        private const val KEY_SEC_CLOSING_TTC = "sec_closing_ttc"
        private const val KEY_AUTO_OPEN_LIVE = "auto_open_live_view"
        private const val KEY_AUTO_RECORD_DRIVE = "auto_record_on_drive"
        private const val KEY_VEHICLE_LOCATION = "vehicle_location_enabled"
        private const val KEY_SPOKEN_NAV = "spoken_nav_guidance"
        private const val KEY_RECORD_STORAGE_GB = "recording_storage_limit_gb"
        private const val KEY_ACTIVE_PRESET = "active_hud_preset"
        private const val KEY_CUSTOM_STYLE = "custom_style"
        private const val KEY_AUDIO_CHIMES = "audio_safety_chimes"
        private const val KEY_AUDIO_COPILOT_MODE = "audio_copilot_mode"
        private const val KEY_OVERSPEED_TOLERANCE = "overspeed_tolerance"
        private const val KEY_AUTO_STAR_EVENT = "auto_star_on_event"
        private const val KEY_FALLBACK_SAVED_HOSTS = "fallback_saved_hosts"
        private const val KEY_DASHCAM_LOOP_BUFFER = "dashcam_loop_buffer"
        private const val KEY_DEMO_SCENARIO = "demo_scenario"
        private const val KEY_CONNECTIVITY_MODE = "connectivity_mode"
        private const val KEY_TELEMETRY_ONLY = "telemetry_only_mode"
        private const val KEY_WIFI_DIRECT_SSID = "wifi_direct_ssid"
        private const val KEY_WIFI_DIRECT_PASS = "wifi_direct_passphrase"
        private const val KEY_WIRELESS_LINK_PASSED = "wireless_link_test_passed"
        private const val KEY_COMMA_AP_DECLINES = "comma_ap_declines"
        private const val KEY_CONNECT_GUIDE = "connect_guide"
        private const val KEY_LAST_CAR = "last_car"
        private const val CAR_RESAVE_MS = 60 * 60 * 1000L
        private const val KEY_LINK_UNDO_PENDING = "link_undo_pending"
        private const val KEY_AUTOSTART_WANTED = "autostart_wanted"
        private const val KEY_HOTSPOT_REMINDER_MISSED = "hotspot_reminder_missed"
        private const val KEY_COMMA_AP_APPROVED = "comma_ap_approved"
        private const val KEY_COMMA_AP_SSID = "comma_ap_ssid"
        private const val KEY_COMMA_AP_PASS = "comma_ap_passphrase"
        private const val KEY_ACCESS_KEY = "access_key"
        private const val KEY_BROWSER_KEY = "browser_view_key"
        private const val BROWSER_KEY_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no 0/O or 1/I/L
        private const val LINK_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789" // lower case is quicker to type on the comma
        private const val KEY_SAVED_HOSTS = "saved_comma_hosts"
        private const val KEY_NAV_HOME = "nav_home_place"
        private const val KEY_NAV_WORK = "nav_work_place"
        private const val KEY_NAV_SAVED = "nav_saved_places"
        private const val KEY_PARKED_LOCATION = "parked_location"
    }
}
