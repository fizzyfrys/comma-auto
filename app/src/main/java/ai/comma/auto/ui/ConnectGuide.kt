package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.discovery.LinkStatus
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.ConnectProblem
import android.os.Build
import androidx.annotation.StringRes

internal enum class AndroidAuto { CABLE, WIRELESS, NONE }

/** Every way to connect that the app offers. A USB cable is an ordinary network to the app, like shared Wi-Fi. */
internal enum class ConnectWay(
    val mode: ConnectivityMode,
    @StringRes val label: Int,
    @StringRes val what: Int,
    @StringRes val goodFor: Int,
    @StringRes val needs: Int,
    @StringRes val data: Int,
) {
    SHARED_WIFI(
        ConnectivityMode.AUTO_LAN, R.string.connect_by_wifi,
        R.string.way_wifi_what, R.string.way_wifi_good, R.string.way_wifi_needs, R.string.way_wifi_data,
    ),
    COMMA_NETWORK(
        ConnectivityMode.COMMA_AP_SCOPED, R.string.connect_by_comma,
        R.string.way_comma_what, R.string.way_comma_good, R.string.way_comma_needs, R.string.way_no_data,
    ),
    PHONE_LINK(
        ConnectivityMode.WIFI_DIRECT_AP, R.string.connect_by_phone,
        R.string.way_phone_what, R.string.way_phone_good, R.string.way_phone_needs, R.string.way_no_data,
    ),
    USB_CABLE(
        ConnectivityMode.AUTO_LAN, R.string.connect_by_usb,
        R.string.way_usb_what, R.string.way_usb_good, R.string.way_usb_needs, R.string.way_usb_data,
    ),
    BLUETOOTH(
        ConnectivityMode.BLUETOOTH, R.string.connect_by_bt,
        R.string.way_bt_what, R.string.way_bt_good, R.string.way_bt_needs, R.string.way_no_data,
    ),
    ;

    /** Why this way can't work with that car or phone, or null. */
    @StringRes
    fun obstacle(car: AndroidAuto?, sdk: Int = Build.VERSION.SDK_INT): Int? = when {
        this == COMMA_NETWORK && sdk < Build.VERSION_CODES.TIRAMISU -> R.string.link_android_too_old
        this == COMMA_NETWORK && car == AndroidAuto.WIRELESS -> R.string.way_not_wireless
        mode.isDirectLink && car == AndroidAuto.NONE -> R.string.way_needs_android_auto
        this == BLUETOOTH && sdk < Build.VERSION_CODES.S -> R.string.way_bt_android
        this == USB_CABLE && car == AndroidAuto.CABLE -> R.string.way_port_taken
        else -> null
    }

    companion object {
        /** The chosen way, unless the connection was changed since, for example to protect Android Auto. */
        fun inUse(settings: CommaSettings, chosen: ConnectWay?): ConnectWay =
            chosen?.takeIf { it.mode == settings.connectivityMode } ?: entries.first { it.mode == settings.connectivityMode }
    }
}

internal data class Recommendation(val way: ConnectWay, @StringRes val reason: Int)

internal fun recommend(car: AndroidAuto, hotspot: Boolean, sdk: Int = Build.VERSION.SDK_INT): Recommendation = when {
    hotspot -> Recommendation(ConnectWay.SHARED_WIFI, R.string.why_wifi)
    car == AndroidAuto.NONE -> Recommendation(ConnectWay.USB_CABLE, R.string.why_usb_phone)
    car == AndroidAuto.CABLE ->
        if (sdk >= Build.VERSION_CODES.TIRAMISU) {
            Recommendation(ConnectWay.COMMA_NETWORK, R.string.why_comma)
        } else {
            Recommendation(ConnectWay.PHONE_LINK, R.string.why_phone_old)
        }
    // Any Wi-Fi link, even for stats alone, would share the phone's Wi-Fi with wireless Android Auto
    else -> Recommendation(ConnectWay.USB_CABLE, R.string.why_usb_wireless)
}

internal enum class GuideAction(@StringRes val label: Int) {
    INSTALL_GUIDE(R.string.action_install_guide),
    MANAGE_COMMA(R.string.guide_open_manage),
    TETHER_SETTINGS(R.string.guide_open_hotspot),
    WIFI_SETTINGS(R.string.guide_open_wifi),
    DIRECT_LINK(R.string.link_setup),
    ALLOW_BLUETOOTH(R.string.action_bt_allow),
}

/** One thing to do. */
internal enum class GuideStep(@StringRes val title: Int, @StringRes val text: Int, val action: GuideAction? = null) {
    STREAM(R.string.step_stream, R.string.step_stream_text, GuideAction.INSTALL_GUIDE),
    PAIR(R.string.step_pair, R.string.step_pair_text),
    PAIR_NETWORK(R.string.step_pair, R.string.step_pair_network_text),
    HOTSPOT(R.string.step_hotspot, R.string.step_hotspot_text, GuideAction.TETHER_SETTINGS),
    JOIN_HOTSPOT(R.string.step_join, R.string.step_join_text),
    NETWORK_ON(R.string.step_network, R.string.step_network_text, GuideAction.MANAGE_COMMA),
    FREE_WIFI(R.string.step_free_wifi, R.string.step_free_wifi_text, GuideAction.WIFI_SETTINGS),
    JOIN_NETWORK(R.string.step_join_comma, R.string.step_join_comma_text, GuideAction.DIRECT_LINK),
    PHONE_LINK(R.string.step_phone_link, R.string.step_phone_link_text, GuideAction.DIRECT_LINK),
    PHONE_LINK_WIRELESS(R.string.step_phone_link, R.string.step_phone_link_wireless_text, GuideAction.DIRECT_LINK),
    WIRELESS_TEST(R.string.step_wireless, R.string.step_wireless_text, GuideAction.DIRECT_LINK),
    CABLE_ON(R.string.step_cable, R.string.step_cable_text, GuideAction.MANAGE_COMMA),
    PLUG_IN(R.string.step_plug, R.string.step_plug_text),
    TETHER(R.string.step_tether, R.string.step_tether_text, GuideAction.TETHER_SETTINGS),
    BT_ON(R.string.step_bt, R.string.step_bt_text, GuideAction.INSTALL_GUIDE),
    BT_ALLOW(R.string.step_bt_allow, R.string.step_bt_allow_text, GuideAction.ALLOW_BLUETOOTH),
    CAR_ON(R.string.step_car, R.string.step_car_text),
    CHECK(R.string.step_check, R.string.check_looking),
}

internal fun ConnectWay.steps(car: AndroidAuto?): List<GuideStep> = when (this) {
    ConnectWay.SHARED_WIFI ->
        listOf(GuideStep.STREAM, GuideStep.PAIR, GuideStep.HOTSPOT, GuideStep.JOIN_HOTSPOT, GuideStep.CAR_ON, GuideStep.CHECK)
    // The code also holds the network, and scanning it joins at once, so the car has to be on by then
    ConnectWay.COMMA_NETWORK -> listOf(
        GuideStep.STREAM, GuideStep.NETWORK_ON, GuideStep.CAR_ON, GuideStep.FREE_WIFI, GuideStep.PAIR_NETWORK, GuideStep.JOIN_NETWORK, GuideStep.CHECK,
    )
    ConnectWay.PHONE_LINK ->
        if (car == AndroidAuto.CABLE) {
            listOf(GuideStep.STREAM, GuideStep.PAIR, GuideStep.CAR_ON, GuideStep.PHONE_LINK, GuideStep.CHECK)
        } else {
            listOf(
                GuideStep.STREAM, GuideStep.PAIR, GuideStep.CAR_ON, GuideStep.PHONE_LINK_WIRELESS, GuideStep.WIRELESS_TEST, GuideStep.CHECK,
            )
        }
    ConnectWay.USB_CABLE ->
        listOf(GuideStep.STREAM, GuideStep.PAIR, GuideStep.CABLE_ON, GuideStep.PLUG_IN, GuideStep.TETHER, GuideStep.CAR_ON, GuideStep.CHECK)
    ConnectWay.BLUETOOTH ->
        listOf(GuideStep.STREAM, GuideStep.PAIR, GuideStep.BT_ON, GuideStep.CAR_ON, GuideStep.BT_ALLOW, GuideStep.CHECK)
}

internal enum class GuidePage { CAR, PICTURE, HOTSPOT, WAYS, STEPS }

/** Where the user is in the guide. Saved after every change, so it survives a rotation and a restart of the app. */
internal data class GuideState(
    val page: GuidePage = GuidePage.CAR,
    val car: AndroidAuto? = null,
    val video: Boolean? = null,
    val hotspot: Boolean? = null,
    val way: ConnectWay? = null,
    val step: Int = 0,
) {
    val recommendation: Recommendation?
        get() = if (car != null && hotspot != null) recommend(car, hotspot) else null

    /** Worth a look next to the best way. Never the best itself, because only some versions on the comma have it. */
    val bluetoothFits: Boolean
        get() = recommendation != null && video == false && hotspot == false && ConnectWay.BLUETOOTH.obstacle(car) == null

    fun save(): String = listOf(page.name, car?.name, video, hotspot, way?.name, step).joinToString(",") { it?.toString().orEmpty() }

    companion object {
        /** Anything unreadable starts afresh. */
        fun load(saved: String): GuideState {
            val parts = saved.split(',')
            if (parts.size != 6) return GuideState()
            val car = AndroidAuto.entries.find { it.name == parts[1] }
            val way = ConnectWay.entries.find { it.name == parts[4] }
            val page = GuidePage.entries.find { it.name == parts[0] } ?: GuidePage.CAR
            return GuideState(
                page = if (page == GuidePage.STEPS && way == null) GuidePage.WAYS else page,
                car = car,
                video = parts[2].toBooleanStrictOrNull(),
                hotspot = parts[3].toBooleanStrictOrNull(),
                way = way,
                step = (parts[5].toIntOrNull() ?: 0).coerceIn(0, way?.steps(car)?.lastIndex ?: 0),
            )
        }
    }
}

internal data class GuideCheck(@StringRes val text: Int, val works: Boolean = false)

/**
 * What the last step says. Only data that arrives [over] the chosen way proves that it works. [over] is null when
 * the app can't tell. A direct link ends by itself after its setup, so there the result of that setup counts too.
 */
internal fun checkConnection(
    way: ConnectWay,
    car: AndroidAuto?,
    mode: ConnectivityMode,
    snap: OpenpilotUiSnapshot,
    statsOnly: Boolean,
    problem: ConnectProblem?,
    link: LinkStatus,
    over: ConnectWay?,
    wirelessTestPassed: Boolean,
    sdk: Int = Build.VERSION.SDK_INT,
): GuideCheck {
    if (snap.phase == ConnectionPhase.DEMO_SIMULATION) return GuideCheck(R.string.check_demo)
    if (mode != way.mode) return GuideCheck(R.string.check_other_way)
    way.obstacle(car, sdk)?.let { return GuideCheck(it) } // working right now says nothing about the drive
    val direct = way.mode.isDirectLink
    val arrives = snap.phase == ConnectionPhase.CONNECTED && !snap.telemetryStale
    val proven = arrives && over == way
    val worked = link.setupResult == R.string.link_setup_worked
    return when {
        direct && !proven && !worked && link.setupResult != null -> GuideCheck(link.setupResult)
        // Without it the app never starts this link next to wireless Android Auto
        way == ConnectWay.PHONE_LINK && car != AndroidAuto.CABLE && !wirelessTestPassed ->
            GuideCheck(if (car == null) R.string.check_wireless_test_or_cable else R.string.check_wireless_test)
        // Not asked about the car: this way never starts next to wireless Android Auto
        way == ConnectWay.COMMA_NETWORK && car == null && !proven && worked -> GuideCheck(R.string.check_link_ready_cable, works = true)
        direct && !proven -> if (worked) GuideCheck(R.string.check_link_ready, works = true) else GuideCheck(R.string.check_link_not_yet)
        proven && way == ConnectWay.BLUETOOTH -> GuideCheck(R.string.check_works_bt, works = true)
        arrives && !proven && way != ConnectWay.BLUETOOTH -> GuideCheck(if (way == ConnectWay.USB_CABLE) R.string.check_not_over_cable else R.string.check_not_over_wifi)
        proven && statsOnly -> GuideCheck(R.string.check_works_stats, works = true)
        proven && snap.videoFps > 0 -> GuideCheck(R.string.check_works, works = true)
        proven -> GuideCheck(R.string.check_no_picture)
        problem == ConnectProblem.ACCESS_KEY -> GuideCheck(R.string.check_key)
        problem == ConnectProblem.NO_ANSWER -> GuideCheck(R.string.check_no_answer)
        problem == ConnectProblem.HOT -> GuideCheck(R.string.drive_hot_help)
        problem == ConnectProblem.BLUETOOTH_OFF -> GuideCheck(R.string.bt_off)
        problem == ConnectProblem.BLUETOOTH_PERMISSION -> GuideCheck(R.string.bt_permission)
        problem == ConnectProblem.NOT_FOUND || problem == ConnectProblem.NO_NETWORK -> GuideCheck(
            when (way) {
                ConnectWay.USB_CABLE -> R.string.check_not_found_usb
                ConnectWay.BLUETOOTH -> R.string.check_not_found_bt
                else -> R.string.check_not_found_wifi
            },
        )
        else -> GuideCheck(R.string.check_looking)
    }
}
