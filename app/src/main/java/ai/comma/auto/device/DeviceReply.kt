package ai.comma.auto.device

/** Takes the marked lines out of what a [DeviceCommands] script printed. */
internal class DeviceReply(text: String) {
    private val values = HashMap<String, String>()
    private val sections = HashMap<String, MutableList<String>>()

    init {
        var section: MutableList<String>? = null
        for (raw in text.lineSequence()) {
            val line = raw.replace(ANSI, "").trimEnd()
            if (!line.startsWith(DeviceCommands.MARK)) {
                section?.add(line)
                continue
            }
            val (name, value) = line.removePrefix(DeviceCommands.MARK).split('=', limit = 2).takeIf { it.size == 2 } ?: continue
            when (value) {
                "begin" -> section = sections.getOrPut(name) { mutableListOf() }
                "end" -> section = null
                else -> values[name] = value
            }
        }
    }

    operator fun get(name: String): String? = values[name]?.trim()?.ifEmpty { null }

    private fun section(name: String): List<String> = sections[name].orEmpty()

    val car: CarState
        get() = when (this["car"]) {
            "parked" -> CarState.PARKED
            "driving" -> CarState.DRIVING
            else -> CarState.UNKNOWN
        }

    val streamerResult: Int? get() = this["result"]?.toIntOrNull()

    /** The script's own explanation; its last line is the one that says why it stopped. */
    val streamerMessage: String? get() = section("output").lastOrNull { it.isNotBlank() }?.take(300)

    val accessKey: AccessKey?
        get() = section("output").firstNotNullOfOrNull { ACCESS_KEY.matchEntire(it) }
            ?.let { AccessKey(it.groupValues[1].replace("-", "")) }

    /** Null when the comma could not say, for example because the script did not run. */
    fun streamer(appSha256: String): StreamerInfo? {
        if (this["installed"] == "no") return StreamerInfo(installed = false)
        val lines = section("status")
        val running = when {
            "Streaming is ready." in lines -> true
            "Not streaming." in lines -> false
            else -> return null
        }
        return StreamerInfo(
            installed = true,
            running = running,
            autostart = when {
                lines.any { it.startsWith("Autostart is paused") } -> Autostart.PAUSED
                "Autostart is on." in lines -> Autostart.ON
                else -> Autostart.OFF
            },
            driverViewAllowed = lines.any { it.startsWith("Driver camera: ON") },
            soundAllowed = lines.any { it.startsWith("Microphone: ON") },
            matchesApp = this["sha256"] == appSha256,
        )
    }

    fun update() = UpdateInfo(
        state = this["UpdaterState"],
        available = this["UpdaterFetchAvailable"] == "1",
        downloaded = this["UpdateAvailable"] == "1",
    )

    fun info(appSha256: String): DeviceInfo {
        val storage = this["storage"]?.split(' ')?.mapNotNull { it.toLongOrNull() }.orEmpty()
        return DeviceInfo(
            car = car,
            version = this["Version"],
            branch = this["GitBranch"],
            description = this["UpdaterCurrentDescription"],
            freeBytes = storage.getOrNull(0)?.times(1024),
            totalBytes = storage.getOrNull(1)?.times(1024),
            temperatureC = this["temperature"]?.toIntOrNull()?.div(1000)?.takeIf { it in -40..150 },
            update = update(),
            settings = DeviceSetting.entries.associateWith { this[it.param] == "1" },
            streamer = streamer(appSha256),
        )
    }

    private companion object {
        val ANSI = Regex("\u001B\\[[0-9;]*m")
        val ACCESS_KEY = Regex("Access key: ((?:[A-HJKMNP-Z2-9]{4}-){3}[A-HJKMNP-Z2-9]{4})")
    }
}
