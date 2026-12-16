package ai.comma.auto.webrtc

import org.junit.Assert.assertEquals
import org.junit.Test

class SdpUtilsTest {

    @Test
    fun preferH264MovesH264AndItsRtxPayloadsFirst() {
        val sdp = listOf(
            "v=0",
            "o=- 1 2 IN IP4 127.0.0.1",
            "m=video 9 UDP/TLS/RTP/SAVPF 96 97 98 99 102 103",
            "a=rtpmap:96 VP8/90000",
            "a=rtpmap:97 rtx/90000",
            "a=fmtp:97 apt=96",
            "a=rtpmap:98 VP9/90000",
            "a=rtpmap:99 rtx/90000",
            "a=fmtp:99 apt=98",
            "a=rtpmap:102 H264/90000",
            "a=rtpmap:103 rtx/90000",
            "a=fmtp:103 apt=102",
        ).joinToString("\r\n")

        val rewritten = SdpUtils.preferH264(sdp)
        val mLine = rewritten.split("\r\n").first { it.startsWith("m=video ") }
        assertEquals("m=video 9 UDP/TLS/RTP/SAVPF 102 103 96 97 98 99", mLine)
    }

    @Test
    fun returnsOriginalSdpWhenNoH264Present() {
        val sdp = "v=0\r\nm=video 9 UDP/TLS/RTP/SAVPF 96\r\na=rtpmap:96 VP8/90000"
        assertEquals(sdp, SdpUtils.preferH264(sdp))
    }
}
