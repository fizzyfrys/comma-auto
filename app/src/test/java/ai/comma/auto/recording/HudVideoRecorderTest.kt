package ai.comma.auto.recording

import ai.comma.auto.model.OpenpilotUiState
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.nio.ByteBuffer
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HudVideoRecorderTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Volatile
    private var failures = 0
    private val log = CopyOnWriteArrayList<String>()

    private fun recorder(dir: File) = HudVideoRecorder(
        clipStore = ClipStore(dir),
        snapshotProvider = { OpenpilotUiState().snapshot() },
        videoBitmapProvider = { null },
        showBadgesProvider = { false },
        onStateChanged = { _, _ -> },
        onLog = { log += it },
        storageLimitBytes = { Long.MAX_VALUE },
        onFailed = { failures++ },
    )

    @Test
    fun doesNotStartOnAFullPhone() = runBlocking {
        val full = object : File(folder.root.path) {
            override fun getUsableSpace() = 1_000_000L
        }
        val recorder = recorder(full)
        assertFalse(recorder.start(CoroutineScope(Dispatchers.Default)))
        assertFalse(recorder.isRecording())
        assertEquals(1, failures)
        assertNull(recorder.stop())
    }

    /** Gives one sample for every look, so that the recorder has something to write. */
    @Implements(MediaCodec::class)
    class FakeEncoder {
        private var formatSent = false
        private var ending = false

        @Implementation
        fun createInputSurface() = Surface(SurfaceTexture(0))

        @Implementation
        fun signalEndOfInputStream() {
            ending = true
        }

        @Implementation
        fun dequeueOutputBuffer(info: MediaCodec.BufferInfo, timeoutUs: Long): Int {
            check(!broken) { "encoder died" }
            if (!formatSent) return MediaCodec.INFO_OUTPUT_FORMAT_CHANGED.also { formatSent = true }
            if (!ending && Random.nextBoolean()) return MediaCodec.INFO_TRY_AGAIN_LATER
            info.set(0, 1_000, 0L, if (ending) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            return 0
        }

        @Implementation
        fun getOutputFormat() = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 1280, 720)

        @Implementation
        fun getOutputBuffer(index: Int): ByteBuffer = ByteBuffer.allocate(1_000)

        @Implementation
        fun releaseOutputBuffer(index: Int, render: Boolean) = Unit

        companion object {
            @Volatile
            var broken = false
        }
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!check()) {
            assertTrue("$what: $log", System.currentTimeMillis() < until)
            Thread.sleep(20)
        }
    }

    @Test
    @Config(sdk = [34], shadows = [FakeEncoder::class])
    fun savesALongDriveInPartsAndKeepsWhatWasRecordedBeforeAFailure() = runBlocking {
        FakeEncoder.broken = false
        val roomy = object : File(folder.root.path) {
            override fun getUsableSpace() = Long.MAX_VALUE
        }
        val store = ClipStore(roomy)
        val recorder = recorder(roomy)
        fun size(id: String?) = File(folder.root, "$id.mp4").length()
        assertTrue(recorder.start(CoroutineScope(Dispatchers.Default)))
        val first = recorder.activeClipId()
        waitFor("video") { size(first) > 2_000 }
        recorder.noteClipEvent(autoStar = true)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        waitFor("first part saved") { store.listClips().size == 1 && recorder.activeClipId() != first }
        assertTrue(store.listClips().single().run { id == first && autoStarred && eventCount == 1 })

        assertTrue(recorder.isRecording())
        val second = recorder.activeClipId()
        waitFor("more video") { size(second) > 2_000 }
        FakeEncoder.broken = true
        waitFor("given up") { !recorder.isRecording() }
        assertEquals(1, failures)
        val clips = store.listClips()
        assertEquals(setOf(first, second), clips.map { it.id }.toSet())
        assertFalse("the event belongs to the first part", clips.first { it.id == second }.autoStarred)
    }
}
