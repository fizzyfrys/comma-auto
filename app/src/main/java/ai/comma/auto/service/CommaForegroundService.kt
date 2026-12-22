package ai.comma.auto.service

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Keeps Live Copy MP4 recording and Browser View LAN streaming alive when the phone screen
 * turns off or moves behind another app, obeying Android 14/15 `dataSync` FGS requirements.
 */
class CommaForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        inForeground = false
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val orchestrator = CommaAutoApp.orchestrator(this)
        when (intent?.action) {
            ACTION_STOP_RECORDING -> {
                orchestrator.stopRecordingAsync()
            }
            ACTION_STOP_BROWSER -> {
                orchestrator.stopBrowserView()
            }
        }

        val snap = orchestrator.uiState.snapshot()
        val recording = orchestrator.isRecording()
        val browserUrl = snap.browserViewUrl

        ensureChannel()
        val notification = buildNotification(recording, browserUrl)
        try {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            inForeground = true
        } catch (_: IllegalStateException) {
            // Android 12+ refuses background starts, and Android 15+ once the daily dataSync
            // allowance is used up. Recording continues while the app is visible.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!recording && browserUrl.isNullOrBlank()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val orchestrator = CommaAutoApp.orchestrator(this)
        if (orchestrator.isRecording()) {
            orchestrator.stopRecordingAsync()
        }
        if (orchestrator.isBrowserViewRunning()) {
            orchestrator.stopBrowserView()
        }
        stopSelf()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.fgs_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(recording: Boolean, browserUrl: String?): Notification {
        val openAppIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent(this, Class.forName("ai.comma.auto.ui.MainActivity"))
        val contentPending = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = when {
            recording && !browserUrl.isNullOrBlank() -> getString(R.string.fgs_title_rec_and_browser)
            recording -> getString(R.string.fgs_title_rec)
            else -> getString(R.string.fgs_title_browser)
        }
        val text = when {
            recording && !browserUrl.isNullOrBlank() -> getString(R.string.fgs_text_both, browserUrl?.substringBefore("/?"))
            recording -> getString(R.string.fgs_text_rec)
            else -> browserUrl.orEmpty().substringBefore("/?") // the key stays off the lock screen
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(contentPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (recording) {
            val stopRecPending = PendingIntent.getService(
                this,
                1,
                Intent(this, CommaForegroundService::class.java).setAction(ACTION_STOP_RECORDING),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, getString(R.string.fgs_action_stop_rec), stopRecPending)
        }
        if (!browserUrl.isNullOrBlank()) {
            val stopBrowserPending = PendingIntent.getService(
                this,
                2,
                Intent(this, CommaForegroundService::class.java).setAction(ACTION_STOP_BROWSER),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, getString(R.string.fgs_action_stop_browser), stopBrowserPending)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "comma_auto_active"
        private const val NOTIF_ID = 4102

        @Volatile
        private var inForeground = false

        const val ACTION_STOP_RECORDING = "ai.comma.auto.action.STOP_RECORDING"
        const val ACTION_STOP_BROWSER = "ai.comma.auto.action.STOP_BROWSER"

        fun sync(context: Context, recording: Boolean, browserUrl: String?) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, CommaForegroundService::class.java)
            if (inForeground) {
                // Already promoted, so a plain start is enough; it refreshes or stops the service itself.
                runCatching { appCtx.startService(intent) }
                return
            }
            // Never stop a service whose startForeground() is still pending: Android kills the app for
            // that. onStartCommand() stops it when it finds nothing left to do.
            if (!recording && browserUrl.isNullOrBlank()) return
            runCatching {
                appCtx.startForegroundService(intent)
            }
        }
    }
}
