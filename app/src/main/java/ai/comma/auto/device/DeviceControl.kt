package ai.comma.auto.device

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale
import javax.net.SocketFactory

/**
 * Runs one [DeviceAction] at a time over SSH. The comma itself checks that it is parked, in the same command
 * that makes a change, and each change is read back. Nothing is retried or queued.
 */
class DeviceControl(
    private val keys: SshKeyStore,
    private val bundledStreamer: () -> ByteArray,
    private val transport: SshTransport = JschTransport(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val oneAtATime = Mutex()

    /** Call this only after the user compared or accepted the fingerprint in [DeviceOutcome.ConfirmComma]. */
    fun trust(key: HostKey): Boolean = keys.trustComma(key)

    suspend fun run(host: String, action: DeviceAction): DeviceOutcome = oneAtATime.withLock {
        coroutineScope {
            try {
                withContext(io) {
                    val privateKey = keys.privateKey() ?: return@withContext DeviceOutcome.Failed(DeviceProblem.NO_SSH_KEY)
                    val session = try {
                        transport.connect(host, privateKey, keys.trustedComma)
                    } finally {
                        privateKey.fill(0)
                    }
                    val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            session.close()
                        }
                    }
                    try {
                        perform(session, action)
                    } finally {
                        canceller.cancel()
                    }
                }
            } catch (e: SshException) {
                ensureActive() // cancelling closes the connection, which is not a failure to report
                val cut = e.problem == SshException.Problem.TIMEOUT || e.problem == SshException.Problem.CONNECTION_LOST
                if (action == DeviceAction.NetworkOff && cut) DeviceOutcome.NetworkSwitching else outcomeOf(e)
            }
        }
    }

    private fun perform(session: SshSession, action: DeviceAction): DeviceOutcome {
        val script = bundledStreamer()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(script)
            .joinToString("") { "%02x".format(Locale.US, it) }
        val command = DeviceCommands.forAction(action, sha256)
        val input = if (action == DeviceAction.UpdateStreamer) script else ByteArray(0)
        var output = session.run(command, input, timeoutMs = timeoutOf(action))
        if (output.exitCode == DeviceCommands.EXIT_NO_STREAMER) {
            val upload = session.run(DeviceCommands.upload(sha256), script, UPLOAD_TIMEOUT_MS)
            refusal(upload)?.let { return it }
            output = session.run(command, input, timeoutMs = timeoutOf(action))
        }
        refusal(output)?.let { return it }
        return read(action, DeviceReply(output.text), sha256)
    }

    private fun refusal(output: SshOutput): DeviceOutcome? = when (output.exitCode) {
        0 -> null
        DeviceCommands.EXIT_NOT_PARKED -> DeviceOutcome.NotParked(DeviceReply(output.text).car)
        DeviceCommands.EXIT_WRITE_FAILED -> DeviceOutcome.Failed(DeviceProblem.WRITE_FAILED)
        DeviceCommands.EXIT_UPDATER_OFF -> DeviceOutcome.Failed(DeviceProblem.UPDATER_OFF)
        else -> DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED, "exit ${output.exitCode}")
    }

    private fun read(action: DeviceAction, reply: DeviceReply, sha256: String): DeviceOutcome {
        val unconfirmed = DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED)
        return when (action) {
            DeviceAction.ReadInfo -> DeviceOutcome.Info(reply.info(sha256))
            DeviceAction.StreamerStatus -> reply.streamer(sha256)?.let { DeviceOutcome.Streamer(it, network = reply.network()) } ?: unconfirmed
            DeviceAction.StartStreamer -> streamer(reply, sha256) { it.running }
            DeviceAction.UpdateStreamer -> updated(reply, sha256)
            DeviceAction.StopStreamer -> streamer(reply, sha256) { !it.running }
            is DeviceAction.SetAutostart -> streamer(reply, sha256) { (it.autostart == Autostart.ON) == action.on }
            DeviceAction.NewKey -> streamer(reply, sha256) { !it.running && reply.accessKey != null }
            DeviceAction.NetworkStatus ->
                if (reply["installed"] == "no") DeviceOutcome.Network(NetworkInfo(null)) else network(reply) { true }
            DeviceAction.NetworkOff -> networkOff(reply)
            DeviceAction.NetworkLogin -> network(reply) { reply.networkLogin != null }
            is DeviceAction.SetAutoNetwork ->
                network(reply) { it.automatic == action.on && (!action.on || reply.networkLogin != null) }
            is DeviceAction.SetCable -> {
                val now = network(reply) { it.cable == action.on }
                if (now is DeviceOutcome.Network) now.copy(notes = reply.cableNotes) else now
            }
            DeviceAction.Reboot -> if (reply["DoReboot"] == "1") DeviceOutcome.Rebooting else unconfirmed
            DeviceAction.CheckForUpdate -> DeviceOutcome.Update(reply.update())
            is DeviceAction.ChangeSetting ->
                if (reply[action.setting.param] == (if (action.on) "1" else "0")) {
                    DeviceOutcome.SettingChanged(action.setting, action.on)
                } else {
                    unconfirmed
                }
        }
    }

    private fun streamer(reply: DeviceReply, sha256: String, asExpected: (StreamerInfo) -> Boolean): DeviceOutcome {
        if (reply.streamerResult != 0) return DeviceOutcome.Failed(DeviceProblem.STREAMER_REFUSED, reply.streamerMessage)
        val info = reply.streamer(sha256)?.takeIf(asExpected) ?: return DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED)
        return DeviceOutcome.Streamer(info, reply.accessKey, reply.network())
    }

    /** Goes by what is on the comma now, because the car may have been started at any point. */
    private fun updated(reply: DeviceReply, sha256: String): DeviceOutcome {
        val info = reply.streamer(sha256)
        val check = reply["check"]
        if (info == null || check == null) return DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED)
        val wasActive = reply["active"] == "yes"
        val result = when {
            check != "0" -> UpdateResult.CHECK_FAILED
            reply["stop"] != "0" -> return DeviceOutcome.Failed(DeviceProblem.STREAMER_REFUSED, reply.streamerMessage)
            info.matchesApp -> if (wasActive && !info.running) UpdateResult.NEW_BUT_OFF else UpdateResult.DONE
            wasActive && !info.running -> UpdateResult.OLD_BUT_OFF
            reply.car != CarState.PARKED -> return DeviceOutcome.NotParked(reply.car)
            else -> return DeviceOutcome.Failed(DeviceProblem.WRITE_FAILED)
        }
        val detail = reply.streamerMessage.takeIf { result != UpdateResult.DONE }
        return DeviceOutcome.Updated(result, DeviceOutcome.Streamer(info, reply.accessKey, reply.network()), detail)
    }

    /** The switch comes a few seconds later, so "off" right away means that nothing had to change. */
    private fun networkOff(reply: DeviceReply): DeviceOutcome {
        val now = network(reply) { true }
        return if (now is DeviceOutcome.Network && now.info.state != NetworkState.OFF) DeviceOutcome.NetworkSwitching else now
    }

    private fun network(reply: DeviceReply, asExpected: (NetworkInfo) -> Boolean): DeviceOutcome = when (reply.streamerResult) {
        0 -> reply.network()?.takeIf(asExpected)?.let { DeviceOutcome.Network(it, reply.networkLogin, reply.accessKey) }
            ?: DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED)
        null -> DeviceOutcome.Failed(DeviceProblem.NOT_CONFIRMED)
        else -> DeviceOutcome.Failed(DeviceProblem.STREAMER_REFUSED, reply.streamerMessage)
    }

    private fun outcomeOf(e: SshException): DeviceOutcome {
        val found = e.hostKey
        return when (e.problem) {
            SshException.Problem.HOST_UNKNOWN ->
                if (found != null) DeviceOutcome.ConfirmComma(found) else DeviceOutcome.Failed(DeviceProblem.UNREACHABLE)
            SshException.Problem.HOST_CHANGED ->
                if (found != null) DeviceOutcome.DifferentComma(keys.trustedComma, found) else DeviceOutcome.Failed(DeviceProblem.UNREACHABLE)
            SshException.Problem.LOGIN_REFUSED -> DeviceOutcome.Failed(DeviceProblem.LOGIN_REFUSED)
            SshException.Problem.UNREACHABLE -> DeviceOutcome.Failed(DeviceProblem.UNREACHABLE, e.message)
            SshException.Problem.TIMEOUT, SshException.Problem.CONNECTION_LOST -> DeviceOutcome.Failed(DeviceProblem.INTERRUPTED)
        }
    }

    private fun timeoutOf(action: DeviceAction): Int = when (action) {
        // The script tries out openpilot's streaming service first, and allows that two minutes
        DeviceAction.StartStreamer, is DeviceAction.SetAutostart -> 180_000
        DeviceAction.UpdateStreamer -> 300_000 // that same check twice
        else -> 45_000
    }

    companion object {
        private const val UPLOAD_TIMEOUT_MS = 30_000
        private const val STREAMER_ASSET = "commaauto_stream.py"

        fun create(context: Context, keys: SshKeyStore, sockets: SocketFactory): DeviceControl {
            val assets = context.applicationContext.assets
            return DeviceControl(keys, { assets.open(STREAMER_ASSET).use { it.readBytes() } }, JschTransport(sockets = sockets))
        }
    }
}
