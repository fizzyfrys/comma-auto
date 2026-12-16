package ai.comma.auto.webrtc

object SdpUtils {
    private val H264_RTPMAP_REGEX = Regex("""^a=rtpmap:(\d+)\s+H264/90000(?:\s|$)""")
    private val RTX_FMTP_REGEX = Regex("""^a=fmtp:(\d+)\s+apt=(\d+)(?:[;\s]|$)""")
    private val RTX_RTPMAP_REGEX = Regex("""^a=rtpmap:(\d+)\s+rtx/90000(?:\s|$)""")

    /**
     * Reorders video media payload types in an SDP offer so H.264 (and its associated
     * RTX retransmission payloads) are preferred for mobile/automotive hardware decoding.
     */
    fun preferH264(sdp: String): String {
        val lineSeparator = if (sdp.contains("\r\n")) "\r\n" else "\n"
        val lines = sdp.split(lineSeparator).toMutableList()

        var mVideoIndex = -1
        val h264Payloads = LinkedHashSet<String>()
        val rtxAptMap = LinkedHashMap<String, String>()
        val rtxPayloadsAll = LinkedHashSet<String>()

        for (i in lines.indices) {
            val line = lines[i]
            if (line.startsWith("m=video ")) {
                if (mVideoIndex == -1) mVideoIndex = i
            } else {
                H264_RTPMAP_REGEX.find(line)?.let { match ->
                    h264Payloads.add(match.groupValues[1])
                }
                RTX_FMTP_REGEX.find(line)?.let { match ->
                    rtxAptMap[match.groupValues[1]] = match.groupValues[2]
                }
                RTX_RTPMAP_REGEX.find(line)?.let { match ->
                    rtxPayloadsAll.add(match.groupValues[1])
                }
            }
        }

        if (mVideoIndex == -1 || h264Payloads.isEmpty()) {
            return sdp
        }

        val h264RtxPayloads = LinkedHashSet<String>()
        for ((rtxPt, aptPt) in rtxAptMap) {
            if (aptPt in h264Payloads && rtxPt in rtxPayloadsAll) {
                h264RtxPayloads.add(rtxPt)
            }
        }

        val preferred = buildList {
            addAll(h264Payloads)
            addAll(h264RtxPayloads)
        }
        val preferredSet = preferred.toSet()

        val mParts = lines[mVideoIndex].split(' ').filter { it.isNotEmpty() }
        if (mParts.size <= 3) return sdp

        val header = mParts.subList(0, 3)
        val payloads = mParts.subList(3, mParts.size)
        val orderedPreferred = payloads.filter { it in preferredSet }
        val others = payloads.filter { it !in preferredSet }

        if (orderedPreferred.isEmpty()) return sdp

        lines[mVideoIndex] = (header + orderedPreferred + others).joinToString(" ")
        return lines.joinToString(lineSeparator)
    }
}
