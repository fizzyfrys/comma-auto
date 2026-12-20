package ai.comma.auto.service

import ai.comma.auto.model.OpenpilotUiSnapshot
import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure maneuver prompt deduplicator/formatter so turn-by-turn TTS speaks once at approach (<=250m),
 * once when imminent (<=60m), and once upon arrival (<=35m).
 */
class NavPromptTracker {
    private var lastKey: String = ""
    private var spokenStage: Int = 0

    fun nextPrompt(snapshot: OpenpilotUiSnapshot): String? {
        if (!snapshot.navValid) {
            reset()
            return null
        }
        val key = "${snapshot.navManeuverType}|${snapshot.navManeuverModifier}|${snapshot.navPrimary}"
        if (key != lastKey) {
            lastKey = key
            spokenStage = 0
        }

        val dist = snapshot.navManeuverDistanceM
        val isArrive = snapshot.navManeuverType.equals("arrive", ignoreCase = true)
        val phrase = formatManeuverPhrase(snapshot.navManeuverType, snapshot.navManeuverModifier, snapshot.navPrimary)

        if (isArrive && dist <= 35.0 && spokenStage < 3) {
            spokenStage = 3
            return if (snapshot.navPrimary.isNotEmpty()) {
                "You have arrived at ${snapshot.navPrimary}"
            } else {
                "You have arrived at your destination"
            }
        }
        if (!isArrive && dist in 1.0..60.0 && spokenStage < 2) {
            spokenStage = 2
            return "$phrase now"
        }
        if (dist in 61.0..250.0 && spokenStage < 1) {
            spokenStage = 1
            return "In ${formatSpokenDistance(dist, snapshot.isMetric)}, $phrase"
        }
        return null
    }

    fun reset() {
        lastKey = ""
        spokenStage = 0
    }

    companion object {
        internal fun formatManeuverPhrase(type: String, modifier: String, primary: String): String {
            val action = when {
                type.equals("arrive", ignoreCase = true) -> "arrive"
                type.equals("off ramp", ignoreCase = true) -> "take the exit"
                type.equals("fork", ignoreCase = true) -> "keep ${modifier.ifEmpty { "right" }}"
                type.equals("roundabout", ignoreCase = true) || type.equals("rotary", ignoreCase = true) ->
                    "enter the roundabout"
                modifier.contains("left", ignoreCase = true) -> "turn left"
                modifier.contains("right", ignoreCase = true) -> "turn right"
                modifier.contains("uturn", ignoreCase = true) -> "make a U-turn"
                else -> "continue"
            }
            return if (primary.isNotEmpty()) "$action onto $primary" else action
        }

        internal fun formatSpokenDistance(meters: Double, isMetric: Boolean): String {
            if (isMetric) {
                val rounded = ((meters / 50.0).roundToInt() * 50).coerceAtLeast(50)
                return "$rounded meters"
            }
            val feet = ((meters * 3.28084 / 50.0).roundToInt() * 50).coerceAtLeast(100)
            return "$feet feet"
        }
    }
}

class NavSpeechEngine(context: Context) {
    private val lock = Any()
    private val appContext = context.applicationContext
    private val tracker = NavPromptTracker()

    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady: Boolean = false
    private var pendingSpeech: Pair<String, Int>? = null
    private var lastAlertText: String = ""
    private var lastAlertAtMs: Long = Long.MIN_VALUE

    fun maybeSpeak(snapshot: OpenpilotUiSnapshot, enabled: Boolean) = synchronized(lock) {
        if (!enabled) return@synchronized
        val prompt = tracker.nextPrompt(snapshot) ?: return@synchronized
        val engine = ensureTtsLocked()
        if (ttsReady) {
            engine.speak(prompt, TextToSpeech.QUEUE_FLUSH, null, "comma_nav_${System.currentTimeMillis()}")
        } else {
            pendingSpeech = prompt to TextToSpeech.QUEUE_FLUSH
        }
    }

    fun speakAlert(text: String, enabled: Boolean, nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        if (!enabled || text.isBlank()) return@synchronized
        if (text == lastAlertText && lastAlertAtMs != Long.MIN_VALUE && nowMs - lastAlertAtMs < 8_000L) return@synchronized
        lastAlertText = text
        lastAlertAtMs = nowMs
        val engine = ensureTtsLocked()
        if (ttsReady) {
            engine.speak(text, TextToSpeech.QUEUE_ADD, null, "comma_alert_$nowMs")
        } else {
            pendingSpeech = text to TextToSpeech.QUEUE_ADD
        }
    }

    fun reset() = synchronized(lock) {
        tracker.reset()
        pendingSpeech = null
        lastAlertText = ""
        lastAlertAtMs = Long.MIN_VALUE
    }

    fun shutdown() = synchronized(lock) {
        tracker.reset()
        pendingSpeech = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
    }

    private fun ensureTtsLocked(): TextToSpeech {
        tts?.let { return it }
        lateinit var created: TextToSpeech
        created = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                runCatching { created.language = Locale.getDefault() }
                val pending = synchronized(lock) {
                    if (tts !== created) {
                        null
                    } else {
                        ttsReady = true
                        pendingSpeech.also { pendingSpeech = null }
                    }
                }
                if (pending != null) {
                    runCatching {
                        created.speak(pending.first, pending.second, null, "comma_pending_${System.currentTimeMillis()}")
                    }
                }
            }
        }
        tts = created
        return created
    }
}
