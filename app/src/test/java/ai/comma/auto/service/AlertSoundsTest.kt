package ai.comma.auto.service

import ai.comma.auto.model.AudioCopilotMode
import ai.comma.auto.model.OpenpilotUiState
import android.content.Context
import android.media.AudioManager
import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack

/** Robolectric's own one ignores 16-bit sound. */
@Implements(AudioTrack::class)
class SpeakerShadow : ShadowAudioTrack() {
    @Implementation
    fun write(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int): Int {
        heard += audioData.contentHashCode()
        return sizeInShorts
    }

    companion object {
        val heard = mutableListOf<Int>()
    }
}

/** Listens to what really goes to the speaker. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [SpeakerShadow::class])
class AlertSoundsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val audio = AlertAudio(app)
    private val engine = SafetyAudioEngine(audio)
    private val state = OpenpilotUiState()
    private val chimes = SpeakerShadow.heard.apply { clear() }

    private fun chime(vararg notes: Int): Int {
        val before = chimes.size
        audio.playChime(notes)
        return chimes.removeAt(before)
    }

    private fun drive(green: Boolean = false, blindspot: Boolean = false, hot: Boolean = false) {
        state.applyCarState(
            vEgo = 20.0, vEgoCluster = 20.0, vCruiseCluster = 110.0, cruiseEnabled = false,
            rightBlinker = blindspot, rightBlindspot = blindspot,
        )
        state.applySelfdriveState(green, false, "", "", 0, 0, if (green) "enabled" else "disabled")
        state.applyDeviceState("mici", if (hot) 99.0 else 60.0, thermalStatus = if (hot) "red" else "green")
    }

    private fun evaluate(nowMs: Long, mode: AudioCopilotMode = AudioCopilotMode.CHIMES, inCall: Boolean = false) =
        engine.evaluate(state.snapshot(), { audibleCues(mode, inCall, spokenDirections = false) }, nowMs)

    @Test
    fun aSilentCueNeverTakesThePlaceOfAWarning() {
        val blindspot = chime(1175, 0, 1175)
        for ((mode, inCall) in listOf(AudioCopilotMode.WARNINGS to false, AudioCopilotMode.CHIMES to true, AudioCopilotMode.VOICE_COPILOT to true)) {
            chimes.clear()
            engine.reset()
            drive()
            assertTrue(evaluate(0, mode, inCall).isEmpty())
            drive(green = true)
            assertEquals("still reported for the screen", listOf(SafetyCue.ENGAGED), evaluate(1_000, mode, inCall))
            assertEquals("$mode", emptyList<Int>(), chimes)
            drive()
            assertEquals(listOf(SafetyCue.DISENGAGED), evaluate(2_000, mode, inCall))
            drive(green = true, blindspot = true)
            assertEquals(setOf(SafetyCue.ENGAGED, SafetyCue.BLINDSPOT_DANGER), evaluate(3_000, mode, inCall).toSet())
            assertEquals("$mode", listOf(blindspot), chimes)
        }
    }

    @Test
    fun heatIsSaidOncePerDriveAndNotLostDuringACall() {
        val heat = chime(587, 0, 587)
        drive(hot = true)
        evaluate(0, inCall = true)
        assertEquals(emptyList<Int>(), chimes)
        for (t in 1_000L..120_000L step 1_000L) evaluate(t)
        assertEquals("after the call", listOf(heat), chimes)
        repeat(2) { round ->
            engine.reset() // a reconnect
            for (t in 1L..5L) evaluate(200_000L * (round + 1) + t * 61_000L)
        }
        assertEquals(1, chimes.size)
        engine.endDrive()
        evaluate(900_000)
        assertEquals(listOf(heat, heat), chimes)
    }

    @Test
    fun aCallIsRecognised() {
        val manager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        for (mode in listOf(AudioManager.MODE_NORMAL, AudioManager.MODE_RINGTONE)) {
            manager.mode = mode
            assertFalse(audio.inCall)
        }
        for (mode in listOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)) {
            manager.mode = mode
            assertTrue(audio.inCall)
        }
    }

    @Test
    fun lostAndBackSoundDifferentFromEveryCue() {
        engine.playAlertsLost(true)
        engine.playAlertsLost(false)
        assertEquals(2, chimes.toSet().size)
        assertEquals(listOf(chime(392, 294), chime(294, 392)), chimes.take(2))
    }
}
