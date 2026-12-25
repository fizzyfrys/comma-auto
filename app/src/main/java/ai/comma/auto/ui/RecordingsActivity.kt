package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.recording.CapturedSnapshot
import ai.comma.auto.recording.ClipStore
import ai.comma.auto.recording.HudSnapshotCapturer
import ai.comma.auto.recording.RecordedClip
import ai.comma.auto.service.CommaConnectionOrchestrator
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class RecordingsActivity : AppCompatActivity() {

    private enum class GalleryFilter {
        ALL,
        STARRED,
        EVENTS,
        SNAPS,
    }

    private lateinit var orchestrator: CommaConnectionOrchestrator
    private lateinit var clipStore: ClipStore
    private lateinit var snapshotCapturer: HudSnapshotCapturer
    private lateinit var txtStorageSummary: TextView
    private lateinit var progressStorageQuota: LinearProgressIndicator
    private lateinit var btnStorageLimit: MaterialButton
    private lateinit var txtEmptyState: TextView
    private lateinit var clipsContainer: LinearLayout

    private var activeFilter: GalleryFilter = GalleryFilter.ALL
    private val thumbJobs = mutableListOf<Job>()
    private val thumbSemaphore = Semaphore(3)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recordings)
        padForSystemBars(findViewById(R.id.recordingsRoot))

        orchestrator = CommaAutoApp.orchestrator(this)
        clipStore = orchestrator.clipStore
        snapshotCapturer = orchestrator.snapshotCapturer
        txtStorageSummary = findViewById(R.id.txtStorageSummary)
        progressStorageQuota = findViewById(R.id.progressStorageQuota)
        btnStorageLimit = findViewById(R.id.btnStorageLimit)
        txtEmptyState = findViewById(R.id.txtEmptyState)
        clipsContainer = findViewById(R.id.clipsContainer)

        findViewById<MaterialButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<ChipGroup>(R.id.filterGroup).setOnCheckedStateChangeListener { _, checked ->
            activeFilter = when (checked.firstOrNull()) {
                R.id.btnFilterStarred -> GalleryFilter.STARRED
                R.id.btnFilterEvents -> GalleryFilter.EVENTS
                R.id.btnFilterSnaps -> GalleryFilter.SNAPS
                else -> GalleryFilter.ALL
            }
            refreshList()
        }

        btnStorageLimit.setOnClickListener { showStorageLimitChoices(orchestrator) { refreshList() } }
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_SNAPSHOTS, false)) {
            findViewById<ChipGroup>(R.id.filterGroup).check(R.id.btnFilterSnaps)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun refreshList() {
        thumbJobs.forEach { it.cancel() }
        thumbJobs.clear()

        val allClips = clipStore.listClips()
        val limitGb = orchestrator.currentSettings().recordingStorageLimitGb
        val totalBytes = allClips.sumOf { it.sizeBytes }
        val totalMb = totalBytes / (1024.0 * 1024.0)
        val limitBytes = (limitGb.toLong() * 1024L * 1024L * 1024L).coerceAtLeast(1L)
        val pct = ((totalBytes.toDouble() / limitBytes.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)

        progressStorageQuota.setProgressCompat(pct, true)
        txtStorageSummary.text = getString(R.string.recordings_summary_fmt, countText(R.plurals.count_recordings, allClips.size), totalMb, limitGb)
        btnStorageLimit.text = getString(
            R.string.setting_value_fmt,
            getString(R.string.label_storage_limit),
            getString(R.string.storage_limit_fmt, limitGb),
        )

        val ownStarsFillLimit = allClips.filter { it.starred }.sumOf { it.sizeBytes } >= limitBytes
        findViewById<TextView>(R.id.txtStorageNote).setText(
            if (ownStarsFillLimit) R.string.recordings_stars_over_limit else R.string.recordings_limit_note,
        )

        clipsContainer.removeAllViews()
        if (activeFilter == GalleryFilter.SNAPS) {
            renderSnapshotsList(snapshotCapturer.listSnapshots())
            return
        }

        val visibleClips = when (activeFilter) {
            GalleryFilter.ALL -> allClips
            GalleryFilter.STARRED -> allClips.filter { it.starred || it.autoStarred }
            GalleryFilter.EVENTS -> allClips.filter { it.eventCount > 0 }
            GalleryFilter.SNAPS -> emptyList()
        }
        if (visibleClips.isEmpty()) {
            val emptyRes = when {
                activeFilter == GalleryFilter.STARRED && allClips.isNotEmpty() -> R.string.recordings_empty_starred
                activeFilter == GalleryFilter.EVENTS && allClips.isNotEmpty() -> R.string.recordings_empty_events
                else -> R.string.recordings_empty
            }
            txtEmptyState.text = getString(emptyRes)
            txtEmptyState.visibility = View.VISIBLE
            return
        }
        txtEmptyState.visibility = View.GONE

        val dateFmt = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US)
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val marginBottom = (10 * density).toInt()
        val thumbW = (104 * density).toInt()
        val thumbH = (60 * density).toInt()

        for (clip in visibleClips) {
            val card = MaterialCardView(this).apply {
                setCardBackgroundColor(getColor(R.color.comma_surface))
                strokeColor = getColor(R.color.comma_border)
                strokeWidth = (1 * density).toInt()
                radius = 12f * density
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, 0, 0, marginBottom) }
            }

            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val thumbView = ImageView(this).apply {
                tag = clip.id
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = getString(R.string.desc_clip_picture)
                setBackgroundColor(0xFF0E131D.toInt())
                layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
                    marginEnd = (10 * density).toInt()
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val baseTitle = if (clip.roadName.isNotBlank()) {
                "${clip.roadName} · ${clip.fileName}"
            } else {
                clip.fileName
            }
            val title = TextView(this).apply {
                val decorated = when {
                    clip.starred -> getString(R.string.clip_title_starred_fmt, baseTitle)
                    clip.autoStarred -> getString(R.string.clip_title_auto_starred_fmt, baseTitle)
                    else -> baseTitle
                }
                text = if (clip.eventCount > 0) {
                    getString(R.string.clip_title_events_fmt, decorated, countText(R.plurals.count_events, clip.eventCount))
                } else {
                    decorated
                }
                setTextColor(getColor(R.color.comma_text_primary))
                textSize = 14f
            }

            val meta = TextView(this).apply {
                val sizeMb = clip.sizeBytes / (1024.0 * 1024.0)
                text = getString(
                    R.string.clip_meta_fmt,
                    dateFmt.format(Date(clip.createdAtMs)),
                    clip.durationSec,
                    sizeMb,
                    clip.deviceName,
                    clip.width,
                    clip.height,
                )
                setTextColor(getColor(R.color.comma_text_secondary))
                textSize = 12f
                setPadding(0, (4 * density).toInt(), 0, 0)
            }

            textCol.addView(title)
            textCol.addView(meta)
            headerRow.addView(thumbView)
            headerRow.addView(textCol)

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (10 * density).toInt(), 0, 0)
            }

            actionsRow.addView(actionBtn(getString(R.string.clip_action_play)) { playClip(clip) })
            actionsRow.addView(
                actionBtn(getString(if (clip.starred) R.string.clip_action_unstar else R.string.clip_action_star)) {
                    clipStore.setStarred(clip.id, !clip.starred)
                    refreshList()
                },
            )
            actionsRow.addView(actionBtn(getString(R.string.clip_action_share)) { shareClip(clip) })
            actionsRow.addView(
                moreBtn(
                    onExport = { exportClip(clip) },
                    onDelete = {
                        confirmDelete(R.string.delete_clip_title, clip.fileName) { clipStore.deleteClip(clip.id) }
                    },
                ),
            )

            col.addView(headerRow)
            col.addView(actionsRow)
            card.addView(col)
            clipsContainer.addView(card)

            val job = lifecycleScope.launch {
                val bmp = thumbSemaphore.withPermit {
                    withContext(Dispatchers.IO) {
                        loadVideoThumbnail(clip.filePath, thumbW, thumbH)
                    }
                }
                if (!isDestroyed && bmp != null && thumbView.tag == clip.id) {
                    thumbView.setImageBitmap(bmp)
                }
            }
            thumbJobs += job
        }
    }

    private fun renderSnapshotsList(snapshots: List<CapturedSnapshot>) {
        if (snapshots.isEmpty()) {
            txtEmptyState.text = getString(R.string.snapshots_empty)
            txtEmptyState.visibility = View.VISIBLE
            return
        }
        txtEmptyState.visibility = View.GONE

        val dateFmt = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US)
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val marginBottom = (10 * density).toInt()
        val thumbW = (104 * density).toInt()
        val thumbH = (60 * density).toInt()

        for (snap in snapshots) {
            val card = MaterialCardView(this).apply {
                setCardBackgroundColor(getColor(R.color.comma_surface))
                strokeColor = getColor(R.color.comma_border)
                strokeWidth = (1 * density).toInt()
                radius = 12f * density
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { setMargins(0, 0, 0, marginBottom) }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad, pad, pad)
            }
            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val thumbView = ImageView(this).apply {
                tag = snap.id
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = getString(R.string.desc_snapshot_picture)
                setBackgroundColor(0xFF0E131D.toInt())
                layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
                    marginEnd = (10 * density).toInt()
                }
                setOnClickListener { viewSnapshot(snap) }
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val title = TextView(this).apply {
                val roadLabel = snap.roadName.ifBlank { getString(R.string.snapshot_untitled) }
                text = if (snap.speedText.isNotBlank()) "$roadLabel · ${snap.speedText}" else roadLabel
                setTextColor(getColor(R.color.comma_text_primary))
                textSize = 14f
            }
            val sizeKb = (snap.sizeBytes / 1024L).coerceAtLeast(1L)
            val meta = TextView(this).apply {
                text = getString(
                    R.string.snapshot_meta_fmt,
                    dateFmt.format(Date(snap.createdAtMs)),
                    sizeKb,
                    snap.width,
                    snap.height,
                    snap.fileName,
                )
                setTextColor(getColor(R.color.comma_text_secondary))
                textSize = 12f
                setPadding(0, (4 * density).toInt(), 0, 0)
            }
            textCol.addView(title)
            textCol.addView(meta)
            headerRow.addView(thumbView)
            headerRow.addView(textCol)

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (10 * density).toInt(), 0, 0)
            }
            actionsRow.addView(actionBtn(getString(R.string.clip_action_open)) { viewSnapshot(snap) })
            actionsRow.addView(actionBtn(getString(R.string.clip_action_share)) { shareSnapshot(snap) })
            actionsRow.addView(
                moreBtn(
                    onExport = { exportSnapshot(snap) },
                    onDelete = {
                        confirmDelete(R.string.delete_snapshot_title, snap.fileName) {
                            snapshotCapturer.deleteSnapshot(snap.id)
                        }
                    },
                ),
            )

            col.addView(headerRow)
            col.addView(actionsRow)
            card.addView(col)
            clipsContainer.addView(card)

            val job = lifecycleScope.launch {
                val bmp = thumbSemaphore.withPermit {
                    withContext(Dispatchers.IO) {
                        loadSnapshotThumbnail(snap.filePath, thumbW, thumbH)
                    }
                }
                if (!isDestroyed && bmp != null && thumbView.tag == snap.id) {
                    thumbView.setImageBitmap(bmp)
                }
            }
            thumbJobs += job
        }
    }

    private fun loadSnapshotThumbnail(filePath: String, targetW: Int, targetH: Int): Bitmap? {
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) return null
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(filePath, opts)
            var inSample = 1
            while ((opts.outWidth / inSample) > targetW * 2 && (opts.outHeight / inSample) > targetH * 2) {
                inSample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = inSample }
            BitmapFactory.decodeFile(filePath, decodeOpts)
        }.getOrNull()
    }

    private fun loadVideoThumbnail(filePath: String, targetW: Int, targetH: Int): Bitmap? {
        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(filePath)
            val raw = retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
            raw?.let { src ->
                val scaled = Bitmap.createScaledBitmap(src, targetW.coerceAtLeast(1), targetH.coerceAtLeast(1), true)
                if (scaled !== src) src.recycle()
                scaled
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun actionBtn(label: String, onClick: () -> Unit): MaterialButton {
        return MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 13f
            val side = (4 * resources.displayMetrics.density).toInt()
            setPadding(side, 0, side, 0)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { setMargins(4, 0, 4, 0) }
            setOnClickListener { onClick() }
        }
    }

    private fun moreBtn(onExport: () -> Unit, onDelete: () -> Unit): MaterialButton {
        val button = actionBtn(getString(R.string.action_more)) {}
        button.setOnClickListener {
            PopupMenu(this, button).apply {
                menu.add(R.string.clip_action_export).setOnMenuItemClickListener {
                    onExport()
                    true
                }
                menu.add(R.string.clip_action_delete).setOnMenuItemClickListener {
                    onDelete()
                    true
                }
            }.show()
        }
        return button
    }

    private fun confirmDelete(@StringRes title: Int, name: String, delete: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(getString(R.string.delete_message_fmt, name))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.clip_action_delete) { _, _ ->
                delete()
                refreshList()
            }
            .show()
    }

    private fun exportClip(clip: RecordedClip) {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) { clipStore.exportToPublicMovies(this@RecordingsActivity, clip) }
            toast(if (uri != null) R.string.msg_exported_movies else R.string.msg_export_failed)
        }
    }

    private fun exportSnapshot(snap: CapturedSnapshot) {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                snapshotCapturer.exportToPublicPictures(this@RecordingsActivity, snap)
            }
            toast(if (uri != null) R.string.msg_exported_pictures else R.string.msg_export_failed)
        }
    }

    private fun playClip(clip: RecordedClip) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(clip.filePath))
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure {
            toast(R.string.msg_no_video_app)
        }
    }

    private fun shareClip(clip: RecordedClip) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(clip.filePath))
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.clip_action_share)))
        }.onFailure {
            toast(R.string.msg_share_failed)
        }
    }

    private fun viewSnapshot(snap: CapturedSnapshot) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(snap.filePath))
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/png")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure {
            toast(R.string.msg_no_image_app)
        }
    }

    private fun shareSnapshot(snap: CapturedSnapshot) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(snap.filePath))
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.clip_action_share)))
        }.onFailure {
            toast(R.string.msg_share_failed)
        }
    }

    companion object {
        private const val EXTRA_SNAPSHOTS = "snapshots"

        fun createIntent(context: Context, snapshots: Boolean): Intent =
            Intent(context, RecordingsActivity::class.java).putExtra(EXTRA_SNAPSHOTS, snapshots)
    }
}
