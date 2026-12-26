package ai.comma.auto.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Plays alerts as navigation guidance, which Android Auto sends to the car speakers and which a silenced
 * ringer does not mute. Everything that makes a sound holds the audio focus, so that music gets quieter
 * meanwhile. Every hold ends by itself, so music never stays quiet.
 */
class AlertAudio(context: Context) {
    private val lock = Any()
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val holders = mutableSetOf<String>()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes(AudioAttributes.CONTENT_TYPE_SPEECH))
        .build()

    /** A phone or internet call is going on. False if the phone can't tell. */
    val inCall: Boolean
        get() = runCatching {
            audioManager.mode == AudioManager.MODE_IN_CALL || audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        }.getOrDefault(false)

    private var chime: Pair<String, AudioTrack>? = null
    private var chimeCount = 0

    /** A refused focus, as during a phone call, does not stop the sound: a warning matters more. */
    fun hold(id: String, maxMs: Long) {
        synchronized(lock) {
            if (holders.add(id) && holders.size == 1) runCatching { audioManager.requestAudioFocus(focus) }
        }
        handler.postDelayed({ release(id) }, maxMs)
    }

    fun release(id: String) {
        synchronized(lock) {
            if (holders.remove(id) && holders.isEmpty()) runCatching { audioManager.abandonAudioFocusRequest(focus) }
        }
    }

    fun playTestChime() = playChime(intArrayOf(523, 659, 784))

    /** One tone for each entry of [notesHz], with 0 for a pause. Replaces a chime that is still playing. */
    fun playChime(notesHz: IntArray) {
        synchronized(lock) {
            val pcm = chimePcm(notesHz)
            val lastsMs = pcm.size * 1000L / SAMPLE_RATE + OUTPUT_DELAY_MS
            val id = "chime_${++chimeCount}"
            hold(id, lastsMs)
            stopChime()
            runCatching {
                val track = createTrack(pcm.size * Short.SIZE_BYTES)
                chime = id to track
                track.write(pcm, 0, pcm.size)
                track.play()
                handler.postDelayed({ stopChime(id) }, lastsMs)
            }.onFailure {
                Log.w("AlertAudio", "Chime could not play", it)
                stopChime()
                release(id)
            }
        }
    }

    /** Stops the chime, or only the one called [id]. */
    fun stopChime(id: String? = null) {
        synchronized(lock) {
            val (playing, track) = chime ?: return
            if (id != null && id != playing) return
            chime = null
            runCatching { track.release() }
            release(playing)
        }
    }

    private fun createTrack(bytes: Int): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(attributes(AudioAttributes.CONTENT_TYPE_SONIFICATION))
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(bytes)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()

    companion object {
        private const val SAMPLE_RATE = 48_000
        private const val NOTE_SAMPLES = SAMPLE_RATE * 120 / 1000
        private const val FADE_SAMPLES = SAMPLE_RATE * 8 / 1000 // without it every tone starts and ends with a click
        private const val VOLUME = 0.75
        private const val OUTPUT_DELAY_MS = 500L // the car plays a little later than the phone

        internal fun attributes(contentType: Int): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(contentType)
            .build()

        internal fun chimePcm(notesHz: IntArray) = ShortArray(notesHz.size * NOTE_SAMPLES) { i ->
            val at = i % NOTE_SAMPLES
            val fade = min(1.0, min(at, NOTE_SAMPLES - 1 - at) / FADE_SAMPLES.toDouble())
            (sin(2 * PI * notesHz[i / NOTE_SAMPLES] * at / SAMPLE_RATE) * fade * VOLUME * Short.MAX_VALUE).toInt().toShort()
        }
    }
}
