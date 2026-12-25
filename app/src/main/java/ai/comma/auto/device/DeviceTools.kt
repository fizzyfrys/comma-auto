package ai.comma.auto.device

import android.content.Context
import java.io.File
import javax.net.SocketFactory

/**
 * What the app uses to look after the comma. There is one of each for the whole app, because
 * [DeviceControl] and [DriveDownloader] each run one job at a time.
 */
class DeviceTools(
    val probe: DeviceProbe,
    val keys: SshKeyStore,
    val control: DeviceControl,
    val drives: CopypartyClient,
    val downloader: DriveDownloader,
) {
    companion object {
        fun create(context: Context, sockets: SocketFactory, accessKey: () -> String): DeviceTools {
            val keys = SshKeyStore(context)
            val drives = CopypartyClient(sockets = sockets)
            return DeviceTools(
                probe = DeviceProbe(accessKey, sockets = sockets),
                keys = keys,
                control = DeviceControl.create(context, keys, sockets),
                drives = drives,
                downloader = DriveDownloader(File(context.filesDir, DriveDownloader.FOLDER), drives),
            )
        }
    }
}
