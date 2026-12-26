package ai.comma.auto.car

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.service.HotspotReminder
import android.content.Intent
import androidx.car.app.AppManager
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

class CommaCarSession : Session() {
    private var surfaceRenderer: CarSurfaceRenderer? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val orchestrator = CommaAutoApp.orchestrator(carContext)
        val renderer = CarSurfaceRenderer(carContext, orchestrator)
        surfaceRenderer = renderer

        val hotspotReminder = HotspotReminder(carContext.applicationContext, orchestrator)
        lifecycle.addObserver(renderer)
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onCreate(owner: LifecycleOwner) {
                    hotspotReminder.onSessionStarted()
                    orchestrator.acquireClient()
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(renderer)
                }

                override fun onDestroy(owner: LifecycleOwner) {
                    runCatching {
                        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                    }
                    hotspotReminder.onSessionEnded()
                    orchestrator.releaseClient()
                }
            },
        )

        return CommaCarScreen(carContext, orchestrator)
    }
}
