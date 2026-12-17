package ai.comma.auto.recording

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Encodes live HUD frames rendered by [OpenpilotCanvasRenderer] directly into local H.264 MP4 clips
 * via [MediaCodec] + [MediaMuxer], with zero screen-capture permission prompts.
 */
class HudVideoRecorder(
    private val clipStore: ClipStore,
    private val snapshotProvider: () -> OpenpilotUiSnapshot,
    private val videoBitmapProvider: () -> Bitmap?,
    private val showBadgesProvider: () -> Boolean,
    private val onStateChanged: (recording: Boolean, durationSec: Int) -> Unit,
    private val onLog: (String) -> Unit,
) {
    private val renderer = OpenpilotCanvasRenderer()
    private val recording = AtomicBoolean(false)
    private val pendingEventCount = AtomicInteger(0)
    private val pendingAutoStar = AtomicBoolean(false)

    private var recordJob: Job? = null
    private var activeId: String = ""
    private var activeFile: File? = null
    private var activeStartedAtMs: Long = 0L
    private var activeDeviceName: String = "comma"
    private var activeRoadName: String = ""
    private var activeWidth: Int = DEFAULT_WIDTH
    private var activeHeight: Int = DEFAULT_HEIGHT

    fun isRecording(): Boolean = recording.get()

    fun activeClipId(): String? = if (recording.get()) activeId.takeIf { it.isNotEmpty() } else null

    fun activeElapsedSec(): Int {
        if (!recording.get() || activeStartedAtMs <= 0L) return 0
        return ((System.currentTimeMillis() - activeStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
    }

    fun noteClipEvent(autoStar: Boolean) {
        if (!recording.get()) return
        pendingEventCount.incrementAndGet()
        if (autoStar) {
            pendingAutoStar.set(true)
        }
    }

    fun start(
        scope: CoroutineScope,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): Boolean {
        if (!recording.compareAndSet(false, true)) return false

        val alignedW = (width / 16) * 16
        val alignedH = (height / 16) * 16
        activeWidth = alignedW.coerceAtLeast(640)
        activeHeight = alignedH.coerceAtLeast(360)

        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val snap = snapshotProvider()
        activeId = "comma_${stamp}_$now"
        activeFile = clipStore.allocateClipFile(activeId)
        activeStartedAtMs = now
        activeDeviceName = snap.friendlyDeviceName.ifEmpty { "comma" }
        activeRoadName = snap.roadName
        pendingEventCount.set(0)
        pendingAutoStar.set(false)

        onStateChanged(true, 0)
        onLog("Recording started -> ${activeFile?.name}")

        recordJob = scope.launch(Dispatchers.Default) {
            encodeLoop()
        }
        return true
    }

    suspend fun stop(storageLimitBytes: Long): RecordedClip? = withContext(Dispatchers.IO) {
        if (!recording.getAndSet(false)) return@withContext null
        recordJob?.join()
        recordJob = null

        val outFile = activeFile
        val elapsed = ((System.currentTimeMillis() - activeStartedAtMs) / 1000L).toInt().coerceAtLeast(1)
        onStateChanged(false, 0)

        if (outFile == null || !outFile.exists() || outFile.length() < 1024L) {
            runCatching { outFile?.delete() }
            onLog("Recording stopped (no frames encoded)")
            return@withContext null
        }

        val clip = clipStore.saveMetadata(
            RecordedClip(
                id = activeId,
                filePath = outFile.absolutePath,
                fileName = outFile.name,
                createdAtMs = activeStartedAtMs,
                durationSec = elapsed,
                sizeBytes = outFile.length(),
                width = activeWidth,
                height = activeHeight,
                deviceName = activeDeviceName,
                starred = pendingAutoStar.get(),
                roadName = activeRoadName,
                eventCount = pendingEventCount.get(),
            ),
        )
        val pruned = clipStore.enforceStorageLimit(storageLimitBytes)
        if (pruned > 0) {
            onLog("Pruned $pruned old recording(s) to stay within quota")
        }
        onLog("Saved clip ${clip.fileName} (${clip.durationSec}s)")
        clip
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.encodeLoop() {
        val outFile = activeFile ?: return
        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var lastReportedSec = -1

        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, activeWidth, activeHeight).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE_BPS)
                setInteger(MediaFormat.KEY_FRAME_RATE, TARGET_FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = codec.createInputSurface()
            codec.start()

            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val bufferInfo = MediaCodec.BufferInfo()

            while (isActive && recording.get()) {
                val snap = snapshotProvider()
                if (activeRoadName.isEmpty() && snap.roadName.isNotEmpty()) {
                    activeRoadName = snap.roadName
                }
                val bmp = videoBitmapProvider()?.takeUnless { it.isRecycled }
                val showBadges = showBadgesProvider()
                val canvas = runCatching { inputSurface.lockHardwareCanvas() }
                    .getOrElse { inputSurface.lockCanvas(null) }
                try {
                    renderer.render(
                        canvas = canvas,
                        width = activeWidth,
                        height = activeHeight,
                        visibleArea = null,
                        snapshot = snap,
                        videoBitmap = bmp,
                        showTelemetryBadges = showBadges,
                    )
                } finally {
                    inputSurface.unlockCanvasAndPost(canvas)
                }

                val pair = drainEncoder(codec, muxer, bufferInfo, muxerStarted, trackIndex, endOfStream = false)
                muxerStarted = pair.first
                trackIndex = pair.second

                val sec = ((System.currentTimeMillis() - activeStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
                if (sec != lastReportedSec) {
                    lastReportedSec = sec
                    onStateChanged(true, sec)
                }
                delay(FRAME_INTERVAL_MS)
            }

            runCatching { codec.signalEndOfInputStream() }
            val pair = drainEncoder(codec, muxer, bufferInfo, muxerStarted, trackIndex, endOfStream = true)
            muxerStarted = pair.first
        } catch (e: Throwable) {
            onLog("Recording encoder error: ${e.message ?: e.javaClass.simpleName}")
            recording.set(false)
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
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
        return muxerStarted to trackIndex
    }

    companion object {
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        private const val TARGET_FPS = 20
        private const val FRAME_INTERVAL_MS = 50L
        private const val BITRATE_BPS = 4_000_000
    }
}
