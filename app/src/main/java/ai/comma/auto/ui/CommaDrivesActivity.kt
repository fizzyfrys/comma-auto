package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.device.DriveFileKind
import ai.comma.auto.device.RemoteDrive
import ai.comma.auto.device.RemoteFile
import android.app.Dialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.Formatter
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date

/** Beta: browses the drives a parked comma shares, and copies chosen files to this phone. */
class CommaDrivesActivity : AppCompatActivity() {
    private val model by lazy {
        val factory = viewModelFactory {
            initializer { CommaDrivesViewModel(CommaAutoApp.orchestrator(application), CommaAutoApp.deviceTools(application)) }
        }
        ViewModelProvider(this, factory)[CommaDrivesViewModel::class.java]
    }

    private lateinit var btnAction: MaterialButton
    private lateinit var progress: LinearProgressIndicator
    private lateinit var txtMessage: TextView
    private lateinit var drivesContainer: LinearLayout
    private lateinit var savedContainer: LinearLayout

    private var visibleDrives = PAGE
    private var shownDrives: Any? = null
    private var shownSaved: Any? = null
    private var dialog: Dialog? = null
    private var dialogFor: Any? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_comma_drives)
        padForSystemBars(findViewById(R.id.commaDrivesRoot))
        btnAction = findViewById(R.id.btnDrivesAction)
        progress = findViewById(R.id.progressDrives)
        txtMessage = findViewById(R.id.txtDrivesMessage)
        drivesContainer = findViewById(R.id.drivesContainer)
        savedContainer = findViewById(R.id.savedContainer)

        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        btnAction.setOnClickListener {
            val state = model.state.value
            when {
                state.busy -> model.cancel()
                state.host == null -> finish()
                else -> model.loadDrives()
            }
        }
        findViewById<View>(R.id.btnMoreDrives).setOnClickListener {
            visibleDrives += PAGE
            shownDrives = null
            show(model.state.value)
        }

        show(model.state.value)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(::show) }
        }
    }

    override fun onStart() {
        super.onStart()
        model.onShown()
    }

    override fun onDestroy() {
        dialog?.setOnDismissListener(null) // after a rotation the question is asked again
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun show(state: CommaDrivesState) {
        btnAction.setText(
            when {
                state.busy -> R.string.action_cancel
                state.host == null -> R.string.action_enter_address
                state.drives == null -> R.string.drives_show
                else -> R.string.device_action_info
            },
        )
        showProgress(state)
        if (state.progress != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        findViewById<View>(R.id.savedTitle).isVisible = state.saved.isNotEmpty()
        if (state.saved !== shownSaved) {
            shownSaved = state.saved
            savedContainer.removeAllViews()
            state.saved.forEach { savedContainer.addView(savedCard(it)) }
        }

        val drives = state.drives.orEmpty()
        findViewById<View>(R.id.commaTitle).isVisible = drives.isNotEmpty()
        findViewById<View>(R.id.btnMoreDrives).isVisible = drives.size > visibleDrives
        if (drives !== shownDrives) {
            shownDrives = drives
            drivesContainer.removeAllViews()
            drives.take(visibleDrives).forEach { drivesContainer.addView(driveCard(it)) }
        }

        val choice = state.choice
        if (choice != null && choice !== dialogFor) {
            dialogFor = choice
            askWhatToDownload(choice)
        }
    }

    private fun showProgress(state: CommaDrivesState) {
        val download = state.progress
        progress.isVisible = state.busy
        if (download != null && download.bytesTotal > 0) {
            progress.setProgressCompat((download.bytesDone * 100 / download.bytesTotal).toInt(), false)
        } else if (!progress.isIndeterminate) {
            progress.isVisible = false // the bar can only change kind while hidden
            progress.isIndeterminate = true
            progress.isVisible = state.busy
        }
        val message = when {
            download != null -> getString(
                R.string.drives_progress_fmt,
                download.fileIndex + 1,
                download.fileCount,
                size(download.bytesDone),
                size(download.bytesTotal),
            )
            state.busy -> getString(R.string.drives_reading)
            state.problem != null -> getString(state.problem.label)
            state.downloaded -> getString(R.string.drives_downloaded)
            state.host == null -> getString(R.string.setup_no_address)
            state.drives?.isEmpty() == true -> getString(R.string.drives_none)
            else -> null
        }
        txtMessage.isVisible = message != null
        message?.let { txtMessage.setTextIfChanged(it) }
    }

    private fun driveCard(drive: RemoteDrive): View {
        val length = resources.getQuantityString(R.plurals.count_minutes, drive.minutes, drive.minutes)
        val gaps = if (drive.hasGaps) getString(R.string.drives_gaps) else ""
        return card(title(drive), length + gaps, listOf(getString(R.string.drives_download) to { model.loadFiles(drive) }))
    }

    private fun savedCard(saved: SavedDrive): View {
        val count = resources.getQuantityString(R.plurals.count_files, saved.files.size, saved.files.size)
        val previews = saved.files.filter { DriveFileKind.of(it.name) == DriveFileKind.PREVIEW }
        return card(
            getString(R.string.drives_unknown_date_fmt, saved.drive.route),
            getString(R.string.drives_saved_fmt, count, size(saved.bytes)),
            listOfNotNull(
                (getString(R.string.clip_action_play) to { choosePreview(previews) }).takeIf { previews.isNotEmpty() },
                getString(R.string.clip_action_share) to { confirmShare(saved) },
                getString(R.string.clip_action_delete) to { confirmDelete(saved) },
            ),
        )
    }

    private fun title(drive: RemoteDrive): String =
        drive.savedAt?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it * 1000)) }
            ?: getString(R.string.drives_unknown_date_fmt, drive.route)

    private fun card(title: String, detail: String, actions: List<Pair<String, () -> Unit>>): View {
        val density = resources.displayMetrics.density
        val body = LinearLayout(ContextThemeWrapper(this, R.style.Widget_CommaAuto_CardBody), null, 0, R.style.Widget_CommaAuto_CardBody)
        body.addView(text(title, R.color.comma_text_primary))
        body.addView(text(detail, R.color.comma_text_secondary))
        val row = LinearLayout(this)
        for ((label, action) in actions) {
            val button = MaterialButton(ContextThemeWrapper(this, R.style.Theme_CommaAuto), null, com.google.android.material.R.attr.borderlessButtonStyle)
            button.text = label
            button.minHeight = (48 * density).toInt()
            button.setOnClickListener { action() }
            row.addView(button)
        }
        body.addView(row)
        return MaterialCardView(this).apply {
            setCardBackgroundColor(getColor(R.color.comma_surface))
            strokeColor = getColor(R.color.comma_border)
            radius = 14 * density
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8 * density).toInt() }
            addView(body)
        }
    }

    private fun text(value: String, color: Int) = TextView(this, null, 0, R.style.Text_CommaAuto_Body).apply {
        text = value
        setTextColor(getColor(color))
    }

    /** Small preview videos are ticked; everything else, and above all the driver camera, is left to the user. */
    private fun askWhatToDownload(files: List<RemoteFile>) {
        val kinds = files.groupBy { it.kind }.toSortedMap().toList()
        val picked = BooleanArray(kinds.size) { kinds[it].first == DriveFileKind.PREVIEW }
        val labels = kinds.map { (kind, of) ->
            getString(R.string.drives_kind_fmt, getString(kind.label), size(of.sumOf { it.size.coerceAtLeast(0) }))
        }
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (kinds.isEmpty()) R.string.drives_no_files else R.string.drives_choose)
            .setMultiChoiceItems(labels.toTypedArray(), picked) { _, which, on -> picked[which] = on }
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.drives_download) { _, _ ->
                val wanted = kinds.filterIndexed { index, _ -> picked[index] }.flatMap { it.second }
                if (wanted.isNotEmpty()) model.download(wanted)
            }
            .setOnDismissListener { model.choiceHandled() }
            .show()
    }

    private fun choosePreview(files: List<File>) {
        if (files.size == 1) return play(files.single())
        val labels = files.map { getString(R.string.drives_minute_fmt, it.parentFile?.name.orEmpty().substringAfterLast("--").toIntOrNull()?.plus(1) ?: 1) }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.clip_action_play)
            .setItems(labels.toTypedArray()) { _, which -> play(files[which]) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun play(file: File) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri(file), "video/mp2t").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { startActivity(intent) }.onFailure { toast(R.string.msg_no_video_app) }
    }

    private fun confirmShare(saved: SavedDrive) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.drives_share_title)
            .setMessage(R.string.drives_share_message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.clip_action_share) { _, _ ->
                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(saved.files.map(::uri)))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                runCatching { startActivity(Intent.createChooser(intent, getString(R.string.clip_action_share))) }
                    .onFailure { toast(R.string.msg_share_failed) }
            }
            .show()
    }

    private fun confirmDelete(saved: SavedDrive) {
        if (model.state.value.busy) {
            toast(R.string.drives_busy)
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.drives_delete_title)
            .setMessage(R.string.drives_delete_message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.clip_action_delete) { _, _ -> model.delete(saved) }
            .show()
    }

    private fun uri(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)

    private fun size(bytes: Long): String = Formatter.formatShortFileSize(this, bytes)

    private companion object {
        const val PAGE = 30
    }
}
