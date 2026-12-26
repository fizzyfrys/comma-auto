package ai.comma.auto.widget

import ai.comma.auto.CommaAutoApp
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Build
import android.os.Bundle

/** Home screen widget with the comma's status, the last drive and the parked spot. [HomeWidget] fills it. */
class CommaWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = redraw(context)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) redraw(context) // newer versions pick the layout themselves
    }

    override fun onDisabled(context: Context) = widget(context).setPlaced(false)

    private fun redraw(context: Context) {
        val pending: PendingResult? = goAsync()
        widget(context).redraw { pending?.finish() }
    }

    private fun widget(context: Context) = (context.applicationContext as CommaAutoApp).widget
}
