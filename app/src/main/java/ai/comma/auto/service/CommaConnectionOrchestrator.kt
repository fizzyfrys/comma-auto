package ai.comma.auto.service

import ai.comma.auto.discovery.CommaDiscoveryManager
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.model.SpeedLimitStyle
import ai.comma.auto.model.VideoScaleMode
import ai.comma.auto.protocol.CerealJsonAdapter
import ai.comma.auto.recording.CapturedSnapshot
import ai.comma.auto.recording.ClipStore
import ai.comma.auto.recording.HudSnapshotCapturer
import ai.comma.auto.recording.HudVideoRecorder
import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.server.BrowserViewServer
import ai.comma.auto.simulation.DemoTelemetrySimulator
import ai.comma.auto.webrtc.WebRtcListener
import ai.comma.auto.webrtc.WebRtcStreamClient
import ai.comma.auto.webrtc.WebrtcdApiClient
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
import kotlinx.coroutines.withContext
import org.webrtc.PeerConnection
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * Coordinates discovery, WebRTC video + cereal data-channel streaming, DataWatchdog recovery,
 * DriveInsights tracking, DriveEvent detection, safety audio cues, Live Copy MP4 recording,
 * PNG snapshots, Browser View v2 server, spoken nav prompts, speed-based camera switching, and Demo Mode.
 * Shared across both Android Auto CarAppService and the companion phone UI.
 */
class CommaConnectionOrchestrator(
    context: Context,
    val settingsRepo: CommaSettingsRepository = CommaSettingsRepository(context),
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleLock = Any()
    private val settingsLock = Any()

    val uiState = OpenpilotUiState()
    val clipStore = ClipStore(appContext)
    val driveInsights = DriveInsightsRepository(appContext)
    val eventRepo = DriveEventRepository(appContext)
    val snapshotCapturer = HudSnapshotCapturer(appContext)

    private val discoveryManager = CommaDiscoveryManager(appContext)
    private val simulator = DemoTelemetrySimulator(uiState)
    private val watchdog = DataWatchdog()
    private val eventDetector = DriveEventDetector()
    private val safetyAudio = SafetyAudioEngine(appContext)
    private val navSpeechEngine = NavSpeechEngine(appContext)
    private val probeClient = WebrtcdApiClient()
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
        eventsProvider = { eventRepo.listEvents() },
        tripsProvider = { driveInsights.listRecentTrips() },
        insightsProvider = { driveInsights.summary() },
        snapshotJpegProvider = {
            snapshotCapturer.renderJpegBytes(
                snapshot = uiState.snapshot(),
                videoBitmap = latestVideoBitmap.get(),
                showBadges = activeSettings.showTelemetryBadges,
            )
        },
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
                uiState.notifyVideoFrame()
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
                    val snap = uiState.snapshot()
                    evaluateAutoCameraSwitch(snap)
                    trackDriveInsightsAndParkedLocation(snap)
                }
            }

            override fun onPeerConnectionState(state: PeerConnection.PeerConnectionState) {
                logStatus("PeerConnection: $state")
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
                        watchdog.connected()
                        uiState.setTelemetryStale(false)
                        val snap = uiState.snapshot()
                        uiState.setConnectionState(
                            phase = ConnectionPhase.CONNECTED,
                            connected = true,
                            host = snap.activeHost,
                            port = snap.activePort,
                        )
                    }
                    PeerConnection.PeerConnectionState.FAILED,
                    PeerConnection.PeerConnectionState.DISCONNECTED,
                    PeerConnection.PeerConnectionState.CLOSED -> {
                        driveInsights.markSessionEnded()
                        eventDetector.reset()
                        safetyAudio.reset()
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

    fun updateSettings(
        forceReconnect: Boolean = false,
        transform: (CommaSettings) -> CommaSettings,
    ): CommaSettings {
        val prev: CommaSettings
        val updated: CommaSettings
        val shouldReconnect: Boolean
        val cameraChanged: Boolean
        synchronized(settingsLock) {
            prev = activeSettings
            updated = settingsRepo.update(transform)
            activeSettings = updated
            shouldReconnect = forceReconnect ||
                prev.demoMode != updated.demoMode ||
                prev.manualHost != updated.manualHost ||
                prev.port != updated.port ||
                prev.autoDiscover != updated.autoDiscover
            cameraChanged = !shouldReconnect && prev.cameraMode != updated.cameraMode && !updated.demoMode
        }
        applySettingsToState(updated)

        if (clientRefCount.get() > 0) {
            if (shouldReconnect) {
                reconnectNow()
            } else if (cameraChanged) {
                val snap = uiState.snapshot()
                if (updated.cameraMode == CameraMode.AUTO) {
                    evaluateAutoCameraSwitch(snap)
                } else {
                    switchStreamCamera(snap.streamType)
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

    fun applyPreset(preset: HudPreset): CommaSettings {
        val updated = updateSettings { it.applyPreset(preset) }
        uiState.showHudToast("PRESET · ${preset.shortName}", accentColor = 0xFF00E5FF.toInt())
        logStatus("HUD Preset -> ${preset.displayName}")
        return updated
    }

    fun cyclePreset(): HudPreset {
        val next = activeSettings.activePreset.next()
        applyPreset(next)
        return next
    }

    fun cycleOverspeedTolerance(): Int {
        val next = when (activeSettings.overspeedTolerance) {
            0 -> 5
            5 -> 10
            10 -> 15
            else -> 0
        }
        updateSettings { it.copy(overspeedTolerance = next) }
        logStatus("Overspeed tolerance -> +$next")
        return next
    }

    fun toggleAudioSafetyChimes(): Boolean {
        val next = !activeSettings.audioSafetyChimes
        updateSettings { it.copy(audioSafetyChimes = next) }
        logStatus("Safety audio chimes -> ${if (next) "ON" else "OFF"}")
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

    fun bookmarkMoment(note: String = ""): DriveEvent {
        val snap = uiState.snapshot()
        val now = System.currentTimeMillis()
        val activeClipId = videoRecorder.activeClipId()
        val clipOffset = videoRecorder.activeElapsedSec()
        val ev = eventDetector.createManualBookmark(
            snap = snap,
            note = note,
            nowMs = now,
            locationOptIn = activeSettings.vehicleLocationEnabled,
            activeClipId = activeClipId,
            clipOffsetSec = clipOffset,
        )
        eventRepo.addEvent(ev)
        driveInsights.recordSessionBookmark()
        if (activeClipId != null) {
            videoRecorder.noteClipEvent(autoStar = activeSettings.autoStarOnEvent)
        }
        val unit = if (snap.isMetric) "km/h" else "mph"
        uiState.showHudToast(
            text = "\u2605 BOOKMARKED \u00B7 ${snap.displaySpeed.roundToInt()} $unit",
            accentColor = 0xFFFFD54F.toInt(),
        )
        logStatus("Bookmarked drive moment (${ev.detail})")
        return ev
    }

    fun captureHudSnapshot(exportToGallery: Boolean = false): CapturedSnapshot? {
        val snap = uiState.snapshot()
        val captured = snapshotCapturer.capturePng(
            snapshot = snap,
            videoBitmap = latestVideoBitmap.get(),
            showBadges = activeSettings.showTelemetryBadges,
        )
        if (captured != null) {
            if (exportToGallery) {
                snapshotCapturer.exportToPublicPictures(appContext, captured)
            }
            uiState.showHudToast("SNAP SAVED", accentColor = 0xFF80D8A6.toInt())
            logStatus("Captured HUD snapshot ${captured.fileName}")
        } else {
            logStatus("Snapshot capture failed")
        }
        return captured
    }

    suspend fun testHostConnection(host: String, port: Int): WebrtcdApiClient.ProbeResult {
        return withContext(Dispatchers.IO) {
            probeClient.probeWebrtcdWithLatency(host, port, timeoutMs = 1800)
        }
    }

    fun exportSettingsBackup(): String {
        return SettingsBackupCodec.exportJson(
            settings = activeSettings,
            hosts = settingsRepo.getSavedHosts(),
            home = settingsRepo.getHomePlace(),
            work = settingsRepo.getWorkPlace(),
            savedPlaces = settingsRepo.getSavedPlaces(),
        )
    }

    fun importSettingsBackup(rawJson: String): Boolean {
        val restored = SettingsBackupCodec.importJson(rawJson) ?: return false
        val updated = synchronized(settingsLock) {
            settingsRepo.update { restored.settings }.also { activeSettings = it }
        }
        applySettingsToState(updated)
        for (h in restored.hosts.reversed()) {
            settingsRepo.saveHost(h)
        }
        restored.home?.let { settingsRepo.setHomePlace(it) }
        restored.work?.let { settingsRepo.setWorkPlace(it) }
        for (p in restored.savedPlaces.reversed()) {
            settingsRepo.addSavedPlace(p)
        }
        logStatus("Restored settings backup (${restored.hosts.size} hosts, ${restored.savedPlaces.size} places)")
        if (clientRefCount.get() > 0) {
            reconnectNow()
        }
        return true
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
        "bookmark" -> bookmarkMoment().title
        "snapshot" -> captureHudSnapshot()?.fileName ?: "failed"
        "preset" -> cyclePreset().displayName
        "night" -> cycleNightMode().displayName
        "scale" -> cycleVideoScaleMode().displayName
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
            recentEventsCount = eventRepo.listEvents().size,
            recentTripsCount = driveInsights.listRecentTrips().size,
        )
    }

    fun acquireClient() {
        synchronized(lifecycleLock) {
            val count = clientRefCount.incrementAndGet()
            if (count == 1) {
                refreshTopologySummary()
                registerNetworkCallback()
                startConnectionLoop()
            }
        }
    }

    fun releaseClient() {
        synchronized(lifecycleLock) {
            val count = clientRefCount.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (count == 0) {
                unregisterNetworkCallback()
                stopEverything()
            }
        }
    }

    fun reconnectNow() {
        synchronized(lifecycleLock) {
            if (clientRefCount.get() <= 0) return
            stopConnectionWorkOnly()
            startConnectionLoop()
        }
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
            overspeedTolerance = settings.overspeedTolerance,
        )
    }

    private fun trackDriveInsightsAndParkedLocation(snap: OpenpilotUiSnapshot) {
        if (activeSettings.demoMode) return
        if (snap.phase != ConnectionPhase.CONNECTED) return
        val now = System.currentTimeMillis()
        val prev = lastInsightSampleMs.get()
        if (prev == 0L) {
            lastInsightSampleMs.set(now)
        } else {
            val dtSec = (now - prev) / 1000.0
            if (dtSec >= 0.45) {
                lastInsightSampleMs.set(now)
                driveInsights.recordLiveSample(
                    vEgoMs = snap.vEgo,
                    engaged = snap.isEngaged,
                    dtSec = dtSec,
                    nowMs = now,
                    roadName = snap.roadName,
                    deviceName = snap.friendlyDeviceName,
                    carBrand = snap.carBrand,
                    latG = snap.lateralG,
                    longG = snap.longitudinalG,
                    maxTempC = snap.maxTempC,
                )
                uiState.updateLiveTrip(driveInsights.currentTripMetrics())
            }
        }

        evaluateSafetyAndEvents(snap, isDemo = false, nowMs = now)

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

    private fun evaluateSafetyAndEvents(
        snap: OpenpilotUiSnapshot,
        isDemo: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val cues = safetyAudio.evaluate(snap, activeSettings.audioSafetyChimes, nowMs)
        uiState.setLeadDeparting(safetyAudio.isLeadDeparting(nowMs))
        if (SafetyCue.LEAD_DEPARTED in cues) {
            uiState.showHudToast("LEAD MOVING \u25B2", accentColor = 0xFF0DF87A.toInt(), durationMs = 2_500L, nowMs = nowMs)
            logStatus("Lead vehicle moving ahead")
        }
        if (SafetyCue.CRITICAL_ALERT in cues && activeSettings.spokenNavGuidance) {
            navSpeechEngine.speakAlert(snap.effectiveAlertText1, enabled = true, nowMs = nowMs)
        }
        if (isDemo) return

        val newEvents = eventDetector.evaluate(
            snap = snap,
            nowMs = nowMs,
            locationOptIn = activeSettings.vehicleLocationEnabled,
            activeClipId = videoRecorder.activeClipId(),
            clipOffsetSec = videoRecorder.activeElapsedSec(),
        )
        for (ev in newEvents) {
            eventRepo.addEvent(ev)
            if (ev.type == DriveEventType.DISENGAGEMENT) {
                driveInsights.recordSessionDisengagement()
            }
            if (videoRecorder.isRecording()) {
                videoRecorder.noteClipEvent(autoStar = activeSettings.autoStarOnEvent)
            }
            logStatus("Event: ${ev.title} (${ev.detail})")
        }
    }

    private fun startConnectionLoop() {
        scope.launch(Dispatchers.IO) {
            refreshTopologySummary()
        }
        val settings = activeSettings
        if (settings.demoMode) {
            latestVideoBitmap.set(null)
            webRtcClient.close()
            adapter.reset()
            watchdog.reset()
            eventDetector.reset()
            safetyAudio.reset()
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
                eventDetector.reset()
                safetyAudio.reset()
                latestVideoBitmap.set(null)
                lastInsightSampleMs.set(0L)

                val target = resolveTargetHost(cfg)
                if (target == null) {
                    uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, port = cfg.port)
                    logStatus("comma device not found on LAN; retrying in 4s...")
                    delay(4_000L)
                    continue
                }
                val (targetHost, targetPort) = target

                uiState.setConnectionState(
                    phase = ConnectionPhase.CONNECTING,
                    connected = false,
                    host = targetHost,
                    port = targetPort,
                )

                val streamType = uiState.snapshot().streamType
                val connectSucceeded = try {
                    webRtcClient.connect(
                        host = targetHost,
                        port = targetPort,
                        camera = streamType.wireName,
                    )
                    synchronized(settingsLock) {
                        activeSettings = settingsRepo.update { it.copy(lastKnownHost = targetHost) }
                    }
                    watchdog.connected()
                    true
                } catch (e: Exception) {
                    logStatus("Connect failed ($targetHost:$targetPort): ${e.message ?: e.javaClass.simpleName}")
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
                val handshakeStartedMs = System.currentTimeMillis()
                // Monitor DataWatchdog every 500ms until PeerConnection drops, handshake stalls, or session restarts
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
                    } else if (System.currentTimeMillis() - handshakeStartedMs >= CONNECT_HANDSHAKE_TIMEOUT_MS) {
                        logStatus("WebRTC ICE handshake timed out — reconnecting...")
                        webRtcClient.close()
                        break
                    }
                }
            }
        }
    }

    private suspend fun resolveTargetHost(settings: CommaSettings): Pair<String, Int>? {
        val manual = settings.manualHost.trim()
        if (manual.isNotEmpty()) {
            logStatus("Using configured host $manual:${settings.port}")
            return manual to settings.port
        }
        if (!settings.autoDiscover) {
            val last = settings.lastKnownHost.trim()
            if (last.isNotEmpty()) return last to settings.port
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
            return discovered.host to settings.port
        }

        if (settings.fallbackToSavedHosts) {
            val savedHosts = settingsRepo.getSavedHosts()
            for (h in savedHosts) {
                if (probeClient.probeWebrtcd(h.host, h.port, timeoutMs = 1200)) {
                    logStatus("Connected via saved host ${h.name} (${h.host}:${h.port})")
                    return h.host to h.port
                }
            }
        }
        return null
    }

    private fun scheduleReconnect(reason: String) {
        if (activeSettings.demoMode || clientRefCount.get() <= 0) return
        uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
        logStatus("$reason — scheduling reconnect")
        reconnectNow()
    }

    private fun evaluateAutoCameraSwitch(snap: OpenpilotUiSnapshot) {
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
        val start = fpsWindowStartMs.get()
        if (now - start >= 1000L && fpsWindowStartMs.compareAndSet(start, now)) {
            val dtSec = ((now - start).coerceAtLeast(1L)) / 1000.0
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
        eventDetector.reset()
        safetyAudio.reset()
        navSpeechEngine.reset()
        lastInsightSampleMs.set(0L)
        if (autoStartedRecording && videoRecorder.isRecording()) {
            stopRecordingAsync()
        }
        autoStartedRecording = false
    }

    private fun stopEverything() {
        stopConnectionWorkOnly()
        safetyAudio.release()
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
        val ts = LocalTime.now().format(LOG_TIME_FMT)
        uiState.addConnectionStatus("[$ts] $message")
    }

    companion object {
        private const val WIDE_CAM_MAX_SPEED_MS = 10.0
        private const val ROAD_CAM_MIN_SPEED_MS = 15.0
        private const val TAKEOVER_PAUSE_MS = 15_000L
        private const val CONNECT_HANDSHAKE_TIMEOUT_MS = 15_000L
        private val LOG_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
    }
}
