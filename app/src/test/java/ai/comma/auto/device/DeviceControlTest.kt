package ai.comma.auto.device

import ai.comma.auto.discovery.PrivateNetwork
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceControlTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication() as Context
    private val bundled by lazy { context.assets.open("commaauto_stream.py").use { it.readBytes() } }
    private val keys = SshKeyStore(context, PlainCipher) { SshKeyPair("ecdsa-sha2-nistp256 AAAA CommaAuto", byteArrayOf(1, 2, 3)) }
    private lateinit var comma: LocalCommaTransport

    private object PlainCipher : KeyCipher {
        override fun encrypt(plain: ByteArray) = plain.reversedArray()
        override fun decrypt(sealed: ByteArray) = sealed.reversedArray()
    }

    @Before
    fun setUp() {
        assumeTrue(listOf("bash", "python3", "flock", "sha256sum").all { tool -> File("/usr/bin/$tool").exists() || File("/bin/$tool").exists() })
        comma = LocalCommaTransport(temp.root)
        comma.setParam("IsOffroad", "1")
        File(temp.root, "data/params/.lock").createNewFile()
        keys.createKey()
    }

    /** The tests of the update leave real supervisors behind. */
    @After
    fun stopStreaming() {
        val pid = File(temp.root, "tmp/commaauto_stream.pid").takeIf { it.exists() }?.readText()?.trim() ?: return
        if (runCatching { temp.root.path in File("/proc/$pid/cmdline").readText() }.getOrDefault(false)) {
            ProcessBuilder("kill", pid).start().waitFor()
        }
    }

    private fun run(action: DeviceAction, transport: SshTransport = comma): DeviceOutcome =
        runBlocking { DeviceControl(keys, { bundled }, transport).run("192.0.2.1", action) }

    @Test
    fun theAppCarriesTheScriptFromTheRepository() {
        val source = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/comma/commaauto_stream.py") }.first { it.isFile }
        assertArrayEquals(source.readBytes(), bundled)
    }

    @Test
    fun nothingChangesUnlessTheCommaSaysItIsParked() {
        comma.script.writeText(WORKING_STREAMER)
        for ((value, state) in listOf("0" to CarState.DRIVING, null to CarState.UNKNOWN, "" to CarState.UNKNOWN, "11" to CarState.UNKNOWN)) {
            comma.setParam("IsOffroad", value)
            val before = comma.snapshot()
            for (action in DeviceAction.all.filter { it.changesDevice }) {
                assertEquals("$action", DeviceOutcome.NotParked(state), run(action))
                assertEquals("$action", before, comma.snapshot())
            }
        }
    }

    @Test
    fun theScriptIsNotUploadedWhileDriving() {
        // Parked for the first command, driving by the time of the upload
        val control = object : SshTransport {
            override fun connect(host: String, privateKey: ByteArray, pinned: HostKey?): SshSession {
                val session = comma.connect(host, privateKey, pinned)
                return object : SshSession by session {
                    override fun run(command: String, input: ByteArray, timeoutMs: Int) =
                        session.run(command, input, timeoutMs).also { comma.setParam("IsOffroad", "0") }
                }
            }
        }
        assertEquals(DeviceOutcome.NotParked(CarState.DRIVING), run(DeviceAction.StartStreamer, control))
        assertFalse(comma.script.exists())
    }

    @Test
    fun checksAgainRightBeforeWriting() {
        comma.rewrite = { it.replace("flock -w 5 9", "printf 0 > /data/params/d/IsOffroad") }
        assertEquals(DeviceOutcome.NotParked(CarState.DRIVING), run(DeviceAction.Reboot))
        assertNull(comma.param("DoReboot"))
        assertTrue(comma.snapshot().keys.none { ".tmp_value" in it })
    }

    @Test
    fun changesSettingsAndReboots() {
        val metric = DeviceSetting.METRIC_UNITS
        assertEquals(DeviceOutcome.SettingChanged(metric, true), run(DeviceAction.ChangeSetting(metric, true)))
        assertEquals("1", comma.param("IsMetric"))
        assertEquals(DeviceOutcome.SettingChanged(metric, false), run(DeviceAction.ChangeSetting(metric, false)))
        assertEquals("0", comma.param("IsMetric"))
        assertEquals(DeviceOutcome.Rebooting, run(DeviceAction.Reboot))
        assertEquals("1", comma.param("DoReboot"))
        assertEquals(DeviceOutcome.Failed(DeviceProblem.UPDATER_OFF), run(DeviceAction.CheckForUpdate))
    }

    @Test
    fun readsInfoEvenWhileDriving() {
        comma.setParam("IsOffroad", "0")
        comma.setParam("Version", "0.10.3\n")
        comma.setParam("GitBranch", "release-tizi")
        comma.setParam("IsMetric", "1")
        comma.setParam("UpdaterState", "idle")
        comma.setParam("UpdaterFetchAvailable", "1")
        val before = comma.snapshot()
        val info = (run(DeviceAction.ReadInfo) as DeviceOutcome.Info).info
        assertEquals(CarState.DRIVING, info.car)
        assertEquals("0.10.3", info.version)
        assertEquals("release-tizi", info.branch)
        assertNull(info.description)
        assertEquals(mapOf(DeviceSetting.METRIC_UNITS to true), info.settings)
        assertEquals(UpdateInfo("idle", available = true, downloaded = false), info.update)
        assertTrue(info.freeBytes!! in 1..info.totalBytes!!)
        assertEquals(StreamerInfo(installed = false), info.streamer)
        assertEquals(before, comma.snapshot())
    }

    @Test
    fun startsAndStopsAndReadsTheKey() {
        comma.script.writeText(WORKING_STREAMER)
        val started = run(DeviceAction.StartStreamer) as DeviceOutcome.Streamer
        assertEquals("ABCDEFGHJKMNPQRS", started.accessKey?.value)
        assertFalse(started.toString().contains("ABCDEFGH"))
        assertTrue(started.info.running)
        assertTrue(started.info.driverViewAllowed)
        assertFalse(started.info.soundAllowed)
        assertFalse(started.info.matchesApp)
        assertEquals(NetworkInfo(NetworkState.OFF, "CommaAuto-AB23", automatic = false), started.network)
        assertFalse((run(DeviceAction.StopStreamer) as DeviceOutcome.Streamer).info.running)
        assertEquals(
            DeviceOutcome.Failed(DeviceProblem.STREAMER_REFUSED, "Not changed: a reason"),
            run(DeviceAction.SetAutostart(true)),
        )
        assertEquals(1, comma.commands.count { "start" in it && "mktemp /tmp" !in it && "\nr=" in it && " start\n" in it })
    }

    private val login = PrivateNetwork.of("CommaAuto-AB23", "QRSTUVWXYZ234567")!!
    private val key = AccessKey("ABCDEFGHJKMNPQRS")

    @Test
    fun switchesAndReadsThePrivateNetwork() {
        comma.script.writeText(WORKING_STREAMER)
        val off = NetworkInfo(NetworkState.OFF, "CommaAuto-AB23", automatic = false)
        assertEquals(DeviceOutcome.Network(off), run(DeviceAction.NetworkStatus))
        assertEquals(off, (run(DeviceAction.ReadInfo) as DeviceOutcome.Info).info.network)
        assertEquals("nothing had to change", DeviceOutcome.Network(off), run(DeviceAction.NetworkOff))
        File(temp.root, "tmp/running.network").createNewFile()
        assertEquals(DeviceOutcome.NetworkSwitching, run(DeviceAction.NetworkOff))
        File(temp.root, "tmp/running.network").delete()
        val shown = run(DeviceAction.NetworkLogin)
        assertEquals(DeviceOutcome.Network(off, login, key), shown)
        for (secret in listOf("QRSTUVWX", "ABCDEFGH")) assertFalse(shown.toString().contains(secret))
        assertEquals(DeviceOutcome.Network(off.copy(automatic = true), login, key), run(DeviceAction.SetAutoNetwork(true)))
        // Another answer than the one asked for is not a success
        assertEquals(DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED), run(DeviceAction.SetAutoNetwork(false)))
    }

    @Test
    fun allowsTheCableAndReadsItBack() {
        val status = "print('Not streaming.')\nprint('Network: off')\nprint('Automatic network: off')\n"
        comma.script.writeText(status + "print('USB cable: on')")
        assertEquals(true, (run(DeviceAction.SetCable(true)) as DeviceOutcome.Network).info.cable)
        assertEquals(DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED), run(DeviceAction.SetCable(false)))
        comma.script.writeText(status + "print('USB cable: on')\nprint('Run stop, then start.')")
        val notes = (run(DeviceAction.SetCable(true)) as DeviceOutcome.Network).notes!!
        assertTrue("what the script warns about is not lost", "Run stop, then start." in notes && "USB cable: on" !in notes)
        assertTrue(comma.commands.any { " cable on\n" in it })
        comma.script.writeText(status) // an older script says nothing about it
        assertEquals(DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED), run(DeviceAction.SetCable(true)))
    }

    @Test
    fun aNetworkThatRefusesOrIsMissingIsReported() {
        assertEquals(DeviceOutcome.Network(NetworkInfo(null)), run(DeviceAction.NetworkStatus))
        assertFalse(comma.script.exists())
        val refusal = "The private network cannot be used on this comma: this version of openpilot is not supported."
        comma.script.writeText("print('$refusal')\nprint('Network password: QRSTUVWXYZ234567')\nraise SystemExit(1)")
        assertEquals(DeviceOutcome.Failed(DeviceProblem.STREAMER_REFUSED, refusal), run(DeviceAction.SetAutoNetwork(true)))
        comma.script.writeText("print('Network: unavailable')\nprint('Automatic network: off')")
        assertEquals(DeviceOutcome.Network(NetworkInfo(NetworkState.UNAVAILABLE, null, false)), run(DeviceAction.NetworkStatus))
    }

    @Test
    fun losingTheConnectionIsExpectedOnlyWhenTheNetworkSwitches() {
        val host = HostKey("t", byteArrayOf(1)).also { keys.trustComma(it) }
        for (problem in listOf(SshException.Problem.TIMEOUT, SshException.Problem.CONNECTION_LOST)) {
            val lost = FakeTransport(host) { throw SshException(problem) }
            assertEquals(DeviceOutcome.NetworkSwitching, run(DeviceAction.NetworkOff, lost))
            assertEquals(DeviceOutcome.Failed(DeviceProblem.INTERRUPTED), run(DeviceAction.SetAutoNetwork(true), lost))
        }
    }

    /** The real script from tools/comma, as far as it goes without openpilot. */
    @Test
    fun worksWithTheRealScript() {
        assertEquals(DeviceOutcome.Streamer(StreamerInfo(installed = false)), run(DeviceAction.StreamerStatus))
        assertFalse(comma.script.exists())

        val made = run(DeviceAction.NewKey) as DeviceOutcome.Streamer
        assertArrayEquals(bundled, comma.script.readBytes())
        assertEquals(File(temp.root, "data/commaauto.key").readText(), made.accessKey?.value)
        assertEquals(StreamerInfo(installed = true, matchesApp = true), made.info)
        assertNull((run(DeviceAction.StreamerStatus) as DeviceOutcome.Streamer).accessKey)

        val refused = run(DeviceAction.StartStreamer) as DeviceOutcome.Failed
        assertEquals(DeviceProblem.STREAMER_REFUSED, refused.problem)
        assertTrue(refused.detail.orEmpty().startsWith("Not started: this openpilot version is not supported"))
        assertFalse((run(DeviceAction.StopStreamer) as DeviceOutcome.Streamer).info.running)
        assertEquals(Autostart.OFF, (run(DeviceAction.SetAutostart(false)) as DeviceOutcome.Streamer).info.autostart)

        // Only reads what the comma saved, so no network service is involved
        val shown = run(DeviceAction.NetworkLogin) as DeviceOutcome.Network
        assertEquals(File(temp.root, "data/commaauto.key.network").readText().trim(), shown.networkLogin!!.let { "${it.name}\n${it.password}" })
        assertEquals(made.accessKey, shown.accessKey)
        assertEquals(shown.networkLogin!!.name, shown.info.name)
        assertEquals(false, shown.info.automatic)
    }

    private val older by lazy { bundled + "\n# older\n".toByteArray() }
    private val inData by lazy { File(temp.root, "data/commaauto_stream.py") }

    private fun streamerPid() = File(temp.root, "tmp/commaauto_stream.pid").readText().trim()
    private fun isAlive(pid: String) = File("/proc/$pid/cmdline").run { exists() && readText().isNotEmpty() }
    private fun leftovers() = comma.snapshot().keys.filter { Regex("commaauto_stream\\.\\w{6}$").containsMatchIn(it) && !it.endsWith(".sha256") }

    private fun update() = run(DeviceAction.UpdateStreamer)

    /** The real script and the real command, with a real supervisor. */
    @Test
    fun aRunningScriptIsSwappedWhereItIsAndStartedAgain() {
        comma.installOpenpilot()
        for (file in listOf(inData, comma.script)) {
            inData.delete()
            file.writeBytes(older)
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rwxr-x--x"))
            val started = run(DeviceAction.StartStreamer) as DeviceOutcome.Streamer
            assertTrue(started.info.running && !started.info.matchesApp)
            val old = streamerPid()
            val key = File(temp.root, "data/commaauto.key").readText()
            val permission = File(temp.root, "data/commaauto.key.allowed").apply { writeText("microphone") }

            val outcome = update() as DeviceOutcome.Updated
            assertEquals(outcome.toString(), UpdateResult.DONE, outcome.result)
            assertTrue(outcome.now.info.running && outcome.now.info.matchesApp && outcome.now.info.soundAllowed)
            assertArrayEquals(bundled, file.readBytes())
            assertEquals("rwxr-x--x", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
            assertFalse("the old supervisor is gone", isAlive(old))
            assertTrue(file.path in File("/proc/${streamerPid()}/cmdline").readText())
            assertEquals(comma.shell("sha256sum < ${file.path.removePrefix(temp.root.path)}").take(64), File(temp.root, "tmp/commaauto_stream.sha256").readText())
            assertEquals(key, File(temp.root, "data/commaauto.key").readText())
            assertEquals("microphone", permission.readText())
            assertEquals(key, outcome.accessKey?.value)
            assertFalse(key in outcome.toString() || key.chunked(4).joinToString("-") in outcome.toString())
            assertEquals(emptyList<String>(), leftovers())
            assertFalse((run(DeviceAction.StopStreamer) as DeviceOutcome.Streamer).info.running)
        }
    }

    @Test
    fun aStoppedScriptIsSwappedAndNotStarted() {
        comma.installOpenpilot()
        comma.script.writeBytes(older)
        val outcome = update() as DeviceOutcome.Updated
        assertEquals(outcome.toString(), UpdateResult.DONE, outcome.result)
        assertFalse(outcome.now.info.running)
        assertNull(outcome.accessKey)
        assertArrayEquals(bundled, comma.script.readBytes())
        assertFalse(File(temp.root, "tmp/commaauto_stream.pid").exists())
        assertFalse("not moved to where autostart looks", inData.exists())
    }

    @Test
    fun aDamagedScriptIsRepaired() {
        comma.installOpenpilot()
        comma.script.writeBytes(older.copyOf(5000))
        assertEquals(UpdateResult.DONE, (update() as DeviceOutcome.Updated).result)
        assertArrayEquals(bundled, comma.script.readBytes())
    }

    /** The waiting process has the old code in memory and would start its next process from the new file. */
    @Test
    fun aWaitingAutostartIsReplacedByTheNewScript() {
        comma.installOpenpilot()
        inData.writeBytes(older)
        val startup = "#!/usr/bin/bash\ncd /data/openpilot\n(python3 ${inData.path} boot > /dev/null 2>&1 &)  # CommaAuto autostart\nexec ./launch_openpilot.sh\n"
        File(temp.root, "data/continue.sh").writeText(startup)
        comma.shell("(python3 /data/commaauto_stream.py boot > /dev/null 2>&1 &)")
        val note = File(temp.root, "tmp/commaauto_stream.waiting")
        val end = System.currentTimeMillis() + 20_000
        while (!note.exists() || note.length() == 0L) check(System.currentTimeMillis() < end).also { Thread.sleep(20) }
        val waiting = (run(DeviceAction.StreamerStatus) as DeviceOutcome.Streamer).info
        assertEquals("openpilot is still starting", waiting.waitingFor)
        assertFalse(waiting.running)
        val old = streamerPid()

        val outcome = update() as DeviceOutcome.Updated
        assertEquals(outcome.toString(), UpdateResult.DONE, outcome.result)
        assertTrue(outcome.now.info.running)
        assertEquals(Autostart.ON, outcome.now.info.autostart)
        assertNull(outcome.now.info.waitingFor)
        assertFalse(isAlive(old))
        assertTrue("supervise" in File("/proc/${streamerPid()}/cmdline").readText())
        assertEquals(startup, File(temp.root, "data/continue.sh").readText())
    }

    @Test
    fun aFailedCheckLeavesTheOldScriptRunning() {
        comma.installOpenpilot()
        comma.script.writeBytes(older)
        run(DeviceAction.StartStreamer)
        val pid = streamerPid()
        File(temp.root, "data/openpilot/msgq_repo/msgq/msgq.h").delete()
        val outcome = update() as DeviceOutcome.Updated
        assertEquals(UpdateResult.CHECK_FAILED, outcome.result)
        assertTrue(outcome.detail, outcome.detail!!.startsWith("Not started: this openpilot version is not supported"))
        assertTrue(outcome.now.info.running)
        assertArrayEquals(older, comma.script.readBytes())
        assertEquals(pid, streamerPid())
        assertTrue(isAlive(pid))
        assertEquals(emptyList<String>(), leftovers())
    }

    private fun startCarAt(line: String) {
        comma.rewrite = { if (line in it) it.replaceFirst(line, "printf 0 > /data/params/d/IsOffroad\n$line") else it }
    }

    @Test
    fun theCarIsCheckedAgainBeforeTheStopAndBeforeTheSwap() {
        comma.installOpenpilot()
        comma.script.writeBytes(older)
        run(DeviceAction.StartStreamer)
        val pid = streamerPid()

        startCarAt("say active ")
        assertEquals(DeviceOutcome.NotParked(CarState.DRIVING), update())
        assertArrayEquals(older, comma.script.readBytes())
        assertTrue(isAlive(pid) && pid == streamerPid())
        assertEquals(emptyList<String>(), leftovers())

        comma.setParam("IsOffroad", "1")
        startCarAt("printf '\\''%s\\n'\\'' \"\$o\"")
        val stopped = update() as DeviceOutcome.Updated
        assertEquals(UpdateResult.OLD_BUT_OFF, stopped.result)
        assertEquals("Turn the car off, wait for the comma's home screen, then try again.", stopped.detail)
        assertFalse(stopped.now.info.running)
        assertArrayEquals(older, comma.script.readBytes())
        assertEquals(emptyList<String>(), leftovers())

        // The same without streaming: nothing was stopped, so it is a plain refusal
        comma.setParam("IsOffroad", "1")
        assertEquals(DeviceOutcome.NotParked(CarState.DRIVING), update())

        comma.setParam("IsOffroad", "1")
        comma.rewrite = { it }
        run(DeviceAction.StartStreamer)
        startCarAt("[ \"\$active\" = no ] || python3 \"\$f\" start")
        val swapped = update() as DeviceOutcome.Updated
        assertEquals(UpdateResult.NEW_BUT_OFF, swapped.result)
        assertArrayEquals(bundled, comma.script.readBytes())
    }

    @Test
    fun anUpdateFinishesWhenThePhoneIsGone() {
        comma.installOpenpilot()
        comma.script.writeBytes(older)
        run(DeviceAction.StartStreamer)
        val old = streamerPid()
        // Nobody reads the answer any more from the moment the check is done
        comma.rewrite = {
            if ("say active " in it) it.replaceFirst("say active ", "exec > >(exec true) 2>&1; sleep 0.5\nsay active ") else it
        }
        update()
        comma.rewrite = { it }
        val now = (run(DeviceAction.StreamerStatus) as DeviceOutcome.Streamer).info
        assertTrue(now.running && now.matchesApp)
        assertFalse(isAlive(old))
    }

    @Test
    fun aDamagedUpdateChangesNothing() {
        comma.script.writeBytes(older)
        comma.rewrite = { it.replace("cat > \"\$t\"", "head -c 100 > \"\$t\"") }
        val before = comma.snapshot()
        assertEquals(DeviceOutcome.Failed(DeviceProblem.WRITE_FAILED), update())
        assertEquals(before, comma.snapshot())
    }

    @Test
    fun aDamagedUploadIsThrownAway() {
        comma.rewrite = { if ("sha256sum < \"\$t\"" in it) it.replace("cat > \"\$t\"", "head -c 100 > \"\$t\"") else it }
        assertEquals(DeviceOutcome.Failed(DeviceProblem.WRITE_FAILED), run(DeviceAction.StartStreamer))
        assertTrue(File(temp.root, "tmp").list()!!.isEmpty())
    }

    private class FakeTransport(private val found: HostKey, private val reply: () -> SshOutput) : SshTransport {
        var logins = 0
        var runs = 0
        override fun connect(host: String, privateKey: ByteArray, pinned: HostKey?): SshSession {
            if (pinned == null) throw SshException(SshException.Problem.HOST_UNKNOWN, hostKey = found)
            if (pinned != found) throw SshException(SshException.Problem.HOST_CHANGED, hostKey = found)
            logins++
            return object : SshSession {
                override fun run(command: String, input: ByteArray, timeoutMs: Int) = reply().also { runs++ }
                override fun close() = Unit
            }
        }
    }

    @Test
    fun trustsOneCommaAfterConfirmationAndRefusesOthers() {
        val ours = HostKey("ecdsa-sha2-nistp256", byteArrayOf(1))
        val other = HostKey("ecdsa-sha2-nistp256", byteArrayOf(2))
        val good = FakeTransport(ours) { SshOutput(0, "${DeviceCommands.MARK}installed=no") }
        val bad = FakeTransport(other) { throw AssertionError("must not be reached") }
        assertEquals(DeviceOutcome.ConfirmComma(ours), run(DeviceAction.StreamerStatus, good))
        assertEquals(0, good.logins)

        val control = DeviceControl(keys, { bundled }, good)
        assertTrue(control.trust(ours))
        assertTrue(run(DeviceAction.StreamerStatus, good) is DeviceOutcome.Streamer)
        assertEquals(DeviceOutcome.DifferentComma(ours, other), run(DeviceAction.StreamerStatus, bad))
        assertFalse(control.trust(other))
        assertEquals(ours, keys.trustedComma)
        keys.forgetComma()
        assertTrue(control.trust(other))
    }

    @Test
    fun failuresAreReportedOnceAndNeverRetried() {
        val host = HostKey("t", byteArrayOf(1)).also { keys.trustComma(it) }
        val lost = FakeTransport(host) { throw SshException(SshException.Problem.TIMEOUT) }
        assertEquals(DeviceOutcome.Failed(DeviceProblem.INTERRUPTED), run(DeviceAction.Reboot, lost))
        assertEquals(1, lost.logins)
        val empty = FakeTransport(host) { SshOutput(0, "") }
        for (action in DeviceAction.all - DeviceAction.ReadInfo - DeviceAction.CheckForUpdate) {
            assertTrue("$action", run(action, empty) is DeviceOutcome.Failed)
        }
        keys.deleteKey()
        assertEquals(DeviceOutcome.Failed(DeviceProblem.NO_SSH_KEY), run(DeviceAction.ReadInfo, empty))
    }

    @Test
    fun cancellingClosesTheConnection() = runBlocking {
        val running = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        val stuck = object : SshTransport {
            override fun connect(host: String, privateKey: ByteArray, pinned: HostKey?) = object : SshSession {
                override fun run(command: String, input: ByteArray, timeoutMs: Int): SshOutput {
                    running.complete(Unit)
                    closed.await()
                    throw SshException(SshException.Problem.CONNECTION_LOST)
                }

                override fun close() = closed.countDown()
            }
        }
        val job = async(Dispatchers.Default) { DeviceControl(keys, { bundled }, stuck).run("192.0.2.1", DeviceAction.ReadInfo) }
        running.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertNotNull(keys.publicKey)
    }
}
