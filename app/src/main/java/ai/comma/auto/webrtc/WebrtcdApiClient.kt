package ai.comma.auto.webrtc

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class StreamAnswer(
    val sdp: String,
    val type: String,
)

class WebrtcdException(
    message: String,
    val isBusy: Boolean = false,
    val unknownService: String? = null,
) : IOException(message) {
    val isUnknownService: Boolean get() = unknownService != null
}

class WebrtcdApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build(),
) {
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
        for (attempt in 0..MAX_SERVICE_RETRIES) {
            try {
                return postStreamAttempt(
                    host = host,
                    port = port,
                    offerSdp = offerSdp,
                    camera = camera,
                    includeVideo = includeVideo,
                    servicesOut = services,
                )
            } catch (e: WebrtcdException) {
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
    ): StreamAnswer {
        val urlHost = formatHostForUrl(host)
        val payload = JSONObject().apply {
            put("sdp", offerSdp)
            put("cameras", if (includeVideo) JSONArray(listOf(camera)) else JSONArray())
            put("bridge_services_in", JSONArray())
            put("bridge_services_out", JSONArray(servicesOut))
            put("enabled", true)
        }

        val request = Request.Builder()
            .url("http://$urlHost:$port/stream")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        httpClient.newCall(request).execute().use { response ->
            val bodyStr = response.body?.string().orEmpty()
            return parseStreamResponse(response.code, bodyStr)
        }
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
            .url("http://$urlHost:$port/schema")
            .get()
            .build()
        return suspendCancellableCoroutine { cont ->
            val call = probeClient.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resume(false)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val ok = response.use { it.isSuccessful }
                    if (cont.isActive) {
                        cont.resume(ok)
                    }
                }
            })
        }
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
                .url("http://$urlHost:$port/schema")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                if (resp.isSuccessful) {
                    ProbeResult(
                        reachable = true,
                        latencyMs = elapsedMs,
                        detail = "webrtcd ready (${elapsedMs}ms)",
                    )
                } else {
                    ProbeResult(
                        reachable = false,
                        latencyMs = elapsedMs,
                        detail = "HTTP ${resp.code} from $urlHost:$port",
                    )
                }
            }
        } catch (e: Exception) {
            ProbeResult(
                reachable = false,
                latencyMs = -1,
                detail = e.message ?: e.javaClass.simpleName,
            )
        }
    }

    companion object {
        const val DEFAULT_PORT = 5001
        private const val MAX_SERVICE_RETRIES = 24
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val KEY_ERROR_REGEX = Regex("""KeyError:\s*'([^']+)'""")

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
