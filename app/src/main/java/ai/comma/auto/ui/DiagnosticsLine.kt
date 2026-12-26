package ai.comma.auto.ui

import ai.comma.auto.R
import ai.comma.auto.model.OpenpilotUiSnapshot
import android.content.Context

/** The technical one-liner above the connection log, for people helping with a problem. */
internal fun Context.diagnosticsLine(snap: OpenpilotUiSnapshot): String {
    val hostStr = if (snap.overBluetooth) getString(R.string.connect_by_bt) else snap.activeHost?.let { "$it:${snap.activePort}" } ?: "—"
    val deviceLabel = snap.friendlyDeviceName.ifEmpty { snap.deviceType }
    val deviceInfo = if (deviceLabel.isNotEmpty()) {
        val sensorSuffix = if (snap.sensor.isNotEmpty()) "/${snap.sensor}" else ""
        " ($deviceLabel$sensorSuffix)"
    } else {
        ""
    }
    val modeInfo = when {
        snap.isLongOnly -> "Long-Only"
        snap.isMadsLatOnly -> "MADS"
        snap.isStockAccLong -> "Lat-Only"
        snap.legacyExperimental -> "Experimental"
        snap.autospeedActive -> "1.0 Autospeed"
        else -> "openpilot Long"
    }
    val personalityStr = snap.personality?.let { " | ${it.label}" } ?: ""
    val tempStr = if (snap.maxTempC > 0.0) " | ${snap.maxTempC.toInt()}°C" else ""
    val rttStr = if (snap.linkStats.rttMs >= 0) {
        " | ${snap.linkStats.rttMs}ms RTT (${snap.linkStats.videoBitrateKbps} kbps)"
    } else {
        ""
    }
    val browserStr = snap.browserViewUrl?.let { " | Web: $it" } ?: ""
    return getString(
        R.string.diagnostics_summary_fmt,
        hostStr,
        deviceInfo,
        snap.videoFps,
        snap.telemetryFps,
        modeInfo,
        personalityStr,
        tempStr,
        rttStr,
        browserStr,
    )
}
