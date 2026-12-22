package ai.comma.auto.ui

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import kotlin.math.max

/**
 * Pads [root] clear of the status bar, navigation bar, camera cutout and keyboard. Android 15 always
 * draws apps behind the bars, so every version is treated that way. [bottomBar] stretches behind the
 * navigation bar and makes room for the keyboard.
 */
internal fun Activity.padForSystemBars(root: View, bottomBar: View? = null) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val left = root.paddingLeft
    val top = root.paddingTop
    val right = root.paddingRight
    val bottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val typing = keyboard > bars.bottom
        val belowContent = if (bottomBar != null && !typing) 0 else max(keyboard, bars.bottom)
        view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + belowContent)
        bottomBar?.isVisible = !typing
        bottomBar?.updatePadding(bottom = bars.bottom)
        WindowInsetsCompat.CONSUMED
    }
}
