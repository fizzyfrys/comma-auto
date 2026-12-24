package ai.comma.auto.ui

import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View

class LiveHudPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val renderer = OpenpilotCanvasRenderer()
    private var orchestrator: CommaConnectionOrchestrator? = null
    private var onSnapshotUpdated: (() -> Unit)? = null

    var isPipMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var previewCompactCoolwalk: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Shows the whole HUD of a car screen in miniature, instead of a HUD sized for reading on the phone. */
    var previewMiniature: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var previewNightOverride: Boolean? = null
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val pendingCallback = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastCallbackMs: Long = 0L

    private val dispatchCallbackRunnable = Runnable {
        pendingCallback.set(false)
        lastCallbackMs = android.os.SystemClock.uptimeMillis()
        onSnapshotUpdated?.invoke()
    }

    private fun scheduleSnapshotCallback() {
        if (onSnapshotUpdated == null) return
        if (!pendingCallback.compareAndSet(false, true)) return
        val now = android.os.SystemClock.uptimeMillis()
        val elapsed = now - lastCallbackMs
        val delayMs = if (elapsed >= CALLBACK_INTERVAL_MS) 0L else CALLBACK_INTERVAL_MS - elapsed
        postDelayed(dispatchCallbackRunnable, delayMs)
    }

    private val frameListener: () -> Unit = {
        if (visibility == View.VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    private val stateListener: () -> Unit = {
        if (visibility == View.VISIBLE) postInvalidateOnAnimation()
        scheduleSnapshotCallback() // also while Details covers this view: the labels around it still change
    }

    fun bind(
        orchestrator: CommaConnectionOrchestrator,
        onUpdated: () -> Unit,
    ) {
        this.orchestrator?.uiState?.removeListener(stateListener)
        this.orchestrator?.uiState?.removeFrameListener(frameListener)
        removeCallbacks(dispatchCallbackRunnable)
        pendingCallback.set(false)
        this.orchestrator = orchestrator
        this.onSnapshotUpdated = onUpdated
        orchestrator.uiState.addListener(stateListener)
        orchestrator.uiState.addFrameListener(frameListener)
        invalidate()
    }

    fun unbind() {
        removeCallbacks(dispatchCallbackRunnable)
        pendingCallback.set(false)
        orchestrator?.uiState?.removeListener(stateListener)
        orchestrator?.uiState?.removeFrameListener(frameListener)
        orchestrator = null
        onSnapshotUpdated = null
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(dispatchCallbackRunnable)
        pendingCallback.set(false)
        super.onDetachedFromWindow()
    }

    companion object {
        private const val CALLBACK_INTERVAL_MS = 250L
    }

    private val visibleRect = Rect()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val orch = orchestrator ?: return
        val systemNightMode =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val effectiveNight = previewNightOverride ?: systemNightMode
        val hasPadding = paddingLeft or paddingTop or paddingRight or paddingBottom != 0
        val visibleArea = when {
            previewCompactCoolwalk -> {
                visibleRect.set(0, 0, (width * 0.62f).toInt(), height)
                visibleRect
            }
            hasPadding && !isPipMode -> {
                visibleRect.set(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom)
                visibleRect
            }
            else -> null
        }
        renderer.render(
            canvas = canvas,
            width = width,
            height = height,
            visibleArea = visibleArea,
            snapshot = orch.uiState.snapshot(),
            videoBitmap = orch.currentVideoBitmap(),
            showTelemetryBadges = orch.currentSettings().showTelemetryBadges,
            systemNightMode = effectiveNight,
            isPipMode = isPipMode,
            density = if (previewMiniature) null else resources.displayMetrics.density,
        )
    }
}
