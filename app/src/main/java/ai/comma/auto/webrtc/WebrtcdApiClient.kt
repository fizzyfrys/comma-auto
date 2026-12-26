package ai.comma.auto.webrtc

import android.system.ErrnoException
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.coroutines.resume

data class StreamAnswer(
    val sdp: String,
    val type: String,
)

class WebrtcdException(
    message: String,
    val isBusy: Boolean = false,
    val unknownService: String? = null,
    /** HTTP 500 with no usable detail, which is how aiohttp-era webrtcd reports any bad request. */
    val isOpaqueServerError: Boolean = false,
    /** The device wants an access key, or a different one. */
    val isKeyProblem: Boolean = false,
) : IOException(message) {
    val isUnknownService: Boolean get() = unknownService != null
}

class WebrtcdApiClient(
    private val httpClient: OkHttpClient = httpClient(),
    /** Access key shown on the comma; blank for a device that does not use one. */
    private val accessKey: () -> String = { "" },
) {
    private val sessions = ConcurrentHashMap<String, String>()

    /** Last device that asked for a key we could not satisfy; lets a scan explain a wrong key. */
    @Volatile
    var lockedHost: String? = null

    /** False for older webrtcd, which ignores camera changes until the next connection. */
    @Volatile
    var canSwitchCamera: Boolean = true
        private set

    data class DevicePermissions(val driverCamera: Boolean = false, val microphone: Boolean = false)

    /**
     * What the owner allowed with a command on the comma. Devices without our script allow nothing extra.
     * Null when the device could not be reached, which says nothing about its rules.
     */
    fun fetchPermissions(host: String, port: Int): DevicePermissions? {
        val nothing = DevicePermissions()
        if (RequestSigner.normalizeKey(accessKey()).isEmpty()) return nothing
        val quickClient = httpClient.newBuilder().callTimeout(2, TimeUnit.SECONDS).build()
        return try {
            val request = Request.Builder().url("http://${formatHostForUrl(host)}:$port/commaauto").get().build()
            val reply = send(quickClient, request)
            if (!reply.isSuccessful) return nothing
            val json = JSONObject(reply.body)
            DevicePermissions(json.optBoolean("driverCamera", false), json.optBoolean("microphone", false))
        } catch (_: IOException) {
            null
        } catch (_: Exception) {
            nothing
        }
    }

    private class Reply(val code: Int, val body: String, val session: String?, val trusted: Boolean) {
        val keyRequired: Boolean get() = session != null
        val isSuccessful: Boolean get() = code in 200..299 && trusted
    }

    private class SignedCall(val request: Request, val key: String, val nonce: String) {
        fun read(response: Response): Reply {
            val bytes = response.body?.source()?.let { source ->
                // Read before the sender is verified, so a stranger must not be able to fill the memory.
                if (source.request(MAX_REPLY_BYTES + 1)) throw IOException("Reply is too large")
                source.readByteArray()
            } ?: ByteArray(0)
            val auth = response.header(RequestSigner.HEADER)
            return Reply(
                code = response.code,
                body = bytes.toString(Charsets.UTF_8),
                session = auth?.takeIf { response.code == 401 && it.startsWith(RequestSigner.KEY_REQUIRED) }
                    ?.removePrefix(RequestSigner.KEY_REQUIRED),
                trusted = key.isEmpty() || RequestSigner.isResponseValid(key, nonce, response.code, bytes, auth),
            )
        }
    }

    private fun signed(request: Request): SignedCall {
        val key = RequestSigner.normalizeKey(accessKey())
        if (key.isEmpty()) return SignedCall(request, "", "")
        val nonce = RequestSigner.newNonce()
        val body = Buffer().also { request.body?.writeTo(it) }.readByteArray()
        val target = request.url.encodedPath + request.url.encodedQuery?.let { "?$it" }.orEmpty()
        val session = sessions[request.url.host + ":" + request.url.port].orEmpty()
        val signature = RequestSigner.signRequest(key, session, nonce, request.method, target, body)
        return SignedCall(request.newBuilder().header(RequestSigner.HEADER, "$nonce:$signature").build(), key, nonce)
    }

    private fun send(client: OkHttpClient, request: Request): Reply {
        val call = signed(request)
        val reply = client.newCall(call.request).execute().use { call.read(it) }
        if (!learnSession(request, reply)) return reply
        val retry = signed(request)
        return client.newCall(retry.request).execute().use { retry.read(it) }
    }

    /** Remembers the device's current session; true when the request is worth signing again with it. */
    private fun learnSession(request: Request, reply: Reply): Boolean {
        val session = reply.session ?: return false
        val previous = sessions.put(request.url.host + ":" + request.url.port, session)
        return previous != session && RequestSigner.normalizeKey(accessKey()).isNotEmpty()
    }

    fun postStream(
        host: String,
        port: Int = DEFAULT_PORT,
        offerSdp: String,
        camera: String = "road",
        includeVideo: Boolean = true,
        servicesOut: List<String> = BRIDGE_SERVICES_OUT,
        onServiceFallback: ((String) -> Unit)? = null,
    ): StreamAnswer {
        var services = servicesOut.toList()
        var legacyRequest = false
        for (attempt in 0..MAX_SERVICE_RETRIES) {
            try {
                val answer = postStreamAttempt(
                    host = host,
                    port = port,
                    offerSdp = offerSdp,
                    camera = camera,
                    includeVideo = includeVideo,
                    servicesOut = services,
                    legacyRequest = legacyRequest,
                )
                canSwitchCamera = !legacyRequest
                return answer
            } catch (e: WebrtcdException) {
                if (e.isOpaqueServerError && !legacyRequest) {
                    // Releases before mid-2026 (openpilot release3, sunnypilot 0.11) reject the "enabled"
                    // field and never say which service they dislike, so ask /schema about each one.
                    onServiceFallback?.invoke("webrtcd is an older version — retrying with its request format")
                    legacyRequest = true
                    services = supportedServices(host, port, services)
                    continue
                }
                val unknown = e.unknownService
                val next = servicesWithout(services, unknown)
                if (!e.isUnknownService || next == null || attempt >= MAX_SERVICE_RETRIES) {
                    throw e
                }
                val legacy = LEGACY_SERVICE_NAMES[unknown]
                if (legacy != null && next.contains(legacy)) {
                    onServiceFallback?.invoke("webrtcd fallback: $unknown -> $legacy")
                } else {
                    onServiceFallback?.invoke("webrtcd dropped unsupported service: $unknown")
                }
                services = next
            }
        }
        throw WebrtcdException("Exceeded max service negotiation retries")
    }

    private fun postStreamAttempt(
        host: String,
        port: Int,
        offerSdp: String,
        camera: String,
        includeVideo: Boolean,
        servicesOut: List<String>,
        legacyRequest: Boolean,
    ): StreamAnswer {
        val urlHost = formatHostForUrl(host)
        val payload = JSONObject().apply {
            put("sdp", offerSdp)
            put("cameras", if (includeVideo) JSONArray(listOf(camera)) else JSONArray())
            put("bridge_services_in", JSONArray())
            put("bridge_services_out", JSONArray(servicesOut))
            if (!legacyRequest) put("enabled", true)
        }

        val request = Request.Builder()
            .url("http://$urlHost:$port/stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val reply = send(httpClient, request)
        if (reply.keyRequired) throw WebrtcdException(accessKeyProblem(), isKeyProblem = true)
        if (!reply.trusted) throw WebrtcdException(UNTRUSTED_DEVICE)
        return parseStreamResponse(reply.code, reply.body)
    }

    /** Keeps the services this webrtcd knows, swapping in the pre-rename name where only that exists. */
    private fun supportedServices(host: String, port: Int, services: List<String>): List<String> {
        val supported = services.mapNotNull { name ->
            listOfNotNull(name, LEGACY_SERVICE_NAMES[name]).firstOrNull { isServiceKnown(host, port, it) }
        }.distinct()
        return supported.ifEmpty { services }
    }

    private fun isServiceKnown(host: String, port: Int, service: String): Boolean {
        val request = Request.Builder().url(schemaUrl(formatHostForUrl(host), port, service)).get().build()
        return send(httpClient, request).isSuccessful
    }

    private fun accessKeyProblem(): String = if (RequestSigner.normalizeKey(accessKey()).isEmpty()) {
        "This comma needs an access key. Enter it on the Device tab."
    } else {
        "The access key is wrong. Check it on the Device tab."
    }

    data class ProbeResult(
        val reachable: Boolean,
        val latencyMs: Int,
        val detail: String,
    )

    fun probeWebrtcd(host: String, port: Int = DEFAULT_PORT, timeoutMs: Int = 900): Boolean {
        return probeWebrtcdWithLatency(host, port, timeoutMs).reachable
    }

    suspend fun probeWebrtcdAsync(
        host: String,
        port: Int = DEFAULT_PORT,
        timeoutMs: Int = 900,
    ): Boolean {
        val urlHost = try {
            formatHostForUrl(host)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val probeClient = httpClient.newBuilder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(schemaUrl(urlHost, port))
            .get()
            .build()
        val first = probeOnce(probeClient, req) ?: return false
        val reply = if (learnSession(req, first)) probeOnce(probeClient, req) ?: return false else first
        if (reply.keyRequired) lockedHost = host
        // With a saved key, only a device that proves it has the same key counts as found.
        return reply.isSuccessful || (reply.keyRequired && RequestSigner.normalizeKey(accessKey()).isEmpty())
    }

    /** True only if a device is at [host] and says that nothing listens on [port]. Silence proves nothing. */
    suspend fun isRefused(host: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        try {
            httpClient.socketFactory.createSocket().use { it.connect(InetSocketAddress(host, port), REFUSED_TIMEOUT_MS) }
            false
        } catch (e: Exception) {
            generateSequence<Throwable>(e) { it.cause }.any {
                (it as? ErrnoException)?.errno == OsConstants.ECONNREFUSED || it.message?.contains("refused", ignoreCase = true) == true
            }
        }
    }

    private suspend fun probeOnce(probeClient: OkHttpClient, req: Request): Reply? =
        suspendCancellableCoroutine { cont ->
            val signedCall = signed(req)
            val call = probeClient.newCall(signedCall.request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resume(null)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val reply = runCatching { response.use { signedCall.read(it) } }.getOrNull()
                    if (cont.isActive) {
                        cont.resume(reply)
                    }
                }
            })
        }

    fun probeWebrtcdWithLatency(
        host: String,
        port: Int = DEFAULT_PORT,
        timeoutMs: Int = 1500,
    ): ProbeResult {
        val t0 = System.nanoTime()
        return try {
            val urlHost = formatHostForUrl(host)
            val probeClient = httpClient.newBuilder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url(schemaUrl(urlHost, port))
                .get()
                .build()
            val reply = send(probeClient, req)
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            ProbeResult(
                reachable = reply.isSuccessful || reply.keyRequired,
                latencyMs = elapsedMs,
                detail = when {
                    reply.isSuccessful -> "webrtcd ready (${elapsedMs}ms)"
                    reply.keyRequired -> accessKeyProblem()
                    !reply.trusted -> UNTRUSTED_DEVICE
                    else -> "HTTP ${reply.code} from $urlHost:$port"
                },
            )
        } catch (e: Exception) {
            ProbeResult(
                reachable = false,
                latencyMs = -1,
                detail = e.message ?: e.javaClass.simpleName,
            )
        }
    }

    /** Forgets connections made over another network. */
    fun dropConnections() = httpClient.connectionPool.evictAll()

    companion object {
        const val DEFAULT_PORT = 5001
        private const val REFUSED_TIMEOUT_MS = 800

        fun httpClient(sockets: SocketFactory = SocketFactory.getDefault()): OkHttpClient = OkHttpClient.Builder()
            .socketFactory(sockets)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

        private const val MAX_REPLY_BYTES = 1024L * 1024L
        private const val UNTRUSTED_DEVICE =
            "This device did not prove it has your access key, so CommaAuto will not use it. " +
                "If it is your comma and needs no key, clear the key on the Device tab."
        private const val MAX_SERVICE_RETRIES = 24
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val KEY_ERROR_REGEX = Regex("""KeyError:\s*'([^']+)'""")

        /** Older webrtcd answers 500 unless `services` is present, even when it is empty. */
        internal fun schemaUrl(urlHost: String, port: Int, services: String = ""): String =
            "http://$urlHost:$port/schema?services=$services"

        internal fun formatHostForUrl(host: String): String {
            val trimmed = host.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("Host is empty")
            }
            if (trimmed.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' || it == '@' }) {
                throw IllegalArgumentException("Invalid host: $trimmed")
            }
            return if (!trimmed.startsWith("[") && trimmed.contains(':')) {
                "[$trimmed]"
            } else {
                trimmed
            }
        }

        val LEGACY_SERVICE_NAMES = mapOf(
            "extrinsicsCalibration" to "liveCalibration",
            "narrowRoadCameraState" to "roadCameraState",
            "vehicleParameters" to "liveParameters",
        )

        val BRIDGE_SERVICES_OUT = listOf(
            "carState",
            "selfdriveState",
            "controlsState",
            "modelV2",
            "extrinsicsCalibration",
            "radarState",
            "longitudinalPlan",
            "deviceState",
            "narrowRoadCameraState",
            "driverMonitoringState",
            "carControl",
            "carOutput",
            "carParams",
            "vehicleParameters",
            "selfdriveStateSP",
            "longitudinalPlanSP",
            "liveMapDataSP",
            "carControlSP",
            "modelDataV2SP",
            "modelManagerSP",
            "carParamsSP",
            "carStateSP",
            "gpsLocationSP",
            "onroadEvents",
            "gpsLocationExternal",
            "gpsLocation",
            "navInstruction",
            "navRoute",
        )

        internal fun extractUnknownService(errorMessage: String): String? {
            return KEY_ERROR_REGEX.find(errorMessage)?.groupValues?.getOrNull(1)
        }

        internal fun servicesWithout(services: List<String>, rejected: String?): List<String>? {
            if (rejected == null || !services.contains(rejected)) return null
            val legacy = LEGACY_SERVICE_NAMES[rejected]
            val out = ArrayList<String>(services.size)
            for (s in services) {
                if (s != rejected) {
                    out.add(s)
                } else if (legacy != null && !services.contains(legacy)) {
                    out.add(legacy)
                }
            }
            return out
        }

        internal fun parseStreamResponse(statusCode: Int, bodyStr: String): StreamAnswer {
            val json = runCatching { JSONObject(bodyStr) }.getOrNull()
            if (json != null && json.has("error")) {
                val err = json.optString("error", "error")
                val msg = json.optString("message", err)
                throw WebrtcdException(
                    message = "webrtcd $err: $msg",
                    isBusy = err == "busy",
                    unknownService = extractUnknownService(msg),
                )
            }
            if (statusCode !in 200..299 || json == null) {
                val unknown = extractUnknownService(bodyStr)
                throw WebrtcdException(
                    message = "webrtcd HTTP $statusCode: $bodyStr",
                    unknownService = unknown,
                    isOpaqueServerError = statusCode == 500 && json == null && unknown == null,
                )
            }
            val sdp = json.optString("sdp", "")
            val type = json.optString("type", "answer")
            if (sdp.isEmpty()) {
                throw WebrtcdException("webrtcd returned empty SDP")
            }
            return StreamAnswer(sdp = sdp, type = type)
        }
    }
}
