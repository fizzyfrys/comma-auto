package ai.comma.auto.device

import ai.comma.auto.device.DriveFilesException.Problem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Response
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class DownloadProgress(val file: RemoteFile, val fileIndex: Int, val fileCount: Int, val bytesDone: Long, val bytesTotal: Long)

/**
 * Copies drive files into the app's private storage, one at a time. Cancelling the coroutine or losing the
 * connection keeps what has arrived, and the next download of the same file continues from there.
 */
class DriveDownloader(
    private val root: File,
    private val client: CopypartyClient = CopypartyClient(),
    private val freeBytes: () -> Long = { root.usableSpace },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val oneAtATime = Mutex()

    fun localFile(file: RemoteFile): File {
        CopypartyClient.requireSafe(file.segment)
        CopypartyClient.requireSafe(file.name)
        val target = File(File(root, file.segment), file.name)
        if (!target.canonicalPath.startsWith(root.canonicalPath + File.separator)) {
            throw DriveFilesException(Problem.UNEXPECTED_REPLY, "unsafe name")
        }
        return target
    }

    fun isDownloaded(file: RemoteFile): Boolean = localFile(file).let { it.isFile && it.length() == file.size }

    /** Everything saved on the phone, finished files only. */
    fun savedFiles(): List<File> =
        root.walkTopDown().filter { it.isFile && !it.name.endsWith(PARTIAL) }.sorted().toList()

    fun deleteSegment(segment: String): Boolean {
        CopypartyClient.requireSafe(segment)
        return File(root, segment).deleteRecursively()
    }

    /** [onProgress] is called from a background thread. Throws [DriveFilesException]. */
    suspend fun download(host: String, files: List<RemoteFile>, onProgress: (DownloadProgress) -> Unit = {}): List<File> =
        oneAtATime.withLock {
            withContext(io) {
                val wanted = files.distinct()
                if (wanted.any { it.size < 0 }) throw DriveFilesException(Problem.UNEXPECTED_REPLY, "unknown size")
                val total = wanted.sumOf { it.size }
                val missing = wanted.filterNot { isDownloaded(it) }.sumOf { it.size - partial(it).length() }
                if (missing + RESERVED_BYTES > freeBytes()) throw DriveFilesException(Problem.NO_SPACE)
                var finished = 0L
                wanted.mapIndexed { index, file ->
                    val report = { bytes: Long -> onProgress(DownloadProgress(file, index, wanted.size, finished + bytes, total)) }
                    if (!isDownloaded(file)) downloadOne(host, file, report)
                    finished += file.size
                    report(0)
                    localFile(file)
                }
            }
        }

    /** The name holds size and date, so a changed file starts again instead of being joined to old data. */
    private fun partial(file: RemoteFile): File =
        localFile(file).let { File(it.parentFile, "${it.name}.${file.size}-${file.modifiedAt}$PARTIAL") }

    private suspend fun downloadOne(host: String, file: RemoteFile, report: (Long) -> Unit) {
        val target = localFile(file)
        val partial = partial(file)
        val folder = partial.parentFile
        if (folder == null || !(folder.isDirectory || folder.mkdirs())) throw DriveFilesException(Problem.STORAGE)
        folder.listFiles { f -> f.name.startsWith("${file.name}.") && f.name.endsWith(PARTIAL) && f != partial }
            ?.forEach { it.delete() }
        if (partial.length() > file.size) partial.delete()

        if (partial.length() < file.size || file.size == 0L) {
            client.fetch(host, file, partial.length()) { append(it, file, partial, report) }
        }
        if (partial.length() != file.size) throw DriveFilesException(Problem.UNREACHABLE, "the download stopped early")
        target.delete()
        if (!partial.renameTo(target)) throw DriveFilesException(Problem.STORAGE)
    }

    private fun append(response: Response, file: RemoteFile, partial: File, report: (Long) -> Unit) {
        var position = partial.length()
        val expectedRange = "bytes $position-${file.size - 1}/${file.size}"
        val body = response.body
        if (body == null || (response.code == 206 && response.header("Content-Range") != expectedRange)) {
            throw DriveFilesException(Problem.UNEXPECTED_REPLY, "wrong part of the file")
        }
        val input = body.byteStream()
        storage { FileOutputStream(partial, true) }.use { output ->
            val buffer = ByteArray(BUFFER_BYTES)
            var checkedAt = position
            var reportedAt = position
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (position + read > file.size) throw DriveFilesException(Problem.UNEXPECTED_REPLY, "the file is larger than listed")
                if (position - checkedAt >= SPACE_CHECK_BYTES) {
                    checkedAt = position
                    if (freeBytes() < RESERVED_BYTES) throw DriveFilesException(Problem.NO_SPACE)
                }
                storage { output.write(buffer, 0, read) }
                position += read
                if (position - reportedAt >= REPORT_BYTES) {
                    reportedAt = position
                    report(position)
                }
            }
        }
    }

    private inline fun <T> storage(action: () -> T): T = try {
        action()
    } catch (e: IOException) {
        throw DriveFilesException(Problem.STORAGE, e.message, e)
    }

    companion object {
        const val FOLDER = "drives"
        /** Kept free so a download can never fill the phone. */
        internal const val RESERVED_BYTES = 200L * 1024 * 1024
        internal const val PARTIAL = ".part"
        private const val BUFFER_BYTES = 64 * 1024
        private const val REPORT_BYTES = 256 * 1024
        private const val SPACE_CHECK_BYTES = 16L * 1024 * 1024
    }
}
