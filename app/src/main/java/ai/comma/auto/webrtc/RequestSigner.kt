package ai.comma.auto.webrtc

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Proves both ends know the access key without sending it (see tools/comma/commaauto_stream.py).
 * Signing the SDP also authenticates the DTLS fingerprints, so the encrypted video cannot be intercepted.
 */
internal object RequestSigner {
    const val HEADER = "X-CommaAuto-Auth"
    /** The comma answers "required:<session>"; the session changes every drive, so old requests cannot be replayed. */
    const val KEY_REQUIRED = "required:"

    fun normalizeKey(raw: String): String = raw.uppercase(Locale.US).filter { it in 'A'..'Z' || it in '0'..'9' }

    fun newNonce(): String = ByteArray(16).also { SecureRandom().nextBytes(it) }.toHex()

    fun signRequest(
        key: String,
        session: String,
        nonce: String,
        method: String,
        target: String,
        body: ByteArray,
    ): String =
        sign(key, "request".toByteArray(), session.toByteArray(), nonce.toByteArray(), method.toByteArray(), target.toByteArray(), body)

    fun isResponseValid(key: String, nonce: String, status: Int, body: ByteArray, signature: String?): Boolean {
        val expected = sign(key, "response".toByteArray(), nonce.toByteArray(), status.toString().toByteArray(), body)
        return signature != null && MessageDigest.isEqual(expected.toByteArray(), signature.toByteArray())
    }

    fun sign(key: String, vararg parts: ByteArray): String = digest(key, *parts).toHex()

    fun digest(key: String, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
        for (part in parts) {
            mac.update(ByteBuffer.allocate(8).putLong(part.size.toLong()).array())
            mac.update(part)
        }
        return mac.doFinal()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.US, it) }
}
