package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.service.CommaForegroundService
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/**
 * Asks once for the Android 13+ notification permission, when the first recording or Browser view
 * starts, or after a drive whose hotspot reminder was missed. All work without it.
 * Create this as a field: registering must happen before onStart.
 */
internal class NotificationPrompt(private val activity: AppCompatActivity) {

    var isShowing = false
        private set

    private val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        isShowing = false
        if (granted) {
            // The notification posted before the answer was dropped, so post it again.
            val orchestrator = CommaAutoApp.orchestrator(activity)
            CommaForegroundService.sync(
                activity,
                orchestrator.isRecording(),
                orchestrator.uiState.snapshot().browserViewUrl,
            )
        }
    }

    fun askOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val settings = CommaAutoApp.orchestrator(activity).settingsRepo
        val granted = ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (granted || settings.wasNotificationPermissionAsked()) return
        settings.setNotificationPermissionAsked()
        isShowing = true
        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}
