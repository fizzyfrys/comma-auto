package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.recording.ClipStore
import ai.comma.auto.recording.RecordedClip
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RecordingsActivity : AppCompatActivity() {

    private lateinit var clipStore: ClipStore
    private lateinit var txtStorageSummary: TextView
    private lateinit var txtEmptyState: TextView
    private lateinit var clipsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_recordings)

        val orchestrator = CommaAutoApp.orchestrator(this)
        clipStore = orchestrator.clipStore
        txtStorageSummary = findViewById(R.id.txtStorageSummary)
        txtEmptyState = findViewById(R.id.txtEmptyState)
        clipsContainer = findViewById(R.id.clipsContainer)

        findViewById<MaterialButton>(R.id.btnBack).setOnClickListener { finish() }
        refreshList()
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    private fun refreshList() {
        val clips = clipStore.listClips()
        val limitGb = CommaAutoApp.orchestrator(this).currentSettings().recordingStorageLimitGb
        val totalMb = clipStore.totalSizeBytes() / (1024.0 * 1024.0)
        txtStorageSummary.text = String.format(
            Locale.US,
            "%d clip(s) \u00B7 %.1f MB used / %d GB limit",
            clips.size,
            totalMb,
            limitGb,
        )

        clipsContainer.removeAllViews()
        if (clips.isEmpty()) {
            txtEmptyState.visibility = View.VISIBLE
            return
        }
        txtEmptyState.visibility = View.GONE

        val dateFmt = SimpleDateFormat("MMM d, yyyy h:mm a", Locale.US)
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val marginBottom = (10 * density).toInt()

        for (clip in clips) {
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

            val title = TextView(this).apply {
                val starPrefix = if (clip.starred) "\u2605 " else ""
                text = "$starPrefix${clip.fileName}"
                setTextColor(getColor(R.color.comma_text_primary))
                textSize = 15f
            }

            val meta = TextView(this).apply {
                val sizeMb = clip.sizeBytes / (1024.0 * 1024.0)
                text = String.format(
                    Locale.US,
                    "%s \u00B7 %ds \u00B7 %.1f MB \u00B7 %s (%dx%d)",
                    dateFmt.format(Date(clip.createdAtMs)),
                    clip.durationSec,
                    sizeMb,
                    clip.deviceName,
                    clip.width,
                    clip.height,
                )
                setTextColor(getColor(R.color.comma_text_secondary))
                textSize = 12f
                setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
            }

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            actionsRow.addView(actionBtn("Play") { playClip(clip) })
            actionsRow.addView(actionBtn(if (clip.starred) "Unstar" else "Star") {
                clipStore.setStarred(clip.id, !clip.starred)
                refreshList()
            })
            actionsRow.addView(actionBtn("Export") {
                val uri = clipStore.exportToPublicMovies(this, clip)
                val msg = if (uri != null) "Exported to Movies/CommaAuto" else "Export failed"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            })
            actionsRow.addView(actionBtn("Share") { shareClip(clip) })
            actionsRow.addView(actionBtn("Delete") {
                clipStore.deleteClip(clip.id)
                refreshList()
            })

            col.addView(title)
            col.addView(meta)
            col.addView(actionsRow)
            card.addView(col)
            clipsContainer.addView(card)
        }
    }

    private fun actionBtn(label: String, onClick: () -> Unit): MaterialButton {
        return MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = label
            textSize = 11f
            setPadding(16, 4, 16, 4)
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
