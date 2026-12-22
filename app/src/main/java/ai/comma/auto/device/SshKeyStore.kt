package ai.comma.auto.device

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** [publicLine] is what the user adds to GitHub. [privateKey] is secret and never leaves the phone. */
class SshKeyPair(val publicLine: String, val privateKey: ByteArray)

interface KeyCipher {
    fun encrypt(plain: ByteArray): ByteArray

    /** Throws [GeneralSecurityException] when the data was not encrypted with this phone's key. */
    fun decrypt(sealed: ByteArray): ByteArray
}

/** AES-256-GCM with a key that Android keeps outside the app and never hands out. */
class AndroidKeystoreCipher(private val alias: String = "commaauto_ssh_v1") : KeyCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key() ?: createKey()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(sealed: ByteArray): ByteArray {
        val key = key() ?: throw GeneralSecurityException("key is gone")
        if (sealed.size <= IV_BYTES) throw GeneralSecurityException("too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    private fun key(): SecretKey? =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(alias, null) as? SecretKey

    private fun createKey(): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
        init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
    }.generateKey()

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

/**
 * The app's own SSH key, and the one comma it trusts. Kept apart from the app's settings, so neither is
 * part of a settings backup.
 */
class SshKeyStore(
    context: Context,
    private val cipher: KeyCipher = AndroidKeystoreCipher(),
    private val generate: () -> SshKeyPair = { JschTransport.generateKeyPair(KEY_COMMENT) },
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Null until [createKey], and also when Android has lost the key that protects it. */
    val publicKey: String? get() = prefs.getString(PUBLIC, null)?.takeIf { privateKey() != null }

    /** Replaces any earlier key, which then has to be replaced on GitHub too. Slow: call it off the main thread. */
    @Synchronized
    fun createKey(): String {
        val pair = generate()
        val sealed = cipher.encrypt(pair.privateKey)
        pair.privateKey.fill(0)
        prefs.edit(commit = true) {
            putString(PUBLIC, pair.publicLine)
            putString(PRIVATE, Base64.getEncoder().encodeToString(sealed))
        }
        return pair.publicLine
    }

    fun deleteKey() = prefs.edit(commit = true) {
        remove(PUBLIC)
        remove(PRIVATE)
    }

    internal fun privateKey(): ByteArray? = try {
        prefs.getString(PRIVATE, null)?.let { cipher.decrypt(Base64.getDecoder().decode(it)) }
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /**
     * One trusted comma whatever its address, because its address changes with the network. A different
     * device at the same address, or a new key, is refused until [forgetComma].
     */
    val trustedComma: HostKey?
        get() {
            val type = prefs.getString(HOST_TYPE, null) ?: return null
            val blob = prefs.getString(HOST_KEY, null) ?: return null
            return runCatching { HostKey(type, Base64.getDecoder().decode(blob)) }.getOrNull()
        }

    /** Only call this after the user confirmed the fingerprint. Never replaces an already trusted key. */
    @Synchronized
    fun trustComma(key: HostKey): Boolean {
        trustedComma?.let { return it == key }
        prefs.edit(commit = true) {
            putString(HOST_TYPE, key.type)
            putString(HOST_KEY, Base64.getEncoder().encodeToString(key.blob))
        }
        return true
    }

    fun forgetComma() = prefs.edit(commit = true) {
        remove(HOST_TYPE)
        remove(HOST_KEY)
    }

    private companion object {
        const val PREFS = "comma_ssh"
        const val PUBLIC = "public_key"
        const val PRIVATE = "private_key_sealed"
        const val HOST_TYPE = "host_key_type"
        const val HOST_KEY = "host_key"
        const val KEY_COMMENT = "CommaAuto"
    }
}
