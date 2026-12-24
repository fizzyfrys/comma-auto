package ai.comma.auto.service

import ai.comma.auto.model.OpenpilotUiSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Builds a sanitized support bundle containing connection diagnostics, telemetry summary,
 * settings snapshot, and weekly drive stats. GPS coordinates are redacted unless vehicle location is enabled.
 */
object DiagnosticsBundleBuilder {

    fun buildReport(
        snapshot: OpenpilotUiSnapshot,
        settings: CommaSettings,
        insights: DriveInsightsSummary,
        watchdogStale: Boolean,
        watchdogRestarts: Int,
        generatedAtMs: Long = System.currentTimeMillis(),
        recentEventsCount: Int = 0,
        recentTripsCount: Int = 0,
    ): String {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date(generatedAtMs))
        val json = JSONObject().apply {
            put("generatedAt", ts)
            put("phase", snapshot.phase.name)
            put("host", snapshot.activeHost ?: JSONObject.NULL)
            put("port", snapshot.activePort)
            put("deviceType", snapshot.deviceType)
            put("friendlyDevice", snapshot.friendlyDeviceName)
            put("sensor", snapshot.sensor)
            put("carBrand", snapshot.carBrand)
            put("carFlags", snapshot.carFlags)
            put("videoFps", snapshot.videoFps)
            put("telemetryFps", snapshot.telemetryFps)
            put("watchdogStale", watchdogStale)
            put("watchdogRestarts", watchdogRestarts)
            put("status", snapshot.status.name)
            put("lateralKind", snapshot.lateralControlKind)
            put("maxTempC", snapshot.maxTempC)
            put("cpuTempC", snapshot.cpuTempC)
            put("memoryUsagePercent", snapshot.memoryUsagePercent)
            put("freeSpacePercent", snapshot.freeSpacePercent)
            put("powerDrawW", snapshot.powerDrawW)
            put("networkStrength", snapshot.networkStrength)
            put("calStatus", snapshot.calStatus)
            put("calPerc", snapshot.calPerc)
            put("rttMs", snapshot.linkStats.rttMs)
            put("videoBitrateKbps", snapshot.linkStats.videoBitrateKbps)
            put("packetsLost", snapshot.linkStats.packetsLost)
            put("jitterMs", snapshot.linkStats.jitterMs)
            put("linkQuality", snapshot.linkQuality.label)
            put("topology", snapshot.topologySummary)
            put("activePreset", settings.activePreset.name)
            put("connectivityMode", settings.connectivityMode.name)
            put("telemetryOnly", settings.telemetryOnly)
            put("hudLayout", settings.hudLayout.name)
            put("cameraMode", settings.cameraMode.name)
            put("videoScaleMode", settings.videoScaleMode.name)
            put("hudSize", settings.hudSize.name)
            put("driverSide", settings.driverSide.name)
            put("speedLimitStyle", settings.speedLimitStyle.name)
            put("leadIndicatorStyle", settings.leadIndicatorStyle.name)
            put("overspeedTolerance", settings.overspeedTolerance)
            put("audioSafetyChimes", settings.audioSafetyChimes)
            put("audioCopilotMode", settings.audioCopilotMode.name)
            put("dashcamLoopBuffer", settings.dashcamLoopBuffer)
            put("dashcamBufferSec", snapshot.dashcamBufferSec)
            put("sunnypilotDetected", snapshot.sunnypilotDetected)
            put("activeDrivingModel", snapshot.activeDrivingModelLabel)
            put("nnlcModel", snapshot.spModel.nnlcModelName)
            put("comfortScore", snapshot.comfortScore)
            put("weekDrives", insights.weekDrives)
            put("weekDistanceKm", (insights.weekDistanceKm * 100.0).roundToInt() / 100.0)
            put("weekDurationSec", insights.weekDurationSec)
            put("recentEventsCount", recentEventsCount)
            put("recentTripsCount", recentTripsCount)
            if (settings.vehicleLocationEnabled && snapshot.gpsFix) {
                put("gpsLat", snapshot.gpsLat)
                put("gpsLon", snapshot.gpsLon)
            } else {
                put("gpsLocation", "redacted")
            }
            put("connectionLog", JSONArray(snapshot.connectionLog))
        }

        val sb = StringBuilder()
        sb.appendLine("=== CommaAuto Support Diagnostics ===")
        sb.appendLine("Generated: $ts")
        sb.appendLine("Connection: ${snapshot.phase.label} (${snapshot.activeHost ?: "none"}:${snapshot.activePort})")
        if (snapshot.topologySummary.isNotEmpty()) {
            sb.appendLine("Topology: ${snapshot.topologySummary}")
        }
        sb.appendLine("Device: ${snapshot.friendlyDeviceName.ifEmpty { "unknown" }} / ${snapshot.sensor.ifEmpty { "unknown" }} | Car: ${snapshot.carBrand.ifEmpty { "unknown" }}")
        val linkPart = if (snapshot.linkStats.rttMs >= 0) {
            " | ${snapshot.linkQuality.label} (${snapshot.linkStats.rttMs}ms) | ${snapshot.linkStats.videoBitrateKbps} kbps | loss=${snapshot.linkStats.packetsLost}"
        } else {
            ""
        }
        sb.appendLine("Streams: ${snapshot.videoFps} fps video | ${snapshot.telemetryFps} Hz telemetry$linkPart | Watchdog stale=$watchdogStale restarts=$watchdogRestarts")
        sb.appendLine("Health: CPU ${snapshot.cpuTempC.roundToInt()}°C | Mem ${snapshot.memoryUsagePercent}% | DiskUsed ${(100 - snapshot.freeSpacePercent).roundToInt()}% | Power ${String.format(Locale.US, "%.1f", snapshot.powerDrawW)}W | Net ${snapshot.networkStrength}")
        val forkLabel = if (snapshot.sunnypilotDetected) "sunnypilot" else "openpilot"
        val nnlcPart = snapshot.spModel.nnlcModelName.takeIf { it.isNotEmpty() }?.let { " | NNLC=$it" } ?: ""
        sb.appendLine("Fork/Model: $forkLabel | ${snapshot.activeDrivingModelLabel}$nnlcPart | Comfort=${snapshot.comfortScore}/100 (${snapshot.comfortLabel}) | LoopBuf=${snapshot.dashcamBufferSec}s")
        sb.appendLine("Preset: ${settings.activePreset.displayName} | Overspeed +${settings.overspeedTolerance} | Audio=${settings.audioCopilotMode.displayName} | Loop=${settings.dashcamLoopBuffer} | Events=$recentEventsCount | Trips=$recentTripsCount")
        sb.appendLine("Insights (This Week): ${insights.weekDrives} drives, ${String.format(Locale.US, "%.1f", insights.weekDistanceMiles)} mi (${String.format(Locale.US, "%.1f", insights.weekDistanceKm)} km), ${insights.engagementPercent}% engaged")
        sb.appendLine()
        sb.appendLine("--- Connection Log ---")
        snapshot.connectionLog.forEach { sb.appendLine(it) }
        sb.appendLine()
        sb.appendLine("--- Structured JSON ---")
        sb.appendLine(json.toString(2))
        return sb.toString()
    }
}
