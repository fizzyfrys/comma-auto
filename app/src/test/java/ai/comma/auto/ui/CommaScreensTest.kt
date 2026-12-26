package ai.comma.auto.ui

import ai.comma.auto.CommaAutoApp
import ai.comma.auto.R
import ai.comma.auto.device.CopypartyClient
import ai.comma.auto.device.DeviceControl
import ai.comma.auto.device.DeviceProbe
import ai.comma.auto.device.DeviceTools
import ai.comma.auto.device.DriveDownloader
import ai.comma.auto.device.FakeHttpServer
import ai.comma.auto.device.FakeHttpServer.Companion.reply
import ai.comma.auto.device.HostKey
import ai.comma.auto.device.KeyCipher
import ai.comma.auto.device.LocalCommaTransport
import ai.comma.auto.device.SshException
import ai.comma.auto.device.SshKeyPair
import ai.comma.auto.device.SshKeyStore
import ai.comma.auto.device.SshTransport
import ai.comma.auto.device.WORKING_STREAMER
import ai.comma.auto.model.ConnectivityMode
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.children
import androidx.core.view.isVisible
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket

/** The screens that look after a comma, against a stand-in comma on this machine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class CommaScreensTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val app = RuntimeEnvironment.getApplication()
    private val orchestrator = CommaAutoApp.orchestrator(app)
    private val hostKey = HostKey("ecdsa-sha2-nistp256", byteArrayOf(4, 5, 6))
    private val keys = SshKeyStore(app, PlainCipher) { SshKeyPair("ecdsa-sha2-nistp256 AAAA CommaAuto", byteArrayOf(1, 2, 3)) }
    private lateinit var comma: LocalCommaTransport
    private var server: FakeHttpServer? = null

    private object PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(sealed: ByteArray) = sealed.reversedArray()
    }

    @Before
    fun setUp() {
        comma = LocalCommaTransport(temp.root)
        File(temp.root, "data/params/.lock").createNewFile()
        comma.script.writeText(WORKING_STREAMER)
        orchestrator.updateSettings { it.copy(manualHost = "127.0.0.1") }
        useTools(filesPort = closedPort())
    }

    @After
    fun tearDown() {
        server?.close()
    }

    private fun useTools(filesPort: Int) {
        val pinning = object : SshTransport {
            override fun connect(host: String, privateKey: ByteArray, pinned: HostKey?) =
                if (pinned == hostKey) comma.connect(host, privateKey, pinned)
                else throw SshException(SshException.Problem.HOST_UNKNOWN, hostKey = hostKey)
        }
        val drives = CopypartyClient(filesPort)
        CommaAutoApp.setDeviceTools(
            app,
            DeviceTools(
                probe = DeviceProbe({ "" }, streamPort = closedPort(), filesPort = filesPort, sshPort = closedPort()),
                keys = keys,
                control = DeviceControl(keys, { WORKING_STREAMER.toByteArray() }, pinning),
                drives = drives,
                downloader = DriveDownloader(File(app.filesDir, DriveDownloader.FOLDER), drives, freeBytes = { Long.MAX_VALUE }),
            ),
        )
    }

    private fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private fun needShell() =
        assumeTrue(listOf("bash", "python3", "flock", "sha256sum").all { File("/usr/bin/$it").exists() || File("/bin/$it").exists() })

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 30_000
        while (true) {
            ShadowLooper.idleMainLooper()
            if (condition()) return
            check(System.currentTimeMillis() < deadline) { "timed out waiting for $what" }
            Thread.sleep(20)
        }
    }

    private fun Activity.view(id: Int): View = findViewById(id)
    private fun Activity.text(id: Int): String = findViewById<TextView>(id).text.toString()
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog?
    private fun confirm() {
        dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun openControls(): CommaControlActivity =
        Robolectric.buildActivity(CommaControlActivity::class.java).create().start().resume().visible().get()

    private fun Activity.enabledChanges(): List<String> = CHANGES.filter { view(it).isEnabled }.map { resources.getResourceEntryName(it) }

    @Test
    fun nothingCanBeChangedUntilTheCommaSaysItIsParked() {
        needShell()
        keys.createKey()
        keys.trustComma(hostKey)
        for (value in listOf(null, "0", "1")) {
            comma.setParam("IsOffroad", value)
            val activity = Robolectric.buildActivity(CommaControlActivity::class.java).create().get()
            assertEquals(emptyList<String>(), activity.enabledChanges())

            val opened = openControls()
            waitFor("info") { opened.text(R.id.txtInfo).startsWith("Car:") }
            if (value == "1") {
                assertEquals(
                    listOf(
                        "btnCheckUpdate", "btnMetric", "btnNewKey", "btnReboot", "btnNetworkOff", "btnNextStep",
                    ),
                    opened.enabledChanges(),
                )
            } else {
                assertEquals(emptyList<String>(), opened.enabledChanges())
            }
            opened.finish()
        }
        assertNull(comma.param("DoReboot"))
    }

    @Test
    fun setupAsksForTheFingerprintThenStartsAndPairs() {
        needShell()
        assertTrue("a comma that never had the script", comma.script.delete())
        comma.setParam("IsOffroad", "1")
        val activity = openControls()
        waitFor("key store") { activity.view(R.id.btnNextStep).isEnabled }
        assertEquals("Make a key", activity.text(R.id.btnNextStep))
        assertFalse(activity.view(R.id.rowKey).isVisible)

        activity.view(R.id.btnNextStep).performClick()
        waitFor("key") { activity.view(R.id.rowKey).isVisible }
        assertEquals("Connect", activity.text(R.id.btnNextStep))
        assertTrue("contacted before asking", comma.commands.isEmpty())

        activity.view(R.id.btnNextStep).performClick()
        waitFor("fingerprint") { dialog()?.isShowing == true }
        assertTrue(dialog()!!.findViewById<TextView>(android.R.id.message)!!.text.contains(hostKey.fingerprint))
        assertNull(keys.trustedComma)
        confirm()
        waitFor("info") { activity.text(R.id.btnNextStep) == "Start streaming" }
        assertEquals(hostKey, keys.trustedComma)

        activity.view(R.id.btnNextStep).performClick()
        assertFalse("started without asking", File(temp.root, "tmp/running").exists())
        assertEquals("", orchestrator.currentSettings().accessKey)
        confirm()
        waitFor("pairing") { orchestrator.currentSettings().accessKey.isNotEmpty() && !activity.view(R.id.progressAction).isVisible }
        assertEquals("Streaming is ready and this phone is paired. It works whenever the car is on.", activity.text(R.id.txtResult))
        assertTrue(activity.view(R.id.btnAutostart).isEnabled)
        assertTrue(activity.view(R.id.btnStopStream).isEnabled)
        assertTrue("the next step, without a refresh", activity.view(R.id.btnNetworkAuto).isEnabled)
        assertEquals("Automatic network: Off", activity.text(R.id.btnNetworkAuto))
    }

    @Test
    fun anotherSavedKeyIsReplacedOnlyAfterAsking() {
        needShell()
        comma.setParam("IsOffroad", "1")
        keys.createKey()
        keys.trustComma(hostKey)
        orchestrator.updateSettings { it.copy(accessKey = "ZZZZZZZZZZZZZZZZ") }
        val activity = openControls()
        waitFor("info") { activity.text(R.id.btnNextStep) == "Start streaming" && activity.view(R.id.btnNextStep).isEnabled }
        activity.view(R.id.btnNextStep).performClick()
        val confirmStart = dialog()
        confirm()
        waitFor("question") { dialog() !== confirmStart && dialog()?.isShowing == true }
        assertEquals("ZZZZZZZZZZZZZZZZ", orchestrator.currentSettings().accessKey)
        confirm()
        assertFalse(orchestrator.currentSettings().accessKey.startsWith("ZZZZ"))
    }

    @Test
    fun leavingTheScreenForgetsThatTheCarWasParked() {
        needShell()
        comma.setParam("IsOffroad", "1")
        keys.createKey()
        keys.trustComma(hostKey)
        val controller = Robolectric.buildActivity(CommaControlActivity::class.java).create().start().resume()
        waitFor("info") { controller.get().view(R.id.btnReboot).isEnabled }
        comma.setParam("IsOffroad", "0")
        controller.pause().stop().restart().start().resume()
        waitFor("new info") { controller.get().text(R.id.txtInfo).startsWith("Car: on") }
        assertFalse(controller.get().view(R.id.btnReboot).isEnabled)
    }

    @Test
    fun anotherScriptIsReplacedAfterAskingUnlessItsCheckFails() {
        needShell()
        comma.setParam("IsOffroad", "1")
        keys.createKey()
        keys.trustComma(hostKey)
        val older = "$WORKING_STREAMER\n# older"
        comma.script.writeText(older)
        fun open(): CommaControlActivity = openControls().also { screen ->
            waitFor("info") { screen.text(R.id.btnNextStep) == "Update the script on the comma" && screen.view(R.id.btnNextStep).isEnabled }
        }
        fun CommaControlActivity.update() {
            view(R.id.btnNextStep).performClick()
            assertEquals(older, comma.script.readText())
            confirm()
            waitFor("result") { view(R.id.txtResult).isVisible && !view(R.id.progressAction).isVisible }
        }
        comma.rewrite = { it.replace(" check\n", " unknown\n") }
        val refused = open()
        refused.update()
        assertEquals(older, comma.script.readText())
        assertTrue(refused.text(R.id.txtResult), refused.text(R.id.txtResult).endsWith("Not changed: a reason"))
        assertEquals("the old one can still be started", "Start streaming", refused.text(R.id.btnNextStep))
        refused.finish()

        comma.rewrite = { it }
        File(temp.root, "tmp/running").createNewFile()
        val activity = open()
        activity.update()
        assertEquals("The script is up to date.", activity.text(R.id.txtResult))
        assertEquals(WORKING_STREAMER, comma.script.readText())
        assertEquals("Refresh", activity.text(R.id.btnNextStep))
        assertEquals("3. Streaming: ready", activity.text(R.id.txtStepStart))
    }

    @Test
    fun saysWhyNothingStreamsAndThatAutostartIsGone() {
        needShell()
        comma.setParam("IsOffroad", "1")
        keys.createKey()
        keys.trustComma(hostKey)
        fun status(vararg lines: String): CommaControlActivity {
            val script = WORKING_STREAMER.replace("  print(\"Driver camera", lines.joinToString("") { "  print(\"$it\")\n" } + "  print(\"Driver camera")
            comma.script.writeText(script)
            // Counts as the script of this app, so that no update is offered
            comma.rewrite = { it.replace("sha256sum < \"\$f\"", "cat /data/app-script | sha256sum") }
            File(temp.root, "data/app-script").writeText(WORKING_STREAMER)
            return openControls().also { waitFor("info") { it.text(R.id.txtInfo).startsWith("Car:") } }
        }
        fun step3(vararg lines: String) = status(*lines).run { text(R.id.txtStepStart).also { finish() } }
        val on = "Autostart is on."
        assertEquals("3. Streaming: openpilot is still starting or compiling. Nothing to do.", step3(on, "Autostart is still waiting: openpilot is not running yet. After an update it may first compile."))
        assertEquals("3. Streaming: starts once the car is off", step3(on, "Autostart is still waiting: it starts once the car is off."))
        assertEquals("3. Streaming: off. Autostart waits: something new", step3(on, "Autostart is still waiting: something new."))
        assertEquals("3. Streaming: off. Autostart did not start: the video encoder was not found", step3(on, "Autostart did not start: the video encoder was not found."))
        File(temp.root, "tmp/running").createNewFile()
        assertTrue(step3("It is off for the rest of this drive, because the comma got hot.").contains("got hot"))

        val gone = status()
        assertEquals("Turn on autostart", gone.text(R.id.btnNextStep))
        assertTrue(gone.text(R.id.txtStepAutostart).contains("it was on before"))
        gone.view(R.id.btnForgetComma).performClick()
        confirm()
        waitFor("forgotten") { !gone.view(R.id.btnForgetComma).isEnabled }
        assertFalse(orchestrator.settingsRepo.autostartWanted)
        keys.trustComma(hostKey)
        gone.finish()
        val never = status()
        assertEquals("Refresh", never.text(R.id.btnNextStep))
        assertEquals("4. Autostart: off", never.text(R.id.txtStepAutostart))
    }

    @Test
    fun thePrivateNetworkIsSwitchedOnlyAfterAskingAndFillsItselfIn() {
        needShell()
        comma.setParam("IsOffroad", "1")
        keys.createKey()
        keys.trustComma(hostKey)
        val activity = openControls()
        waitFor("info") { activity.view(R.id.btnNetworkOff).isEnabled }
        assertFalse("streaming has to run first", activity.view(R.id.btnNetworkAuto).isEnabled)
        File(temp.root, "tmp/running").createNewFile()
        activity.view(R.id.btnRefresh).performClick()
        waitFor("streaming") { activity.view(R.id.btnNetworkAuto).isEnabled }
        assertEquals("Network: Off\nName: CommaAuto-AB23", activity.text(R.id.txtNetwork))
        assertEquals(ConnectivityMode.AUTO_LAN, orchestrator.currentSettings().connectivityMode)
        val before = comma.commands.size

        activity.view(R.id.btnNetworkAuto).performClick()
        assertTrue(dialog()!!.findViewById<TextView>(android.R.id.message)!!.text.contains("autostart"))
        assertEquals(before, comma.commands.size)
        confirm()
        waitFor("automatic") { activity.text(R.id.btnNetworkAuto) == "Automatic network: On" }
        val settings = orchestrator.currentSettings()
        assertEquals("CommaAuto-AB23", settings.commaApSsid)
        assertEquals("QRSTUVWXYZ234567", settings.commaApPassphrase)
        assertEquals("ABCDEFGHJKMNPQRS", settings.accessKey)
        assertEquals(ConnectivityMode.COMMA_AP_SCOPED, settings.connectivityMode)
        assertTrue(activity.text(R.id.txtResult).contains("Last step"))
        assertFalse(activity.text(R.id.txtResult).contains("QRSTUVWX"))

        File(temp.root, "tmp/running.network").createNewFile()
        activity.view(R.id.btnNetworkOff).performClick()
        assertTrue(dialog()!!.findViewById<TextView>(android.R.id.message)!!.text.contains("this connection drops"))
        confirm()
        waitFor("switching") { activity.text(R.id.txtResult).startsWith("The private network turns off") }
        assertFalse("nothing is known about the comma any more", activity.view(R.id.btnNetworkOff).isEnabled)
    }

    @Test
    fun theCableIsAllowedOnlyWhileStreamingAndShowsWhatTheScriptSays() {
        needShell()
        comma.setParam("IsOffroad", "1")
        keys.createKey()
        keys.trustComma(hostKey)
        comma.script.writeText("$WORKING_STREAMER\n# older")
        val activity = openControls()
        waitFor("info") { activity.view(R.id.btnNetworkOff).isEnabled }
        assertFalse(activity.view(R.id.btnCable).isEnabled)
        assertTrue("an older script is named as the reason", activity.text(R.id.txtNetwork).contains("another version of the streaming script"))
        assertTrue(activity.text(R.id.txtNetwork).startsWith("Network: Off"))

        val allowed = File(temp.root, "tmp/running.cable")
        comma.script.writeText(
            WORKING_STREAMER
                .replace("def login():", "  print(\"USB cable: \" + (\"on\" if os.path.exists(flag + \".cable\") else \"off\"))\ndef login():")
                .replace("else:\n  print(\"Not", "elif command == \"cable on\":\n  open(flag + \".cable\", \"w\").close()\n  print(\"Run stop, then start\")\nelse:\n  print(\"Not"),
        )
        fun refresh() {
            activity.view(R.id.btnRefresh).performClick()
            waitFor("refresh") { activity.view(R.id.btnRefresh).isEnabled }
        }
        refresh()
        assertEquals("Allow the USB cable: Off", activity.text(R.id.btnCable))
        assertFalse("nothing would block the comma's uploads", activity.view(R.id.btnCable).isEnabled)
        allowed.createNewFile()
        refresh()
        assertTrue("it can always be turned off", activity.view(R.id.btnCable).isEnabled)
        allowed.delete()
        File(temp.root, "tmp/running").createNewFile()
        refresh()
        activity.view(R.id.btnCable).performClick()
        confirm()
        waitFor("cable") { activity.text(R.id.btnCable) == "Allow the USB cable: On" }
        assertTrue(activity.text(R.id.txtResult), activity.text(R.id.txtResult).contains("Run stop, then start"))
    }

    @Test
    fun deviceTabChecksOnlyTheKnownAddress() {
        val files = serveDrives()
        useTools(files.port)
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()
        assertTrue("checked without being asked", files.requests.isEmpty())
        activity.view(R.id.btnDeviceCheck).performClick()
        waitFor("status") { activity.view(R.id.txtDeviceFiles).visibility == View.VISIBLE }
        assertEquals("127.0.0.1\nFound, but not streaming. That is normal while parked.", activity.text(R.id.txtDeviceState))
        assertEquals(View.GONE, activity.view(R.id.txtDeviceSsh).visibility)
    }

    @Test
    fun drivesAreListedAndDownloadedWithoutTheDriverCamera() {
        val files = serveDrives()
        useTools(files.port)
        val activity = Robolectric.buildActivity(CommaDrivesActivity::class.java).create().start().resume().get()
        ShadowLooper.idleMainLooper()
        assertTrue("read without being asked", files.requests.isEmpty())
        activity.view(R.id.btnDrivesAction).performClick()
        waitFor("drives") { activity.buttons(R.id.drivesContainer).isNotEmpty() && activity.text(R.id.btnDrivesAction) == "Refresh" }

        activity.buttons(R.id.drivesContainer).single().performClick()
        waitFor("choice") { dialog()?.isShowing == true }
        val list = dialog()!!.listView
        val ticked = (0 until list.count).associate { list.adapter.getItem(it).toString().substringBefore(" (") to list.isItemChecked(it) }
        assertEquals(mapOf("Preview video" to true, "Driver camera" to false), ticked)

        confirm()
        waitFor("saved drive") { activity.buttons(R.id.savedContainer).isNotEmpty() }
        assertEquals(listOf("Play", "Share", "Delete"), activity.buttons(R.id.savedContainer).map { it.text.toString() })
        assertEquals("preview", File(app.filesDir, "drives/$SEGMENT/qcamera.ts").readText())
        assertFalse(File(app.filesDir, "drives/$SEGMENT/dcamera.hevc").exists())
        assertTrue(files.requests.all { it.method == "GET" })
        assertNotNull(androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", File(app.filesDir, "drives/$SEGMENT/qcamera.ts")))
    }

    private fun Activity.buttons(container: Int): List<TextView> =
        descendants(view(container)).filterIsInstance<com.google.android.material.button.MaterialButton>()

    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) view.children.flatMap { descendants(it) }.toList() else emptyList()

    private fun serveDrives() = FakeHttpServer { request, out ->
        val path = request.target.substringBefore('?')
        when {
            path == "/routes/" -> out.reply("200 OK", """{"dirs":[{"href":"$SEGMENT/","sz":0,"ts":1700000000}],"files":[]}""".toByteArray())
            path == "/routes/$SEGMENT/" -> out.reply(
                "200 OK",
                """{"dirs":[],"files":[{"href":"dcamera.hevc","sz":6,"ts":1},{"href":"qcamera.ts","sz":7,"ts":1}]}""".toByteArray(),
            )
            path.endsWith("qcamera.ts") -> out.reply("200 OK", "preview".toByteArray())
            else -> out.reply("404 Not Found")
        }
    }.also { server = it }

    private companion object {
        const val SEGMENT = "00000012--0a1b2c3d4e--0"
        val CHANGES = listOf(
            R.id.btnCheckUpdate, R.id.btnMetric, R.id.btnStopStream, R.id.btnNewKey, R.id.btnReboot,
            R.id.btnNetworkOff, R.id.btnNetworkLogin, R.id.btnNetworkAuto, R.id.btnCable, R.id.btnAutostart, R.id.btnNextStep,
        )
    }

    @Test
    fun addressIsAskedForInPlace() {
        orchestrator.updateSettings { it.copy(manualHost = "") }
        val activity = openControls()
        assertEquals("Enter address", activity.text(R.id.btnNextStep))
        activity.view(R.id.btnNextStep).performClick()
        val window = dialog()!!.window!!.decorView as android.view.ViewGroup
        val views = ArrayList<View>().also { window.addFocusables(it, View.FOCUS_DOWN) }
        views.filterIsInstance<android.widget.EditText>().single().setText(" 127.0.0.1 ")
        confirm()
        assertFalse(activity.isFinishing)
        waitFor("address") { activity.text(R.id.txtStepAddress) == "Address: 127.0.0.1" }
        assertEquals("a fixed address would block the cable", "", orchestrator.currentSettings().manualHost)
    }
}
