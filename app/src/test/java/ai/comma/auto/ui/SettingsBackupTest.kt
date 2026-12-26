package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.service.CommaConnectionOrchestrator
import ai.comma.auto.service.CommaSettings
import ai.comma.auto.service.DriveData
import ai.comma.auto.service.DriveEvent
import ai.comma.auto.service.DriveEventType
import ai.comma.auto.service.SettingsBackupCodec
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsBackupTest {
    private val orchestrator = CommaAutoApp.orchestrator(RuntimeEnvironment.getApplication())
    private val controller = Robolectric.buildActivity(TripHistoryActivity::class.java).create() // starting MainActivity scans the network
    private val activity get() = controller.get()
    private val backup = SettingsBackup(
        object : PhoneShell {
            override val activity: AppCompatActivity get() = controller.get()
            override val orchestrator: CommaConnectionOrchestrator get() = this@SettingsBackupTest.orchestrator
            override val notifications: NotificationPrompt get() = error("not used")
            override fun refresh() = Unit
            override fun openDevice(field: Int?) = Unit
        },
    ).also { controller.start().resume() }
    private val file = Uri.parse("content://files/backup")

    private fun waitFor(what: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        assertTrue(what, done())
    }

    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog?
    private fun message() = dialog()?.findViewById<TextView>(android.R.id.message)?.text?.toString()
    private fun agree() {
        dialog()!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun answerPicker(action: String) {
        val asked = shadowOf(activity).nextStartedActivityForResult.intent
        assertEquals(action, asked.action)
        shadowOf(activity).receiveResult(asked, Activity.RESULT_OK, Intent().setData(file))
    }

    private fun saveTo(stream: OutputStream): String {
        shadowOf(activity.contentResolver).registerOutputStream(file, stream)
        backup.save()
        ShadowLooper.idleMainLooper()
        assertNull("asks first", shadowOf(activity).peekNextStartedActivityForResult())
        agree()
        ShadowToast.reset()
        answerPicker(Intent.ACTION_CREATE_DOCUMENT)
        waitFor("a message") { ShadowToast.getTextOfLatestToast() != null }
        return ShadowToast.getTextOfLatestToast()
    }

    private fun restoreFrom(stream: InputStream) {
        shadowOf(activity.contentResolver).registerInputStream(file, stream)
        ShadowToast.reset()
        backup.open()
        answerPicker(Intent.ACTION_OPEN_DOCUMENT)
    }

    @Test
    fun savesOnlyAfterAskingAndSaysWhenItFailed() {
        val saved = ByteArrayOutputStream()
        assertEquals("Backup saved", saveTo(saved))
        assertEquals(orchestrator.currentSettings(), SettingsBackupCodec.importJson(saved.toString())!!.settings)
        val full = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun close() = throw IOException("disk full")
        }
        assertEquals("Couldn't save the backup", saveTo(full))
    }

    @Test
    fun restoresOnlyAfterAskingAndSaysWhatIsLeftToDo() {
        val mark = DriveEvent("m", System.currentTimeMillis(), DriveEventType.MANUAL_BOOKMARK, "", "", 0.0, "")
        val text = SettingsBackupCodec.exportJson(
            CommaSettings(isMetric = true, vehicleLocationEnabled = true), emptyList(), null, null, emptyList(), null, DriveData(events = listOf(mark)),
        )
        restoreFrom(text.byteInputStream())
        waitFor("asks") { message() != null }
        assertEquals(
            "It replaces your settings.\n\nIt adds its 0 trips and 1 event to the ones here. Marks count as events. Only the newest 50 trips and 15 routes are kept, so older ones can drop out.\n\n" +
                "It also turns on remembering where you parked and your routes.",
            message(),
        )
        assertFalse(orchestrator.currentSettings().isMetric)
        agree()
        waitFor("says what is left") { message()?.startsWith("Still to do: pair") == true }
        assertTrue(message()!!.contains("SSH key"))
        assertTrue(orchestrator.currentSettings().isMetric)
        assertEquals(listOf("m"), orchestrator.eventRepo.listEvents().map { it.id })
    }

    @Test
    fun refusesOtherAndOversizedFiles() {
        assertNull(SettingsBackup.readBackup(ByteArrayInputStream(ByteArray(SettingsBackup.MAX_BYTES + 1))))
        for (content in listOf("holiday".toByteArray(), ByteArray(SettingsBackup.MAX_BYTES + 1) { ' '.code.toByte() })) {
            restoreFrom(ByteArrayInputStream(content))
            waitFor("refused") { ShadowToast.getTextOfLatestToast() == "That is not a CommaAuto backup" }
            assertNull(dialog())
        }
    }

    @Test
    fun olderEventsAreShownFortyAtATime() {
        orchestrator.eventRepo.merge(List(90) { DriveEvent("$it", 1_000L + it, DriveEventType.MANUAL_BOOKMARK, "", "", 0.0, "") })
        controller.pause().resume()
        val list = activity.findViewById<ViewGroup>(R.id.eventsContainer)
        val more = activity.findViewById<View>(R.id.btnMoreEvents)
        assertEquals(40, list.childCount)
        more.performClick()
        assertEquals(80, list.childCount)
        more.performClick()
        assertEquals(90, list.childCount)
        assertEquals(View.GONE, more.visibility)
        activity.findViewById<View>(R.id.btnEventFilterBookmarks).performClick()
        assertEquals(40, list.childCount)
    }
}
