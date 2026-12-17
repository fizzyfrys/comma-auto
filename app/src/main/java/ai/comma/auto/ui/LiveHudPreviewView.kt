package ai.comma.auto.ui

import ai.comma.auto.render.OpenpilotCanvasRenderer
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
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

    private val stateListener: () -> Unit = {
        postInvalidateOnAnimation()
        post { onSnapshotUpdated?.invoke() }
    }

    fun bind(
        orchestrator: CommaConnectionOrchestrator,
        onUpdated: () -> Unit,
    ) {
        this.orchestrator?.uiState?.removeListener(stateListener)
        this.orchestrator = orchestrator
        this.onSnapshotUpdated = onUpdated
        orchestrator.uiState.addListener(stateListener)
        invalidate()
    }

    fun unbind() {
        orchestrator?.uiState?.removeListener(stateListener)
        orchestrator = null
        onSnapshotUpdated = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val orch = orchestrator ?: return
        val systemNightMode =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        renderer.render(
            canvas = canvas,
            width = width,
            height = height,
            visibleArea = null,
            snapshot = orch.uiState.snapshot(),
            videoBitmap = orch.currentVideoBitmap(),
            showTelemetryBadges = orch.currentSettings().showTelemetryBadges,
            systemNightMode = systemNightMode,
            isPipMode = isPipMode,
        )
    }
}
