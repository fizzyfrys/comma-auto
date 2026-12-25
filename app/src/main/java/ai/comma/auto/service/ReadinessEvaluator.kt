package ai.comma.auto.service

import ai.comma.auto.model.ConnectionPhase
import ai.comma.auto.model.LinkQualityGrade
import ai.comma.auto.model.OpenpilotUiSnapshot
import kotlin.math.roundToInt

enum class ReadinessStatus(val label: String) {
    READY("READY"),
    ATTENTION("CHECK"),
    OFFLINE("OFFLINE"),
}

data class ReadinessCheck(
    val name: String,
    val detail: String,
    val ok: Boolean,
    val warning: Boolean = false,
)

data class ReadinessReport(
    val forkName: String,
    val modelName: String,
    val overallStatus: ReadinessStatus,
    val summaryLine: String,
    val checks: List<ReadinessCheck>,
)

/**
 * Pure pre-drive / live readiness evaluator checking fork & driving model, WebRTC link,
 * AA topology, thermal headroom, disk space, calibration, GPS fix, and map speed limits.
 */
object ReadinessEvaluator {

    fun evaluate(snapshot: OpenpilotUiSnapshot, settings: CommaSettings): ReadinessReport {
        val isOnline = snapshot.isConnected || snapshot.phase == ConnectionPhase.DEMO_SIMULATION
        val forkName = when {
            snapshot.sunnypilotDetected -> "sunnypilot"
            snapshot.phase == ConnectionPhase.DEMO_SIMULATION && settings.demoScenario.name.startsWith("SUNNYPILOT") -> "sunnypilot"
            else -> "openpilot"
        }
        val modelName = snapshot.activeDrivingModelLabel

        if (!isOnline) {
            val topologyDetail = snapshot.topologySummary.ifBlank { "Waiting for comma Wi-Fi / LAN" }
            return ReadinessReport(
                forkName = forkName,
                modelName = modelName,
                overallStatus = ReadinessStatus.OFFLINE,
                summaryLine = "${snapshot.phase.label} · $topologyDetail",
                checks = listOf(
                    ReadinessCheck("Link", topologyDetail, ok = false),
                ),
            )
        }

        val checks = ArrayList<ReadinessCheck>(7)

        // 1. Fork & Model
        val nnlcPart = snapshot.spModel.nnlcModelName.takeIf { it.isNotEmpty() }?.let { " · NNLC $it" } ?: ""
        val runnerPart = snapshot.spModel.runner.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: ""
        checks.add(
            ReadinessCheck(
                name = "Fork / Model",
                detail = "$forkName · $modelName$runnerPart$nnlcPart",
                ok = true,
            ),
        )

        // 2. WebRTC Link & Topology
        val linkOk = !snapshot.telemetryStale && snapshot.linkQuality != LinkQualityGrade.POOR
        val linkWarn = snapshot.linkQuality == LinkQualityGrade.FAIR || snapshot.telemetryStale
        val rttPart = when {
            snapshot.overBluetooth -> "${snapshot.telemetryFps} updates/s"
            snapshot.linkStats.rttMs >= 0 -> "${snapshot.linkStats.rttMs}ms"
            else -> "${snapshot.videoFps}fps"
        }
        checks.add(
            ReadinessCheck(
                name = "WebRTC Link",
                detail = "${snapshot.linkQuality.label} ($rttPart)",
                ok = linkOk,
                warning = linkWarn,
            ),
        )

        // 3. Thermals
        val tempC = snapshot.maxTempC
        val thermalAlert = tempC >= 90.0 ||
            snapshot.thermalStatus.equals("red", ignoreCase = true) ||
            snapshot.thermalStatus.equals("danger", ignoreCase = true)
        val thermalWarn = !thermalAlert && (tempC >= 80.0 || snapshot.thermalStatus.equals("yellow", ignoreCase = true))
        checks.add(
            ReadinessCheck(
                name = "Thermal",
                detail = if (tempC > 0.0) "${tempC.roundToInt()}°C" else "no data",
                ok = !thermalAlert && snapshot.deviceSeen,
                warning = thermalWarn || !snapshot.deviceSeen,
            ),
        )

        // 4. Storage
        val diskLow = snapshot.deviceSeen && snapshot.freeSpacePercent <= 15.0
        checks.add(
            ReadinessCheck(
                name = "Disk Free",
                detail = if (snapshot.deviceSeen) "${snapshot.freeSpacePercent.roundToInt()}%" else "–",
                ok = !diskLow,
                warning = diskLow,
            ),
        )

        // Bluetooth does not carry these two
        if (!snapshot.overBluetooth) {
            // 5. Calibration
            val calibrationKnown = snapshot.calStatus.isNotEmpty()
            val calibrated = calibrationKnown && !snapshot.isCalibrating
            checks.add(
                ReadinessCheck(
                    name = "Calibration",
                    detail = when {
                        !calibrationKnown -> "no data"
                        calibrated -> "100%"
                        else -> "${snapshot.calPerc}%"
                    },
                    ok = calibrated,
                    warning = !calibrated,
                ),
            )

            // 6. GPS Fix
            checks.add(
                ReadinessCheck(
                    name = "GPS",
                    detail = if (snapshot.gpsFix) "Fixed" else "No fix",
                    ok = snapshot.gpsFix,
                    warning = !snapshot.gpsFix,
                ),
            )
        }

        // 7. Speed limit: only sunnypilot sends one, and plenty of roads have none, so it is information only
        if (snapshot.sunnypilotDetected) {
            val slActive = snapshot.activeSpeedLimitMs != null || snapshot.speedLimitAheadValid
            checks.add(
                ReadinessCheck(
                    name = "Map / Limits",
                    detail = if (slActive) snapshot.speedLimitSource else "none here",
                    ok = true,
                ),
            )
        }

        val anyFail = checks.any { !it.ok && !it.warning }
        val anyWarn = checks.any { !it.ok || it.warning }
        val overall = when {
            anyFail || anyWarn -> ReadinessStatus.ATTENTION
            else -> ReadinessStatus.READY
        }

        val issues = checks.filter { !it.ok || it.warning }.map { "${it.name}: ${it.detail}" }
        val summary = if (issues.isEmpty()) {
            "$forkName · $modelName · ${overall.label} (${snapshot.linkQuality.label})"
        } else {
            "$forkName · $modelName · ${issues.take(2).joinToString(" · ")}"
        }

        return ReadinessReport(
            forkName = forkName,
            modelName = modelName,
            overallStatus = overall,
            summaryLine = summary,
            checks = checks,
        )
    }
}
