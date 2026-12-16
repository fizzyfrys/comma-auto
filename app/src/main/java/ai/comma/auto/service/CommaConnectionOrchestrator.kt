package ai.comma.auto.service

import ai.comma.auto.discovery.CommaDiscoveryManager
import ai.comma.auto.model.CameraMode
import ai.comma.auto.model.CameraStreamType
import ai.comma.auto.model.HudLayout
import ai.comma.auto.model.NightMode
import ai.comma.auto.model.OpenpilotGeneration
import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.OpenpilotUiState
import ai.comma.auto.model.PathColorTheme
import ai.comma.auto.protocol.CerealJsonAdapter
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
 * Coordinates discovery, WebRTC video + cereal data-channel streaming, reconnection on
 * Wi-Fi/hotspot drops or vehicle restarts, speed-based camera switching, and Demo Mode.
 * Shared across both Android Auto CarAppService and the companion phone UI.
 */
class CommaConnectionOrchestrator(
    context: Context,
    val settingsRepo: CommaSettingsRepository = CommaSettingsRepository(context),
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val uiState = OpenpilotUiState()
    private val discoveryManager = CommaDiscoveryManager(appContext)
    private val simulator = DemoTelemetrySimulator(uiState)
    private val latestVideoBitmap = AtomicReference<Bitmap?>(null)

    private val adapter = CerealJsonAdapter { disconnectReason ->
        logStatus("Server disconnect: $disconnectReason")
        scheduleReconnect("Disconnected by comma ($disconnectReason)")
    }

    private val clientRefCount = AtomicInteger(0)
    private val sessionEpoch = AtomicInteger(0)
    private var connectionLoopJob: Job? = null
    private var networkCallbackRegistered = false

    private val videoFrameCount = AtomicInteger(0)
    private val telemetryMsgCount = AtomicInteger(0)
    private val fpsWindowStartMs = AtomicLong(System.currentTimeMillis())

    @Volatile
    private var activeSettings: CommaSettings = settingsRepo.load()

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
                val updated = adapter.apply(uiState, message)
                updateFpsWindow()
                if (updated) {
                    evaluateAutoCameraSwitch()
                }
            }

            override fun onPeerConnectionState(state: PeerConnection.PeerConnectionState) {
                logStatus("PeerConnection: $state")
                when (state) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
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
            if (clientRefCount.get() > 0 && !activeSettings.demoMode) {
                logStatus("Wi-Fi / network available — refreshing connection")
                reconnectNow()
            }
        }

        override fun onLost(network: Network) {
            if (clientRefCount.get() > 0 && !activeSettings.demoMode) {
                logStatus("Network lost — waiting to reconnect")
                uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
            }
        }
    }

    init {
        applySettingsToState(activeSettings)
    }

    fun currentSettings(): CommaSettings = activeSettings

    fun currentVideoBitmap(): Bitmap? = latestVideoBitmap.get()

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

    fun acquireClient() {
        val count = clientRefCount.incrementAndGet()
        if (count == 1) {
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
        )
    }

    private fun startConnectionLoop() {
        val settings = activeSettings
        if (settings.demoMode) {
            latestVideoBitmap.set(null)
            webRtcClient.close()
            adapter.reset()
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
                val cfg = activeSettings
                adapter.reset()
                latestVideoBitmap.set(null)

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
                // Monitor until PeerConnection leaves healthy states or reconnect requested
                while (isActive && epoch == sessionEpoch.get() && clientRefCount.get() > 0 && !activeSettings.demoMode) {
                    delay(1_000L)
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
        webRtcClient.close()
        latestVideoBitmap.set(null)
    }

    private fun stopEverything() {
        stopConnectionWorkOnly()
        adapter.reset()
        uiState.setConnectionState(ConnectionPhase.DISCONNECTED, connected = false)
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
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
    }
}
