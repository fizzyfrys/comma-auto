package ai.comma.auto.recording

import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BufferedFrame(
    val timestampMs: Long,
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val roadName: String = "",
)

/**
 * Memory-bounded rolling dashcam loop buffer (~20s @ 4 FPS).
 * Holds recent JPEG-compressed HUD+road frames in RAM and can flush them to a starred MP4
 * in [ClipStore] on manual trigger or safety event.
 */
class RollingClipBuffer(
    private val maxFrames: Int = DEFAULT_MAX_FRAMES,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    private val lock = Any()
    private val frames = ArrayDeque<BufferedFrame>(maxFrames.coerceAtLeast(1))
    private var currentBytes: Long = 0L

    fun pushFrame(
        jpegBytes: ByteArray,
        width: Int,
        height: Int,
        roadName: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (jpegBytes.isEmpty() || jpegBytes.size.toLong() > maxBytes) return
        synchronized(lock) {
            while (frames.size >= maxFrames || currentBytes + jpegBytes.size.toLong() > maxBytes) {
                val removed = frames.removeFirstOrNull() ?: break
                currentBytes = (currentBytes - removed.jpegBytes.size.toLong()).coerceAtLeast(0L)
            }
            frames.addLast(
                BufferedFrame(
                    timestampMs = nowMs,
                    jpegBytes = jpegBytes,
                    width = width,
                    height = height,
                    roadName = roadName,
                ),
            )
            currentBytes += jpegBytes.size.toLong()
        }
    }

    fun bufferedSeconds(): Int = synchronized(lock) {
        if (frames.size < 2) return 0
        val spanMs = (frames.last().timestampMs - frames.first().timestampMs).coerceAtLeast(1000L)
        (spanMs / 1000L).toInt().coerceAtLeast(1)
    }

    fun frameCount(): Int = synchronized(lock) { frames.size }

    fun totalSizeBytes(): Long = synchronized(lock) { currentBytes }

    fun snapshotFrames(): List<BufferedFrame> = synchronized(lock) { frames.toList() }

    fun clear() {
        synchronized(lock) {
            frames.clear()
            currentBytes = 0L
        }
    }

    suspend fun saveBufferedClip(
        clipStore: ClipStore,
        deviceName: String,
        reason: String,
        storageLimitBytes: Long,
    ): RecordedClip? = withContext(Dispatchers.IO) {
        val captured = snapshotFrames()
        if (captured.size < 2) return@withContext null

        val first = captured.first()
        val last = captured.last()
        val outW = ((first.width / 16) * 16).coerceAtLeast(320)
        val outH = ((first.height / 16) * 16).coerceAtLeast(180)
        val startedAtMs = first.timestampMs
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(startedAtMs))
        val id = "loop_${stamp}_$startedAtMs"
        val outFile = clipStore.allocateClipFile(id)
        val durationSec = ((last.timestampMs - startedAtMs) / 1000L).toInt().coerceAtLeast(1)
        val roadPart = captured.lastOrNull { it.roadName.isNotBlank() }?.roadName.orEmpty()
        val clipLabel = if (roadPart.isNotEmpty()) "[LOOP] $roadPart · $reason" else "[LOOP] $reason"

        val encodedOk = runCatching {
            encodeFramesToMp4(captured, outFile, outW, outH)
        }.getOrDefault(false)

        if (!encodedOk || !outFile.exists() || outFile.length() < 1024L) {
            runCatching { outFile.delete() }
            return@withContext null
        }

        val clip = clipStore.saveMetadata(
            RecordedClip(
                id = id,
                filePath = outFile.absolutePath,
                fileName = outFile.name,
                createdAtMs = startedAtMs,
                durationSec = durationSec,
                sizeBytes = outFile.length(),
                width = outW,
                height = outH,
                deviceName = deviceName.ifEmpty { "comma" },
                starred = true,
                roadName = clipLabel,
                eventCount = 1,
            ),
        )
        clipStore.enforceStorageLimit(storageLimitBytes)
        clip
    }

    private fun encodeFramesToMp4(
        captured: List<BufferedFrame>,
        outFile: File,
        width: Int,
        height: Int,
    ): Boolean {
        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1

        return try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 8)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()
            val dstRect = RectF(0f, 0f, width.toFloat(), height.toFloat())

            for (frame in captured) {
                val bmp = BitmapFactory.decodeByteArray(frame.jpegBytes, 0, frame.jpegBytes.size) ?: continue
                val canvas = runCatching { inputSurface.lockHardwareCanvas() }
                    .getOrElse { inputSurface.lockCanvas(null) }
                try {
                    canvas.drawColor(Color.BLACK)
                    canvas.drawBitmap(bmp, null, dstRect, null)
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                    bmp.recycle()
                }
                val pair = drainEncoder(codec, muxer, bufferInfo, muxerStarted, trackIndex, endOfStream = false)
                muxerStarted = pair.first
                trackIndex = pair.second
            }

            runCatching { codec.signalEndOfInputStream() }
            val pair = drainEncoder(codec, muxer, bufferInfo, muxerStarted, trackIndex, endOfStream = true)
            muxerStarted = pair.first
            muxerStarted
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { inputSurface?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
        }
    }

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        bufferInfo: MediaCodec.BufferInfo,
        initialMuxerStarted: Boolean,
        initialTrackIndex: Int,
        endOfStream: Boolean,
    ): Pair<Boolean, Int> {
        var muxerStarted = initialMuxerStarted
        var trackIndex = initialTrackIndex
        val timeoutUs = if (endOfStream) 10_000L else 0L
        var loops = 0
        while (loops < 64) {
            loops++
            val status = codec.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                status == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                }
                status == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
                status >= 0 -> {
                    val encodedData = codec.getOutputBuffer(status)
                    if (encodedData != null && bufferInfo.size > 0 && muxerStarted &&
                        (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                    }
                    codec.releaseOutputBuffer(status, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
        return muxerStarted to trackIndex
    }

    companion object {
        const val DEFAULT_MAX_FRAMES = 80
        const val DEFAULT_MAX_BYTES = 6L * 1024L * 1024L
    }
}
