package ai.comma.auto.service

import ai.comma.auto.R
import ai.comma.auto.bluetooth.BluetoothStatsClient
import ai.comma.auto.discovery.CommaApConnector
import ai.comma.auto.discovery.CommaDiscoveryManager
import ai.comma.auto.discovery.CommaSockets
import ai.comma.auto.discovery.DirectLink
import ai.comma.auto.discovery.DirectLinkManager
import ai.comma.auto.discovery.LinkService
import ai.comma.auto.discovery.LinkStatus
import ai.comma.auto.discovery.PrivateNetwork
import ai.comma.auto.discovery.WifiDirectGroupController
import ai.comma.auto.discovery.linkPermissions
import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.ClockMode
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.ConnectivityMode
import ai.comma.auto.model.DemoScenario
import ai.comma.auto.model.DriverSide
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.HudPreset
import ai.comma.auto.model.HudSize
import ai.comma.auto.model.LeadIndicatorStyle
import ai.comma.auto.model.LiveTripMetrics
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
import ai.comma.auto.recording.RollingClipBuffer
import ai.comma.auto.server.BrowserViewServer
import ai.comma.auto.simulation.DemoTelemetrySimulator
import ai.comma.auto.webrtc.WebRtcListener
import ai.comma.auto.webrtc.WebRtcStreamClient
import ai.comma.auto.webrtc.WebrtcdApiClient
import ai.comma.auto.webrtc.WebrtcdException
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection

/**
 * Coordinates discovery, WebRTC video + cereal data-channel streaming, DataWatchdog recovery,
 * DriveInsights tracking, DriveEvent detection, RideComfort scoring, opt-in GPS route logging,
 * rolling 20s dashcam loop buffer, safety audio/voice co-pilot cues, Live Copy MP4 recording,
 * PNG snapshots, Browser View v3 Cockpit server, spoken nav prompts, speed-based camera switching,
 * and multi-scenario Demo Mode. Shared across both Android Auto CarAppService and the phone UI.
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
    val comfortScorer = RideComfortScorer()
    val tripRouteStore = TripRouteStore(appContext)
    val rollingClipBuffer = RollingClipBuffer()

    private val discoveryManager by lazy { CommaDiscoveryManager(appContext, apiClient) }
    private val simulator = DemoTelemetrySimulator(uiState)
    private val watchdog = DataWatchdog()
    private val eventDetector = DriveEventDetector()
    private val alertAudio = AlertAudio(appContext)
    private val safetyAudio = SafetyAudioEngine(alertAudio)
    private val navSpeechEngine = NavSpeechEngine(appContext, alertAudio)
    private val alertsLost = AlertsLostTimer()
    private var alertsLostJob: Job? = null

    /** For everything that talks to the comma, so that it follows the direct link. */
    val sockets = CommaSockets()
    private val apiClient = WebrtcdApiClient(WebrtcdApiClient.httpClient(sockets)) { activeSettings.accessKey }
    private val probeClient get() = apiClient
    private val latestVideoBitmap = AtomicReference<Bitmap?>(null)
    @Volatile
    private var lastVideoFrameMs = 0L

    private val lastInsightSampleMs = AtomicLong(0L)
    private val lastDriveDataMs = AtomicLong(0L)
    private val lastParkedSaveMs = AtomicLong(0L)
    private val takeoverPauseUntilMs = AtomicLong(0L)
    private val standstillStartMs = AtomicLong(0L)
    private val lastLoopAutoSaveMs = AtomicLong(0L)
    private val lastMarkClipMs = AtomicLong(0L)
    private var dashcamLoopJob: Job? = null

    private val videoRest = VideoRest()

    /** Why the video rests now. Never saved: the user's own Stats only stays as it is. */
    @Volatile
    private var resting = VideoRest.State.NONE

    @Volatile
    private var phoneHeat = PowerManager.THERMAL_STATUS_NONE
    private val heatListener = PowerManager.OnThermalStatusChangedListener { phoneHeat = it }

    @Volatile
    private var activeSettings: CommaSettings =
        // The driver camera is never carried over from an earlier run of the app.
        settingsRepo.load().takeIf { it.cameraMode != CameraMode.DRIVER }
            ?: settingsRepo.update { it.copy(cameraMode = CameraMode.AUTO) }

    private val videoRecorder = HudVideoRecorder(
        clipStore = clipStore,
        snapshotProvider = { uiState.snapshot() },
        videoBitmapProvider = { currentVideoBitmap() },
        showBadgesProvider = { activeSettings.showTelemetryBadges },
        onStateChanged = { recording, sec -> uiState.setRecordingState(recording, sec) },
        onLog = { msg -> logStatus(msg) },
        storageLimitBytes = { recordingLimitBytes() },
        onFailed = {
            uiState.showHudToast("NOT RECORDING", accentColor = 0xFFFFD54F.toInt())
            autoRecordSuppressed = true
            autoStartedRecording = false
            scope.launch { onBackgroundWorkEnded() }
        },
    )

    @Volatile
    private var autoStartedRecording: Boolean = false

    /** Set when the user stops a recording or the encoder fails, so auto-record waits for the next drive. */
    @Volatile
    private var autoRecordSuppressed: Boolean = false

    private val browserViewServer = BrowserViewServer(
        snapshotProvider = { uiState.snapshot() },
        videoBitmapProvider = { currentVideoBitmap() },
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
                videoBitmap = currentVideoBitmap(),
                showBadges = activeSettings.showTelemetryBadges,
            )
        },
        modelsJsonProvider = { buildModelsJson() },
        routesJsonProvider = {
            if (activeSettings.vehicleLocationEnabled) tripRouteStore.buildRoutesJson() else """{"activeCount":0,"routes":[]}"""
        },
        gpxProvider = {
            if (activeSettings.vehicleLocationEnabled) tripRouteStore.exportGpx() else ""
        },
        accessKey = settingsRepo.browserViewKey(),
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
            navSpeechEngine.maybeSpeak(uiState.snapshot(), activeSettings.spokenNavGuidance && !alertAudio.inCall)
        },
        onMicrophone = { pcm16, sampleRate -> if (listening) microphonePlayer.play(pcm16, sampleRate) },
        onCarFacts = { if (!activeSettings.demoMode) settingsRepo.rememberCar(it) },
    )

    private val clientRefCount = AtomicInteger(0)

    /** True while recording or Browser View holds a client reference after every screen has closed. */
    private var backgroundHold = false
    private var holdMonitorJob: Job? = null

    /** Runs for a few seconds after the last screen closed. It holds a client reference, so all goes on as before. */
    @Volatile
    private var lingerJob: Job? = null

    /** The demo or Bluetooth filled in the telemetry. The next session may not replace all of it, so it starts empty. */
    private var otherTelemetryShown = false
    private var driveEndJob: Job? = null
    private val microphonePlayer = MicrophonePlayer()

    /** What the owner allowed on the comma itself; asked again on every connection. */
    @Volatile
    private var permissions = WebrtcdApiClient.DevicePermissions()

    @Volatile
    private var listening = false
    /** Why the app is still trying to connect, or null while the first try runs and once connected. */
    @Volatile
    var connectProblem: ConnectProblem? = null
        private set

    /** The comma was nearly too hot at the last data. Kept after that, because the heat explains why it went silent. */
    @Volatile
    private var commaNearlyTooHot = false

    /** When the last data arrived and when the first screen opened, in [SystemClock.elapsedRealtime]. 0 for no data yet. */
    @Volatile
    private var lastDataMs = 0L

    @Volatile
    private var clientSinceMs = 0L

    /** How long no data has arrived, or null before the first. */
    val sinceDataMs: Long? get() = lastDataMs.takeIf { it != 0L }?.let { SystemClock.elapsedRealtime() - it }

    /** How long the app has been looking for the comma. */
    val searchingMs: Long get() = SystemClock.elapsedRealtime() - maxOf(clientSinceMs, lastDataMs)
    private val sessionEpoch = AtomicInteger(0)
    private var connectionLoopJob: Job? = null
    private var networkCallbackRegistered = false

    private val videoFrameCount = AtomicInteger(0)
    private val telemetryMsgCount = AtomicInteger(0)
    private val fpsWindowStartMs = AtomicLong(System.currentTimeMillis())

    private val bluetooth = BluetoothStatsClient(appContext)

    private val webRtcClient = WebRtcStreamClient(
        context = appContext,
        apiClient = apiClient,
        listener = object : WebRtcListener {
            override fun skipVideoFrame(): Boolean {
                if (isVideoWanted()) return false
                latestVideoBitmap.set(null)
                videoFrameCount.incrementAndGet()
                updateFpsWindow()
                return true
            }

            override fun onVideoBitmap(bitmap: Bitmap) {
                latestVideoBitmap.set(bitmap) // before its time, or an older picture could look new
                lastVideoFrameMs = SystemClock.elapsedRealtime()
                videoFrameCount.incrementAndGet()
                updateFpsWindow()
                uiState.notifyVideoFrame()
            }

            override fun onTelemetryMessage(message: String) = applyTelemetry(message)

            override fun onPeerConnectionState(state: PeerConnection.PeerConnectionState) {
                logStatus("PeerConnection: $state")
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> markConnected()
                    PeerConnection.PeerConnectionState.FAILED,
                    PeerConnection.PeerConnectionState.DISCONNECTED,
                    PeerConnection.PeerConnectionState.CLOSED -> {
                        // A short drop is not the end of a drive; see scheduleDriveEnd().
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
            if (activeSettings.overBluetooth) return
            if (activeSettings.connectivityMode == ConnectivityMode.COMMA_AP_SCOPED && network.isOnlyForThisApp()) return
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

    /** The link that is up now. */
    @Volatile
    private var directLink: DirectLink? = null

    /** Where the comma was last found on [directLink]. */
    @Volatile
    private var linkHost: String? = null

    @Volatile
    private var linkWantsService = false

    val needsLinkService: Boolean get() = linkWantsService || usesBluetooth

    /** Bluetooth is chosen and a screen, the car or a recording needs it. */
    private val usesBluetooth: Boolean
        get() = activeSettings.run { overBluetooth && !demoMode } && clientRefCount.get() > 0

    private val linkManager by lazy(LazyThreadSafetyMode.NONE) { createLinkManager() }
    private var linkJob: Job? = null

    init {
        // Listed now, while nothing can be recording or saving yet; deleting large files can take a moment
        val unfinished = clipStore.unfinishedFiles()
        if (unfinished.isNotEmpty()) scope.launch { unfinished.forEach { it.delete() } }
        applySettingsToState(activeSettings)
        refreshTopologySummary()
    }

    fun currentSettings(): CommaSettings = activeSettings

    /** The last screen has closed and the connection is about to end, unless one opens again. */
    val isLingering: Boolean get() = lingerJob != null

    /** The comma's address as far as the app knows it, without looking for it. Null before the first connection. */
    fun knownHost(): String? {
        val snap = uiState.snapshot()
        val settings = activeSettings
        val link = directLink
        return listOfNotNull(
            link?.commaHost ?: linkHost.takeIf { link != null },
            snap.activeHost.takeIf { snap.phase == ConnectionPhase.CONNECTED },
            settings.manualHost,
            settings.lastKnownHost,
            settingsRepo.getSavedHosts().firstOrNull()?.host,
        ).firstOrNull { it.isNotBlank() }
    }

    /** Null once the picture is too old to pass for live, for example after a while in which nobody was watching. */
    fun currentVideoBitmap(): Bitmap? =
        latestVideoBitmap.get()?.takeIf { SystemClock.elapsedRealtime() - lastVideoFrameMs <= VIDEO_FRESH_MS }

    internal fun isVideoWanted(): Boolean =
        uiState.hasFrameListeners() || hasBackgroundWork() || activeSettings.dashcamLoopBuffer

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
                (updated.demoMode && prev.demoScenario != updated.demoScenario) ||
                prev.manualHost != updated.manualHost ||
                prev.port != updated.port ||
                prev.autoDiscover != updated.autoDiscover ||
                ((prev.statsOnly != updated.statsOnly || prev.overBluetooth != updated.overBluetooth) && !updated.demoMode)
            cameraChanged = !shouldReconnect && prev.cameraMode != updated.cameraMode && !updated.demoMode && !isVideoOff(updated)
        }
        applySettingsSideEffects(prev, updated)
        // Whoever changes the framing has seen the choice.
        if (prev.videoScaleMode != updated.videoScaleMode) settingsRepo.setFramingHintDismissed()

        if (clientRefCount.get() > 0) {
            if (shouldReconnect) {
                reconnectNow()
            } else if (cameraChanged) {
                val snap = uiState.snapshot()
                if (updated.cameraMode == CameraMode.AUTO && prev.cameraMode != CameraMode.DRIVER) {
                    evaluateAutoCameraSwitch(snap)
                } else {
                    switchStreamCamera(snap.streamType)
                    reconnectNow()
                }
            }
        }
        return updated
    }

    private fun applySettingsSideEffects(prev: CommaSettings, updated: CommaSettings) {
        applySettingsToState(updated)
        followLinks()
        if (!updated.vehicleLocationEnabled) {
            tripRouteStore.clearAll()
        }
        if (prev.audioCopilotMode != updated.audioCopilotMode && updated.audioCopilotMode != AudioCopilotMode.OFF) playTestSound()
        if (prev.autoRecordOnDrive != updated.autoRecordOnDrive) {
            autoRecordSuppressed = false
        }
        if (prev.dashcamLoopBuffer != updated.dashcamLoopBuffer) {
            if (updated.dashcamLoopBuffer) {
                syncDashcamLoopJob()
            } else {
                dashcamLoopJob?.cancel()
                dashcamLoopJob = null
                rollingClipBuffer.clear()
                uiState.updateDashcamBufferSec(0)
            }
        }
    }

    /** Plays the comma's microphone on this phone. CommaAutoApp turns it off when the app leaves the screen. */
    fun setListening(on: Boolean) {
        if (listening == on) return
        listening = on && permissions.microphone
        if (!listening) microphonePlayer.stop()
        publishCabinAccess()
        reconnectNow() // what a session carries is fixed when it starts
    }

    private fun publishCabinAccess() =
        uiState.setCabinAccess(permissions.driverCamera, permissions.microphone, listening)

    private fun applyPermissions(latest: WebrtcdApiClient.DevicePermissions) {
        permissions = latest
        if (!permissions.microphone) {
            listening = false
            microphonePlayer.stop()
        }
        if (!permissions.driverCamera) leaveDriverCamera()
        publishCabinAccess()
    }

    private fun leaveDriverCamera() {
        if (activeSettings.cameraMode != CameraMode.DRIVER) return
        synchronized(settingsLock) {
            activeSettings = settingsRepo.update { it.copy(cameraMode = it.cameraMode.withoutDriver()) }
        }
        applySettingsToState(activeSettings)
    }

    fun cycleCameraMode(offerDriver: Boolean = true): CameraMode {
        val next = activeSettings.cameraMode.next(driverAllowed = offerDriver && permissions.driverCamera)
        updateSettings { it.copy(cameraMode = next) }
        logStatus("Camera mode -> ${next.displayName}")
        return next
    }

    /** Ignored for the driver camera unless the comma still allows it; permission can end while a menu is open. */
    fun setCameraMode(mode: CameraMode) {
        if (mode == CameraMode.DRIVER && !permissions.driverCamera) return
        updateSettings { it.copy(cameraMode = mode) }
        logStatus("Camera mode -> ${mode.displayName}")
    }

    /** Only driving data, no camera picture. Reconnects, because what a session carries is fixed when it starts. */
    fun setStatsOnly(on: Boolean) {
        updateSettings { it.copy(telemetryOnly = on) }
        logStatus(if (on) "Stats only, no video" else "Video and stats")
    }

    private fun isVideoOff(settings: CommaSettings = activeSettings): Boolean =
        settings.statsOnly || (resting != VideoRest.State.NONE && !settings.demoMode)

    /** The user wants the picture although the phone is hot. It then stays until every screen has closed. */
    fun showVideoAnyway() {
        synchronized(lifecycleLock) {
            videoRest.showAnyway()
            if (setResting(VideoRest.State.NONE)) reconnectNow()
        }
    }

    /** Returns true if the stream has to start again to follow. */
    internal fun setResting(state: VideoRest.State): Boolean {
        val wasOff = isVideoOff()
        resting = state
        applySettingsToState(activeSettings)
        return wasOff != isVideoOff()
    }

    /** Called twice a second while connected. Returns true if the stream started again. */
    private fun restOrShowVideo(epoch: Int): Boolean = synchronized(lifecycleLock) {
        if (epoch != sessionEpoch.get()) return true
        val snap = uiState.snapshot()
        val state = videoRest.update(
            nowMs = SystemClock.elapsedRealtime(),
            heat = phoneHeat,
            wanted = isVideoWanted(),
            moving = isCarMoving(),
            blocked = hasBackgroundWork() || activeSettings.statsOnly,
            // A new start leaves a few seconds without data, so not in the middle of something
            quiet = !snap.telemetryStale && snap.effectiveAlertStatus == OpenpilotUiState.ALERT_STATUS_NORMAL &&
                !snap.leftBlinker && !snap.rightBlinker &&
                !snap.isBlindspotDangerLeft && !snap.isBlindspotDangerRight && !snap.isClosingFast,
        )
        if (state == resting) return false
        logStatus("Video rest: $resting -> $state (phone heat $phoneHeat)")
        return setResting(state).also { if (it) reconnectNow() }
    }

    private fun followPhoneHeat(on: Boolean) {
        val power = appContext.getSystemService(PowerManager::class.java)
        if (on) {
            runCatching {
                power.addThermalStatusListener(heatListener)
                phoneHeat = power.currentThermalStatus
            } // a phone that can't tell counts as cool
            return
        }
        runCatching { power.removeThermalStatusListener(heatListener) }
        phoneHeat = PowerManager.THERMAL_STATUS_NONE
        videoRest.reset()
        setResting(VideoRest.State.NONE)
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

    fun cycleHudSize(): HudSize {
        val next = activeSettings.hudSize.next()
        updateSettings { it.copy(hudSize = next) }
        return next
    }

    fun cycleDriverSide(): DriverSide {
        val next = activeSettings.driverSide.next()
        updateSettings { it.copy(driverSide = next) }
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
        activeSettings.takeIf { it.matchingPreset() == null }?.let(settingsRepo::saveCustomStyle)
        val updated = updateSettings { it.applyPreset(preset) }
        uiState.showHudToast("PRESET · ${preset.shortName}", accentColor = 0xFF00E5FF.toInt())
        logStatus("HUD Preset -> ${preset.displayName}")
        return updated
    }

    /** Brings back the user's own style from before a built-in one was chosen. False when there was none. */
    fun applyCustomStyle(): Boolean {
        val custom = settingsRepo.customStyle() ?: return false
        updateSettings { it.withStyleOf(custom) }
        uiState.showHudToast("PRESET · Custom", accentColor = 0xFF00E5FF.toInt())
        logStatus("HUD Preset -> Custom")
        return true
    }

    /** The user's own style comes after the last built-in one. Null means that it was applied. */
    fun cyclePreset(): HudPreset? {
        val current = activeSettings.matchingPreset()
        if (current == HudPreset.entries.last() && applyCustomStyle()) return null
        return (current?.next() ?: HudPreset.entries.first()).also { applyPreset(it) }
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

    fun cycleAudioCopilotMode(): AudioCopilotMode {
        val next = activeSettings.audioCopilotMode.next()
        updateSettings { it.copy(audioCopilotMode = next) }
        uiState.showHudToast("AUDIO · ${next.displayName.uppercase(Locale.US)}", accentColor = 0xFF00E5FF.toInt())
        logStatus("Co-Pilot Audio -> ${next.displayName}")
        return next
    }

    /** Plays what the chosen alert sounds are like. False when every sound is off. */
    fun playTestSound(): Boolean {
        val mode = activeSettings.audioCopilotMode
        val spoken = mode == AudioCopilotMode.VOICE_COPILOT || activeSettings.spokenNavGuidance
        if (mode != AudioCopilotMode.OFF) alertAudio.playTestChime()
        if (spoken) navSpeechEngine.speakTest()
        return spoken || mode != AudioCopilotMode.OFF
    }

    fun cycleDemoScenario(): DemoScenario {
        val next = activeSettings.demoScenario.next()
        updateSettings { it.copy(demoScenario = next) }
        uiState.showHudToast("DEMO · ${next.displayName}", accentColor = 0xFF00E5FF.toInt())
        logStatus("Demo scenario -> ${next.displayName}")
        return next
    }

    fun readinessReport(): ReadinessReport = ReadinessEvaluator.evaluate(uiState.snapshot(), activeSettings)

    fun exportLatestGpx(tripId: String? = null): String {
        if (!activeSettings.vehicleLocationEnabled) return ""
        return tripRouteStore.exportGpx(tripId)
    }

    fun modelLeaderboard(): List<ModelShowdownEntry> = driveInsights.computeModelLeaderboard()

    private fun buildModelsJson(): String {
        val arr = JSONArray()
        for (entry in modelLeaderboard()) {
            arr.put(
                JSONObject().apply {
                    put("modelName", entry.modelName)
                    put("forkName", entry.forkName)
                    put("trips", entry.tripCount)
                    put("distanceMiles", (entry.totalDistanceMiles * 10.0).roundToInt() / 10.0)
                    put("distanceKm", (entry.totalDistanceKm * 10.0).roundToInt() / 10.0)
                    put("engagementPct", entry.avgEngagementPct)
                    put("madsPct", entry.avgMadsPct)
                    put("assistedPct", (entry.avgEngagementPct + entry.avgMadsPct).coerceIn(0, 100))
                    put("avgComfortScore", entry.avgComfortScore)
                    put("disengagementsPer100Mi", (entry.disengagementsPer100Mi * 10.0).roundToInt() / 10.0)
                },
            )
        }
        return arr.toString()
    }

    fun saveDashcamLoopClipAsync(
        reason: String = "Manual Save",
        automatic: Boolean = false,
        onComplete: ((RecordedClip?) -> Unit)? = null,
    ) {
        scope.launch {
            val snap = uiState.snapshot()
            val clip = rollingClipBuffer.saveBufferedClip(
                clipStore = clipStore,
                deviceName = snap.friendlyDeviceName.ifEmpty { "comma" },
                reason = reason,
                storageLimitBytes = recordingLimitBytes(),
                automatic = automatic,
            )
            if (clip != null) {
                uiState.showHudToast("20s CLIP SAVED", accentColor = 0xFF80D8A6.toInt())
                logStatus("Saved 20s dashcam loop (${clip.durationSec}s · ${clip.fileName})")
            } else {
                logStatus("Dashcam loop buffer empty — enable Dashcam Loop during stream")
            }
            withContext(Dispatchers.Main) {
                onComplete?.invoke(clip)
            }
        }
    }

    private fun syncDashcamLoopJob() {
        if (!activeSettings.dashcamLoopBuffer || clientRefCount.get() <= 0) {
            dashcamLoopJob?.cancel()
            dashcamLoopJob = null
            return
        }
        if (dashcamLoopJob?.isActive == true) return
        dashcamLoopJob = scope.launch {
            while (isActive && activeSettings.dashcamLoopBuffer && clientRefCount.get() > 0) {
                val snap = uiState.snapshot()
                if (snap.isConnected || snap.phase == ConnectionPhase.DEMO_SIMULATION) {
                    val bytes = runCatching {
                        snapshotCapturer.renderJpegBytes(
                            snapshot = snap,
                            videoBitmap = currentVideoBitmap(),
                            showBadges = activeSettings.showTelemetryBadges,
                            width = 720,
                            height = 405,
                            quality = 72,
                        )
                    }.getOrNull()
                    if (bytes != null && bytes.isNotEmpty()) {
                        rollingClipBuffer.pushFrame(
                            jpegBytes = bytes,
                            width = 720,
                            height = 405,
                            roadName = snap.roadName,
                        )
                        uiState.updateDashcamBufferSec(rollingClipBuffer.bufferedSeconds())
                    }
                }
                delay(250L)
            }
        }
    }

    /** Demo controls stay hidden until unlocked, so simulated data cannot be switched on by accident while driving. */
    fun demoControlsVisible(): Boolean = activeSettings.demoMode || settingsRepo.isDemoUnlocked()

    /** Shows the demo controls and starts the demo, or stops it and hides them again. */
    fun setDemoUnlocked(unlocked: Boolean) {
        settingsRepo.setDemoUnlocked(unlocked)
        updateSettings { it.copy(demoMode = unlocked) }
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

    /** True when this also started saving the last seconds as a clip. */
    fun bookmarkMoment(note: String = ""): Boolean {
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
            videoRecorder.noteClipEvent(autoStar = activeSettings.autoStarOnEvent, byUser = true)
        }
        val unit = if (snap.isMetric) "km/h" else "mph"
        uiState.showHudToast(
            text = "\u2605 BOOKMARKED \u00B7 ${snap.displaySpeed.roundToInt()} $unit",
            accentColor = 0xFFFFD54F.toInt(),
        )
        logStatus("Bookmarked drive moment")
        return saveClipOfMark(snap, now)
    }

    /** A recording already holds the moment. A second tap right after the first is the same mark. */
    private fun saveClipOfMark(snap: OpenpilotUiSnapshot, nowMs: Long): Boolean {
        if (!activeSettings.dashcamLoopBuffer || videoRecorder.isRecording()) return false
        if (!snap.isConnected && snap.phase != ConnectionPhase.DEMO_SIMULATION) return false // the buffer may be old
        if (rollingClipBuffer.bufferedSeconds() == 0) return false
        val previous = lastMarkClipMs.get()
        if (nowMs - previous in 0 until 2_000L || !lastMarkClipMs.compareAndSet(previous, nowMs)) return false
        saveDashcamLoopClipAsync("Mark") { if (it == null) uiState.showHudToast("CLIP NOT SAVED") }
        return true
    }

    fun captureHudSnapshot(exportToGallery: Boolean = false): CapturedSnapshot? {
        val snap = uiState.snapshot()
        val captured = snapshotCapturer.capturePng(
            snapshot = snap,
            videoBitmap = currentVideoBitmap(),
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
        val totals = driveInsights.summary()
        return SettingsBackupCodec.exportJson(
            settings = activeSettings,
            hosts = settingsRepo.getSavedHosts(),
            home = settingsRepo.getHomePlace(),
            work = settingsRepo.getWorkPlace(),
            savedPlaces = settingsRepo.getSavedPlaces(),
            customStyle = settingsRepo.customStyle(),
            drives = DriveData(
                trips = driveInsights.listRecentTrips(),
                events = eventRepo.listEvents(),
                routes = tripRouteStore.listRoutes(),
                lifetimeDrives = totals.lifetimeDrives,
                lifetimeDistanceMeters = totals.lifetimeDistanceMeters,
            ),
        )
    }

    /** Writes files, so call it off the main thread. Throws when the disk is full; trying again is safe. */
    fun importSettingsBackup(rawJson: String): Boolean {
        val restored = SettingsBackupCodec.importJson(rawJson, activeSettings) ?: return false
        // First what can fail, so that a failure leaves the settings alone
        restored.drives.run {
            if (events.isNotEmpty()) eventRepo.merge(events)
            if (routes.isNotEmpty()) tripRouteStore.merge(routes)
            driveInsights.merge(trips, lifetimeDrives, lifetimeDistanceMeters)
        }
        val prev = activeSettings
        val updated = synchronized(settingsLock) {
            settingsRepo.update { restored.settings }.also { activeSettings = it }
        }
        applySettingsSideEffects(prev, updated)
        restored.customStyle?.let { settingsRepo.saveCustomStyle(it) }
        // The addresses already here go in last, because only the first few are kept
        for (h in restored.hosts.reversed() + settingsRepo.getSavedHosts().reversed()) {
            settingsRepo.saveHost(h)
        }
        restored.home?.let { settingsRepo.setHomePlace(it) }
        restored.work?.let { settingsRepo.setWorkPlace(it) }
        for (p in restored.savedPlaces.reversed()) {
            settingsRepo.addSavedPlace(p)
        }
        logStatus("Restored settings backup (${restored.hosts.size} hosts, ${restored.savedPlaces.size} places, ${restored.drives.trips.size} trips)")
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
        autoRecordSuppressed = true
        return finishRecording()
    }

    private suspend fun finishRecording(): RecordedClip? {
        autoStartedRecording = false
        val clip = videoRecorder.stop()
        onBackgroundWorkEnded()
        return clip
    }

    fun stopRecordingAsync() {
        autoRecordSuppressed = true
        finishRecordingAsync()
    }

    private fun finishRecordingAsync() {
        autoStartedRecording = false
        scope.launch {
            finishRecording()
        }
    }

    private fun recordingLimitBytes(): Long = activeSettings.recordingStorageLimitGb.toLong() * 1024L * 1024L * 1024L

    private fun hasBackgroundWork(): Boolean = videoRecorder.isRecording() || browserViewServer.isRunning()

    /** Refreshes the notification and, if only background work kept the session alive, tears it down. */
    private fun onBackgroundWorkEnded() {
        CommaForegroundService.sync(
            appContext,
            recording = videoRecorder.isRecording(),
            browserUrl = browserViewServer.currentUrl(),
        )
        synchronized(lifecycleLock) {
            if (!backgroundHold || hasBackgroundWork()) return
            backgroundHold = false
            holdMonitorJob?.cancel()
            holdMonitorJob = null
            releaseClient(mayLinger = false)
        }
    }

    /** Stops background work once the comma has been gone for a while and no screen is open. */
    private fun startHoldMonitor() {
        holdMonitorJob?.cancel()
        holdMonitorJob = scope.launch {
            var idleSinceMs = 0L
            while (isActive) {
                delay(HOLD_CHECK_INTERVAL_MS)
                val snap = uiState.snapshot()
                val inUse = snap.isConnected || clientRefCount.get() > 1
                val now = System.currentTimeMillis()
                when {
                    inUse -> idleSinceMs = 0L
                    idleSinceMs == 0L -> idleSinceMs = now
                    now - idleSinceMs >= HOLD_IDLE_TIMEOUT_MS -> {
                        logStatus("No comma connection for 10 min — stopping background recording and Browser View")
                        if (videoRecorder.isRecording()) finishRecordingAsync()
                        stopBrowserView()
                        return@launch
                    }
                }
            }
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
        onBackgroundWorkEnded()
        return result
    }

    fun stopBrowserView() {
        if (browserViewServer.isRunning()) {
            browserViewServer.stop()
        }
        uiState.setBrowserViewUrl(null)
        onBackgroundWorkEnded()
    }

    private fun refreshTopologySummary() {
        val link = directLink?.mode
        val summary = when {
            activeSettings.overBluetooth -> "Bluetooth, stats only"
            link == ConnectivityMode.WIFI_DIRECT_AP -> "Direct link made by this phone"
            link == ConnectivityMode.COMMA_AP_SCOPED -> "Direct link over the comma's private network"
            else -> discoveryManager.detectNetworkTopologySummary()
        }
        uiState.setTopologySummary(summary)
    }

    private fun handleBrowserAction(cmd: String): String? = when (cmd) {
        "camera" -> cycleCameraMode(offerDriver = false).displayName // only the app itself may pick the driver camera
        "layout" -> cycleHudLayout().displayName
        "theme" -> cyclePathTheme().displayName
        "record" -> if (toggleRecording()) "recording" else "stopped"
        "save_loop" -> {
            saveDashcamLoopClipAsync("Browser Cockpit")
            "saving (${rollingClipBuffer.bufferedSeconds()}s)"
        }
        "bookmark" -> if (bookmarkMoment()) "marked, saving the last 20 s" else "marked"
        "snapshot" -> captureHudSnapshot()?.fileName ?: "failed"
        "preset" -> cyclePreset()?.displayName ?: "Custom"
        "preset_sunny" -> {
            applyPreset(HudPreset.SUNNYPILOT)
            HudPreset.SUNNYPILOT.displayName
        }
        "night" -> cycleNightMode().displayName
        "scale" -> cycleVideoScaleMode().displayName
        "scenario" -> cycleDemoScenario().displayName
        "audio_mode" -> cycleAudioCopilotMode().displayName
        else -> null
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
            val stillRunning = lingerJob != null
            lingerJob?.cancel()
            lingerJob = null
            val count = if (stillRunning) clientRefCount.get() else clientRefCount.incrementAndGet()
            onMain { linkManager.start() }
            followLinks()
            if (count == 1 && !stillRunning) {
                clientSinceMs = SystemClock.elapsedRealtime()
                refreshTopologySummary()
                registerNetworkCallback()
                followPhoneHeat(true)
                startConnectionLoop()
            }
        }
    }

    fun releaseClient() = releaseClient(mayLinger = true)

    private fun releaseClient(mayLinger: Boolean) {
        synchronized(lifecycleLock) {
            val count = clientRefCount.updateAndGet { (it - 1).coerceAtLeast(0) }
            if (count == 0 && !backgroundHold && hasBackgroundWork()) {
                // Recording / Browser View outlive the screens; released in onBackgroundWorkEnded().
                backgroundHold = true
                clientRefCount.set(1)
                startHoldMonitor()
                return
            }
            if (count == 0) {
                saveDrive()
                // The driver camera and the microphone stop at once. Otherwise turning the phone or a loose cable costs nothing.
                if (mayLinger && !listening && activeSettings.run { cameraMode != CameraMode.DRIVER && !demoMode }) {
                    clientRefCount.set(1)
                    lingerJob?.cancel()
                    lingerJob = scope.launch {
                        delay(LINGER_MS)
                        synchronized(lifecycleLock) {
                            if (!isActive) return@launch // a screen came back
                            lingerJob = null
                            releaseClient(mayLinger = false)
                        }
                    }
                    uiState.notifyNow() // the home screen widget stops saying "Live" now, in case Android ends the app
                    return
                }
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
            hudSize = settings.hudSize,
            driverSide = settings.driverSide,
            statsOnly = isVideoOff(settings),
            phoneHot = resting == VideoRest.State.HOT && !settings.statsOnly && !settings.demoMode,
            overBluetooth = settings.overBluetooth && !settings.demoMode,
        )
    }

    private fun applyTelemetry(message: String, overBluetooth: Boolean = false) {
        telemetryMsgCount.incrementAndGet()
        lastDataMs = SystemClock.elapsedRealtime()
        if (watchdog.onData()) {
            uiState.setTelemetryStale(false)
            logStatus("Telemetry stream resumed")
        }
        val updated = adapter.apply(uiState, message)
        updateFpsWindow()
        // Only the driving model's message counts as an update, and Bluetooth does not carry it
        if (updated || overBluetooth) {
            val snap = uiState.snapshot()
            if (alertsLost.onData()) announceAlerts(lost = false)
            commaNearlyTooHot = snap.maxTempC >= COMMA_NEARLY_TOO_HOT_C
            evaluateAutoCameraSwitch(snap)
            trackDriveInsightsAndParkedLocation(snap)
        }
    }

    private fun markConnected() {
        driveEndJob?.cancel()
        driveEndJob = null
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

    private fun trackDriveInsightsAndParkedLocation(snap: OpenpilotUiSnapshot) {
        if (activeSettings.demoMode) return
        if (snap.phase != ConnectionPhase.CONNECTED) return
        val now = System.currentTimeMillis()

        // The timer of scheduleDriveEnd() stands still while the phone sleeps
        val elapsedMs = SystemClock.elapsedRealtime()
        if (elapsedMs - lastDriveDataMs.getAndSet(elapsedMs) > DRIVE_END_GRACE_MS) {
            endDrive()
            autoRecordSuppressed = false
        }

        // Track standstill timer for intersection wait & green-light wait awareness
        if (snap.vEgo < 0.35 && (snap.standstill || snap.gearShifter == "drive" || snap.gearShifter == "unknown")) {
            val startedAt = standstillStartMs.get()
            if (startedAt == 0L) {
                standstillStartMs.compareAndSet(0L, now)
                uiState.updateStandstillDuration(0)
            } else {
                uiState.updateStandstillDuration(((now - startedAt) / 1000L).toInt())
            }
        } else {
            if (standstillStartMs.getAndSet(0L) != 0L) {
                uiState.updateStandstillDuration(0)
            }
        }

        // Update ride comfort scorer smoothly
        val liveComfort = comfortScorer.ingest(
            vEgoMs = snap.vEgo,
            longAccelMs2 = snap.effectiveAccelMs2,
            latAccelMs2 = snap.latAccelGot,
            steerRateDegS = snap.steeringRateDeg,
            lateralSaturated = snap.lateralSaturated,
            nowMs = now,
        )
        uiState.updateComfortMetrics(liveComfort, comfortScorer.gradeLabel(liveComfort))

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
                    madsLatOnly = snap.isMadsLatOnly,
                    comfortScore = comfortScorer.sessionAverageScore(),
                    drivingModel = snap.activeDrivingModelLabel,
                    forkName = if (snap.sunnypilotDetected) "sunnypilot" else "openpilot",
                )
                uiState.updateLiveTrip(driveInsights.currentTripMetrics())
            }
        }

        evaluateSafetyAndEvents(snap, isDemo = false, nowMs = now)

        if (activeSettings.vehicleLocationEnabled && snap.gpsFix) {
            if (snap.vEgo > 0.8) {
                tripRouteStore.recordPoint(
                    lat = snap.gpsLat,
                    lon = snap.gpsLon,
                    speedMs = snap.vEgo,
                    engaged = snap.isEngaged,
                    madsOnly = snap.isMadsLatOnly,
                    nowMs = now,
                )
            }
            val minInterval = if (snap.vEgo < 0.8) 3_000L else 10_000L
            val prevSave = lastParkedSaveMs.get()
            if (now - prevSave >= minInterval) {
                lastParkedSaveMs.set(now)
                settingsRepo.saveParkedLocation(
                    ai.comma.auto.service.ParkedLocation(
                        latitude = snap.gpsLat,
                        longitude = snap.gpsLon,
                        timestampMs = now,
                        moving = snap.vEgo >= 0.8,
                    ),
                )
            }
        }

        if (activeSettings.autoRecordOnDrive &&
            snap.vEgo >= 2.0 &&
            snap.isEngaged &&
            !autoRecordSuppressed &&
            lingerJob == null &&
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
        val copilotMode = activeSettings.audioCopilotMode
        val inCall by lazy { alertAudio.inCall }
        val audible by lazy {
            val soundMode = if (copilotMode == AudioCopilotMode.OFF && activeSettings.audioSafetyChimes) AudioCopilotMode.CHIMES else copilotMode
            audibleCues(soundMode, inCall, activeSettings.spokenNavGuidance)
        }
        val cues = safetyAudio.evaluate(snap, { audible }, nowMs)
        uiState.setLeadDeparting(safetyAudio.isLeadDeparting(nowMs))
        if (SafetyCue.LEAD_DEPARTED in cues) {
            uiState.showHudToast("LEAD MOVING \u25B2", accentColor = 0xFF0DF87A.toInt(), durationMs = 2_500L, nowMs = nowMs)
            logStatus("Lead vehicle moving ahead")
        }
        if (SafetyCue.GREEN_LIGHT in cues) {
            uiState.showHudToast("GREEN LIGHT \u25B2", accentColor = 0xFF0DF87A.toInt(), durationMs = 2_500L, nowMs = nowMs)
            logStatus("Green light detected ahead")
        }

        if (cues.isNotEmpty()) {
            spokenPhrase(cues, audible, copilotMode, inCall, activeSettings.spokenNavGuidance, snap)
                ?.let { navSpeechEngine.speakAlert(it, enabled = true, nowMs = nowMs) }
        }
        if (isDemo) return

        if (eventDetector.commaBookmarked(snap, nowMs)) bookmarkMoment("Marked on the comma")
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
            if (activeSettings.dashcamLoopBuffer &&
                (ev.type == DriveEventType.CRITICAL_ALERT || ev.type == DriveEventType.HARD_BRAKE)
            ) {
                val prevAuto = lastLoopAutoSaveMs.get()
                if (nowMs - prevAuto >= 20_000L && lastLoopAutoSaveMs.compareAndSet(prevAuto, nowMs)) {
                    saveDashcamLoopClipAsync("Auto: ${ev.title}", automatic = true)
                }
            }
            logStatus("Event: ${ev.title}")
        }
    }

    private fun startConnectionLoop() {
        scope.launch(Dispatchers.IO) {
            refreshTopologySummary()
        }
        val settings = activeSettings
        if (settings.dashcamLoopBuffer) {
            syncDashcamLoopJob()
        }
        if (usesBluetooth) {
            CommaForegroundService.startForLink(appContext) // if Android refuses, it works while the app is open
        } else if (CommaForegroundService.holdsLink && !needsLinkService) {
            CommaForegroundService.sync(appContext, videoRecorder.isRecording(), browserViewServer.currentUrl())
        }
        if (settings.demoMode) {
            latestVideoBitmap.set(null)
            webRtcClient.close()
            adapter.reset()
            watchdog.reset()
            eventDetector.reset()
            safetyAudio.reset()
            comfortScorer.reset()
            standstillStartMs.set(0L)
            driveEndJob?.cancel()
            driveEndJob = null
            endDrive()
            forgetLostAlerts()
            uiState.resetTelemetry()
            otherTelemetryShown = true
            simulator.start(scope, settings.demoScenario)
            return
        }

        simulator.stop()
        connectProblem = null
        if (otherTelemetryShown) uiState.resetTelemetry()
        otherTelemetryShown = settings.overBluetooth
        watchdog.reset()
        val epoch = sessionEpoch.incrementAndGet()
        connectionLoopJob?.cancel()
        connectionLoopJob = scope.launch {
            var retryAttempt = 0
            var emptySearches = 0
            var lastSweepMs = 0L
            var searchedFrom: String? = null
            while (isActive && epoch == sessionEpoch.get() && clientRefCount.get() > 0 && !activeSettings.demoMode) {
                val pauseRemaining = takeoverPauseUntilMs.get() - System.currentTimeMillis()
                if (pauseRemaining > 0L) {
                    delay(minOf(pauseRemaining, TAKEOVER_PAUSE_MS))
                    takeoverPauseUntilMs.set(0L)
                    continue
                }

                val cfg = activeSettings
                adapter.reset()
                watchdog.beginSession()
                eventDetector.reset()
                safetyAudio.reset()
                latestVideoBitmap.set(null)
                lastInsightSampleMs.set(0L)

                if (cfg.overBluetooth) {
                    if (runBluetoothSession(epoch)) {
                        retryAttempt = 0
                    } else {
                        // A comma without Bluetooth must not keep the radio that carries calls and music busy all drive
                        val rest = ++retryAttempt > 4 && connectProblem == ConnectProblem.NOT_FOUND
                        delay(if (rest) 60_000L else minOf(retryAttempt, 4) * 2_000L)
                    }
                    continue
                }

                val lanAddress = discoveryManager.selectBestLanIpv4()
                if (lanAddress != searchedFrom) emptySearches = 0 // Android does not report a hotspot as a new network
                searchedFrom = lanAddress
                val sweep = isSweepDue(emptySearches, SystemClock.elapsedRealtime() - lastSweepMs)
                if (sweep) lastSweepMs = SystemClock.elapsedRealtime()
                val target = resolveTargetHost(cfg, sweep)
                if (target == null) {
                    emptySearches++
                    connectProblem = whyNotFound(cfg)
                    uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, port = cfg.port)
                    logStatus("comma device not found on LAN; retrying in 4s...")
                    delay(4_000L)
                    continue
                }
                emptySearches = 0
                val (targetHost, targetPort) = target

                uiState.setConnectionState(
                    phase = ConnectionPhase.CONNECTING,
                    connected = false,
                    host = targetHost,
                    port = targetPort,
                )

                val latestPermissions = apiClient.fetchPermissions(targetHost, targetPort)
                synchronized(lifecycleLock) {
                    if (!isActive || epoch != sessionEpoch.get()) return@launch
                    latestPermissions?.let { applyPermissions(it) }
                }
                val streamType = uiState.snapshot().streamType
                val includeVideo = !isVideoOff()
                val connectSucceeded = try {
                    webRtcClient.connect(
                        host = targetHost,
                        port = targetPort,
                        camera = streamType.wireName,
                        includeVideo = includeVideo,
                        includeMicrophone = listening,
                        overWifiDirect = directLink?.mode == ConnectivityMode.WIFI_DIRECT_AP,
                    )
                    if (targetHost != linkHost) {
                        synchronized(settingsLock) {
                            activeSettings = settingsRepo.update { it.copy(lastKnownHost = targetHost) }
                        }
                    }
                    watchdog.connected()
                    connectProblem = null
                    true
                } catch (e: Exception) {
                    // Superseded while connecting: a newer session owns the client, so leave it alone.
                    if (!isActive || epoch != sessionEpoch.get()) return@launch
                    connectProblem = if ((e as? WebrtcdException)?.isKeyProblem == true) {
                        ConnectProblem.ACCESS_KEY
                    } else if (commaNearlyTooHot && apiClient.isRefused(targetHost, targetPort)) {
                        ConnectProblem.HOT
                    } else {
                        ConnectProblem.NO_ANSWER
                    }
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
                        if (hasStalled()) {
                            scheduleDriveEnd() // closing here silences the callback that would do it
                            webRtcClient.close()
                            break
                        }
                        if (restOrShowVideo(epoch)) return@launch
                    } else if (System.currentTimeMillis() - handshakeStartedMs >= CONNECT_HANDSHAKE_TIMEOUT_MS) {
                        logStatus("WebRTC ICE handshake timed out — reconnecting...")
                        scheduleDriveEnd()
                        webRtcClient.close()
                        break
                    }
                }
            }
        }
    }

    /** A closed port at the address of the comma means that it is there, but not streaming. */
    private suspend fun whyNotFound(settings: CommaSettings): ConnectProblem {
        // While a direct link is chosen, a hotspot is not what is missing
        val onSharedNetwork = directLink == null && !settings.connectivityMode.isDirectLink
        if (onSharedNetwork && discoveryManager.selectBestLanIpv4() == null) return ConnectProblem.NO_NETWORK
        val known = if (directLink != null) linkHost else settings.lastKnownHost.takeIf { isOnSharedNetwork(it) }
        return when {
            known.isNullOrBlank() || !apiClient.isRefused(known, settings.port) -> ConnectProblem.NOT_FOUND
            commaNearlyTooHot -> ConnectProblem.HOT
            else -> ConnectProblem.NO_ANSWER
        }
    }

    /** Shows that data is late, and returns true once the session has to start again. */
    private fun hasStalled(): Boolean {
        when (watchdog.check()) {
            WatchdogAction.STALE -> {
                uiState.setTelemetryStale(true)
                logStatus("Telemetry paused — waiting for cereal data...")
            }
            WatchdogAction.RESTART -> {
                logStatus("Telemetry stalled — restarting the session...")
                return true
            }
            WatchdogAction.NONE -> Unit
        }
        return false
    }

    /** One Bluetooth session, from the search to its end. Returns true when stats had arrived. */
    private suspend fun runBluetoothSession(epoch: Int): Boolean = coroutineScope {
        fun isCurrent() = isActive && epoch == sessionEpoch.get()
        synchronized(lifecycleLock) {
            if (!isCurrent()) return@coroutineScope false
            applyPermissions(WebrtcdApiClient.DevicePermissions()) // no driver camera, no microphone
        }
        uiState.resetTelemetry()
        uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, host = "")
        logStatus("Looking for the comma over Bluetooth")
        val session = async {
            bluetooth.run(
                activeSettings.accessKey,
                onFound = { if (isCurrent()) uiState.setConnectionState(ConnectionPhase.CONNECTING, connected = false, host = "") },
                onMessage = { message ->
                    if (isCurrent()) {
                        applyTelemetry(message, overBluetooth = true)
                        if (uiState.snapshot().phase != ConnectionPhase.CONNECTED) {
                            connectProblem = null
                            markConnected()
                        }
                    }
                },
            )
        }
        while (withTimeoutOrNull(500L) { session.join() } == null) {
            if (uiState.snapshot().phase == ConnectionPhase.CONNECTED && hasStalled()) session.cancelAndJoin()
        }
        val problem = if (session.isCancelled) null else session.await()
        if (isCurrent()) {
            connectProblem = problem
            uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
            logStatus(if (problem == null) "Bluetooth connection ended" else "No stats over Bluetooth ($problem)")
            if (problem == null) scheduleDriveEnd()
        }
        problem == null
    }

    private suspend fun resolveTargetHost(settings: CommaSettings, sweep: Boolean): Pair<String, Int>? {
        directLink?.let { link ->
            uiState.setConnectionState(ConnectionPhase.DISCOVERING, connected = false, port = settings.port)
            logStatus("Looking for the comma on the direct link")
            val found = discoveryManager.discoverOnLink(link, settings.port, linkHost)
            if (found != null) {
                linkHost = found.host
                return found.host to settings.port
            }
            // On the comma's private network nothing else can be reached. Next to the phone-made link everything still can.
            if (link.network != null) return null
        }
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
            sweep = sweep,
            onProgress = { msg -> logStatus(msg) },
        )
        val locked = discovered?.takeIf { it.source == "locked" }
        if (discovered != null && locked == null) {
            logStatus("Found ${discovered.displayName} via ${discovered.source}")
            return discovered.host to settings.port
        }

        if (settings.fallbackToSavedHosts) {
            val savedHosts = settingsRepo.getSavedHosts()
            for (h in savedHosts) {
                if (probeClient.probeWebrtcdAsync(h.host, h.port, timeoutMs = 1200)) {
                    logStatus("Connected via saved host ${h.host}:${h.port}")
                    return h.host to h.port
                }
            }
        }
        return locked?.let { it.host to settings.port }
    }

    private fun scheduleReconnect(reason: String) {
        if (activeSettings.demoMode || clientRefCount.get() <= 0) return
        uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
        logStatus("$reason — scheduling reconnect")
        // Called from WebRTC callbacks: reconnecting disposes the PeerConnection, which must not
        // happen on its own callback thread. A stale epoch means someone already reconnected.
        val epoch = sessionEpoch.get()
        scope.launch {
            synchronized(lifecycleLock) {
                if (epoch == sessionEpoch.get()) reconnectNow()
            }
        }
    }

    private fun evaluateAutoCameraSwitch(snap: OpenpilotUiSnapshot) {
        if (snap.cameraMode != CameraMode.AUTO) return
        // Claiming a camera the video is not using would draw the lane lines for the wrong lens.
        if (!activeSettings.demoMode && (isVideoOff() || !apiClient.canSwitchCamera)) return

        val desired = when {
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
        dashcamLoopJob?.cancel()
        dashcamLoopJob = null
        simulator.stop()
        latestVideoBitmap.set(null)
        webRtcClient.close()
        scheduleDriveEnd()
        eventDetector.reset()
        safetyAudio.reset()
        navSpeechEngine.reset()
        standstillStartMs.set(0L)
        uiState.updateStandstillDuration(0)
        uiState.updateDashcamBufferSec(rollingClipBuffer.bufferedSeconds())
        lastInsightSampleMs.set(0L)
    }

    /**
     * Reconnects are routine (newer webrtcd ends every session after five minutes), so a trip, its route
     * and an automatic recording only end once the comma has stayed away for a while.
     */
    private fun scheduleDriveEnd() {
        watchForLostAlerts() // every drop passes here
        if (driveEndJob?.isActive == true) return
        driveEndJob = scope.launch {
            delay(DRIVE_END_GRACE_MS)
            endDrive()
            autoRecordSuppressed = false
        }
    }

    /** While Maps covers the app, silence would otherwise sound like all is well. */
    private fun watchForLostAlerts() {
        if (!alertsLost.onLost(moving = uiState.snapshot().vEgo > WALKING_MS, nowMs = SystemClock.elapsedRealtime())) return
        alertsLostJob?.cancel()
        alertsLostJob = scope.launch {
            do {
                delay(AlertsLostTimer.AFTER_MS + 100L) // a little longer, because the two clocks may differ
                val wanted = clientRefCount.get() > 0 && activeSettings.run { !demoMode && audioCopilotMode != AudioCopilotMode.OFF }
                if (alertsLost.isDue(SystemClock.elapsedRealtime(), wanted)) announceAlerts(lost = true)
            } while (alertsLost.isWaiting)
        }
    }

    private fun announceAlerts(lost: Boolean) {
        val mode = activeSettings.audioCopilotMode
        if (mode == AudioCopilotMode.OFF) return
        safetyAudio.playAlertsLost(lost)
        if (mode == AudioCopilotMode.VOICE_COPILOT && !alertAudio.inCall) {
            navSpeechEngine.speakAlert(appContext.getString(if (lost) R.string.say_alerts_paused else R.string.say_alerts_back), enabled = true)
        }
    }

    /** For the car view: the sound was heard a moment ago, and there is no data yet. */
    val alertsJustLost: Boolean get() = alertsLost.wasJustAnnounced(SystemClock.elapsedRealtime())

    private fun forgetLostAlerts() {
        alertsLostJob?.cancel()
        alertsLost.clear()
    }

    private fun endDrive() {
        saveDrive(ended = true)
        uiState.updateLiveTrip(LiveTripMetrics())
        comfortScorer.reset()
        safetyAudio.endDrive()
        if (autoStartedRecording && videoRecorder.isRecording()) {
            finishRecordingAsync()
        }
        autoStartedRecording = false
    }

    /** Unless it has [ended], data that comes back within [DRIVE_END_GRACE_MS] continues the same trip and route. */
    private fun saveDrive(ended: Boolean = false) {
        val trip = driveInsights.markSessionEnded(keepOpen = !ended)
        if (trip != null && activeSettings.vehicleLocationEnabled && tripRouteStore.activePointCount() >= 2) {
            tripRouteStore.finalizeTrip(
                tripId = trip.id,
                roadName = trip.roadName,
                modelName = trip.drivingModel,
                keepOpen = !ended,
            )
        } else if (ended) {
            tripRouteStore.discardActive()
        }
    }

    private fun stopEverything() {
        listening = false
        microphonePlayer.stop()
        publishCabinAccess()
        leaveDriverCamera()
        stopConnectionWorkOnly()
        saveDrive()
        onMain { linkManager.stop() }
        safetyAudio.release()
        forgetLostAlerts()
        followPhoneHeat(false)
        commaNearlyTooHot = false
        lastDataMs = 0L
        if (videoRecorder.isRecording()) {
            finishRecordingAsync()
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

    // --- Direct link ---

    private fun onMain(action: () -> Unit) {
        scope.launch(Dispatchers.Main) { action() }
    }

    private fun createLinkManager() = DirectLinkManager(
        host = object : DirectLinkManager.Host {
            override fun config(): DirectLinkManager.Config {
                val settings = activeSettings
                val mode = settings.connectivityMode.takeIf { it.isDirectLink && !settings.demoMode } ?: ConnectivityMode.AUTO_LAN
                val fromComma = mode == ConnectivityMode.COMMA_AP_SCOPED
                val network = PrivateNetwork.of(settings.commaApSsid, settings.commaApPassphrase)
                return DirectLinkManager.Config(
                    mode = mode,
                    name = if (fromComma) network?.name.orEmpty() else WifiDirectGroupController.normalizeSsid(settings.wifiDirectSsid),
                    password = if (fromComma) network?.password.orEmpty() else settings.wifiDirectPassphrase,
                    permissionGranted = linkPermissions(mode).all {
                        appContext.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
                    },
                    sdk = Build.VERSION.SDK_INT,
                )
            }

            /** Reaching the comma over the internet does not count: that would use mobile data for the whole drive. */
            override fun isConnected(): Boolean {
                val snap = uiState.snapshot()
                return snap.isConnected && !snap.telemetryStale && snap.activeHost?.let { discoveryManager.isSameSubnet24(it) } == true
            }

            override fun isStreaming(): Boolean = isStreamingOverLink()

            override fun isMoving(): Boolean = isCarMoving()

            override var wirelessTestPassed by settingsRepo::wirelessLinkTestPassed
            override var approvedNetwork by settingsRepo::approvedCommaAp
            override var declinedSessions by settingsRepo::commaApDeclines
            private var logged = 0

            override fun onStatus(status: LinkStatus) {
                val text = when {
                    status.link != null -> R.string.link_ready
                    status.starting -> R.string.link_starting
                    else -> status.reason?.label ?: return
                }
                if (text == logged) return // something else about the link changed
                logged = text
                logStatus(appContext.getString(R.string.link_log_fmt, appContext.getString(text)))
            }

            override fun onLink(link: DirectLink?) {
                directLink = link
                linkHost = null
                sockets.network = link?.network
                apiClient.dropConnections()
                scope.launch { refreshTopologySummary() }
                reconnectNow()
            }

            override fun onUndo() {
                settingsRepo.linkUndoPending = true
                synchronized(settingsLock) {
                    activeSettings = settingsRepo.update { it.copy(connectivityMode = ConnectivityMode.AUTO_LAN) }
                }
                logStatus(appContext.getString(R.string.link_undo_title))
            }
        },
        makers = mapOf(
            ConnectivityMode.WIFI_DIRECT_AP to WifiDirectGroupController(appContext),
            ConnectivityMode.COMMA_AP_SCOPED to CommaApConnector(appContext),
        ),
        service = object : LinkService {
            override val running: Boolean get() = linkWantsService && CommaForegroundService.holdsLink

            override fun start(): Boolean {
                linkWantsService = true
                return CommaForegroundService.startForLink(appContext).also { if (!it) linkWantsService = false }
            }

            override fun stop() {
                linkWantsService = false
                CommaForegroundService.sync(appContext, videoRecorder.isRecording(), browserViewServer.currentUrl())
            }
        },
        clock = SystemClock::elapsedRealtime,
    )

    /** Watches Android Auto and the phone's network for as long as a direct link is chosen, and tidies up after it. */
    private fun followLinks() {
        if (!activeSettings.connectivityMode.isDirectLink && directLink == null) return
        onMain {
            if (linkJob?.isActive == true) return@onMain
            linkJob = scope.launch(Dispatchers.Main) {
                val car = CarConnection(appContext).type
                val observer = Observer<Int> { linkManager.onProjection(it == CarConnection.CONNECTION_TYPE_PROJECTION) }
                linkManager.forgetCar()
                car.observeForever(observer)
                try {
                    while (!linkManager.idle) {
                        linkManager.tick(withContext(Dispatchers.IO) { discoveryManager.interfacesInUse() })
                        delay(LINK_TICK_MS)
                    }
                } finally {
                    car.removeObserver(observer)
                }
            }
        }
    }

    fun linkStatus(): LinkStatus = linkManager.status

    /** Data arrives from the comma over the direct link, not over another network both share. */
    fun isStreamingOverLink(): Boolean {
        val snap = uiState.snapshot()
        val host = linkHost ?: return false
        return snap.phase == ConnectionPhase.CONNECTED && !snap.telemetryStale && snap.activeHost == host
    }

    fun isOnUsbCable(host: String): Boolean = discoveryManager.isOnUsbCable(host)

    fun isOnHotspot(host: String): Boolean = discoveryManager.isOnHotspot(host)

    fun isOnSharedNetwork(host: String): Boolean = discoveryManager.isSameSubnet24(host)

    /** Only known while the comma is connected. */
    fun isCarMoving(): Boolean {
        val snap = uiState.snapshot()
        return snap.phase == ConnectionPhase.CONNECTED && snap.vEgo > WALKING_MS
    }

    /** Only the setup screen calls this, and only after the user asked for the link. */
    fun setLinkSetup(on: Boolean) {
        linkManager.setSetup(on)
        followLinks()
    }

    fun startWirelessLinkTest() = linkManager.startWirelessTest()

    fun finishWirelessLinkTest(smooth: Boolean) = linkManager.finishWirelessTest(smooth)

    /** The first time, the phone-made link gets a name and password no other phone has. */
    fun chooseConnection(mode: ConnectivityMode) {
        updateSettings {
            val chosen = it.copy(connectivityMode = mode)
            if (mode != ConnectivityMode.WIFI_DIRECT_AP || it.wifiDirectPassphrase.isNotBlank()) return@updateSettings chosen
            chosen.copy(
                wifiDirectSsid = CommaSettings.DEFAULT_WIFI_DIRECT_SSID + "-" + CommaSettingsRepository.randomText(4),
                wifiDirectPassphrase = CommaSettingsRepository.randomText(LINK_PASSWORD_LENGTH),
            )
        }
    }

    /**
     * Saves what the comma said or its code held, and connects that way from now on. Joining is left to the setup
     * screen. Phones that cannot join it keep their way to connect. Returns false for those.
     */
    fun usePrivateNetwork(network: PrivateNetwork): Boolean {
        val canJoin = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (canJoin) {
            updateSettings {
                it.copy(
                    commaApSsid = network.name,
                    commaApPassphrase = network.password,
                    connectivityMode = ConnectivityMode.COMMA_AP_SCOPED,
                )
            }
        }
        return canJoin
    }

    /** The comma's private network joined by [CommaApConnector]; [DirectLinkManager] reconnects for that one itself. */
    private fun Network.isOnlyForThisApp(): Boolean {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val capabilities = manager?.getNetworkCapabilities(this) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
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
        private const val WALKING_MS = 1.0
        private const val COMMA_NEARLY_TOO_HOT_C = 88.0 // the script stops at 90 °C
        private const val LINK_TICK_MS = 1_000L
        private const val LINK_PASSWORD_LENGTH = 12
        private const val TAKEOVER_PAUSE_MS = 15_000L
        private const val CONNECT_HANDSHAKE_TIMEOUT_MS = 15_000L
        private const val DRIVE_END_GRACE_MS = 2L * 60L * 1000L
        private const val LINGER_MS = 5_000L
        private const val VIDEO_FRESH_MS = 3_000L
        private const val HOLD_CHECK_INTERVAL_MS = 30_000L
        private const val HOLD_IDLE_TIMEOUT_MS = 10L * 60L * 1000L

        /** Trying every address of the network over and over heats the phone, so after a few searches only once a minute. */
        internal fun isSweepDue(emptySearches: Int, sinceSweepMs: Long): Boolean =
            emptySearches < 5 || sinceSweepMs >= 60_000L

        private val LOG_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
    }
}
