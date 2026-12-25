package ai.comma.auto.device

import ai.comma.auto.device.DriveFilesException.Problem
import ai.comma.auto.device.FakeHttpServer.Companion.reply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val segment = "00000012--0a1b2c3d4e--0"
    private val content = ByteArray(700_000) { (it * 31).toByte() }
    private val file = RemoteFile(segment, "qcamera.ts", content.size.toLong(), 1_700_000_000)

    /** Same shape as tx_ls() in the copyparty 1.18.9 that sunnypilot ships. */
    private fun listing(dirs: String = "", files: String = "") =
        """{"dirs":[$dirs],"files":[$files],"taglist":[],"srvinf":"comma","acct":"*","perms":["read"],"cfg":{}}""".toByteArray()

    private fun item(href: String, size: Long = 4096) =
        """{"lead":"-","href":"$href","sz":$size,"ext":"---","ts":1700000000}"""

    private fun problemOf(action: suspend () -> Unit): Problem =
        assertThrows(DriveFilesException::class.java) { runBlocking { action() } }.problem

    private fun downloader(server: FakeHttpServer, free: Long = Long.MAX_VALUE) =
        DriveDownloader(temp.root, CopypartyClient(server.port), { free })

    private fun serveContent(data: ByteArray = content) = FakeHttpServer { request, out ->
        val from = request.headers["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        val part = data.copyOfRange(from, data.size)
        if (from == 0) out.reply("200 OK", part) else out.reply("206 Partial Content", part, "Content-Range: bytes $from-${data.size - 1}/${data.size}")
    }

    @Test
    fun listsDrivesAndFilesWithGetOnly() = FakeHttpServer { request, out ->
        if (request.target.startsWith("/routes/?")) {
            out.reply("200 OK", listing(dirs = item("$segment/") + "," + item("boot/") + "," + item("..%2f..%2fetc/")))
        } else {
            out.reply("200 OK", listing(files = item("rlog.zst", 9) + "," + item("qcamera.ts", 5) + "," + item("../../x", 5) + "," + item("a%2Fb", 5) + "," + item(".hidden")))
        }
    }.use { server ->
        runBlocking {
            val client = CopypartyClient(server.port)
            assertEquals(segment, client.listDrives("127.0.0.1").single().segments.single().folder)
            val files = client.listFiles("127.0.0.1", segment)
            assertEquals(listOf("qcamera.ts", "rlog.zst"), files.map { it.name })
            assertEquals(listOf(DriveFileKind.PREVIEW, DriveFileKind.LOG), files.map { it.kind })
            assertEquals(5L, files.first().size)
        }
        assertEquals(listOf("/routes/?ls=", "/routes/$segment/?ls="), server.requests.map { it.target })
        assertTrue(server.requests.all { it.method == "GET" })
    }

    @Test
    fun refusesRedirectsWebPagesAndMissingFolders() {
        FakeHttpServer { _, out -> out.reply("302 Found", ByteArray(0), "Location: http://127.0.0.1:1/elsewhere") }.use { server ->
            assertEquals(Problem.UNEXPECTED_REPLY, problemOf { CopypartyClient(server.port).listDrives("127.0.0.1") })
            assertEquals(1, server.requests.size)
            assertEquals(Problem.UNEXPECTED_REPLY, problemOf { downloader(server).download("127.0.0.1", listOf(file)) })
        }
        FakeHttpServer { _, out -> out.reply("200 OK", "<html>router</html>".toByteArray()) }.use {
            assertEquals(Problem.UNEXPECTED_REPLY, problemOf { CopypartyClient(it.port).listDrives("127.0.0.1") })
        }
        FakeHttpServer { _, out -> out.reply("404 Not Found") }.use {
            assertEquals(Problem.NOT_FOUND, problemOf { CopypartyClient(it.port).listFiles("127.0.0.1", segment) })
            it.close()
            assertEquals(Problem.UNREACHABLE, problemOf { CopypartyClient(it.port).listDrives("127.0.0.1") })
        }
    }

    @Test
    fun downloadsWithProgressAndSkipsFinishedFiles() = serveContent().use { server ->
        val downloader = downloader(server)
        val progress = ArrayList<DownloadProgress>()
        val saved = runBlocking { downloader.download("127.0.0.1", listOf(file)) { progress.add(it) } }
        assertArrayEquals(content, saved.single().readBytes())
        assertEquals(File(temp.root, "$segment/qcamera.ts"), saved.single())
        assertEquals(content.size.toLong(), progress.last().bytesDone)
        assertTrue(progress.size > 1)
        assertEquals(progress.map { it.bytesDone }.sorted(), progress.map { it.bytesDone })

        runBlocking { downloader.download("127.0.0.1", listOf(file)) }
        assertEquals(1, server.requests.size)
        assertEquals(saved, downloader.savedFiles())
    }

    @Test
    fun continuesAfterTheConnectionBreaks() {
        FakeHttpServer { _, out -> out.reply("200 OK", content.copyOf(300_000), length = content.size) }.use {
            assertEquals(Problem.UNREACHABLE, problemOf { downloader(it).download("127.0.0.1", listOf(file)) })
            assertFalse(downloader(it).isDownloaded(file))
            assertTrue(downloader(it).savedFiles().isEmpty())
        }
        serveContent().use { server ->
            val saved = runBlocking { downloader(server).download("127.0.0.1", listOf(file)) }
            assertEquals("bytes=300000-", server.requests.single().headers["range"])
            assertArrayEquals(content, saved.single().readBytes())
        }
    }

    @Test
    fun neverJoinsAChangedFileToOldData() {
        FakeHttpServer { _, out -> out.reply("200 OK", content.copyOf(300_000), length = content.size) }.use {
            problemOf { downloader(it).download("127.0.0.1", listOf(file)) }
        }
        val other = ByteArray(400_000) { 7 }
        serveContent(other).use { server ->
            val changed = file.copy(size = other.size.toLong(), modifiedAt = file.modifiedAt + 5)
            assertArrayEquals(other, runBlocking { downloader(server).download("127.0.0.1", listOf(changed)) }.single().readBytes())
            assertEquals(listOf("qcamera.ts"), File(temp.root, segment).list()!!.toList())
        }
    }

    @Test
    fun refusesWrongRangesAndOversizedFiles() {
        FakeHttpServer { request, out ->
            if (request.headers["range"] == null) out.reply("200 OK", content.copyOf(300_000), length = content.size)
            else out.reply("206 Partial Content", content, "Content-Range: bytes 0-${content.size - 1}/${content.size}")
        }.use {
            problemOf { downloader(it).download("127.0.0.1", listOf(file)) }
            assertEquals(Problem.UNEXPECTED_REPLY, problemOf { downloader(it).download("127.0.0.1", listOf(file)) })
        }
        serveContent().use {
            val small = file.copy(name = "qlog.zst", size = 100)
            assertEquals(Problem.UNEXPECTED_REPLY, problemOf { downloader(it).download("127.0.0.1", listOf(small)) })
        }
    }

    @Test
    fun checksFreeSpaceBeforeAskingForAnything() = serveContent().use { server ->
        val free = DriveDownloader.RESERVED_BYTES + content.size - 1
        assertEquals(Problem.NO_SPACE, problemOf { downloader(server, free).download("127.0.0.1", listOf(file)) })
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun namesCannotLeaveTheDownloadFolder() = serveContent().use { server ->
        for (name in listOf("../evil", "..", ".", "a/b", "a\\b", "", ".nomedia", "a\u0000b", "/etc/passwd")) {
            assertEquals(name, Problem.UNEXPECTED_REPLY, problemOf { downloader(server).download("127.0.0.1", listOf(file.copy(name = name))) })
            assertEquals(name, Problem.UNEXPECTED_REPLY, problemOf { downloader(server).download("127.0.0.1", listOf(file.copy(segment = name))) })
            assertThrows(DriveFilesException::class.java) { downloader(server).deleteSegment(name) }
        }
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun cancellingStopsPromptlyAndKeepsThePart() {
        val stuck = CompletableDeferred<Unit>()
        FakeHttpServer { _, out ->
            out.reply("200 OK", content.copyOf(300_000), length = content.size)
            out.flush()
            runBlocking { stuck.await() }
        }.use { server ->
            runBlocking {
                val started = CompletableDeferred<Unit>()
                val job = async(Dispatchers.Default) {
                    downloader(server).download("127.0.0.1", listOf(file)) { started.complete(Unit) }
                }
                started.await()
                val before = System.nanoTime()
                job.cancelAndJoin()
                assertTrue(System.nanoTime() - before < 4_000_000_000)
                assertTrue(job.isCancelled)
                assertTrue(File(temp.root, segment).list()!!.single().endsWith(DriveDownloader.PARTIAL))
            }
            stuck.complete(Unit)
        }
    }
}
