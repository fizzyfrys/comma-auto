package ai.comma.auto.service

import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.webrtc.WebrtcdApiClient
import android.content.Context
import android.content.SharedPreferences

data class CommaSettings(
    val manualHost: String = "",
    val lastKnownHost: String = "",
    val port: Int = WebrtcdApiClient.DEFAULT_PORT,
    val autoDiscover: Boolean = true,
    val demoMode: Boolean = false,
    val isMetric: Boolean = false,
    val cameraMode: CameraMode = CameraMode.AUTO,
    val pathTheme: PathColorTheme = PathColorTheme.STOCK_GREEN,
    val showTelemetryBadges: Boolean = true,
    val displayProfile: String = DISPLAY_STANDARD_800X480,
) {
    companion object {
        const val DISPLAY_STANDARD_800X480 = "800x480 Standard"
        const val DISPLAY_WIDESCREEN_1280X720 = "1280x720 Widescreen"
    }
}

class CommaSettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("comma_auto_prefs", Context.MODE_PRIVATE)

    fun load(): CommaSettings {
        val camStr = prefs.getString(KEY_CAMERA_MODE, CameraMode.AUTO.name)
        val themeStr = prefs.getString(KEY_PATH_THEME, PathColorTheme.STOCK_GREEN.name)
        return CommaSettings(
            manualHost = prefs.getString(KEY_MANUAL_HOST, "").orEmpty(),
            lastKnownHost = prefs.getString(KEY_LAST_HOST, "").orEmpty(),
            port = prefs.getInt(KEY_PORT, WebrtcdApiClient.DEFAULT_PORT),
            autoDiscover = prefs.getBoolean(KEY_AUTO_DISCOVER, true),
            demoMode = prefs.getBoolean(KEY_DEMO_MODE, false),
            isMetric = prefs.getBoolean(KEY_IS_METRIC, false),
            cameraMode = runCatching { CameraMode.valueOf(camStr!!) }.getOrDefault(CameraMode.AUTO),
            pathTheme = runCatching { PathColorTheme.valueOf(themeStr!!) }.getOrDefault(PathColorTheme.STOCK_GREEN),
            showTelemetryBadges = prefs.getBoolean(KEY_SHOW_BADGES, true),
            displayProfile = prefs.getString(KEY_DISPLAY_PROFILE, CommaSettings.DISPLAY_STANDARD_800X480)
                ?: CommaSettings.DISPLAY_STANDARD_800X480,
        )
    }

    fun update(transform: (CommaSettings) -> CommaSettings): CommaSettings {
        val next = transform(load())
        prefs.edit()
            .putString(KEY_MANUAL_HOST, next.manualHost.trim())
            .putString(KEY_LAST_HOST, next.lastKnownHost.trim())
            .putInt(KEY_PORT, next.port)
            .putBoolean(KEY_AUTO_DISCOVER, next.autoDiscover)
            .putBoolean(KEY_DEMO_MODE, next.demoMode)
            .putBoolean(KEY_IS_METRIC, next.isMetric)
            .putString(KEY_CAMERA_MODE, next.cameraMode.name)
            .putString(KEY_PATH_THEME, next.pathTheme.name)
            .putBoolean(KEY_SHOW_BADGES, next.showTelemetryBadges)
            .putString(KEY_DISPLAY_PROFILE, next.displayProfile)
            .apply()
        return next
    }

    companion object {
        private const val KEY_MANUAL_HOST = "manual_host"
        private const val KEY_LAST_HOST = "last_known_host"
        private const val KEY_PORT = "webrtcd_port"
        private const val KEY_AUTO_DISCOVER = "auto_discover"
        private const val KEY_DEMO_MODE = "demo_mode"
        private const val KEY_IS_METRIC = "is_metric"
        private const val KEY_CAMERA_MODE = "camera_mode"
        private const val KEY_PATH_THEME = "path_theme"
        private const val KEY_SHOW_BADGES = "show_telemetry_badges"
        private const val KEY_DISPLAY_PROFILE = "display_profile"
    }
}
