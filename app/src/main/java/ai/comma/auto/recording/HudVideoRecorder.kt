package ai.comma.auto.recording

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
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
 * An MP4 can only be played once it is closed, so a long recording becomes several files of [SEGMENT_MS].
 */
class HudVideoRecorder(
    private val clipStore: ClipStore,
    private val snapshotProvider: () -> OpenpilotUiSnapshot,
    private val videoBitmapProvider: () -> Bitmap?,
    private val showBadgesProvider: () -> Boolean,
    private val onStateChanged: (recording: Boolean, durationSec: Int) -> Unit,
    private val onLog: (String) -> Unit,
    private val storageLimitBytes: () -> Long,
    private val onFailed: () -> Unit = {},
) {
    private val renderer = OpenpilotCanvasRenderer()
    private val recording = AtomicBoolean(false)
    private val stateLock = Any()
    private val pendingEventCount = AtomicInteger(0)
    private val pendingAutoStar = AtomicBoolean(false)
    private val pendingUserStar = AtomicBoolean(false)

    private var recordJob: Job? = null
    private var stopping: Boolean = false
    @Volatile
    private var activeId: String = ""
    @Volatile
    private var activeFile: File? = null
    @Volatile
    private var activeStartedAtMs: Long = 0L
    @Volatile
    private var segmentStartedAtMs: Long = 0L
    @Volatile
    private var lastClip: RecordedClip? = null
    private var activeDeviceName: String = "comma"
    @Volatile
    private var activeRoadName: String = ""
    private var activeWidth: Int = DEFAULT_WIDTH
    private var activeHeight: Int = DEFAULT_HEIGHT

    fun isRecording(): Boolean = recording.get()

    fun activeClipId(): String? = if (recording.get()) activeId.takeIf { it.isNotEmpty() } else null

    /** Seconds into the file of [activeClipId]. */
    fun activeElapsedSec(): Int {
        val started = segmentStartedAtMs
        if (!recording.get() || started <= 0L) return 0
        return elapsedSecSince(started)
    }

    private fun elapsedSecSince(startedAtMs: Long): Int =
        ((System.currentTimeMillis() - startedAtMs) / 1000L).toInt().coerceAtLeast(0)

    /** A moment that the user marked counts as the user's own star, which the storage limit never deletes. */
    fun noteClipEvent(autoStar: Boolean, byUser: Boolean = false) {
        if (!recording.get()) return
        pendingEventCount.incrementAndGet()
        if (autoStar) {
            (if (byUser) pendingUserStar else pendingAutoStar).set(true)
        }
    }

    fun start(
        scope: CoroutineScope,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
    ): Boolean = synchronized(stateLock) {
        if (stopping || recording.get()) return@synchronized false
        if (!clipStore.hasFreeSpace()) {
            onLog("Not recording: this phone is almost full")
            onFailed()
            return@synchronized false
        }
        recording.set(true)

        val alignedW = (width / 16) * 16
        val alignedH = (height / 16) * 16
        activeWidth = alignedW.coerceAtLeast(640)
        activeHeight = alignedH.coerceAtLeast(368)

        activeStartedAtMs = System.currentTimeMillis()
        activeDeviceName = snapshotProvider().friendlyDeviceName.ifEmpty { "comma" }
        lastClip = null
        beginSegment()

        onStateChanged(true, 0)
        onLog("Recording started -> ${activeFile?.name}")

        recordJob = scope.launch(Dispatchers.Default) {
            encodeLoop()
        }
        true
    }

    private fun beginSegment() = synchronized(stateLock) {
        val now = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        activeId = "comma_${stamp}_$now"
        activeFile = clipStore.allocateClipFile(activeId)
        segmentStartedAtMs = now
        activeRoadName = snapshotProvider().roadName
        pendingEventCount.set(0)
        pendingAutoStar.set(false)
        pendingUserStar.set(false)
    }

    /** Returns the last file of the recording. */
    suspend fun stop(): RecordedClip? = withContext(Dispatchers.IO) {
        val job = synchronized(stateLock) {
            if (stopping || !recording.getAndSet(false)) return@withContext null
            stopping = true
            recordJob.also { recordJob = null }
        }
        try {
            job?.join()

            onStateChanged(false, 0)
            if (lastClip == null) onLog("Recording stopped (no frames encoded)")
            lastClip
        } finally {
            synchronized(stateLock) {
                stopping = false
            }
        }
    }

    /** Lists the finished file, so that nothing that happens later can lose it. */
    private fun saveSegment(outFile: File) {
        val clip = clipStore.saveMetadata(
            RecordedClip(
                id = activeId,
                filePath = outFile.absolutePath,
                fileName = outFile.name,
                createdAtMs = segmentStartedAtMs,
                durationSec = elapsedSecSince(segmentStartedAtMs).coerceAtLeast(1),
                sizeBytes = outFile.length(),
                width = activeWidth,
                height = activeHeight,
                deviceName = activeDeviceName,
                starred = pendingUserStar.get(),
                roadName = activeRoadName,
                eventCount = pendingEventCount.get(),
                autoStarred = pendingAutoStar.get(),
            ),
        )
        lastClip = clip
        onLog("Saved clip ${clip.fileName} (${clip.durationSec}s)")
        val pruned = clipStore.enforceStorageLimit(storageLimitBytes(), justSavedId = clip.id)
        if (pruned > 0) {
            onLog("Pruned $pruned old recording(s) to stay within quota")
        }
    }

    private suspend fun CoroutineScope.encodeLoop() {
        while (encodeSegment() && isActive && recording.get() && clipStore.hasFreeSpace()) beginSegment()
        if (recording.getAndSet(false)) { // nobody asked it to stop
            if (!clipStore.hasFreeSpace()) onLog("Recording stopped: this phone is almost full")
            onFailed()
            onStateChanged(false, 0)
        }
    }

    /** Encodes one file. Returns false when recording cannot go on; what can be played is kept either way. */
    private suspend fun CoroutineScope.encodeSegment(): Boolean {
        val outFile = activeFile ?: return false
        var codec: MediaCodec? = null
        var inputSurface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        var lastReportedSec = -1
        var failed = false
        var playable = false
        val segmentEndMs = SystemClock.elapsedRealtime() + SEGMENT_MS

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

            while (isActive && recording.get() && SystemClock.elapsedRealtime() < segmentEndMs) {
                val frameStartMs = SystemClock.elapsedRealtime()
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

                val sec = elapsedSecSince(activeStartedAtMs)
                if (sec != lastReportedSec) {
                    lastReportedSec = sec
                    onStateChanged(true, sec)
                    if (!clipStore.hasFreeSpace()) break
                }
                val elapsedMs = SystemClock.elapsedRealtime() - frameStartMs
                delay((FRAME_INTERVAL_MS - elapsedMs).coerceAtLeast(1L))
            }

            runCatching { codec.signalEndOfInputStream() }
            val pair = drainEncoder(codec, muxer, bufferInfo, muxerStarted, trackIndex, endOfStream = true)
            muxerStarted = pair.first
        } catch (e: Throwable) {
            failed = true
            onLog("Recording encoder error: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { inputSurface?.release() }
            if (muxerStarted) {
                playable = runCatching { muxer?.stop() }.isSuccess
            }
            runCatching { muxer?.release() }
        }
        if (!playable || outFile.length() < 1024L) {
            runCatching { outFile.delete() }
            return false
        }
        return runCatching { saveSegment(outFile) }
            .onFailure { onLog("Could not save the recording: ${it.message ?: it.javaClass.simpleName}") }
            .isSuccess && !failed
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
        private const val SEGMENT_MS = 5L * 60L * 1000L
        private const val TARGET_FPS = 20
        private const val FRAME_INTERVAL_MS = 50L
        private const val BITRATE_BPS = 4_000_000
    }
}
