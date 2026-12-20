package ai.comma.auto.service

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure deterministic ride-comfort scorer estimating smoothness (0..100) from
 * longitudinal jerk, lateral jerk, steering rate spikes, hard braking, and lateral saturation.
 */
class RideComfortScorer {

    private var hasPrev: Boolean = false
    private var prevTimeMs: Long = 0L
    private var prevLongAccelMs2: Double = 0.0
    private var prevLatAccelMs2: Double = 0.0
    private var emaScore: Double = 100.0
    private var scoreSum: Double = 0.0
    private var sampleCount: Int = 0

    fun ingest(
        vEgoMs: Double,
        longAccelMs2: Double,
        latAccelMs2: Double,
        steerRateDegS: Double,
        lateralSaturated: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        if (!vEgoMs.isFinite() || !longAccelMs2.isFinite() || !latAccelMs2.isFinite() || !steerRateDegS.isFinite()) {
            return liveScore()
        }
        if (vEgoMs < 1.0) {
            hasPrev = false
            return liveScore()
        }
        if (!hasPrev) {
            hasPrev = true
            prevTimeMs = nowMs
            prevLongAccelMs2 = longAccelMs2
            prevLatAccelMs2 = latAccelMs2
            return liveScore()
        }

        val dtSec = ((nowMs - prevTimeMs) / 1000.0).coerceIn(0.02, 1.0)
        val longJerk = abs(longAccelMs2 - prevLongAccelMs2) / dtSec
        val latJerk = abs(latAccelMs2 - prevLatAccelMs2) / dtSec

        prevTimeMs = nowMs
        prevLongAccelMs2 = longAccelMs2
        prevLatAccelMs2 = latAccelMs2

        val longJerkPenalty = ((longJerk - 1.2) * 8.0).coerceAtLeast(0.0)
        val latJerkPenalty = ((latJerk - 0.9) * 10.0).coerceAtLeast(0.0)
        val steerRatePenalty = ((abs(steerRateDegS) - 35.0) * 0.45).coerceAtLeast(0.0)
        val hardBrakePenalty = if (longAccelMs2 < -3.0) (-longAccelMs2 - 3.0) * 18.0 else 0.0
        val satPenalty = if (lateralSaturated) 12.0 else 0.0

        val instantScore = (100.0 - (longJerkPenalty + latJerkPenalty + steerRatePenalty + hardBrakePenalty + satPenalty))
            .coerceIn(0.0, 100.0)

        val alpha = if (dtSec >= 0.35) 0.14 else 0.07
        emaScore = (emaScore + alpha * (instantScore - emaScore)).coerceIn(0.0, 100.0)
        scoreSum += instantScore
        sampleCount++
        return liveScore()
    }

    fun liveScore(): Int = emaScore.roundToInt().coerceIn(0, 100)

    fun sessionAverageScore(): Int {
        if (sampleCount <= 0) return 100
        return (scoreSum / sampleCount.toDouble()).roundToInt().coerceIn(0, 100)
    }

    fun gradeLabel(score: Int = liveScore()): String = when {
        score >= 85 -> "SMOOTH"
        score >= 70 -> "STEADY"
        score >= 50 -> "FIRM"
        else -> "ROUGH"
    }

    fun reset() {
        hasPrev = false
        prevTimeMs = 0L
        prevLongAccelMs2 = 0.0
        prevLatAccelMs2 = 0.0
        emaScore = 100.0
        scoreSum = 0.0
        sampleCount = 0
    }
}
