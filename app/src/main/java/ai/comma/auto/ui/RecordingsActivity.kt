package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.recording.ClipStore
import ai.comma.auto.recording.RecordedClip
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class RecordingsActivity : AppCompatActivity() {

    private lateinit var clipStore: ClipStore
    private lateinit var txtStorageSummary: TextView
    private lateinit var progressStorageQuota: LinearProgressIndicator
    private lateinit var btnFilterAll: MaterialButton
    private lateinit var btnFilterStarred: MaterialButton
    private lateinit var txtEmptyState: TextView
    private lateinit var clipsContainer: LinearLayout

    private var starredOnly: Boolean = false
    private val thumbJobs = mutableListOf<Job>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recordings)

        val orchestrator = CommaAutoApp.orchestrator(this)
        clipStore = orchestrator.clipStore
        txtStorageSummary = findViewById(R.id.txtStorageSummary)
        progressStorageQuota = findViewById(R.id.progressStorageQuota)
        btnFilterAll = findViewById(R.id.btnFilterAll)
        btnFilterStarred = findViewById(R.id.btnFilterStarred)
        txtEmptyState = findViewById(R.id.txtEmptyState)
        clipsContainer = findViewById(R.id.clipsContainer)

        findViewById<MaterialButton>(R.id.btnBack).setOnClickListener { finish() }
        btnFilterAll.setOnClickListener {
            starredOnly = false
            updateFilterButtons()
            refreshList()
        }
        btnFilterStarred.setOnClickListener {
            starredOnly = true
            updateFilterButtons()
            refreshList()
        }
        updateFilterButtons()
        refreshList()
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun updateFilterButtons() {
        val activeColor = getColor(R.color.comma_cyan)
        val inactiveColor = getColor(R.color.comma_text_secondary)
        btnFilterAll.setTextColor(if (!starredOnly) activeColor else inactiveColor)
        btnFilterStarred.setTextColor(if (starredOnly) activeColor else inactiveColor)
    }

    private fun refreshList() {
        thumbJobs.forEach { it.cancel() }
        thumbJobs.clear()

        val allClips = clipStore.listClips()
        val limitGb = CommaAutoApp.orchestrator(this).currentSettings().recordingStorageLimitGb
        val totalBytes = clipStore.totalSizeBytes()
        val totalMb = totalBytes / (1024.0 * 1024.0)
        val limitBytes = (limitGb.toLong() * 1024L * 1024L * 1024L).coerceAtLeast(1L)
        val pct = ((totalBytes.toDouble() / limitBytes.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)

        progressStorageQuota.setProgressCompat(pct, true)
        txtStorageSummary.text = getString(R.string.recordings_summary_fmt, allClips.size, totalMb, limitGb)

        val visibleClips = if (starredOnly) allClips.filter { it.starred } else allClips
        clipsContainer.removeAllViews()
        if (visibleClips.isEmpty()) {
            txtEmptyState.text = getString(
                if (starredOnly && allClips.isNotEmpty()) R.string.recordings_empty_starred else R.string.recordings_empty,
            )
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
                setBackgroundColor(0xFF0E131D.toInt())
                layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply {
                    marginEnd = (10 * density).toInt()
                }
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val title = TextView(this).apply {
                text = if (clip.starred) {
                    getString(R.string.clip_title_starred_fmt, clip.fileName)
                } else {
                    clip.fileName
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
            actionsRow.addView(actionBtn(getString(R.string.clip_action_export)) {
                val uri = clipStore.exportToPublicMovies(this, clip)
                val msg = if (uri != null) "Exported to Movies/CommaAuto" else "Export failed"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            })
            actionsRow.addView(actionBtn(getString(R.string.clip_action_share)) { shareClip(clip) })
            actionsRow.addView(actionBtn(getString(R.string.clip_action_delete)) {
                clipStore.deleteClip(clip.id)
                refreshList()
            })

            col.addView(headerRow)
            col.addView(actionsRow)
            card.addView(col)
            clipsContainer.addView(card)

            val job = lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    loadVideoThumbnail(clip.filePath, thumbW, thumbH)
                }
                if (!isDestroyed && bmp != null && thumbView.tag == clip.id) {
                    thumbView.setImageBitmap(bmp)
                }
            }
            thumbJobs += job
        }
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
            textSize = 11f
            setPadding(12, 4, 12, 4)
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { setMargins(4, 0, 4, 0) }
            setOnClickListener { onClick() }
        }
    }

    private fun playClip(clip: RecordedClip) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(clip.filePath))
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "No video player found for MP4", Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareClip(clip: RecordedClip) {
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", File(clip.filePath))
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share Drive Clip"))
    }
}
