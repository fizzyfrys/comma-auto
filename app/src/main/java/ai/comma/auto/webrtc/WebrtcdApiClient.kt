package ai.comma.auto.webrtc

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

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
        servicesOut: List<String>,
    ): StreamAnswer {
        val payload = JSONObject().apply {
            put("sdp", offerSdp)
            put("cameras", JSONArray(listOf(camera)))
            put("bridge_services_in", JSONArray())
            put("bridge_services_out", JSONArray(servicesOut))
            put("enabled", true)
        }

        val request = Request.Builder()
            .url("http://$host:$port/stream")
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

    fun probeWebrtcdWithLatency(
        host: String,
        port: Int = DEFAULT_PORT,
        timeoutMs: Int = 1500,
    ): ProbeResult {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) {
            return ProbeResult(reachable = false, latencyMs = -1, detail = "Host is empty")
        }
        val t0 = System.nanoTime()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(cleanHost, port), timeoutMs)
            }
            val probeClient = httpClient.newBuilder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("http://$cleanHost:$port/schema")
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
                        detail = "HTTP ${resp.code} from $cleanHost:$port",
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
        private const val MAX_SERVICE_RETRIES = 16
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val KEY_ERROR_REGEX = Regex("""KeyError:\s*'([^']+)'""")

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
