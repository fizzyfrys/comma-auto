package ai.comma.auto.webrtc

import ai.comma.auto.model.WebRtcLinkStats
import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.NetworkMonitor
import org.webrtc.NetworkMonitorAutoDetect
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStatsReport
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

class WebRtcStatsParser {
    private val lock = Any()
    private var prevVideoBytes: Long = -1L
    private var prevTimestampMs: Long = -1L

    fun reset() {
        synchronized(lock) {
            prevVideoBytes = -1L
            prevTimestampMs = -1L
        }
    }

    fun parse(report: RTCStatsReport, nowMs: Long = System.currentTimeMillis()): WebRtcLinkStats {
        val entries = report.statsMap.values.map { stats -> stats.type to stats.members }
        return parseMaps(entries, nowMs)
    }

    internal fun parseMaps(
        stats: Collection<Pair<String, Map<String, Any>>>,
        nowMs: Long,
    ): WebRtcLinkStats = synchronized(lock) {
        var rttMs = -1
        var bytesReceived = -1L
        var packetsLost = 0L
        var jitterMs = 0

        for ((type, members) in stats) {
            if (type == "candidate-pair") {
                val state = members["state"]?.toString().orEmpty()
                val nominated = members["nominated"] as? Boolean ?: false
                if (state == "succeeded" || nominated) {
                    val rttSec = (members["currentRoundTripTime"] as? Number)?.toDouble()
                    if (rttSec != null && rttSec.isFinite() && rttSec >= 0.0) {
                        rttMs = (rttSec * 1000.0).roundToInt().coerceAtLeast(0)
                    }
                }
            } else if (type == "inbound-rtp") {
                val kind = (members["kind"] ?: members["mediaType"])?.toString().orEmpty()
                if (kind == "video") {
                    val bytes = (members["bytesReceived"] as? Number)?.toLong() ?: -1L
                    if (bytes >= 0L) bytesReceived = bytes
                    packetsLost = (members["packetsLost"] as? Number)?.toLong() ?: 0L
                    val jitterSec = (members["jitter"] as? Number)?.toDouble() ?: 0.0
                    if (jitterSec.isFinite() && jitterSec >= 0.0) {
                        jitterMs = (jitterSec * 1000.0).roundToInt().coerceAtLeast(0)
                    }
                }
            }
        }

        var bitrateKbps = 0
        if (bytesReceived >= 0L) {
            if (prevVideoBytes in 0L..bytesReceived && nowMs > prevTimestampMs && prevTimestampMs > 0L) {
                val deltaBytes = bytesReceived - prevVideoBytes
                val deltaMs = (nowMs - prevTimestampMs).coerceAtLeast(1L)
                bitrateKbps = ((deltaBytes * 8.0) / deltaMs.toDouble()).roundToInt().coerceAtLeast(0)
            }
            prevVideoBytes = bytesReceived
            prevTimestampMs = nowMs
        }

        WebRtcLinkStats(
            rttMs = rttMs,
            videoBitrateKbps = bitrateKbps,
            packetsLost = packetsLost,
            jitterMs = jitterMs,
        )
    }
}

interface WebRtcListener {
    /** Asked for every frame. When this returns true the costly conversion to a picture is left out. */
    fun skipVideoFrame(): Boolean
    fun onVideoBitmap(bitmap: Bitmap)
    fun onTelemetryMessage(message: String)
    fun onPeerConnectionState(state: PeerConnection.PeerConnectionState)
    fun onStatusLog(message: String)
}

/** webrtcd reads `payload["data"]["camera"]`; a bare string is rejected and the switch is ignored. */
internal fun cameraSwitchPayload(camera: String): String = JSONObject().apply {
    put("type", "livestreamCameraSwitch")
    put("data", JSONObject().put("camera", camera))
}.toString()

class WebRtcStreamClient(
    private val context: Context,
    private val apiClient: WebrtcdApiClient = WebrtcdApiClient(),
    private val listener: WebRtcListener,
) {
    private val converter = I420BitmapConverter()
    private val statsParser = WebRtcStatsParser()
    private val connectGeneration = AtomicInteger(0)
    private val lock = Any()

    @Volatile
    private var activeVideoGen: Int = 0

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var attachedVideoTrack: VideoTrack? = null

    private val videoSink = VideoSink { frame: VideoFrame ->
        if (activeVideoGen != connectGeneration.get() || listener.skipVideoFrame()) return@VideoSink
        val bitmap = converter.convert(frame)
        if (bitmap != null && activeVideoGen == connectGeneration.get()) {
            listener.onVideoBitmap(bitmap)
        }
    }

    private fun ensureFactory(): PeerConnectionFactory {
        synchronized(lock) {
            factory?.let { return it }

            ensureWebRtcInitialized(context.applicationContext)
            val egl = EglBase.create()
            eglBase = egl

            val decoderFactory = DefaultVideoDecoderFactory(egl.eglBaseContext)
            val encoderFactory = DefaultVideoEncoderFactory(egl.eglBaseContext, true, true)

            val created = PeerConnectionFactory.builder()
                .setVideoDecoderFactory(decoderFactory)
                .setVideoEncoderFactory(encoderFactory)
                .createPeerConnectionFactory()

            factory = created
            return created
        }
    }

    suspend fun connect(
        host: String,
        port: Int = WebrtcdApiClient.DEFAULT_PORT,
        camera: String = "road",
        includeVideo: Boolean = true,
        includeMicrophone: Boolean = false,
        overWifiDirect: Boolean = false,
    ) = withContext(Dispatchers.IO) {
        val gen = connectGeneration.incrementAndGet()
        closeInternal()
        if (gen != connectGeneration.get()) return@withContext

        // Read when the first connection starts watching the networks. Without it WebRTC ignores a Wi-Fi Direct group.
        NetworkMonitorAutoDetect.setIncludeWifiDirect(overWifiDirect)
        val pcFactory = ensureFactory()
        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            // Android reports the group a moment after WebRTC asks, which would be too late for a single look
            continualGatheringPolicy = if (overWifiDirect) {
                PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            } else {
                PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            }
        }

        val pc = pcFactory.createPeerConnection(
            rtcConfig,
            object : PeerConnection.Observer {
                override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) = Unit
                override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
                override fun onIceCandidate(candidate: IceCandidate) = Unit
                override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) = Unit
                override fun onAddStream(stream: MediaStream) {
                    val track = stream.videoTracks.firstOrNull()
                    if (track != null && gen == connectGeneration.get()) {
                        attachVideoTrack(track, gen)
                    }
                }
                override fun onRemoveStream(stream: MediaStream) = Unit
                override fun onDataChannel(channel: DataChannel) {
                    if (gen == connectGeneration.get()) {
                        setupDataChannel(channel, gen)
                    }
                }
                override fun onRenegotiationNeeded() = Unit
                override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {
                    val track = receiver.track() as? VideoTrack
                    if (track != null && gen == connectGeneration.get()) {
                        attachVideoTrack(track, gen)
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver) {
                    val track = transceiver.receiver.track() as? VideoTrack
                    if (track != null && gen == connectGeneration.get()) {
                        attachVideoTrack(track, gen)
                    }
                }
                override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                    if (gen == connectGeneration.get()) {
                        listener.onPeerConnectionState(newState)
                    }
                }
            },
        ) ?: throw IllegalStateException("Failed to create PeerConnection")

        synchronized(lock) {
            if (gen != connectGeneration.get()) {
                pc.close()
                pc.dispose()
                return@withContext
            }
            peerConnection = pc
        }

        try {
            val dcInit = DataChannel.Init()
            val dc = pc.createDataChannel("data", dcInit)
            if (dc != null) {
                setupDataChannel(dc, gen)
            }

            if (includeVideo) {
                pc.addTransceiver(
                    MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                    RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
                )
            }

            val streamLabel = if (includeVideo) camera else "telemetry-only"
            listener.onStatusLog("Creating WebRTC offer ($streamLabel)...")
            val rawOffer = pc.awaitCreateOffer()
            if (gen != connectGeneration.get()) return@withContext

            val offerSdp = if (includeVideo) SdpUtils.preferH264(rawOffer.description) else rawOffer.description
            val h264Offer = SessionDescription(rawOffer.type, offerSdp)
            pc.awaitSetLocalDescription(h264Offer)
            if (gen != connectGeneration.get()) return@withContext

            listener.onStatusLog("Signaling http://$host:$port/stream ($streamLabel)...")
            val answer = apiClient.postStream(
                host = host,
                port = port,
                offerSdp = h264Offer.description,
                camera = camera,
                includeVideo = includeVideo,
                servicesOut = WebrtcdApiClient.BRIDGE_SERVICES_OUT +
                    if (includeMicrophone) listOf("rawAudioData") else emptyList(),
                onServiceFallback = { msg -> listener.onStatusLog(msg) },
            )
            if (gen != connectGeneration.get()) return@withContext

            val remoteType = when (answer.type.lowercase()) {
                "offer" -> SessionDescription.Type.OFFER
                "pranswer" -> SessionDescription.Type.PRANSWER
                else -> SessionDescription.Type.ANSWER
            }
            pc.awaitSetRemoteDescription(SessionDescription(remoteType, answer.sdp))
            listener.onStatusLog("WebRTC remote SDP applied, awaiting media...")
        } catch (t: Throwable) {
            if (gen == connectGeneration.get()) {
                closeInternal()
            }
            throw t
        }
    }

    fun pollStats(onStats: (WebRtcLinkStats) -> Unit) {
        val pc = synchronized(lock) { peerConnection } ?: return
        val gen = connectGeneration.get()
        runCatching {
            pc.getStats { report ->
                if (gen == connectGeneration.get() && report != null) {
                    onStats(statsParser.parse(report))
                }
            }
        }
    }

    fun isDataChannelOpen(): Boolean {
        val dc = synchronized(lock) { dataChannel } ?: return false
        return dc.state() == DataChannel.State.OPEN
    }

    fun switchCamera(camera: String): Boolean {
        return sendDataChannelJson(cameraSwitchPayload(camera))
    }

    fun sendNavDestination(
        latitude: Double,
        longitude: Double,
        placeName: String,
        placeDetails: String = "",
    ): Boolean {
        val data = JSONObject().apply {
            put("latitude", latitude)
            put("longitude", longitude)
            put("place_name", placeName)
            put("place_details", placeDetails)
        }
        val payload = JSONObject().apply {
            put("type", "navDestination")
            put("data", data)
        }.toString()
        return sendDataChannelJson(payload)
    }

    fun clearNavDestination(): Boolean {
        val payload = JSONObject().apply {
            put("type", "navDestination")
            put("data", JSONObject.NULL)
        }.toString()
        return sendDataChannelJson(payload)
    }

    private fun sendDataChannelJson(payload: String): Boolean {
        val dc = synchronized(lock) { dataChannel } ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        val bytes = payload.toByteArray(StandardCharsets.UTF_8)
        return dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    fun close() {
        connectGeneration.incrementAndGet()
        closeInternal()
    }

    fun dispose() {
        close()
        synchronized(lock) {
            factory?.dispose()
            factory = null
            eglBase?.release()
            eglBase = null
        }
        converter.release()
    }

    private fun attachVideoTrack(track: VideoTrack, gen: Int) {
        synchronized(lock) {
            if (gen != connectGeneration.get()) return
            activeVideoGen = gen
            if (attachedVideoTrack === track) return
            attachedVideoTrack?.removeSink(videoSink)
            attachedVideoTrack = track
            track.setEnabled(true)
            track.addSink(videoSink)
        }
    }

    private fun setupDataChannel(channel: DataChannel, gen: Int) {
        val prevDc: DataChannel?
        synchronized(lock) {
            if (gen != connectGeneration.get()) return
            prevDc = if (dataChannel !== channel) dataChannel else null
            dataChannel = channel
        }
        if (prevDc != null) {
            runCatching {
                prevDc.unregisterObserver()
                prevDc.close()
                prevDc.dispose()
            }
        }
        channel.registerObserver(
            object : DataChannel.Observer {
                override fun onBufferedAmountChange(previousAmount: Long) = Unit
                override fun onStateChange() {
                    if (gen == connectGeneration.get()) {
                        listener.onStatusLog("DataChannel state: ${channel.state()}")
                    }
                }
                override fun onMessage(buffer: DataChannel.Buffer) {
                    if (gen != connectGeneration.get()) return
                    val data = buffer.data
                    val bytes = ByteArray(data.remaining())
                    data.get(bytes)
                    val text = String(bytes, StandardCharsets.UTF_8)
                    if (text.isNotEmpty()) {
                        listener.onTelemetryMessage(text)
                    }
                }
            },
        )
    }

    private fun closeInternal() {
        statsParser.reset()
        val pc: PeerConnection?
        val dc: DataChannel?
        val track: VideoTrack?
        synchronized(lock) {
            activeVideoGen = -1
            pc = peerConnection
            dc = dataChannel
            track = attachedVideoTrack
            peerConnection = null
            dataChannel = null
            attachedVideoTrack = null
        }
        try {
            track?.removeSink(videoSink)
        } catch (_: Throwable) {
        }
        try {
            dc?.unregisterObserver()
            dc?.close()
            dc?.dispose()
        } catch (_: Throwable) {
        }
        try {
            pc?.close()
            pc?.dispose()
        } catch (_: Throwable) {
        }
    }

    private suspend fun PeerConnection.awaitCreateOffer(): SessionDescription {
        val deferred = CompletableDeferred<SessionDescription>()
        createOffer(
            object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) {
                    deferred.complete(sdp)
                }
                override fun onSetSuccess() = Unit
                override fun onCreateFailure(error: String) {
                    deferred.completeExceptionally(IllegalStateException("createOffer failed: $error"))
                }
                override fun onSetFailure(error: String) = Unit
            },
            MediaConstraints(),
        )
        return withTimeout(SDP_OP_TIMEOUT_MS) { deferred.await() }
    }

    private suspend fun PeerConnection.awaitSetLocalDescription(sdp: SessionDescription) {
        val deferred = CompletableDeferred<Unit>()
        setLocalDescription(
            object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) = Unit
                override fun onSetSuccess() {
                    deferred.complete(Unit)
                }
                override fun onCreateFailure(error: String) = Unit
                override fun onSetFailure(error: String) {
                    deferred.completeExceptionally(IllegalStateException("setLocalDescription failed: $error"))
                }
            },
            sdp,
        )
        withTimeout(SDP_OP_TIMEOUT_MS) { deferred.await() }
    }

    private suspend fun PeerConnection.awaitSetRemoteDescription(sdp: SessionDescription) {
        val deferred = CompletableDeferred<Unit>()
        setRemoteDescription(
            object : SdpObserver {
                override fun onCreateSuccess(sdp: SessionDescription) = Unit
                override fun onSetSuccess() {
                    deferred.complete(Unit)
                }
                override fun onCreateFailure(error: String) = Unit
                override fun onSetFailure(error: String) {
                    deferred.completeExceptionally(IllegalStateException("setRemoteDescription failed: $error"))
                }
            },
            sdp,
        )
        withTimeout(SDP_OP_TIMEOUT_MS) { deferred.await() }
    }

    companion object {
        private const val SDP_OP_TIMEOUT_MS = 10_000L
        private val webrtcInitialized = AtomicBoolean(false)

        private fun ensureWebRtcInitialized(appContext: Context) {
            if (webrtcInitialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions(),
                )
                NetworkMonitor.getInstance().setNetworkChangeDetectorFactory(::quietNetworkMonitor)
            }
        }
    }
}
