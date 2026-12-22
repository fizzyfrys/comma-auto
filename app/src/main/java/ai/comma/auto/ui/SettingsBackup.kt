package ai.comma.auto.ui

import ai.comma.auto.R
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.widget.EditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal class SettingsBackup(private val shell: PhoneShell) {
    private val activity = shell.activity
    private val orchestrator = shell.orchestrator

    fun share() = activity.shareText(orchestrator.exportSettingsBackup(), R.string.backup_subject)

    fun copy() {
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val label = activity.getString(R.string.backup_subject)
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, orchestrator.exportSettingsBackup()))
        activity.toast(R.string.msg_backup_copied)
    }

    fun restore() {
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
                if (orchestrator.importSettingsBackup(input.text?.toString().orEmpty().trim())) {
                    shell.refresh()
                    activity.toast(R.string.msg_backup_restored)
                } else {
                    activity.toast(R.string.msg_backup_invalid)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
