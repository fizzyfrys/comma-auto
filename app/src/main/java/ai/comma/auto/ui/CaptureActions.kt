package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.model.CameraMode
import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Actions shared by several screens. */

internal fun Context.toast(@StringRes message: Int, vararg args: Any) {
    Toast.makeText(this, getString(message, *args), Toast.LENGTH_SHORT).show()
}

internal fun Context.countText(@PluralsRes name: Int, count: Int): String =
    resources.getQuantityString(name, count, count)

/** Shows a place in any maps app. The place leaves this app only when the user opens it. */
internal fun Context.mapIntent(latitude: Double, longitude: Double, @StringRes label: Int): Intent {
    val spot = String.format(Locale.US, "%.6f,%.6f", latitude, longitude)
    return Intent(Intent.ACTION_VIEW, Uri.parse("geo:$spot?q=$spot(${Uri.encode(getString(label))})"))
}

internal fun Context.openMap(latitude: Double, longitude: Double, @StringRes label: Int) {
    runCatching { startActivity(mapIntent(latitude, longitude, label)) }.onFailure { toast(R.string.msg_no_maps_app) }
}

internal fun parkedTime(timestampMs: Long): String = SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(timestampMs))

internal fun Context.toggleRecording(orchestrator: CommaConnectionOrchestrator, notifications: NotificationPrompt) {
    val wasRecording = orchestrator.isRecording()
    val started = orchestrator.toggleRecording()
    toast(
        when {
            wasRecording -> R.string.msg_recording_stopped
            started -> R.string.msg_recording_started
            else -> R.string.msg_recording_failed
        },
    )
    if (started) notifications.askOnce()
}

internal fun Context.toggleBrowserView(orchestrator: CommaConnectionOrchestrator, notifications: NotificationPrompt) {
    val url = orchestrator.toggleBrowserView()
    val message = if (url != null) getString(R.string.msg_browser_on_fmt, url) else getString(R.string.msg_browser_off)
    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    if (url != null) notifications.askOnce()
}

internal fun Context.mark(orchestrator: CommaConnectionOrchestrator) =
    toast(if (orchestrator.bookmarkMoment()) R.string.msg_marked_clip else R.string.msg_marked)

/** Returns the dialog offering to turn the buffer on, or null when there was a buffer to save from. */
internal fun Context.saveLastSeconds(
    orchestrator: CommaConnectionOrchestrator,
    reason: String,
    onChanged: () -> Unit,
): AlertDialog? {
    if (orchestrator.currentSettings().dashcamLoopBuffer) {
        orchestrator.saveDashcamLoopClipAsync(reason) { clip ->
            if (clip != null) toast(R.string.msg_loop_saved_fmt, clip.durationSec) else toast(R.string.msg_loop_empty)
            onChanged()
        }
        return null
    }
    return MaterialAlertDialogBuilder(this)
        .setTitle(R.string.loop_off_title)
        .setMessage(R.string.loop_off_message)
        .setNegativeButton(R.string.action_cancel, null)
        .setPositiveButton(R.string.loop_off_confirm) { _, _ ->
            orchestrator.updateSettings { it.copy(dashcamLoopBuffer = true) }
            toast(R.string.msg_loop_on)
            onChanged()
        }
        .show()
}

/** The driver camera is listed only while the comma's owner allows it there. */
internal fun Context.showCameraChoices(orchestrator: CommaConnectionOrchestrator, onChanged: () -> Unit): AlertDialog {
    val driverAllowed = orchestrator.uiState.snapshot().driverCameraAllowed
    return showChoices(
        R.string.label_camera,
        CameraMode.entries.filter { it != CameraMode.DRIVER || driverAllowed },
        orchestrator.currentSettings().cameraMode,
        { getString(it.labelRes) },
    ) {
        orchestrator.setCameraMode(it)
        onChanged()
    }
}

internal fun Context.showStorageLimitChoices(orchestrator: CommaConnectionOrchestrator, onChanged: () -> Unit): AlertDialog {
    val current = orchestrator.currentSettings().recordingStorageLimitGb
    return showChoices(
        R.string.label_storage_limit,
        STORAGE_LIMITS_GB.including(current),
        current,
        { getString(R.string.storage_limit_fmt, it) },
    ) { picked ->
        orchestrator.updateSettings { it.copy(recordingStorageLimitGb = picked) }
        onChanged()
    }
}

internal fun Context.shareText(text: String, @StringRes subject: Int) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, getString(subject))
        putExtra(Intent.EXTRA_TEXT, text)
    }
    startActivity(Intent.createChooser(intent, getString(subject)))
}

/** Opens [clip] in the phone's own video player. */
internal fun Context.playVideo(clip: RecordedClip) {
    runCatching {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(clip.filePath))
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }.onFailure {
        toast(R.string.msg_no_video_app)
    }
}

private val STORAGE_LIMITS_GB = listOf(2, 4, 8, 16)
