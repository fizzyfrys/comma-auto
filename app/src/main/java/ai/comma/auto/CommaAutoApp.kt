package ai.comma.auto

import ai.comma.auto.device.DeviceTools
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.widget.HomeWidget
import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.annotation.VisibleForTesting

class CommaAutoApp : Application() {
    val orchestrator: CommaConnectionOrchestrator by lazy {
        CommaConnectionOrchestrator(this).also(widget::follow)
    }

    internal val widget by lazy { HomeWidget(this) }

    private var tools: DeviceTools? = null

    override fun onCreate() {
        super.onCreate()
        widget.start()
        registerActivityLifecycleCallbacks(StopListeningWhenHidden { orchestrator.setListening(false) })
    }

    /**
     * The microphone switch is only on the phone screen, so sound must not go on once that is gone, even
     * if Android Auto or a recording keeps the connection open. Rotation and moving between screens don't count.
     */
    internal class StopListeningWhenHidden(private val onHidden: () -> Unit) : ActivityLifecycleCallbacks {
        private var visible = 0

        override fun onActivityStarted(activity: Activity) {
            visible++
        }

        override fun onActivityStopped(activity: Activity) {
            visible = (visible - 1).coerceAtLeast(0)
            if (visible == 0 && !activity.isChangingConfigurations) onHidden()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    companion object {
        @Volatile
        private var fallbackOrchestrator: CommaConnectionOrchestrator? = null

        fun orchestrator(context: Context): CommaConnectionOrchestrator {
            val app = context.applicationContext
            if (app is CommaAutoApp) {
                return app.orchestrator
            }
            return fallbackOrchestrator ?: synchronized(this) {
                fallbackOrchestrator ?: CommaConnectionOrchestrator(app).also {
                    fallbackOrchestrator = it
                }
            }
        }

        /** Phone screens only. The car screens never manage the comma. */
        fun deviceTools(context: Context): DeviceTools = synchronized(this) {
            val app = context.applicationContext as CommaAutoApp
            app.tools ?: DeviceTools.create(app, app.orchestrator.sockets) { app.orchestrator.currentSettings().accessKey }.also { app.tools = it }
        }

        @VisibleForTesting
        fun setDeviceTools(context: Context, tools: DeviceTools) = synchronized(this) {
            (context.applicationContext as CommaAutoApp).tools = tools
        }
    }
}
