package ai.comma.auto

import ai.comma.auto.service.CommaConnectionOrchestrator
import android.app.Application
import android.content.Context

class CommaAutoApp : Application() {
    val orchestrator: CommaConnectionOrchestrator by lazy {
        CommaConnectionOrchestrator(this)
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
    }
}
