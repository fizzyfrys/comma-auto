package ai.comma.auto.service

import ai.comma.auto.R
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.ui.MainActivity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

/**
 * After a drive in which the comma was reached over this phone's hotspot, says that the hotspot is still on. Only the
 * user can turn it off. One per car session. It stays silent when it is not sure.
 */
internal class HotspotReminder(
    private val context: Context,
    private val orchestrator: CommaConnectionOrchestrator,
    private val isOnHotspot: (String) -> Boolean = orchestrator::isOnHotspot,
) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    /** Where the comma was in this session. The connection can be gone by the time the session ends. */
    @Volatile
    private var host: String? = null

    private val listener: () -> Unit = {
        val snap = orchestrator.uiState.snapshot()
        if (snap.phase == ConnectionPhase.CONNECTED) host = snap.activeHost
    }

    fun onSessionStarted() {
        manager.cancel(NOTIF_ID)
        orchestrator.uiState.addListener(listener)
        listener() // the phone screen may have connected before
    }

    fun onSessionEnded() {
        orchestrator.uiState.removeListener(listener)
        val settings = orchestrator.currentSettings()
        if (settings.demoMode || settings.overBluetooth || settings.connectivityMode.isDirectLink) return
        if (host?.let(isOnHotspot) != true) return
        if (manager.areNotificationsEnabled()) post() else orchestrator.settingsRepo.hotspotReminderMissed = true
    }

    private fun post() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.hotspot_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.hotspot_channel_desc)
                setShowBadge(false)
            },
        )
        val open = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_HOTSPOT)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val text = context.getString(R.string.hotspot_reminder_text)
        manager.notify(
            NOTIF_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_nav_connect)
                .setContentTitle(context.getString(R.string.hotspot_reminder_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .setTimeoutAfter(TIMEOUT_MS)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL_ID = "comma_auto_hotspot"
        const val NOTIF_ID = 4103
        const val TIMEOUT_MS = 30 * 60_000L
    }
}
