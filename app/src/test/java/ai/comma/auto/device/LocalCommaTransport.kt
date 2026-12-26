package ai.comma.auto.device

import java.io.File
import java.util.concurrent.TimeUnit

/** Runs the real commands in a real shell, with /data and /tmp moved into a test folder. */
class LocalCommaTransport(private val root: File) : SshTransport {
    val commands = ArrayList<String>()
    /** Lets a test change something in the middle of a command. */
    var rewrite: (String) -> String = { it }

    private val params = File(root, "data/params/d").apply { mkdirs() }
    val script = File(root, "tmp/commaauto_stream.py").apply { parentFile!!.mkdirs() }

    /** Just enough of openpilot for the real script's own check. Nothing of it runs while the car is off. */
    fun installOpenpilot() {
        fun put(path: String, text: String) = File(root, "data/openpilot/$path").apply { parentFile!!.mkdirs() }.also { it.writeText(text) }
        put("openpilot/system/webrtc/webrtcd.py", "from openpilot.cereal import messaging\nclass StreamRequestBody: pass\ndef webrtcd_thread(host, port): pass\n")
        put("openpilot/system/webrtc/device/video.py", "class LiveStreamVideoStreamTrack:\n  camera_to_sock_mapping = {'driver': 'd', 'wideRoad': 'w', 'road': 'r'}\n")
        put("openpilot/cereal/messaging.py", "class SubMaster: pass\ndef sub_sock(name): pass\ndef pub_sock(name): pass\ndef log_from_bytes(data): pass\n")
        put("msgq_repo/msgq/msgq.h", "#define NUM_READERS 15\n")
        put("openpilot/system/loggerd/encoderd", "#!/bin/sh\nexec sleep 60\n").setExecutable(true)
    }

    fun shell(command: String): String = connect("", ByteArray(0), null).run(command, timeoutMs = 0).text

    fun setParam(name: String, value: String?) = File(params, name).let { if (value == null) it.delete() else it.writeText(value) }
    fun param(name: String): String? = File(params, name).takeIf { it.exists() }?.readText()

    /** Every file with its content, to show that a refused action left no trace. */
    fun snapshot(): Map<String, String> =
        root.walkTopDown().filter { it.isFile }.associate { it.relativeTo(root).path to it.readText() }

    override fun connect(host: String, privateKey: ByteArray, pinned: HostKey?) = object : SshSession {
        override fun run(command: String, input: ByteArray, timeoutMs: Int): SshOutput {
            commands += command
            val local = rewrite(command)
                .replace("pkill ", "false ")
                .replace(Regex("""/(data|tmp)\b"""), root.path + "/$1")
            val process = ProcessBuilder("bash", "-c", local).redirectErrorStream(true).apply {
                environment() += mapOf(
                    "COMMAAUTO_ROOT" to "$root/data/openpilot",
                    "COMMAAUTO_PARAMS" to params.path,
                    "COMMAAUTO_RUN" to "$root/tmp",
                    "COMMAAUTO_KEY" to "$root/data/commaauto.key",
                    "COMMAAUTO_INSTALLED" to "$root/data/commaauto_stream.py",
                    "COMMAAUTO_CONTINUE" to "$root/data/continue.sh",
                    "PYTHONDONTWRITEBYTECODE" to "1",
                )
            }.start()
            process.outputStream.use { runCatching { it.write(input) } }
            val text = process.inputStream.readBytes().toString(Charsets.UTF_8)
            check(process.waitFor(60, TimeUnit.SECONDS))
            return SshOutput(process.exitValue(), text)
        }

        override fun close() = Unit
    }
}

/** Behaves like the real script for the commands that need openpilot. */
internal val WORKING_STREAMER = """
    import os, sys
    flag = os.environ["COMMAAUTO_RUN"] + "/running"
    def network():
      print("Network: " + ("on" if os.path.exists(flag + ".network") else "off"))
      print("Network name: CommaAuto-AB23")
      print("Automatic network: " + ("on" if os.path.exists(flag + ".auto") else "off"))
    def login():
      print("Access key: ABCD-EFGH-JKMN-PQRS")
      print("Network name: CommaAuto-AB23")
      print("Network password: QRSTUVWXYZ234567")
      print("Treat it like a password.")
    command = " ".join(sys.argv[1:])
    if command == "check":
      print("This version is supported. Nothing was started or changed.")
    elif command == "start":
      open(flag, "w").close()
      print("Ready. CommaAuto can connect whenever the car is on, until the comma reboots.")
      print("\033[30;107m \u2584\u2580\u2588\033[0m")
      print("Access key: ABCD-EFGH-JKMN-PQRS")
      print("Treat it like a password.")
    elif command == "stop":
      os.remove(flag)
      print("Stopped.")
    elif command == "status":
      print("Streaming is ready." if os.path.exists(flag) else "Not streaming.")
      print("Driver camera: ON - paired phones can use it")
      print("Microphone: off")
      network()
    elif command == "network status":
      network()
    elif command == "network show":
      login()
    elif command == "network off":
      print("The private network turns off in a few seconds." if os.path.exists(flag + ".network") else "The private network is already off.")
    elif command == "network auto on":
      open(flag + ".auto", "w").close()
      login()
      print("Automatic network: on")
    elif command == "network auto off":
      print("Automatic network: off")
    else:
      print("Not changed: a reason")
      sys.exit(1)
""".trimIndent()
