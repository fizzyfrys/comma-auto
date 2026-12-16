package ai.comma.auto.car

import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.graphics.Rect
import android.view.Surface
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Renders the live openpilot camera + 2D/3D HUD directly onto the Android Auto
 * head unit SurfaceContainer surface while respecting Android Auto visibleArea insets.
 */
class CarSurfaceRenderer(
    private val carContext: CarContext,
    private val orchestrator: CommaConnectionOrchestrator,
) : SurfaceCallback, DefaultLifecycleObserver {

    private val renderer = OpenpilotCanvasRenderer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val surfaceLock = Any()
    private val dirtySignals = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var surface: Surface? = null
    @Volatile
    private var surfaceWidth: Int = 0
    @Volatile
    private var surfaceHeight: Int = 0
    @Volatile
    private var visibleArea: Rect? = null
    @Volatile
    private var stableArea: Rect? = null

    private var renderJob: Job? = null

    private val stateListener: () -> Unit = {
        dirtySignals.trySend(Unit)
    }

    override fun onStart(owner: LifecycleOwner) {
        orchestrator.uiState.addListener(stateListener)
        startRenderLoopIfReady()
    }

    override fun onStop(owner: LifecycleOwner) {
        orchestrator.uiState.removeListener(stateListener)
        stopRenderLoop()
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        synchronized(surfaceLock) {
            surface = surfaceContainer.surface
            surfaceWidth = surfaceContainer.width
            surfaceHeight = surfaceContainer.height
        }
        startRenderLoopIfReady()
        dirtySignals.trySend(Unit)
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        dirtySignals.trySend(Unit)
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        this.stableArea = Rect(stableArea)
        dirtySignals.trySend(Unit)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        synchronized(surfaceLock) {
            surface = null
            surfaceWidth = 0
            surfaceHeight = 0
        }
        stopRenderLoop()
    }

    override fun onClick(x: Float, y: Float) {
        val snap = orchestrator.uiState.snapshot()
        if (!snap.isConnected && !orchestrator.currentSettings().demoMode) {
            orchestrator.reconnectNow()
            CarToast.makeText(carContext, "Reconnecting to comma…", CarToast.LENGTH_SHORT).show()
        } else {
            val next = orchestrator.updateSettings { it.copy(showTelemetryBadges = !it.showTelemetryBadges) }
            val msg = if (next.showTelemetryBadges) "Telemetry pills shown" else "Telemetry pills hidden"
            CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
            dirtySignals.trySend(Unit)
        }
    }

    private fun startRenderLoopIfReady() {
        val hasSurface = synchronized(surfaceLock) { surface != null && surfaceWidth > 0 && surfaceHeight > 0 }
        if (!hasSurface || renderJob?.isActive == true) return

        renderJob = scope.launch {
            while (isActive) {
                drawCurrentFrame()
                // Wait up to 250ms for next state/video signal, paced to max ~30 FPS
                withTimeoutOrNull(250L) {
                    dirtySignals.receive()
                }
                delay(16L)
            }
        }
    }

    private fun stopRenderLoop() {
        renderJob?.cancel()
        renderJob = null
    }

    private fun drawCurrentFrame() {
        synchronized(surfaceLock) {
            val targetSurface = surface ?: return
            if (!targetSurface.isValid || surfaceWidth <= 0 || surfaceHeight <= 0) return

            val snapshot = orchestrator.uiState.snapshot()
            val bitmap = orchestrator.currentVideoBitmap()
            val showBadges = orchestrator.currentSettings().showTelemetryBadges

            val canvas = try {
                targetSurface.lockHardwareCanvas()
            } catch (_: Throwable) {
                try {
                    targetSurface.lockCanvas(null)
                } catch (_: Throwable) {
                    null
                }
            } ?: return

            try {
                renderer.render(
                    canvas = canvas,
                    width = surfaceWidth,
                    height = surfaceHeight,
                    visibleArea = visibleArea,
                    snapshot = snapshot,
                    videoBitmap = bitmap,
                    showTelemetryBadges = showBadges,
                    stableArea = stableArea,
                    systemNightMode = carContext.isDarkMode,
                )
            } finally {
                try {
                    targetSurface.unlockCanvasAndPost(canvas)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
