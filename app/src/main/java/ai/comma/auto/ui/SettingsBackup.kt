package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.service.SettingsBackupCodec
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.LocalDate

/** Create this in onCreate: registering for the chosen file must happen before onStart. */
internal class SettingsBackup(private val shell: PhoneShell) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator

    private val createFile =
        activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(::write) }
    private val openFile = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::read) }

    fun save() {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.backup_save)
            .setMessage(R.string.backup_save_message)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.action_save) { _, _ -> createFile.open("CommaAuto-backup-${LocalDate.now()}.json") }
            .show()
    }

    /** Of any type, because many file apps do not know .json. */
    fun open() = openFile.open(arrayOf("*/*"))

    private fun <T> ActivityResultLauncher<T>.open(input: T) {
        runCatching { launch(input) }.onFailure { activity.toast(R.string.msg_no_file_app) }
    }

    private fun write(uri: Uri) {
        activity.lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val backup = orchestrator.exportSettingsBackup().toByteArray()
                    activity.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(backup) }
                }.isSuccess
            }
            activity.toast(if (saved) R.string.msg_backup_saved else R.string.msg_backup_save_failed)
        }
    }

    private fun read(uri: Uri) {
        activity.lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching { activity.contentResolver.openInputStream(uri)!!.use(::readBackup) }
            }
            if (file.isFailure) return@launch activity.toast(R.string.msg_backup_unreadable)
            confirm(file.getOrNull().orEmpty())
        }
    }

    fun paste() {
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.backup_restore_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            maxLines = 8
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.backup_restore_title)
            .setView(input)
            .setPositiveButton(R.string.backup_restore_confirm) { _, _ ->
                activity.lifecycleScope.launch { confirm(input.text?.toString().orEmpty().trim()) }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    /** Says what [text] would change. Nothing has changed until the user agrees. */
    private suspend fun confirm(text: String) {
        val current = orchestrator.currentSettings()
        val backup = withContext(Dispatchers.Default) { SettingsBackupCodec.importJson(text, current) }
            ?: return activity.toast(R.string.msg_backup_invalid)
        val trips = backup.drives.trips.size
        val events = backup.drives.events.size
        val message = listOfNotNull(
            activity.getString(R.string.backup_replaces),
            activity.getString(
                R.string.backup_adds_fmt,
                activity.countText(R.plurals.count_trips, trips),
                activity.countText(R.plurals.count_events, events),
            ).takeIf { trips + events > 0 },
            activity.getString(R.string.backup_turns_on_location)
                .takeIf { backup.settings.vehicleLocationEnabled && !current.vehicleLocationEnabled },
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.backup_confirm_title)
            .setMessage(message.joinToString("\n\n"))
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(R.string.backup_restore_confirm) { _, _ -> restore(text) }
            .show()
    }

    private fun restore(text: String) {
        activity.lifecycleScope.launch {
            val restored = withContext(Dispatchers.IO) { runCatching { orchestrator.importSettingsBackup(text) }.getOrDefault(false) }
            shell.refresh()
            if (!restored) return@launch activity.toast(R.string.msg_backup_restore_failed)
            val hasSshKey = withContext(Dispatchers.IO) { CommaAutoApp.deviceTools(activity).keys.publicKey != null }
            val steps = listOfNotNull(
                R.string.backup_step_pair.takeIf { orchestrator.currentSettings().accessKey.isBlank() },
                R.string.backup_step_ssh.takeIf { !hasSshKey },
            )
            if (steps.isEmpty()) return@launch activity.toast(R.string.msg_backup_restored)
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.msg_backup_restored)
                .setMessage(steps.joinToString("\n\n") { activity.getString(it) })
                .setPositiveButton(R.string.action_ok, null)
                .show()
        }
    }

    internal companion object {
        /** A full backup is about 2 MB. */
        const val MAX_BYTES = 8 * 1024 * 1024

        /** Null when there is more than a backup can hold. */
        fun readBackup(input: InputStream): String? {
            val bytes = ByteArray(MAX_BYTES + 1)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) return String(bytes, 0, size)
                size += count
            }
            return null
        }
    }
}
