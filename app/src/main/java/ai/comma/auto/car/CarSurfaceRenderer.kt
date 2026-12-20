package ai.comma.auto.car

import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.Surface
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
    private val loopLock = Any()
    private val crashGuard: CoroutineExceptionHandler = CoroutineExceptionHandler { _, t ->
        Log.e(TAG, "Render loop stopped unexpectedly; restarting in 500ms", t)
        synchronized(loopLock) {
            renderJob = null
        }
        if (scope.isActive) {
            scope.launch {
                delay(500L)
                startRenderLoopIfReady()
            }
        }
    }
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + crashGuard)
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
        orchestrator.uiState.addFrameListener(stateListener)
        startRenderLoopIfReady()
    }

    override fun onStop(owner: LifecycleOwner) {
        orchestrator.uiState.removeListener(stateListener)
        orchestrator.uiState.removeFrameListener(stateListener)
        stopRenderLoop()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        orchestrator.uiState.removeListener(stateListener)
        orchestrator.uiState.removeFrameListener(stateListener)
        stopRenderLoop()
        dirtySignals.close()
        scope.cancel()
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

    @Volatile
    private var lastGestureMs: Long = 0L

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

    override fun onFling(velocityX: Float, velocityY: Float) {
        val now = System.currentTimeMillis()
        if (now - lastGestureMs < 500L) return
        val absX = kotlin.math.abs(velocityX)
        val absY = kotlin.math.abs(velocityY)
        when {
            absX > 400f && absX > absY * 1.4f -> {
                lastGestureMs = now
                val next = orchestrator.cycleHudLayout()
                CarToast.makeText(carContext, "HUD layout: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                dirtySignals.trySend(Unit)
            }
            velocityY < -450f && absY > absX * 1.4f -> {
                lastGestureMs = now
                orchestrator.bookmarkMoment()
                CarToast.makeText(carContext, "\u2605 Moment bookmarked", CarToast.LENGTH_SHORT).show()
                dirtySignals.trySend(Unit)
            }
            velocityY > 450f && absY > absX * 1.4f -> {
                lastGestureMs = now
                val next = orchestrator.cycleCameraMode()
                CarToast.makeText(carContext, "Camera: ${next.displayName}", CarToast.LENGTH_SHORT).show()
                dirtySignals.trySend(Unit)
            }
        }
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        val now = System.currentTimeMillis()
        if (kotlin.math.abs(scaleFactor - 1f) > 0.15f && now - lastGestureMs >= 700L) {
            lastGestureMs = now
            val next = orchestrator.cycleVideoScaleMode()
            CarToast.makeText(carContext, "Video framing: ${next.displayName}", CarToast.LENGTH_SHORT).show()
            dirtySignals.trySend(Unit)
        }
    }

    private fun startRenderLoopIfReady() = synchronized(loopLock) {
        if (!scope.isActive) return@synchronized
        val hasSurface = synchronized(surfaceLock) { surface != null && surfaceWidth > 0 && surfaceHeight > 0 }
        if (!hasSurface || renderJob?.isActive == true) return@synchronized

        renderJob = scope.launch {
            while (isActive) {
                val frameStartNs = System.nanoTime()
                drawCurrentFrame()
                // Wait up to 250ms for next state/video signal, paced to max ~30 FPS
                withTimeoutOrNull(250L) {
                    dirtySignals.receive()
                }
                val elapsedMs = (System.nanoTime() - frameStartNs) / 1_000_000L
                val remainingMs = TARGET_FRAME_MS - elapsedMs
                if (remainingMs > 0L) {
                    delay(remainingMs)
                }
            }
        }
    }

    private fun stopRenderLoop() = synchronized(loopLock) {
        renderJob?.cancel()
        renderJob = null
    }

    private fun drawCurrentFrame() {
        synchronized(surfaceLock) {
            val targetSurface = surface ?: return
            if (!targetSurface.isValid || surfaceWidth <= 0 || surfaceHeight <= 0) return

            val snapshot = orchestrator.uiState.snapshot()
            val bitmap = orchestrator.currentVideoBitmap()?.takeUnless { it.isRecycled }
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
            } catch (t: Throwable) {
                // Never let one bad frame (e.g. a bitmap swapped mid-draw) take down the
                // Android Auto session. Paint a plain frame instead and try again next tick.
                Log.w(TAG, "Head unit frame render failed; skipping frame", t)
                runCatching { canvas.drawColor(Color.BLACK) }
            } finally {
                try {
                    targetSurface.unlockCanvasAndPost(canvas)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private companion object {
        const val TAG = "CarSurfaceRenderer"
        const val TARGET_FRAME_MS = 33L
    }
}

