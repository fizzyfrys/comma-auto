package ai.comma.auto.device

import java.io.Closeable
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

/** The key a comma identifies itself with. */
class HostKey(val type: String, val blob: ByteArray) {
    /** Same form as `ssh-keygen -l`. */
    val fingerprint: String
        get() = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))

    override fun equals(other: Any?): Boolean = other is HostKey && type == other.type && blob.contentEquals(other.blob)

    override fun hashCode(): Int = blob.contentHashCode()

    override fun toString(): String = "$type $fingerprint"
}

class SshOutput(val exitCode: Int, val text: String)

class SshException(
    val problem: Problem,
    detail: String? = null,
    /** What the device presented, for [Problem.HOST_UNKNOWN] and [Problem.HOST_CHANGED]. */
    val hostKey: HostKey? = null,
    cause: Throwable? = null,
) : IOException(detail ?: problem.name, cause) {
    enum class Problem { UNREACHABLE, HOST_UNKNOWN, HOST_CHANGED, LOGIN_REFUSED, TIMEOUT, CONNECTION_LOST }
}

/** All calls block, and throw [SshException]. Closing a session from another thread ends a call in progress. */
interface SshSession : Closeable {
    fun run(command: String, input: ByteArray = ByteArray(0), timeoutMs: Int): SshOutput
}

interface SshTransport {
    /** Logs in only when the device's key equals [pinned]; a null pin always ends in HOST_UNKNOWN. */
    fun connect(host: String, privateKey: ByteArray, pinned: HostKey?): SshSession

    companion object {
        const val DEFAULT_PORT = 22
    }
}
