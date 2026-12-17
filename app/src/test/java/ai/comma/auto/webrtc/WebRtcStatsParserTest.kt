package ai.comma.auto.webrtc

import org.junit.Assert.assertEquals
import org.junit.Test

class WebRtcStatsParserTest {

    @Test
    fun parsesRttBitratePacketLossAndJitterAcrossPolls() {
        val parser = WebRtcStatsParser()

        val firstPoll = listOf(
            "candidate-pair" to mapOf(
                "state" to "succeeded",
                "nominated" to true,
                "currentRoundTripTime" to 0.012,
            ),
            "inbound-rtp" to mapOf(
                "kind" to "video",
                "bytesReceived" to 100_000L,
                "packetsLost" to 2L,
                "jitter" to 0.004,
            ),
        )
        val initial = parser.parseMaps(firstPoll, nowMs = 1_000L)
        assertEquals(12, initial.rttMs)
        assertEquals(0, initial.videoBitrateKbps)
        assertEquals(2L, initial.packetsLost)
        assertEquals(4, initial.jitterMs)

        val secondPoll = listOf(
            "candidate-pair" to mapOf(
                "state" to "succeeded",
                "nominated" to true,
                "currentRoundTripTime" to 0.015,
            ),
            "inbound-rtp" to mapOf(
                "kind" to "video",
                "bytesReceived" to 1_100_000L,
                "packetsLost" to 3L,
                "jitter" to 0.003,
            ),
        )
        val next = parser.parseMaps(secondPoll, nowMs = 3_000L)
        assertEquals(15, next.rttMs)
        assertEquals(4000, next.videoBitrateKbps)
        assertEquals(3L, next.packetsLost)
        assertEquals(3, next.jitterMs)

        parser.reset()
        val afterReset = parser.parseMaps(secondPoll, nowMs = 5_000L)
        assertEquals(0, afterReset.videoBitrateKbps)
    }
}
