package ai.comma.auto

import ai.comma.auto.device.DeviceTools
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting

class CommaAutoApp : Application() {
    val orchestrator: CommaConnectionOrchestrator by lazy {
        CommaConnectionOrchestrator(this)
    }

    private var tools: DeviceTools? = null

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
            app.tools ?: DeviceTools.create(app) { app.orchestrator.currentSettings().accessKey }.also { app.tools = it }
        }

        @VisibleForTesting
        fun setDeviceTools(context: Context, tools: DeviceTools) = synchronized(this) {
            (context.applicationContext as CommaAutoApp).tools = tools
        }
    }
}
