package ai.comma.auto.ui

import ai.comma.auto.R
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.annotation.StringRes

/** Android has no public name for this screen, so some phones only get the one above it. */
internal fun Context.openHotspotSettings() =
    openFirst(R.string.guide_no_settings, Intent("android.settings.TETHER_SETTINGS"), Intent(Settings.ACTION_WIRELESS_SETTINGS))

/** Opens the first of [screens] that this phone has, or says [none]. */
internal fun Context.openFirst(@StringRes none: Int, vararg screens: Intent) {
    for (screen in screens) {
        try {
            startActivity(screen)
            return
        } catch (_: ActivityNotFoundException) {
            continue
        } catch (_: SecurityException) {
            continue
        }
    }
    toast(none)
}
