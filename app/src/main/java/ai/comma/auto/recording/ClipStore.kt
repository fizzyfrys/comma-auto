package ai.comma.auto.recording

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File

data class RecordedClip(
    val id: String,
    val filePath: String,
    val fileName: String,
    val createdAtMs: Long,
    val durationSec: Int,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val deviceName: String,
    val starred: Boolean = false,
    val roadName: String = "",
    val eventCount: Int = 0,
    /** Set by the app because of an event. Unlike the user's own [starred], the storage limit may still delete it. */
    val autoStarred: Boolean = false,
)

/**
 * Manages locally recorded MP4 Live Copy clips and JSON sidecar metadata in [recordingsDir].
 */
class ClipStore(
    val recordingsDir: File,
) {
    constructor(context: Context) : this(File(context.filesDir, "recordings"))

    private val lock = Any()

    init {
        recordingsDir.mkdirs()
    }

    fun allocateClipFile(id: String): File {
        require(isSafeId(id)) { "Invalid clip id: $id" }
        recordingsDir.mkdirs()
        return File(recordingsDir, "$id.mp4")
    }

    fun listClips(): List<RecordedClip> = synchronized(lock) {
        if (!recordingsDir.exists()) return emptyList()
        val files = recordingsDir.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
            ?: return emptyList()

        return files.mapNotNull { metaFile ->
            runCatching {
                val obj = JSONObject(metaFile.readText())
                val id = obj.getString("id")
                val mp4Path = obj.optString("filePath", File(recordingsDir, "$id.mp4").absolutePath)
                val mp4File = File(mp4Path)
                if (!mp4File.exists()) return@mapNotNull null
                RecordedClip(
                    id = id,
                    filePath = mp4File.absolutePath,
                    fileName = obj.optString("fileName", mp4File.name),
                    createdAtMs = obj.optLong("createdAtMs", mp4File.lastModified()),
                    durationSec = obj.optInt("durationSec", 0),
                    sizeBytes = mp4File.length().takeIf { it > 0L } ?: obj.optLong("sizeBytes", 0L),
                    width = obj.optInt("width", 1280),
                    height = obj.optInt("height", 720),
                    deviceName = obj.optString("deviceName", "comma"),
                    starred = obj.optBoolean("starred", false),
                    roadName = obj.optString("roadName", ""),
                    eventCount = obj.optInt("eventCount", 0),
                    autoStarred = obj.optBoolean("autoStarred", false),
                )
            }.getOrNull()
        }.sortedByDescending { it.createdAtMs }
    }

    fun saveMetadata(clip: RecordedClip): RecordedClip = synchronized(lock) {
        recordingsDir.mkdirs()
        val mp4 = File(clip.filePath)
        val actualSize = if (mp4.exists()) mp4.length() else clip.sizeBytes
        val updated = clip.copy(sizeBytes = actualSize)
        val metaFile = File(recordingsDir, "${updated.id}.json")
        val json = JSONObject().apply {
            put("id", updated.id)
            put("filePath", updated.filePath)
            put("fileName", updated.fileName)
            put("createdAtMs", updated.createdAtMs)
            put("durationSec", updated.durationSec)
            put("sizeBytes", updated.sizeBytes)
            put("width", updated.width)
            put("height", updated.height)
            put("deviceName", updated.deviceName)
            put("starred", updated.starred)
            put("roadName", updated.roadName)
            put("eventCount", updated.eventCount)
            put("autoStarred", updated.autoStarred)
        }
        val payload = json.toString(2)
        val tmpFile = File(recordingsDir, "${updated.id}.json.tmp")
        tmpFile.writeText(payload)
        if (!tmpFile.renameTo(metaFile)) {
            metaFile.writeText(payload)
            tmpFile.delete()
        }
        updated
    }

    fun setStarred(id: String, starred: Boolean): RecordedClip? = synchronized(lock) {
        val current = listClips().firstOrNull { it.id == id } ?: return null
        return saveMetadata(current.copy(starred = starred, autoStarred = false))
    }

    fun incrementEventCount(id: String, autoStar: Boolean = false): RecordedClip? = synchronized(lock) {
        val current = listClips().firstOrNull { it.id == id } ?: return null
        return saveMetadata(
            current.copy(
                eventCount = current.eventCount + 1,
                autoStarred = current.autoStarred || autoStar,
            ),
        )
    }

    fun deleteClip(id: String): Boolean = synchronized(lock) {
        if (!isSafeId(id)) return@synchronized false
        val mp4 = File(recordingsDir, "$id.mp4")
        val meta = File(recordingsDir, "$id.json")
        val deletedMp4 = if (mp4.exists()) mp4.delete() else true
        val deletedMeta = if (meta.exists()) meta.delete() else true
        deletedMp4 && deletedMeta
    }

    fun totalSizeBytes(): Long = synchronized(lock) {
        listClips().sumOf { it.sizeBytes }
    }

    fun hasFreeSpace(): Boolean = recordingsDir.usableSpace >= MIN_FREE_BYTES

    /**
     * Videos the app was still writing when it was killed. They cannot be played. Ask before anything records or
     * saves, because a video that is being written looks the same.
     */
    fun unfinishedFiles(): List<File> = synchronized(lock) {
        recordingsDir.listFiles { f ->
            f.isFile && OWN_VIDEO_NAME.matches(f.name) &&
                !File(recordingsDir, "${f.nameWithoutExtension}.json").exists() &&
                !File(recordingsDir, "${f.nameWithoutExtension}.json.tmp").exists()
        }.orEmpty().toList()
    }

    /**
     * Deletes clips until total clip size is <= [limitBytes]: oldest unstarred ones first, then the oldest the app
     * starred itself. The user's own stars and [justSavedId] are never deleted. Returns number of clips deleted.
     */
    fun enforceStorageLimit(limitBytes: Long, justSavedId: String? = null): Int = synchronized(lock) {
        if (limitBytes <= 0L) return 0
        val allClips = listClips()
        var total = allClips.sumOf { it.sizeBytes }
        if (total <= limitBytes) return 0

        val candidates = allClips
            .filter { !it.starred && it.id != justSavedId }
            .sortedWith(compareBy({ it.autoStarred }, { it.createdAtMs }))

        var deleted = 0
        for (clip in candidates) {
            if (total <= limitBytes) break
            if (deleteClip(clip.id)) {
                total -= clip.sizeBytes
                deleted++
            }
        }
        deleted
    }

    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && !id.contains('/') && !id.contains('\\') && !id.contains("..")

    fun exportToPublicMovies(context: Context, clip: RecordedClip): Uri? {
        val src = File(clip.filePath)
        if (!src.exists()) return null

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, clip.fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/CommaAuto")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            val stream = resolver.openOutputStream(uri)
            if (stream == null) {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            stream.use { out ->
                src.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    companion object {
        private const val MIN_FREE_BYTES = 200L * 1024L * 1024L

        /** The names HudVideoRecorder and RollingClipBuffer give their files. */
        private val OWN_VIDEO_NAME = Regex("""(comma|loop)_\d{8}_\d{6}_\d+\.mp4""")
    }
}
