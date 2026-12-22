package ai.comma.auto.service

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/** Plays the comma's microphone live. Nothing is stored, and late sound is dropped so it never lags behind. */
class MicrophonePlayer {
    private val lock = Any()
    private var track: AudioTrack? = null
    private var trackRate = 0

    fun play(pcm16: ByteArray, sampleRate: Int) {
        if (sampleRate !in 8_000..48_000) return
        synchronized(lock) {
            runCatching {
                if (sampleRate != trackRate) stop()
                val current = track ?: create(sampleRate).also {
                    track = it
                    trackRate = sampleRate
                    it.play()
                }
                current.write(pcm16, 0, pcm16.size and 1.inv(), AudioTrack.WRITE_NON_BLOCKING)
            }.onFailure { stop() }
        }
    }

    fun stop() {
        synchronized(lock) {
            track?.let { old ->
                runCatching { old.pause() }
                runCatching { old.flush() }
                old.release()
            }
            track = null
            trackRate = 0
        }
    }

    private fun create(sampleRate: Int): AudioTrack {
        val minimum = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minimum, sampleRate)) // half a second
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }
}
