package ai.comma.auto.ui

import ai.comma.auto.device.DeviceTools
import ai.comma.auto.device.DownloadProgress
import ai.comma.auto.device.DriveFilesException
import ai.comma.auto.device.RemoteDrive
import ai.comma.auto.device.RemoteFile
import ai.comma.auto.device.RouteGrouper
import ai.comma.auto.service.CommaConnectionOrchestrator
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A drive with files on this phone. */
data class SavedDrive(val drive: RemoteDrive, val files: List<File>) {
    val bytes: Long get() = files.sumOf { it.length() }
}

data class CommaDrivesState(
    val host: String? = null,
    val busy: Boolean = false,
    /** Null until they were read from the comma. */
    val drives: List<RemoteDrive>? = null,
    val saved: List<SavedDrive> = emptyList(),
    val problem: DriveFilesException.Problem? = null,
    /** What a drive holds, waiting for the user to choose. */
    val choice: List<RemoteFile>? = null,
    val progress: DownloadProgress? = null,
    val downloaded: Boolean = false,
)

/** Reads and copies only; nothing here can change the comma. Closing the screen stops a download, which can resume later. */
class CommaDrivesViewModel(private val orchestrator: CommaConnectionOrchestrator, private val tools: DeviceTools) : ViewModel() {
    private var job: Job? = null

    private val mutableState = MutableStateFlow(CommaDrivesState(host = orchestrator.knownHost()))
    val state: StateFlow<CommaDrivesState> = mutableState

    fun onShown() {
        mutableState.update { it.copy(host = orchestrator.knownHost()) }
        viewModelScope.launch { loadSaved() }
    }

    fun loadDrives() = work { host ->
        val drives = tools.drives.listDrives(host)
        mutableState.update { it.copy(drives = drives) }
    }

    /** Asks for the files of one drive only when it is chosen: each minute is a request of its own. */
    fun loadFiles(drive: RemoteDrive) = work { host ->
        val files = drive.segments.flatMap { tools.drives.listFiles(host, it.folder) }
        mutableState.update { it.copy(choice = files) }
    }

    fun download(files: List<RemoteFile>) = work { host ->
        try {
            tools.downloader.download(host, files) { progress -> mutableState.update { it.copy(progress = progress) } }
            mutableState.update { it.copy(downloaded = true) }
        } finally {
            mutableState.update { it.copy(progress = null) }
            withContext(NonCancellable) { loadSaved() }
        }
    }

    fun choiceHandled() = mutableState.update { it.copy(choice = null) }

    fun cancel() {
        job?.cancel()
    }

    fun delete(saved: SavedDrive) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { saved.drive.segments.forEach { tools.downloader.deleteSegment(it.folder) } }
            loadSaved()
        }
    }

    private fun work(action: suspend (host: String) -> Unit) {
        val host = state.value.host ?: return
        if (state.value.busy) return
        mutableState.update { it.copy(busy = true, problem = null, downloaded = false) }
        job = viewModelScope.launch {
            try {
                action(host)
            } catch (e: DriveFilesException) {
                mutableState.update { it.copy(problem = e.problem) }
            } finally {
                mutableState.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun loadSaved() {
        val saved = withContext(Dispatchers.IO) {
            val byFolder = tools.downloader.savedFiles().groupBy { it.parentFile?.name.orEmpty() }
            val folders = byFolder.map { (name, files) -> RouteGrouper.Folder(name, files.maxOf { it.lastModified() } / 1000) }
            RouteGrouper.group(folders).map { drive ->
                SavedDrive(drive, drive.segments.flatMap { byFolder[it.folder].orEmpty() })
            }
        }
        mutableState.update { it.copy(saved = saved) }
    }
}
