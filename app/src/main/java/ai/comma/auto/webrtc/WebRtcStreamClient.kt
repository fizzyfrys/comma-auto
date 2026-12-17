package ai.comma.auto.webrtc

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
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

interface WebRtcListener {
    fun onVideoBitmap(bitmap: Bitmap)
    fun onTelemetryMessage(message: String)
    fun onPeerConnectionState(state: PeerConnection.PeerConnectionState)
    fun onStatusLog(message: String)
}

class WebRtcStreamClient(
    private val context: Context,
    private val apiClient: WebrtcdApiClient = WebrtcdApiClient(),
    private val listener: WebRtcListener,
) {
    private val converter = I420BitmapConverter()
    private val connectGeneration = AtomicInteger(0)
    private val lock = Any()

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var attachedVideoTrack: VideoTrack? = null

    private val videoSink = VideoSink { frame: VideoFrame ->
        val bitmap = converter.convert(frame)
        if (bitmap != null) {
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
    ) = withContext(Dispatchers.IO) {
        val gen = connectGeneration.incrementAndGet()
        closeInternal()
        if (gen != connectGeneration.get()) return@withContext

        val pcFactory = ensureFactory()
        val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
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
                        attachVideoTrack(track)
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
                        attachVideoTrack(track)
                    }
                }
                override fun onTrack(transceiver: RtpTransceiver) {
                    val track = transceiver.receiver.track() as? VideoTrack
                    if (track != null && gen == connectGeneration.get()) {
                        attachVideoTrack(track)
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

        val dcInit = DataChannel.Init()
        val dc = pc.createDataChannel("data", dcInit)
        if (dc != null) {
            setupDataChannel(dc, gen)
        }

        pc.addTransceiver(
            MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY),
        )

        listener.onStatusLog("Creating WebRTC offer ($camera)...")
        val rawOffer = pc.awaitCreateOffer()
        if (gen != connectGeneration.get()) return@withContext

        val h264Offer = SessionDescription(rawOffer.type, SdpUtils.preferH264(rawOffer.description))
        pc.awaitSetLocalDescription(h264Offer)
        if (gen != connectGeneration.get()) return@withContext

        listener.onStatusLog("Signaling http://$host:$port/stream...")
        val answer = apiClient.postStream(
            host = host,
            port = port,
            offerSdp = h264Offer.description,
            camera = camera,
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
    }

    fun isDataChannelOpen(): Boolean {
        val dc = synchronized(lock) { dataChannel } ?: return false
        return dc.state() == DataChannel.State.OPEN
    }

    fun switchCamera(camera: String): Boolean {
        val payload = JSONObject().apply {
            put("type", "livestreamCameraSwitch")
            put("data", camera)
        }.toString()
        return sendDataChannelJson(payload)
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

    private fun attachVideoTrack(track: VideoTrack) {
        synchronized(lock) {
            if (attachedVideoTrack === track) return
            attachedVideoTrack?.removeSink(videoSink)
            attachedVideoTrack = track
            track.setEnabled(true)
            track.addSink(videoSink)
        }
    }

    private fun setupDataChannel(channel: DataChannel, gen: Int) {
        synchronized(lock) {
            dataChannel = channel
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
        val pc: PeerConnection?
        val dc: DataChannel?
        val track: VideoTrack?
        synchronized(lock) {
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
        return deferred.await()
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
        deferred.await()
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
        deferred.await()
    }

    companion object {
        private val webrtcInitialized = AtomicBoolean(false)

        private fun ensureWebRtcInitialized(appContext: Context) {
            if (webrtcInitialized.compareAndSet(false, true)) {
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(appContext)
                        .setEnableInternalTracer(false)
                        .createInitializationOptions(),
                )
            }
        }
    }
}
