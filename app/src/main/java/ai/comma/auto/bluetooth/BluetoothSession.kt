package ai.comma.auto.bluetooth

import ai.comma.auto.webrtc.RequestSigner
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

/** The connection broke or did not follow the rules, so it has to be closed. */
internal class BluetoothLinkLost : Exception()

/** [sentAt] is in milliseconds since the comma received the hello. */
internal class BluetoothMessage(val text: String, val sentAt: Long)

/**
 * The phone's side of one Bluetooth connection, without the radio (see tools/comma/commaauto_stream.py).
 * Both ends prove that they know the access key, and every frame is encrypted and signed for this connection only.
 */
internal class BluetoothSession(
    private val key: String,
    private val phoneNonce: ByteArray = ByteArray(NONCE_SIZE).also { SecureRandom().nextBytes(it) },
) {
    val hello: ByteArray = byteArrayOf(HELLO, VERSION) + phoneNonce

    /** A comma answered, but none has proven yet that it knows the key. */
    var wrongKey = false
        private set

    private var encryptKey = ""
    private var signKey = ""
    private var nextCounter = 0
    private val text = ByteArrayOutputStream()

    /** What to answer to a frame that arrives before the handshake is done, or null for one meant for another phone. */
    fun proofFor(frame: ByteArray): ByteArray? {
        if (frame.size != CHALLENGE_SIZE || frame[0] != CHALLENGE || frame[1] != VERSION) return null
        val commaNonce = frame.copyOfRange(2, 2 + NONCE_SIZE)
        fun signed(label: String) = RequestSigner.digest(key, label.toByteArray(), phoneNonce, commaNonce)
        if (!MessageDigest.isEqual(signed("bt1 comma"), frame.copyOfRange(2 + NONCE_SIZE, CHALLENGE_SIZE))) {
            wrongKey = true
            return null
        }
        wrongKey = false
        encryptKey = RequestSigner.sign(key, "bt1 encrypt".toByteArray(), phoneNonce, commaNonce)
        signKey = RequestSigner.sign(key, "bt1 authenticate".toByteArray(), phoneNonce, commaNonce)
        return byteArrayOf(PROOF) + signed("bt1 phone")
    }

    /** Returns a message once its last frame is here. */
    fun read(frame: ByteArray): BluetoothMessage? {
        if (frame.firstOrNull() == CHALLENGE) return null // for another phone
        if (signKey.isEmpty() || frame.size < MIN_DATA_SIZE || frame[0] != DATA) throw BluetoothLinkLost()
        val header = frame.copyOf(HEADER_SIZE)
        val secret = frame.copyOfRange(HEADER_SIZE, frame.size - TAG_SIZE)
        val tag = RequestSigner.digest(signKey, header, secret).copyOf(TAG_SIZE)
        if (!MessageDigest.isEqual(tag, frame.copyOfRange(frame.size - TAG_SIZE, frame.size))) throw BluetoothLinkLost()
        val counter = ByteBuffer.wrap(header, 1, 4).int
        if (counter != nextCounter++) throw BluetoothLinkLost()

        val plain = decrypt(counter, secret)
        val flags = plain[0].toInt()
        if (flags != LAST && flags != MORE) throw BluetoothLinkLost()
        text.write(plain, PREFIX_SIZE, plain.size - PREFIX_SIZE)
        if (text.size() > MAX_MESSAGE) throw BluetoothLinkLost()
        if (flags == MORE) return null
        val message = String(text.toByteArray(), Charsets.UTF_8)
        text.reset()
        return BluetoothMessage(message, sentAt = ByteBuffer.wrap(plain, 1, 4).int.toLong() and 0xFFFFFFFFL)
    }

    private fun decrypt(counter: Int, secret: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(encryptKey.toByteArray(), "HmacSHA256")) }
        var stream = ByteArray(0)
        return ByteArray(secret.size) { i ->
            val at = i % mac.macLength
            if (at == 0) stream = mac.doFinal(ByteBuffer.allocate(8).putInt(counter).putInt(i / mac.macLength).array())
            secret[i] xor stream[at]
        }
    }

    companion object {
        private const val HELLO: Byte = 0x01
        private const val CHALLENGE: Byte = 0x02
        private const val PROOF: Byte = 0x03
        private const val DATA: Byte = 0x10
        private const val VERSION: Byte = 0x01
        private const val NONCE_SIZE = 16
        private const val CHALLENGE_SIZE = 50
        private const val TAG_SIZE = 16

        /** Type and counter. */
        private const val HEADER_SIZE = 5

        /** Flags and time, in front of the text. */
        private const val PREFIX_SIZE = 5
        private const val MIN_DATA_SIZE = HEADER_SIZE + PREFIX_SIZE + TAG_SIZE
        private const val LAST = 0
        private const val MORE = 1
        private const val MAX_MESSAGE = 4096

        /** Old speeds and alerts must never look current. The second part allows for two clocks running apart. */
        fun isLate(sinceHelloMs: Long, sentAt: Long): Boolean = sinceHelloMs - sentAt > 1_500L + sinceHelloMs / 5_000L
    }
}
