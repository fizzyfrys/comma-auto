package ai.comma.auto.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlertAudioTest {
    private val app = RuntimeEnvironment.getApplication()
    private val manager = shadowOf(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
    private val audio = AlertAudio(app)

    private fun assertReleased() {
        assertNotNull(manager.lastAudioFocusRequest)
        assertSame(manager.lastAudioFocusRequest.audioFocusRequest, manager.lastAbandonedAudioFocusRequest)
    }

    @Test
    fun chimeAsksForGuidanceFocusAndGivesItBack() {
        audio.playTestChime()
        val request = manager.lastAudioFocusRequest.audioFocusRequest
        assertEquals(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, request.audioAttributes.usage)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, request.focusGain)
        ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
        assertReleased()
    }

    @Test
    fun focusStaysUntilTheLastSoundEndsAndNeverForGood() {
        audio.hold("a", 1_000)
        audio.hold("b", 5_000)
        audio.release("a")
        assertNull(manager.lastAbandonedAudioFocusRequest)
        ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
        assertReleased()
    }

    @Test
    fun speechHoldsTheFocusOnlyWhileItSpeaks() {
        val speech = NavSpeechEngine(app, audio)
        speech.speakAlert("Take control", enabled = true)
        ShadowLooper.idleMainLooper()
        val engine = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        assertEquals("Take control", engine.lastSpokenText)
        ShadowLooper.idleMainLooper()
        assertReleased()
    }

    @Test
    fun chimesAreAudibleAndDoNotClip() {
        val pcm = AlertAudio.chimePcm(intArrayOf(880, 0))
        assertTrue(pcm.max() > 20_000)
        assertEquals(0, pcm.first().toInt())
        assertTrue(pcm.drop(pcm.size / 2).all { it.toInt() == 0 })
    }
}
