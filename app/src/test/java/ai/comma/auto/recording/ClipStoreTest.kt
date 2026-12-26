package ai.comma.auto.recording

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipStoreTest {

    private lateinit var tempDir: File
    private lateinit var store: ClipStore

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("clip_store_test").toFile()
        store = ClipStore(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun listsSortsStarsAndPrunesOldestUnstarredClipsUnderLimit() {
        val fOld = store.allocateClipFile("clip_old").apply { writeBytes(ByteArray(600)) }
        val fStar = store.allocateClipFile("clip_star").apply { writeBytes(ByteArray(600)) }
        val fNew = store.allocateClipFile("clip_new").apply { writeBytes(ByteArray(600)) }

        store.saveMetadata(
            RecordedClip("clip_old", fOld.absolutePath, "old.mp4", 1_000L, 10, 600L, 1280, 720, "comma 4", starred = false),
        )
        store.saveMetadata(
            RecordedClip("clip_star", fStar.absolutePath, "star.mp4", 2_000L, 12, 600L, 1280, 720, "comma 4", starred = false),
        )
        store.saveMetadata(
            RecordedClip("clip_new", fNew.absolutePath, "new.mp4", 3_000L, 14, 600L, 1280, 720, "comma 4", starred = false),
        )

        store.setStarred("clip_star", true)

        val listed = store.listClips()
        assertEquals(listOf("clip_new", "clip_star", "clip_old"), listed.map { it.id })
        assertEquals(1800L, store.totalSizeBytes())

        // Enforce 1200B quota: deletes clip_old (600B), protects starred clip_star and newest clip_new
        val deletedCount = store.enforceStorageLimit(1200L)
        assertEquals(1, deletedCount)
        assertFalse(fOld.exists())
        assertTrue(fStar.exists())
        assertTrue(fNew.exists())

        val remaining = store.listClips()
        assertEquals(listOf("clip_new", "clip_star"), remaining.map { it.id })
        assertTrue(remaining.first { it.id == "clip_star" }.starred)

        assertTrue(store.deleteClip("clip_new"))
        assertEquals(listOf("clip_star"), store.listClips().map { it.id })
    }

    private fun save(id: String, createdAtMs: Long, starred: Boolean = false, autoStarred: Boolean = false) {
        val file = store.allocateClipFile(id).apply { writeBytes(ByteArray(600)) }
        store.saveMetadata(
            RecordedClip(id, file.absolutePath, file.name, createdAtMs, 10, 600L, 1280, 720, "comma 4", starred, autoStarred = autoStarred),
        )
    }

    private fun ids() = store.listClips().map { it.id }

    @Test
    fun automaticStarsGoLastAndTheUsersStarsAndTheNewClipStay() {
        save("mine", 1L, starred = true)
        save("auto_old", 2L, autoStarred = true)
        save("auto_new", 3L, autoStarred = true)
        save("plain", 4L)
        save("new", 5L)

        store.enforceStorageLimit(2_400L, justSavedId = "new")
        assertEquals(listOf("new", "auto_new", "auto_old", "mine"), ids())
        store.enforceStorageLimit(1_800L, justSavedId = "new")
        assertEquals(listOf("new", "auto_new", "mine"), ids())
        store.setStarred("auto_new", true) // from now on the user's own
        store.enforceStorageLimit(1L, justSavedId = "new")
        assertEquals(listOf("new", "auto_new", "mine"), ids())
    }

    @Test
    fun starsFromBeforeTheAppMarkedItsOwnAreTheUsers() {
        store.allocateClipFile("old").writeBytes(ByteArray(600))
        File(tempDir, "old.json").writeText("""{"id":"old","starred":true}""")
        store.enforceStorageLimit(1L)
        assertTrue(store.listClips().single().run { starred && !autoStarred })
    }

    @Test
    fun onlyTheAppsOwnUnfinishedVideosAreFound() {
        save("comma_20260101_120000_1767268800000", 1L)
        for (name in listOf("comma_20260101_130000_1767272400000.mp4", "loop_20260101_130000_1767272400000.mp4", "holiday.mp4", "comma_notes.txt")) {
            File(tempDir, name).writeBytes(ByteArray(10))
        }
        assertEquals(
            setOf("comma_20260101_130000_1767272400000.mp4", "loop_20260101_130000_1767272400000.mp4"),
            store.unfinishedFiles().map { it.name }.toSet(),
        )
    }
}
