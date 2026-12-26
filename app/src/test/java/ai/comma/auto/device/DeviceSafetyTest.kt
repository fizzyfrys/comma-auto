package ai.comma.auto.device

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSafetyTest {
    /** Never reachable from the app, whatever else changes here. */
    private val forbidden = listOf(
        "driver-camera", "microphone", ".allowed", "RecordFront", "RecordAudio", "EnableCopyparty", "OffroadMode",
        "OpenpilotEnabledToggle", "ExperimentalMode", "Disengage", "Personality", "AlwaysOnDM", "Monitoring", "Longitudinal",
        "Maneuver", "Joystick", "Mads", "Torque", "Steer", "Lateral", "LaneChange", "Cruise", "SpeedLimit", "Blind", "Vehicle", "CarPlatform",
        "SshEnabled", "GithubSshKeys", "GithubUsername", "Adb", "DoUninstall", "DoShutdown", "UpdaterTargetBranch", "sudo ", "eval ",
        "authorized_keys", "rm -r", "git ",
    )

    private val upload = DeviceCommands.upload(NO_HASH)

    @Test
    fun noActionOrSettingTouchesAnythingForbidden() {
        val everything = DeviceAction.all.map { it.toString() to DeviceCommands.forAction(it, NO_HASH) } + ("upload" to upload) +
            DeviceSetting.entries.map { it.name to it.param }
        for ((name, text) in everything) {
            for (word in forbidden) assertFalse("$name contains $word", text.contains(word, ignoreCase = true))
        }
    }

    @Test
    fun theListOfActionsIsComplete() {
        val declared = DeviceAction::class.java.declaredClasses.filter { DeviceAction::class.java.isAssignableFrom(it) }.toSet()
        assertEquals(declared, DeviceAction.all.map { it.javaClass }.toSet())
        // Anything new here needs a deliberate look, not just a new line in an enum
        assertEquals(listOf("IsMetric"), DeviceSetting.entries.map { it.param })
    }

    @Test
    fun everyChangeStartsWithTheParkedCheckAndReadsNeverWrite() {
        val prelude = "say car \"\$(car)\"\n"
        for (command in DeviceAction.all.filter { it.changesDevice }.map { DeviceCommands.forAction(it, NO_HASH) } + upload) {
            assertTrue(command, command.substringAfter(prelude).startsWith("need_parked\n"))
        }
        for (action in DeviceAction.all.filterNot { it.changesDevice }) {
            val body = DeviceCommands.forAction(action, NO_HASH).substringAfter(prelude)
            assertFalse("$action", listOf("put ", "mv ", "> \"", "pkill", "mktemp").any { it in body })
        }
    }

    @Test
    fun quotingKeepsTextInOnePiece() {
        assertEquals("'a'\\''b \$(x) \"c\"'", DeviceCommands.quote("a'b \$(x) \"c\""))
    }

    @Test
    fun onlyAWholeKeyFromTheScriptCounts() {
        fun key(line: String) = DeviceReply("${DeviceCommands.MARK}output=begin\n$line\n${DeviceCommands.MARK}output=end").accessKey?.value
        assertEquals("ABCDEFGHJKMN2345", key("Access key: ABCD-EFGH-JKMN-2345"))
        for (line in listOf("Access key: ????-????-????-????", "Access key: ABCD-EFGH-JKMN", "x Access key: ABCD-EFGH-JKMN-2345", "")) {
            assertEquals(line, null, key(line))
        }
        assertEquals(null, DeviceReply("Access key: ABCD-EFGH-JKMN-2345").accessKey)
    }

    @Test
    fun readsWhyNothingStreams() {
        fun info(vararg lines: String) =
            DeviceReply("${DeviceCommands.MARK}status=begin\n${lines.joinToString("\n")}\n${DeviceCommands.MARK}status=end").streamer("")!!
        val hot = info("Streaming is ready.", "It is off for the rest of this drive, because the comma got hot.")
        assertTrue(hot.hot && hot.running)
        val waiting = info("Not streaming.", "Autostart is on.", "Autostart is still waiting: it starts once the car is off.")
        assertEquals("it starts once the car is off", waiting.waitingFor)
        assertEquals(null, waiting.autostartProblem)
        val gaveUp = info("Not streaming.", "Autostart is on.", "Autostart did not start: the video encoder was not found.")
        assertEquals("the video encoder was not found", gaveUp.autostartProblem)
        assertEquals(null, gaveUp.waitingFor)
        assertEquals(StreamerInfo(installed = true), info("Not streaming.", "Network: off"))
    }

    private companion object {
        val NO_HASH = "0".repeat(64)
    }
}
