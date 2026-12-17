package ai.comma.auto.service

import ai.comma.auto.discovery.CommaDiscoveryManager
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.protocol.CerealJsonAdapter
import ai.comma.auto.recording.ClipStore
import ai.comma.auto.recording.HudVideoRecorder
import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.server.BrowserViewServer
import ai.comma.auto.simulation.DemoTelemetrySimulator
import ai.comma.auto.webrtc.WebRtcListener
import ai.comma.auto.webrtc.WebRtcStreamClient
import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.PeerConnection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Coordinates discovery, WebRTC video + cereal data-channel streaming, DataWatchdog recovery,
 * DriveInsights tracking, Live Copy MP4 recording, Browser View server, spoken nav prompts,
 * speed-based camera switching, and Demo Mode.
 * Shared across both Android Auto CarAppService and the companion phone UI.
 */
class CommaConnectionOrchestrator(
    context: Context,
    val settingsRepo: CommaSettingsRepository = CommaSettingsRepository(context),
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val uiState = OpenpilotUiState()
    val clipStore = ClipStore(appContext)
    val driveInsights = DriveInsightsRepository(appContext)

    private val discoveryManager = CommaDiscoveryManager(appContext)
    private val simulator = DemoTelemetrySimulator(uiState)
    private val watchdog = DataWatchdog()
    private val navSpeechEngine = NavSpeechEngine(appContext)
    private val latestVideoBitmap = AtomicReference<Bitmap?>(null)

    private val lastInsightSampleMs = AtomicLong(0L)
    private val lastParkedSaveMs = AtomicLong(0L)
    private val takeoverPauseUntilMs = AtomicLong(0L)

    @Volatile
    private var activeSettings: CommaSettings = settingsRepo.load()

    private val videoRecorder = HudVideoRecorder(
        clipStore = clipStore,
        snapshotProvider = { uiState.snapshot() },
        videoBitmapProvider = { latestVideoBitmap.get() },
        showBadgesProvider = { activeSettings.showTelemetryBadges },
        onStateChanged = { recording, sec -> uiState.setRecordingState(recording, sec) },
        onLog = { msg -> logStatus(msg) },
    )

    @Volatile
    private var autoStartedRecording: Boolean = false

    private val browserViewServer = BrowserViewServer(
        snapshotProvider = { uiState.snapshot() },
        videoBitmapProvider = { latestVideoBitmap.get() },
        showBadgesProvider = { activeSettings.showTelemetryBadges },
        ipAddressProvider = { discoveryManager.selectBestLanIpv4() },
        onAction = { cmd -> handleBrowserAction(cmd) },
        onLog = { msg -> logStatus(msg) },
    )

    private val adapter = CerealJsonAdapter(
        onDisconnectMessage = { disconnectReason ->
            logStatus("Server disconnect: $disconnectReason")
            if (DataWatchdog.isTakeover(disconnectReason)) {
                takeoverPauseUntilMs.set(System.currentTimeMillis() + TAKEOVER_PAUSE_MS)
                logStatus("Another viewer took over — waiting 15s before reconnecting")
            }
            scheduleReconnect("Disconnected by comma ($disconnectReason)")
        },
        onNavInstructionUpdate = {
            navSpeechEngine.maybeSpeak(uiState.snapshot(), activeSettings.spokenNavGuidance)
        },
    )

    private val clientRefCount = AtomicInteger(0)
    private val sessionEpoch = AtomicInteger(0)
    private var connectionLoopJob: Job? = null
    private var networkCallbackRegistered = false

    private val videoFrameCount = AtomicInteger(0)
    private val telemetryMsgCount = AtomicInteger(0)
    private val fpsWindowStartMs = AtomicLong(System.currentTimeMillis())

    private val webRtcClient = WebRtcStreamClient(
        context = appContext,
        listener = object : WebRtcListener {
            override fun onVideoBitmap(bitmap: Bitmap) {
                latestVideoBitmap.set(bitmap)
                videoFrameCount.incrementAndGet()
                updateFpsWindow()
                uiState.notifyNow()
            }

            override fun onTelemetryMessage(message: String) {
                telemetryMsgCount.incrementAndGet()
                if (watchdog.onData()) {
                    uiState.setTelemetryStale(false)
                    logStatus("Telemetry stream resumed")
                }
                val updated = adapter.apply(uiState, message)
                updateFpsWindow()
                if (updated) {
                    evaluateAutoCameraSwitch()
                    trackDriveInsightsAndParkedLocation()
                }
            }

            override fun onPeerConnectionState(state: PeerConnection.PeerConnectionState) {
                logStatus("PeerConnection: $state")
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
                        watchdog.connected()
                        uiState.setTelemetryStale(false)
                        uiState.setConnectionState(
                            phase = ConnectionPhase.CONNECTED,
                            connected = true,
                            host = uiState.snapshot().activeHost,
                            port = activeSettings.port,
                        )
                    }
                    PeerConnection.PeerConnectionState.FAILED,
                    PeerConnection.PeerConnectionState.DISCONNECTED,
                    PeerConnection.PeerConnectionState.CLOSED -> {
                        driveInsights.markSessionEnded()
                        navSpeechEngine.reset()
                        if (!activeSettings.demoMode && clientRefCount.get() > 0) {
                            scheduleReconnect("WebRTC $state")
                        }
                    }
                    else -> Unit
                }
            }

            override fun onStatusLog(message: String) {
                logStatus(message)
            }
        },
    )

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshTopologySummary()
            val snap = uiState.snapshot()
            val healthy = snap.isConnected && !snap.telemetryStale && webRtcClient.isDataChannelOpen()
            if (clientRefCount.get() > 0 && !activeSettings.demoMode && !healthy) {
                logStatus("Network available — refreshing connection")
                reconnectNow()
            }
        }

        override fun onLost(network: Network) {
            refreshTopologySummary()
            if (clientRefCount.get() > 0 && !activeSettings.demoMode) {
                // In Wireless AA (STA+AP) or Tailscale VPN, secondary interfaces can change
                // without affecting the active SoftAP/VPN path; let DataWatchdog + WebRTC decide.
                logStatus("Network interface lost — monitoring active stream")
            }
        }
    }

    init {
        applySettingsToState(activeSettings)
        refreshTopologySummary()
    }

    fun currentSettings(): CommaSettings = activeSettings

    fun currentVideoBitmap(): Bitmap? = latestVideoBitmap.get()

    fun isWatchdogStale(): Boolean = watchdog.isStale

    fun watchdogRestarts(): Int = watchdog.restarts

    fun networkTopologySummary(): String = discoveryManager.detectNetworkTopologySummary()

    fun bestLanIpv4(): String? = discoveryManager.selectBestLanIpv4()

    fun isRecording(): Boolean = videoRecorder.isRecording()

    fun isBrowserViewRunning(): Boolean = browserViewServer.isRunning()

    fun updateSettings(transform: (CommaSettings) -> CommaSettings): CommaSettings {
        val updated = settingsRepo.update(transform)
        val prev = activeSettings
        activeSettings = updated
        applySettingsToState(updated)

        if (clientRefCount.get() > 0) {
            if (prev.demoMode != updated.demoMode ||
                prev.manualHost != updated.manualHost ||
                prev.port != updated.port ||
                prev.autoDiscover != updated.autoDiscover
            ) {
                reconnectNow()
            } else if (prev.cameraMode != updated.cameraMode && !updated.demoMode) {
                if (updated.cameraMode == CameraMode.AUTO) {
                    evaluateAutoCameraSwitch()
                } else {
                    switchStreamCamera(uiState.snapshot().streamType)
                    reconnectNow()
                }
            }
        }
        return updated
    }

    fun cycleCameraMode(): CameraMode {
        val next = activeSettings.cameraMode.next()
        updateSettings { it.copy(cameraMode = next) }
        logStatus("Camera mode -> ${next.displayName}")
        return next
    }

    fun cyclePathTheme(): PathColorTheme {
        val next = activeSettings.pathTheme.next()
        updateSettings { it.copy(pathTheme = next) }
        logStatus("Path theme -> ${next.displayName}")
        return next
    }

    fun cycleHudLayout(): HudLayout {
        val next = activeSettings.hudLayout.next()
        updateSettings { it.copy(hudLayout = next) }
        return next
    }

    fun cycleNightMode(): NightMode {
        val next = activeSettings.nightMode.next()
        updateSettings { it.copy(nightMode = next) }
        return next
    }

    fun cycleGeneration(): OpenpilotGeneration {
        val next = activeSettings.generation.next()
        updateSettings { it.copy(generation = next) }
        return next
    }

    fun cycleVideoScaleMode(): VideoScaleMode {
        val next = activeSettings.videoScaleMode.next()
        updateSettings { it.copy(videoScaleMode = next) }
        return next
    }

    fun cycleSpeedLimitStyle(): SpeedLimitStyle {
        val next = activeSettings.speedLimitStyle.next()
        updateSettings { it.copy(speedLimitStyle = next) }
        return next
    }

    fun cycleLeadIndicatorStyle(): LeadIndicatorStyle {
        val next = activeSettings.leadIndicatorStyle.next()
        updateSettings { it.copy(leadIndicatorStyle = next) }
        return next
    }

    fun cycleClockMode(): ClockMode {
        val next = activeSettings.clockMode.next()
        updateSettings { it.copy(clockMode = next) }
        return next
    }

    fun toggleDemoMode(): Boolean {
        val next = !activeSettings.demoMode
        updateSettings { it.copy(demoMode = next) }
        return next
    }

    fun toggleMetricUnits(): Boolean {
        val next = !activeSettings.isMetric
        updateSettings { it.copy(isMetric = next) }
        return next
    }

    fun startRecording(): Boolean {
        val started = videoRecorder.start(scope)
        if (started) {
            CommaForegroundService.sync(appContext, recording = true, browserUrl = browserViewServer.currentUrl())
        }
        return started
    }

    suspend fun stopRecording(): RecordedClip? {
        autoStartedRecording = false
        val limitBytes = activeSettings.recordingStorageLimitGb.toLong() * 1024L * 1024L * 1024L
        val clip = videoRecorder.stop(limitBytes)
        CommaForegroundService.sync(appContext, recording = false, browserUrl = browserViewServer.currentUrl())
        return clip
    }

    fun stopRecordingAsync() {
        autoStartedRecording = false
        scope.launch {
            stopRecording()
        }
    }

    fun toggleRecording(): Boolean {
        return if (videoRecorder.isRecording()) {
            stopRecordingAsync()
            false
        } else {
            startRecording()
        }
    }

    fun toggleBrowserView(): String? {
        val result = if (browserViewServer.isRunning()) {
            browserViewServer.stop()
            uiState.setBrowserViewUrl(null)
            null
        } else {
            val url = browserViewServer.start(scope)
            uiState.setBrowserViewUrl(url)
            url
        }
        CommaForegroundService.sync(appContext, recording = videoRecorder.isRecording(), browserUrl = result)
        return result
    }

    fun stopBrowserView() {
        if (browserViewServer.isRunning()) {
            browserViewServer.stop()
        }
        uiState.setBrowserViewUrl(null)
        CommaForegroundService.sync(appContext, recording = videoRecorder.isRecording(), browserUrl = null)
    }

    private fun refreshTopologySummary() {
        uiState.setTopologySummary(discoveryManager.detectNetworkTopologySummary())
    }

    private fun handleBrowserAction(cmd: String): String? = when (cmd) {
        "camera" -> cycleCameraMode().displayName
        "layout" -> cycleHudLayout().displayName
        "theme" -> cyclePathTheme().displayName
        "record" -> if (toggleRecording()) "recording" else "stopped"
        else -> null
    }

    fun sendDestination(place: SavedPlace): Boolean {
        val sent = webRtcClient.sendNavDestination(
            latitude = place.latitude,
            longitude = place.longitude,
            placeName = place.name,
            placeDetails = place.address,
        )
        if (sent) {
            settingsRepo.addRecentPlace(place)
            logStatus("Sent destination: ${place.name}")
        } else {
            logStatus("Cannot send destination (WebRTC DataChannel not open)")
        }
        return sent
    }

    fun clearDestination(): Boolean {
        val cleared = webRtcClient.clearNavDestination()
        if (cleared) {
            logStatus("Cleared destination on comma")
        }
        return cleared
    }

    fun buildDiagnosticsBundle(): String {
        return DiagnosticsBundleBuilder.buildReport(
            snapshot = uiState.snapshot(),
            settings = activeSettings,
            insights = driveInsights.summary(),
            watchdogStale = watchdog.isStale,
            watchdogRestarts = watchdog.restarts,
        )
    }

    fun acquireClient() {
        val count = clientRefCount.incrementAndGet()
        if (count == 1) {
            refreshTopologySummary()
            registerNetworkCallback()
            startConnectionLoop()
        }
    }

    fun releaseClient() {
        val count = clientRefCount.decrementAndGet().coerceAtLeast(0)
        if (count == 0) {
            unregisterNetworkCallback()
            stopEverything()
        }
    }

    fun reconnectNow() {
        if (clientRefCount.get() <= 0) return
        stopConnectionWorkOnly()
        startConnectionLoop()
    }

    private fun applySettingsToState(settings: CommaSettings) {
        uiState.setPreferences(
            isMetric = settings.isMetric,
            cameraMode = settings.cameraMode,
            pathTheme = settings.pathTheme,
            hudLayout = settings.hudLayout,
            nightMode = settings.nightMode,
            generation = settings.generation,
            videoScaleMode = settings.videoScaleMode,
            speedLimitStyle = settings.speedLimitStyle,
            leadIndicatorStyle = settings.leadIndicatorStyle,
            clockMode = settings.clockMode,
            hudSections = settings.hudSections,
        )
    }

    private fun trackDriveInsightsAndParkedLocation() {
        if (activeSettings.demoMode) return
        val snap = uiState.snapshot()
        if (snap.phase != ConnectionPhase.CONNECTED) return
        val now = System.currentTimeMillis()
        val prev = lastInsightSampleMs.get()
        if (prev == 0L) {
            lastInsightSampleMs.set(now)
        } else {
            val dtSec = (now - prev) / 1000.0
            if (dtSec >= 0.45) {
                lastInsightSampleMs.set(now)
                driveInsights.recordLiveSample(snap.vEgo, snap.isEngaged, dtSec, now)
            }
        }

        if (activeSettings.vehicleLocationEnabled && snap.gpsFix) {
            val minInterval = if (snap.vEgo < 0.8) 3_000L else 10_000L
            val prevSave = lastParkedSaveMs.get()
            if (now - prevSave >= minInterval) {
                lastParkedSaveMs.set(now)
                settingsRepo.saveParkedLocation(
                    ai.comma.auto.service.ParkedLocation(
                        latitude = snap.gpsLat,
                        longitude = snap.gpsLon,
                        timestampMs = now,
                    ),
                )
            }
        }

        if (activeSettings.autoRecordOnDrive &&
            snap.vEgo >= 2.0 &&
            snap.isEngaged &&
            !videoRecorder.isRecording()
        ) {
            if (startRecording()) {
                autoStartedRecording = true
                logStatus("Auto-started Live Copy MP4 recording on engaged drive")
            }
        }
    }

    private fun startConnectionLoop() {
        val settings = activeSettings
        if (settings.demoMode) {
            latestVideoBitmap.set(null)
            webRtcClient.close()
            adapter.reset()
            watchdog.reset()
            uiState.resetTelemetry()
            simulator.start(scope)
            return
        }

        simulator.stop()
        val epoch = sessionEpoch.incrementAndGet()
        connectionLoopJob?.cancel()
        connectionLoopJob = scope.launch {
            var retryAttempt = 0
            while (isActive && epoch == sessionEpoch.get() && clientRefCount.get() > 0 && !activeSettings.demoMode) {
                val pauseRemaining = takeoverPauseUntilMs.get() - System.currentTimeMillis()
                if (pauseRemaining > 0L) {
                    delay(minOf(pauseRemaining, TAKEOVER_PAUSE_MS))
                    takeoverPauseUntilMs.set(0L)
                    continue
                }

                val cfg = activeSettings
                adapter.reset()
                watchdog.reset()
                latestVideoBitmap.set(null)
                lastInsightSampleMs.set(0L)

                val targetHost = resolveTargetHost(cfg)
                if (targetHost == null) {
                    uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, port = cfg.port)
                    logStatus("comma device not found on LAN; retrying in 4s...")
                    delay(4_000L)
                    continue
                }

                uiState.setConnectionState(
                    phase = ConnectionPhase.CONNECTING,
                    connected = false,
                    host = targetHost,
                    port = cfg.port,
                )

                val streamType = uiState.snapshot().streamType
                val connectSucceeded = try {
                    webRtcClient.connect(
                        host = targetHost,
                        port = cfg.port,
                        camera = streamType.wireName,
                    )
                    settingsRepo.update { it.copy(lastKnownHost = targetHost) }
                    activeSettings = settingsRepo.load()
                    watchdog.connected()
                    true
                } catch (e: Exception) {
                    logStatus("Connect failed ($targetHost): ${e.message ?: e.javaClass.simpleName}")
                    false
                }

                if (!connectSucceeded) {
                    webRtcClient.close()
                    retryAttempt++
                    val backoffMs = (minOf(retryAttempt, 4) * 2000L)
                    logStatus("Retrying in ${backoffMs / 1000}s...")
                    delay(backoffMs)
                    continue
                }

                retryAttempt = 0
                var statsTick = 0
                // Monitor DataWatchdog every 500ms until PeerConnection drops or session restarts
                while (isActive && epoch == sessionEpoch.get() && clientRefCount.get() > 0 && !activeSettings.demoMode) {
                    delay(500L)
                    if (uiState.snapshot().phase == ConnectionPhase.CONNECTED) {
                        if (++statsTick % 4 == 0) {
                            webRtcClient.pollStats { stats -> uiState.applyLinkStats(stats) }
                        }
                        when (watchdog.check()) {
                            WatchdogAction.STALE -> {
                                uiState.setTelemetryStale(true)
                                logStatus("Telemetry paused — waiting for cereal data...")
                            }
                            WatchdogAction.RESTART -> {
                                logStatus("Telemetry stalled — restarting WebRTC session...")
                                webRtcClient.close()
                                break
                            }
                            WatchdogAction.NONE -> Unit
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolveTargetHost(settings: CommaSettings): String? {
        val manual = settings.manualHost.trim()
        if (manual.isNotEmpty()) {
            logStatus("Using configured host $manual:${settings.port}")
            return manual
        }
        if (!settings.autoDiscover) {
            val last = settings.lastKnownHost.trim()
            if (last.isNotEmpty()) return last
        }

        uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, port = settings.port)
        val cached = settings.lastKnownHost.takeIf { it.isNotBlank() }
        val discovered = discoveryManager.discover(
            port = settings.port,
            cachedHost = cached,
            onProgress = { msg -> logStatus(msg) },
        )
        if (discovered != null) {
            logStatus("Found ${discovered.displayName} via ${discovered.source}")
            return discovered.host
        }
        return null
    }

    private fun scheduleReconnect(reason: String) {
        if (activeSettings.demoMode || clientRefCount.get() <= 0) return
        uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
        logStatus("$reason — scheduling reconnect")
        reconnectNow()
    }

    private fun evaluateAutoCameraSwitch() {
        val snap = uiState.snapshot()
        if (snap.cameraMode != CameraMode.AUTO) return

        val desired = when {
            snap.legacyExperimental -> CameraStreamType.WIDE_ROAD
            snap.vEgo < WIDE_CAM_MAX_SPEED_MS -> CameraStreamType.WIDE_ROAD
            snap.vEgo > ROAD_CAM_MIN_SPEED_MS -> CameraStreamType.ROAD
            else -> snap.streamType
        }
        if (desired != snap.streamType) {
            uiState.setStreamType(desired)
            switchStreamCamera(desired)
        }
    }

    private fun switchStreamCamera(target: CameraStreamType) {
        if (activeSettings.demoMode) return
        val switched = webRtcClient.switchCamera(target.wireName)
        if (switched) {
            logStatus("Switched camera track -> ${target.wireName}")
        }
    }

    private fun updateFpsWindow() {
        val now = System.currentTimeMillis()
        val elapsed = now - fpsWindowStartMs.get()
        if (elapsed >= 1000L) {
            val prev = fpsWindowStartMs.getAndSet(now)
            val dtSec = ((now - prev).coerceAtLeast(1L)) / 1000.0
            val vFps = (videoFrameCount.getAndSet(0) / dtSec).toInt()
            val tFps = (telemetryMsgCount.getAndSet(0) / dtSec).toInt()
            uiState.updateFps(telemetryFps = tFps, videoFps = vFps)
        }
    }

    private fun stopConnectionWorkOnly() {
        sessionEpoch.incrementAndGet()
        connectionLoopJob?.cancel()
        connectionLoopJob = null
        simulator.stop()
        latestVideoBitmap.set(null)
        webRtcClient.close()
        driveInsights.markSessionEnded()
        navSpeechEngine.reset()
        lastInsightSampleMs.set(0L)
        if (autoStartedRecording && videoRecorder.isRecording()) {
            stopRecordingAsync()
        }
        autoStartedRecording = false
    }

    private fun stopEverything() {
        stopConnectionWorkOnly()
        if (videoRecorder.isRecording()) {
            stopRecordingAsync()
        }
        if (browserViewServer.isRunning()) {
            browserViewServer.stop()
            uiState.setBrowserViewUrl(null)
        }
        CommaForegroundService.sync(appContext, recording = false, browserUrl = null)
        adapter.reset()
        watchdog.reset()
        uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(req, networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
        } finally {
            networkCallbackRegistered = false
        }
    }

    private fun logStatus(message: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        uiState.addConnectionStatus("[$ts] $message")
    }

    companion object {
        private const val WIDE_CAM_MAX_SPEED_MS = 10.0
        private const val ROAD_CAM_MIN_SPEED_MS = 15.0
        private const val TAKEOVER_PAUSE_MS = 15_000L
    }
}
