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

class WebrtcdException(message: String, val isBusy: Boolean = false) : IOException(message)

class WebrtcdApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build(),
) {
    fun postStream(
        host: String,
        port: Int = DEFAULT_PORT,
        offerSdp: String,
        camera: String = "road",
        servicesOut: List<String> = BRIDGE_SERVICES_OUT,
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
            if (!response.isSuccessful) {
                throw WebrtcdException("webrtcd HTTP ${response.code}: $bodyStr")
            }
            val json = JSONObject(bodyStr)
            if (json.has("error")) {
                val err = json.optString("error", "error")
                val msg = json.optString("message", err)
                throw WebrtcdException("webrtcd $err: $msg", isBusy = err == "busy")
            }
            val sdp = json.optString("sdp", "")
            val type = json.optString("type", "answer")
            if (sdp.isEmpty()) {
                throw WebrtcdException("webrtcd returned empty SDP")
            }
            return StreamAnswer(sdp = sdp, type = type)
        }
    }

    fun probeWebrtcd(host: String, port: Int = DEFAULT_PORT, timeoutMs: Int = 900): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            val probeClient = httpClient.newBuilder()
                .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("http://$host:$port/schema")
                .get()
                .build()
            probeClient.newCall(req).execute().use { resp ->
                resp.isSuccessful
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        const val DEFAULT_PORT = 5001
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        val BRIDGE_SERVICES_OUT = listOf(
            "carState",
            "selfdriveState",
            "controlsState",
            "modelV2",
            "liveCalibration",
            "radarState",
            "longitudinalPlan",
            "deviceState",
            "roadCameraState",
            "driverMonitoringState",
            "carControl",
        )
    }
}
