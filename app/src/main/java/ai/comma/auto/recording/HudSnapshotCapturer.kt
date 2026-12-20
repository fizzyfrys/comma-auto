package ai.comma.auto.recording

import ai.comma.auto.model.OpenpilotUiSnapshot
import ai.comma.auto.render.OpenpilotCanvasRenderer
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

data class CapturedSnapshot(
    val id: String,
    val filePath: String,
    val fileName: String,
    val createdAtMs: Long,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val roadName: String,
    val speedText: String,
)

/**
 * Captures single-frame HUD + road PNG snapshots locally and renders on-demand JPEG frames
 * for Browser View /snapshot.jpg.
 */
class HudSnapshotCapturer(
    val snapshotsDir: File,
) {
    constructor(context: Context) : this(File(context.filesDir, "snapshots"))

    private val lock = Any()
    private val renderer = OpenpilotCanvasRenderer()

    init {
        snapshotsDir.mkdirs()
    }

    fun capturePng(
        snapshot: OpenpilotUiSnapshot,
        videoBitmap: Bitmap?,
        showBadges: Boolean,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        nowMs: Long = System.currentTimeMillis(),
    ): CapturedSnapshot? = synchronized(lock) {
        snapshotsDir.mkdirs()
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(180)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            renderer.render(
                canvas = Canvas(bmp),
                width = w,
                height = h,
                visibleArea = null,
                snapshot = snapshot,
                videoBitmap = videoBitmap?.takeUnless { it.isRecycled },
                showTelemetryBadges = showBadges,
            )
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            val id = "snap_${stamp}_$nowMs"
            val fileName = "$id.png"
            val pngFile = File(snapshotsDir, fileName)
            FileOutputStream(pngFile).use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            val unit = if (snapshot.isMetric) "km/h" else "mph"
            val speedText = "${snapshot.displaySpeed.roundToInt()} $unit"
            val captured = CapturedSnapshot(
                id = id,
                filePath = pngFile.absolutePath,
                fileName = fileName,
                createdAtMs = nowMs,
                sizeBytes = pngFile.length(),
                width = w,
                height = h,
                roadName = snapshot.roadName,
                speedText = speedText,
            )
            saveSidecarLocked(captured)
            pruneOldSnapshotsLocked()
            captured
        } catch (_: Throwable) {
            null
        } finally {
            bmp.recycle()
        }
    }

    fun renderJpegBytes(
        snapshot: OpenpilotUiSnapshot,
        videoBitmap: Bitmap?,
        showBadges: Boolean,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        quality: Int = 88,
    ): ByteArray = synchronized(lock) {
        val w = width.coerceAtLeast(320)
        val h = height.coerceAtLeast(180)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            renderer.render(
                canvas = Canvas(bmp),
                width = w,
                height = h,
                visibleArea = null,
                snapshot = snapshot,
                videoBitmap = videoBitmap?.takeUnless { it.isRecycled },
                showTelemetryBadges = showBadges,
            )
            val baos = ByteArrayOutputStream(64 * 1024)
            bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 100), baos)
            baos.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    fun listSnapshots(): List<CapturedSnapshot> = synchronized(lock) {
        if (!snapshotsDir.exists()) return emptyList()
        val files = snapshotsDir.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
            ?: return emptyList()
        return files.mapNotNull { meta ->
            runCatching {
                val obj = JSONObject(meta.readText())
                val id = obj.getString("id")
                val pngPath = obj.optString("filePath", File(snapshotsDir, "$id.png").absolutePath)
                val pngFile = File(pngPath)
                if (!pngFile.exists()) return@mapNotNull null
                CapturedSnapshot(
                    id = id,
                    filePath = pngFile.absolutePath,
                    fileName = obj.optString("fileName", pngFile.name),
                    createdAtMs = obj.optLong("createdAtMs", pngFile.lastModified()),
                    sizeBytes = pngFile.length().takeIf { it > 0L } ?: obj.optLong("sizeBytes", 0L),
                    width = obj.optInt("width", DEFAULT_WIDTH),
                    height = obj.optInt("height", DEFAULT_HEIGHT),
                    roadName = obj.optString("roadName", ""),
                    speedText = obj.optString("speedText", ""),
                )
            }.getOrNull()
        }.sortedByDescending { it.createdAtMs }
    }

    fun deleteSnapshot(id: String): Boolean = synchronized(lock) {
        if (!isSafeId(id)) return@synchronized false
        val png = File(snapshotsDir, "$id.png")
        val meta = File(snapshotsDir, "$id.json")
        val deletedPng = if (png.exists()) png.delete() else true
        val deletedMeta = if (meta.exists()) meta.delete() else true
        deletedPng && deletedMeta
    }

    fun exportToPublicPictures(context: Context, snap: CapturedSnapshot): Uri? {
        val src = File(snap.filePath)
        if (!src.exists()) return null

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, snap.fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/CommaAuto")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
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
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun saveSidecarLocked(snap: CapturedSnapshot) {
        val metaFile = File(snapshotsDir, "${snap.id}.json")
        val json = JSONObject().apply {
            put("id", snap.id)
            put("filePath", snap.filePath)
            put("fileName", snap.fileName)
            put("createdAtMs", snap.createdAtMs)
            put("sizeBytes", snap.sizeBytes)
            put("width", snap.width)
            put("height", snap.height)
            put("roadName", snap.roadName)
            put("speedText", snap.speedText)
        }
        val payload = json.toString(2)
        val tmpFile = File(snapshotsDir, "${snap.id}.json.tmp")
        tmpFile.writeText(payload)
        if (!tmpFile.renameTo(metaFile)) {
            metaFile.writeText(payload)
            tmpFile.delete()
        }
    }

    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && !id.contains('/') && !id.contains('\\') && !id.contains("..")

    private fun pruneOldSnapshotsLocked() {
        val all = listSnapshots()
        if (all.size <= MAX_SNAPSHOTS) return
        for (old in all.drop(MAX_SNAPSHOTS)) {
            deleteSnapshot(old.id)
        }
    }

    companion object {
        const val DEFAULT_WIDTH = 1280
        const val DEFAULT_HEIGHT = 720
        const val MAX_SNAPSHOTS = 60
    }
}
