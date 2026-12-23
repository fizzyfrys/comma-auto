package ai.comma.auto.device

import ai.comma.auto.R
import ai.comma.auto.webrtc.WebrtcdApiClient
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

class DriveFilesException(val problem: Problem, detail: String? = null, cause: Throwable? = null) :
    IOException(detail ?: problem.name, cause) {

    enum class Problem(@StringRes val label: Int) {
        /** Closed or lost connection. Normal when the car starts: the file server only runs while parked. */
        UNREACHABLE(R.string.drives_unreachable),
        NOT_FOUND(R.string.drives_not_found),
        UNEXPECTED_REPLY(R.string.drives_unexpected_reply),
        NO_SPACE(R.string.drives_no_space),
        STORAGE(R.string.drives_storage_error),
    }
}

enum class DriveFileKind(@StringRes val label: Int) {
    /** Small, low-resolution road video that phones can play. */
    PREVIEW(R.string.drive_file_preview),
    ROAD_VIDEO(R.string.drive_file_road),
    WIDE_VIDEO(R.string.drive_file_wide),
    /** Only there if the owner turned on driver camera recording on the comma. */
    DRIVER_VIDEO(R.string.drive_file_driver),
    LOG(R.string.drive_file_log),
    OTHER(R.string.drive_file_other),
    ;

    companion object {
        fun of(name: String): DriveFileKind = when {
            name == "qcamera.ts" -> PREVIEW
            name == "fcamera.hevc" -> ROAD_VIDEO
            name == "ecamera.hevc" -> WIDE_VIDEO
            name == "dcamera.hevc" -> DRIVER_VIDEO
            name.startsWith("rlog") || name.startsWith("qlog") -> LOG
            else -> OTHER
        }
    }
}

/** A file in one segment folder. [modifiedAt] is in seconds. */
data class RemoteFile(val segment: String, val name: String, val size: Long, val modifiedAt: Long) {
    val kind: DriveFileKind get() = DriveFileKind.of(name)
}

/**
 * Reads drives from sunnypilot's copyparty file server. The server also accepts uploads and deletions in
 * openpilot's own folder, so this class can only send GET, and only below /routes.
 */
class CopypartyClient(
    private val port: Int = DEFAULT_PORT,
    timeoutMs: Int = 8000,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    sockets: SocketFactory = SocketFactory.getDefault(),
) {
    private val http = OkHttpClient.Builder()
        .socketFactory(sockets)
        .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .proxy(Proxy.NO_PROXY)
        .build()

    /** True when anyone on this network can read the drives. */
    suspend fun isOpen(host: String): Boolean = try {
        list(url(host))
        true
    } catch (_: DriveFilesException) {
        false
    }

    suspend fun listDrives(host: String): List<RemoteDrive> =
        RouteGrouper.group(list(url(host)).filter { it.isFolder }.map { RouteGrouper.Folder(it.name, it.modifiedAt) })

    suspend fun listFiles(host: String, segment: String): List<RemoteFile> {
        requireSafe(segment)
        return list(url(host, segment)).filterNot { it.isFolder }
            .map { RemoteFile(segment, it.name, it.size, it.modifiedAt) }
            .sortedWith(compareBy({ it.kind }, { it.name }))
    }

    /** Hands [consume] the reply for the part of the file from [offset]; whoever cancels waits until it has returned. */
    internal suspend fun <T> fetch(host: String, file: RemoteFile, offset: Long, consume: (Response) -> T): T {
        requireSafe(file.segment)
        requireSafe(file.name)
        return get(url(host, file.segment, file.name), offset, consume)
    }

    private data class Entry(val name: String, val isFolder: Boolean, val size: Long, val modifiedAt: Long)

    private suspend fun list(folder: HttpUrl): List<Entry> =
        get(folder.newBuilder().addPathSegment("").addQueryParameter("ls", "").build(), 0) { response ->
            val source = response.body?.source() ?: throw unexpected("empty listing")
            if (source.request(MAX_LISTING_BYTES + 1)) throw unexpected("listing is too large")
            parseListing(source.buffer.readUtf8())
        }

    private suspend fun <T> get(url: HttpUrl, offset: Long, consume: (Response) -> T): T {
        val request = Request.Builder().url(url).get()
            .header("Accept-Encoding", "identity") // sizes and resume positions must match the file itself
            .apply { if (offset > 0) header("Range", "bytes=$offset-") }
            .build()
        val call = http.newCall(request)
        return coroutineScope {
            val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                withContext(io) {
                    call.execute().use { response ->
                        when {
                            response.code == 404 -> throw DriveFilesException(DriveFilesException.Problem.NOT_FOUND)
                            response.code != if (offset > 0) 206 else 200 -> throw unexpected("HTTP ${response.code}")
                        }
                        consume(response)
                    }
                }
            } catch (e: IOException) {
                ensureActive() // cancelling breaks the connection, which is not a failure to report
                if (e is DriveFilesException) throw e
                throw DriveFilesException(DriveFilesException.Problem.UNREACHABLE, e.message, e)
            } finally {
                canceller.cancel()
            }
        }
    }

    private fun url(host: String, vararg path: String): HttpUrl = try {
        "http://${WebrtcdApiClient.formatHostForUrl(host)}:$port/$ROOT".toHttpUrl().newBuilder()
            .apply { path.forEach { addPathSegment(it) } }.build()
    } catch (e: IllegalArgumentException) {
        throw DriveFilesException(DriveFilesException.Problem.UNREACHABLE, e.message, e)
    }

    companion object {
        const val DEFAULT_PORT = 8080
        private const val ROOT = "routes"
        private const val MAX_LISTING_BYTES = 16L * 1024 * 1024
        private val SAFE_NAME = Regex("[A-Za-z0-9_][A-Za-z0-9._-]{0,127}")

        /** Names from the network become file names on the phone, so only plain ones are used. */
        internal fun isSafeName(name: String): Boolean = SAFE_NAME.matches(name) && !name.contains("..")

        internal fun requireSafe(name: String) {
            if (!isSafeName(name)) throw unexpected("unsafe name")
        }

        private fun unexpected(detail: String) =
            DriveFilesException(DriveFilesException.Problem.UNEXPECTED_REPLY, detail)

        private fun parseListing(text: String): List<Entry> = try {
            val json = JSONObject(text)
            listOf("dirs" to true, "files" to false).flatMap { (key, isFolder) ->
                val items = json.getJSONArray(key)
                (0 until items.length()).mapNotNull { i ->
                    val item = items.getJSONObject(i)
                    // "href" is the only name in the listing. Folders end in "/", and some setups add "?k=...".
                    val name = item.getString("href").substringBefore('?').removeSuffix("/")
                    if (!isSafeName(name)) return@mapNotNull null
                    Entry(name, isFolder, item.optLong("sz", -1), item.optLong("ts", 0))
                }
            }
        } catch (e: JSONException) {
            throw DriveFilesException(DriveFilesException.Problem.UNEXPECTED_REPLY, "not a file listing", e)
        }
    }
}
