package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.discovery.LinkReason
import ai.comma.auto.discovery.LinkStatus
import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.DemoScenario
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.service.CommaSettings
import android.content.Context
import android.view.View
import androidx.annotation.StringRes

/** Phone wording for stored options. The enum names stay as they are because backups contain them. */

@get:StringRes
internal val CameraMode.labelRes: Int
    get() = when (this) {
        CameraMode.AUTO -> R.string.camera_auto
        CameraMode.ROAD -> R.string.camera_road
        CameraMode.WIDE_ROAD -> R.string.camera_wide
        CameraMode.DRIVER -> R.string.camera_driver
    }

@get:StringRes
internal val ConnectivityMode.labelRes: Int
    get() = when (this) {
        ConnectivityMode.AUTO_LAN -> R.string.connect_by_wifi
        ConnectivityMode.WIFI_DIRECT_AP -> R.string.connect_by_phone
        ConnectivityMode.COMMA_AP_SCOPED -> R.string.connect_by_comma
        ConnectivityMode.BLUETOOTH -> R.string.connect_by_bt
    }

internal fun LinkStatus.describe(context: Context): String = context.getString(
    when {
        link?.mode == ConnectivityMode.COMMA_AP_SCOPED -> R.string.link_state_on_network
        link != null && occupied -> R.string.link_state_joined
        link != null -> R.string.link_state_waiting
        starting -> R.string.link_starting
        else -> (reason ?: LinkReason.MODE_OFF).label
    },
)

/** For the setup screen, where how the setup ended matters more than why there is no link now. */
internal fun LinkStatus.setupText(context: Context): String =
    setupResult?.takeIf { link == null && !starting }?.let(context::getString) ?: describe(context)

@get:StringRes
internal val PathColorTheme.labelRes: Int
    get() = when (this) {
        PathColorTheme.AUTOSPEED -> R.string.path_autospeed
        PathColorTheme.STOCK_GREEN -> R.string.path_green
        PathColorTheme.SUNNY_CYAN -> R.string.path_cyan
        PathColorTheme.DRAGON_RAINBOW -> R.string.path_rainbow
    }

@get:StringRes
internal val HudLayout.labelRes: Int
    get() = when (this) {
        HudLayout.FULL -> R.string.layout_full
        HudLayout.DETAILED -> R.string.layout_detailed
        HudLayout.MINIMAL -> R.string.layout_minimal
    }

@get:StringRes
internal val NightMode.labelRes: Int
    get() = when (this) {
        NightMode.OFF -> R.string.night_off
        NightMode.AUTO -> R.string.night_auto
        NightMode.ALWAYS -> R.string.night_always
    }

@get:StringRes
internal val OpenpilotGeneration.labelRes: Int
    get() = when (this) {
        OpenpilotGeneration.V1_AUTOSPEED -> R.string.generation_v1
        OpenpilotGeneration.LEGACY -> R.string.generation_legacy
    }

@get:StringRes
internal val SpeedLimitStyle.labelRes: Int
    get() = when (this) {
        SpeedLimitStyle.AUTO -> R.string.sign_auto
        SpeedLimitStyle.MUTCD_US -> R.string.sign_us
        SpeedLimitStyle.CANADA_MAX -> R.string.sign_canada
        SpeedLimitStyle.VIENNA_EU -> R.string.sign_europe
        SpeedLimitStyle.OFF -> R.string.sign_off
    }

@get:StringRes
internal val VideoScaleMode.labelRes: Int
    get() = when (this) {
        VideoScaleMode.AUTOMATIC -> R.string.framing_auto
        VideoScaleMode.FILL_SCREEN -> R.string.framing_fill
        VideoScaleMode.FULL_CAMERA -> R.string.framing_full
    }

@get:StringRes
internal val VideoScaleMode.helpRes: Int
    get() = when (this) {
        VideoScaleMode.AUTOMATIC -> R.string.framing_auto_help
        VideoScaleMode.FILL_SCREEN -> R.string.framing_fill_help
        VideoScaleMode.FULL_CAMERA -> R.string.framing_full_help
    }

@get:StringRes
internal val HudSize.labelRes: Int
    get() = when (this) {
        HudSize.SMALL -> R.string.hud_size_small
        HudSize.NORMAL -> R.string.hud_size_normal
        HudSize.LARGE -> R.string.hud_size_large
    }

@get:StringRes
internal val HudSize.helpRes: Int
    get() = when (this) {
        HudSize.SMALL -> R.string.hud_size_small_help
        HudSize.NORMAL -> R.string.hud_size_normal_help
        HudSize.LARGE -> R.string.hud_size_large_help
    }

@get:StringRes
internal val DriverSide.labelRes: Int
    get() = when (this) {
        DriverSide.LEFT -> R.string.driver_side_left
        DriverSide.RIGHT -> R.string.driver_side_right
    }

@get:StringRes
internal val DriverSide.helpRes: Int
    get() = when (this) {
        DriverSide.LEFT -> R.string.driver_side_left_help
        DriverSide.RIGHT -> R.string.driver_side_right_help
    }

@get:StringRes
internal val LeadIndicatorStyle.labelRes: Int
    get() = when (this) {
        LeadIndicatorStyle.CHEVRON -> R.string.lead_chevron
        LeadIndicatorStyle.BOX -> R.string.lead_box
    }

@get:StringRes
internal val ClockMode.labelRes: Int
    get() = when (this) {
        ClockMode.HOUR_12 -> R.string.clock_12
        ClockMode.HOUR_24 -> R.string.clock_24
        ClockMode.OFF -> R.string.clock_off
    }

@get:StringRes
internal val AudioCopilotMode.labelRes: Int
    get() = when (this) {
        AudioCopilotMode.OFF -> R.string.sounds_off
        AudioCopilotMode.WARNINGS -> R.string.sounds_warnings
        AudioCopilotMode.CHIMES -> R.string.sounds_chimes
        AudioCopilotMode.VOICE_COPILOT -> R.string.sounds_voice
    }

@get:StringRes
internal val AudioCopilotMode.helpRes: Int
    get() = when (this) {
        AudioCopilotMode.OFF -> R.string.sounds_off_help
        AudioCopilotMode.WARNINGS -> R.string.sounds_warnings_help
        AudioCopilotMode.CHIMES -> R.string.sounds_chimes_help
        AudioCopilotMode.VOICE_COPILOT -> R.string.sounds_voice_help
    }

@get:StringRes
internal val DemoScenario.labelRes: Int
    get() = when (this) {
        DemoScenario.HIGHWAY_AUTO -> R.string.scenario_highway
        DemoScenario.SUNNYPILOT_MADS_SCC -> R.string.scenario_sunnypilot
        DemoScenario.CITY_GREEN_LIGHT -> R.string.scenario_city
    }

@get:StringRes
internal val HudPreset.labelRes: Int
    get() = when (this) {
        HudPreset.HIGHWAY -> R.string.style_highway
        HudPreset.TELEMETRY_PRO -> R.string.style_pro
        HudPreset.SUNNYPILOT -> R.string.style_sunnypilot
        HudPreset.NIGHT_STEALTH -> R.string.style_night
        HudPreset.CITY_WIDE -> R.string.style_city
    }

@StringRes
internal fun displayProfileLabel(profile: String): Int = when (profile) {
    CommaSettings.DISPLAY_WIDESCREEN_1280X720 -> R.string.profile_wide
    CommaSettings.DISPLAY_COOLWALK_TILE -> R.string.profile_split
    else -> R.string.profile_standard
}

@StringRes
internal fun OpenpilotUiSnapshot.statusRes(): Int = when {
    isConnected && telemetryStale -> R.string.status_paused
    else -> when (phase) {
        ConnectionPhase.DISCONNECTED -> R.string.status_disconnected
        ConnectionPhase.DISCOVERING -> R.string.status_discovering
        ConnectionPhase.CONNECTING -> R.string.status_connecting
        ConnectionPhase.CONNECTED -> R.string.status_live
        ConnectionPhase.DEMO_SIMULATION -> R.string.status_demo
    }
}

/** What a screen reader says for a drawn view. Leaves out speed so it only changes with the state. */
internal fun Context.describeView(@StringRes name: Int, snap: OpenpilotUiSnapshot): String {
    val live = snap.phase == ConnectionPhase.DEMO_SIMULATION || (snap.isConnected && !snap.telemetryStale)
    val format = if (live && snap.isEngaged) R.string.desc_view_engaged_fmt else R.string.desc_view_state_fmt
    return getString(format, getString(name), getString(snap.statusRes()))
}

internal fun View.describe(@StringRes name: Int, snap: OpenpilotUiSnapshot) {
    val text = context.describeView(name, snap)
    if (contentDescription != text) contentDescription = text
}
