package ai.comma.auto.device

/**
 * The shell commands behind each [DeviceAction]. They are fixed texts: the only things filled in are
 * [DeviceSetting.param], a 0 or 1, and a checksum.
 */
internal object DeviceCommands {
    const val EXIT_NOT_PARKED = 20
    const val EXIT_NO_STREAMER = 21
    const val EXIT_WRITE_FAILED = 22
    const val EXIT_UPDATER_OFF = 23

    /** Lines the app reads start with this, so greetings and warnings from the comma are not mistaken for answers. */
    const val MARK = "@@commaauto "

    fun quote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

    fun forAction(action: DeviceAction, sha256: String): String = when (action) {
        DeviceAction.ReadInfo -> script(INFO + "\n" + DeviceSetting.entries.joinToString("\n") { sayParam(it.param) } + "\nstreamer_report")
        DeviceAction.StreamerStatus -> script("streamer_report")
        DeviceAction.StartStreamer -> streamer("start")
        DeviceAction.UpdateStreamer -> update(sha256)
        DeviceAction.StopStreamer -> streamer("stop")
        is DeviceAction.SetAutostart -> streamer(if (action.on) "autostart on" else "autostart off")
        DeviceAction.NewKey -> streamer("newkey")
        DeviceAction.NetworkStatus -> script(NETWORK_STATUS)
        DeviceAction.NetworkOff -> streamer("network off")
        DeviceAction.NetworkLogin -> streamer("network show")
        is DeviceAction.SetAutoNetwork -> streamer(if (action.on) "network auto on" else "network auto off")
        is DeviceAction.SetCable -> streamer(if (action.on) "cable on" else "cable off")
        DeviceAction.Reboot -> put("DoReboot", true)
        DeviceAction.CheckForUpdate -> script(CHECK_FOR_UPDATE)
        is DeviceAction.ChangeSetting -> put(action.setting.param, action.on)
    }

    /** Expects the script on standard input and puts it in place only if it arrived complete. */
    fun upload(sha256: String): String = script(
        """
        need_parked
        t=${'$'}(mktemp /tmp/commaauto_stream.XXXXXX) || exit $EXIT_WRITE_FAILED
        trap 'rm -f "${'$'}t"' EXIT
        cat > "${'$'}t" || exit $EXIT_WRITE_FAILED
        [ "${'$'}(sha256sum < "${'$'}t" | cut -d ' ' -f 1)" = ${quote(sha256)} ] || exit $EXIT_WRITE_FAILED
        need_parked
        mv -f "${'$'}t" /tmp/commaauto_stream.py || exit $EXIT_WRITE_FAILED
        """.trimIndent(),
    )

    /**
     * Expects the script on standard input. Until the swap, the old file is not touched: a running supervisor starts
     * its next process from that path. Stopping first and starting afterwards leaves no old process with a new file.
     * The new script does the checking and stopping, so this also repairs a damaged one.
     */
    private fun update(sha256: String) = script(
        """
        need_parked
        find_streamer
        [ -n "${'$'}f" ] || exit $EXIT_NO_STREAMER
        t=${'$'}(mktemp "${'$'}{f%.py}.XXXXXX") || exit $EXIT_WRITE_FAILED
        trap 'rm -f "${'$'}t"' EXIT
        cat > "${'$'}t" || exit $EXIT_WRITE_FAILED
        [ "${'$'}(sha256sum < "${'$'}t" | cut -d ' ' -f 1)" = ${quote(sha256)} ] || exit $EXIT_WRITE_FAILED
        chmod --reference="${'$'}f" "${'$'}t" && chown --reference="${'$'}f" "${'$'}t" && sync "${'$'}t" || exit $EXIT_WRITE_FAILED
        say output begin
        python3 "${'$'}t" check
        r=${'$'}?
        say output end
        say check "${'$'}r"
        [ "${'$'}r" = 0 ] || { streamer_report; exit 0; }
        # From here on, finish even if the phone is gone
        trap '' HUP PIPE
        case "${'$'}(python3 "${'$'}t" status)" in
          *"Streaming is ready."*|*"Autostart is still waiting"*) active=yes;;
          *) active=no;;
        esac
        say active "${'$'}active"
        need_parked
        o=
        [ "${'$'}active" = no ] || o=${'$'}(python3 "${'$'}t" stop)
        r=${'$'}?
        say output begin
        printf '%s\n' "${'$'}o"
        if [ "${'$'}r" = 0 ]; then
          [ "${'$'}(car)" = parked ] && mv -f "${'$'}t" "${'$'}f" && sync "${'$'}(dirname "${'$'}f")"
          [ "${'$'}active" = no ] || python3 "${'$'}f" start
        fi
        say output end
        say stop "${'$'}r"
        say car "${'$'}(car)"
        streamer_report
        """.trimIndent(),
    )

    private fun streamer(arguments: String) = script(
        """
        need_parked
        find_streamer
        [ -n "${'$'}f" ] || exit $EXIT_NO_STREAMER
        say output begin
        python3 "${'$'}f" $arguments
        r=${'$'}?
        say output end
        say result "${'$'}r"
        streamer_report
        """.trimIndent(),
    )

    private fun put(param: String, on: Boolean) =
        script("need_parked\nput ${quote(param)} ${if (on) 1 else 0}\n${sayParam(param)}")

    private fun sayParam(name: String) = "say ${quote(name)} \"\$(param ${quote(name)})\""

    /**
     * A login shell sets up Python the same way as logging in by hand. The lowest priority keeps even
     * reading out of openpilot's way.
     */
    private fun script(body: String) = "nice -n 19 bash -lc " + quote("$COMMON\nsay car \"\$(car)\"\n$body")

    private val COMMON = """
        exec 2>&1
        export PYTHONIOENCODING=utf-8
        P=/data/params/d
        say() { printf '\n$MARK%s=%s\n' "${'$'}1" "${'$'}2"; }
        param() { head -c 300 "${'$'}P/${'$'}1" 2>/dev/null | tr -cd '[:print:]'; }
        car() {
          case "${'$'}(cat "${'$'}P/IsOffroad" 2>/dev/null)" in
            1) echo parked;;
            0) echo driving;;
            *) echo unknown;;
          esac
        }
        need_parked() {
          c=${'$'}(car)
          [ "${'$'}c" = parked ] && return
          say car "${'$'}c"
          exit $EXIT_NOT_PARKED
        }
        put() {
          t=${'$'}(mktemp /data/params/.tmp_value_XXXXXX) || exit $EXIT_WRITE_FAILED
          trap 'rm -f "${'$'}t"' EXIT
          printf %s "${'$'}2" > "${'$'}t" && sync "${'$'}t" || exit $EXIT_WRITE_FAILED
          exec 9<>/data/params/.lock && flock -w 5 9 || exit $EXIT_WRITE_FAILED
          need_parked
          mv -f "${'$'}t" "${'$'}P/${'$'}1" && sync "${'$'}P/" || exit $EXIT_WRITE_FAILED
          exec 9>&-
        }
        find_streamer() {
          f=/data/commaauto_stream.py
          [ -f "${'$'}f" ] || f=/tmp/commaauto_stream.py
          [ -f "${'$'}f" ] || f=
        }
        streamer_report() {
          find_streamer
          [ -n "${'$'}f" ] || { say installed no; return; }
          say installed yes
          say sha256 "${'$'}(sha256sum < "${'$'}f" | cut -d ' ' -f 1)"
          say status begin
          python3 "${'$'}f" status
          say status end
        }
    """.trimIndent()

    private val INFO = """
        for name in Version GitBranch UpdaterCurrentDescription UpdaterState UpdaterFetchAvailable UpdateAvailable; do
          say "${'$'}name" "${'$'}(param "${'$'}name")"
        done
        say storage "${'$'}(df -Pk /data | awk 'NR == 2 { print ${'$'}4, ${'$'}2 }')"
        hottest=
        for zone in /sys/class/thermal/thermal_zone*; do
          read -r type < "${'$'}zone/type" || continue
          case "${'$'}type" in cpu?-silver-usr|cpu?-gold-usr) ;; *) continue;; esac
          read -r temp < "${'$'}zone/temp" || continue
          [ "${'$'}temp" -gt "${'$'}{hottest:--1000000}" ] && hottest=${'$'}temp
        done
        say temperature "${'$'}hottest"
    """.trimIndent()

    private val NETWORK_STATUS = """
        find_streamer
        [ -n "${'$'}f" ] || { say installed no; exit; }
        say status begin
        python3 "${'$'}f" network status
        r=${'$'}?
        say status end
        say result "${'$'}r"
    """.trimIndent()

    // The brackets stop pkill from finding, and ending, the shell that runs this very line
    private val CHECK_FOR_UPDATE = """
        need_parked
        pkill -USR1 -f '[s]ystem[.]updated[.]updated' || exit $EXIT_UPDATER_OFF
        sleep 2
        for name in UpdaterState UpdaterFetchAvailable UpdateAvailable; do
          say "${'$'}name" "${'$'}(param "${'$'}name")"
        done
    """.trimIndent()
}
