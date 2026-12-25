package ai.comma.auto.bluetooth

import ai.comma.auto.service.ConnectProblem
import ai.comma.auto.webrtc.RequestSigner
import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelUuid
import android.os.SystemClock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives stats from the comma over Bluetooth LE. It never pairs, never turns Bluetooth on or off and writes
 * nothing but the handshake. All work is done in the coroutine that calls [run]; Android's callbacks only pass
 * events on, so neither the main thread nor Android's Bluetooth threads ever wait for it.
 */
@SuppressLint("MissingPermission") // run() checks, and handles it being taken back
internal class BluetoothStatsClient(
    private val context: Context,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    /** A new session waits until the previous one has let go of the radio. */
    private val oneAtATime = Mutex()
    private var lastScanAt: Long? = null

    /** Commas that do not know [skippedForKey], such as another car's, and until when to pass over them. */
    private val skipped = HashMap<String, Long>()
    private var skippedForKey = ""

    /**
     * Looks for the comma once and stays connected for as long as it goes well. Returns why no stats arrived, or null
     * when they did and the connection has ended since. Cancel it to disconnect.
     */
    suspend fun run(accessKey: String, onFound: () -> Unit, onMessage: (String) -> Unit): ConnectProblem? = oneAtATime.withLock {
        val key = RequestSigner.normalizeKey(accessKey)
        if (key.isEmpty()) return ConnectProblem.ACCESS_KEY
        if (key != skippedForKey) skipped.clear()
        skippedForKey = key
        if (!isAllowed(context)) return ConnectProblem.BLUETOOTH_PERMISSION
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter?.isEnabled != true) return ConnectProblem.BLUETOOTH_OFF
        try {
            val device = scan(adapter) ?: return if (skipped.isEmpty()) ConnectProblem.NOT_FOUND else ConnectProblem.ACCESS_KEY
            onFound()
            talk(device, key, onMessage)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            ConnectProblem.BLUETOOTH_PERMISSION
        } catch (_: IllegalStateException) {
            ConnectProblem.BLUETOOTH_OFF // turned off in the middle
        }
    }

    private suspend fun scan(adapter: BluetoothAdapter): BluetoothDevice? {
        // Android ignores an app that starts scans too often
        lastScanAt?.let { delay(it + SCAN_GAP_MS - clock()) }
        val now = clock()
        lastScanAt = now
        skipped.values.removeAll { it <= now }
        val pass = skipped.keys.toSet()
        val scanner = adapter.bluetoothLeScanner ?: return null
        val found = CompletableDeferred<BluetoothDevice?>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (result.device.address !in pass) found.complete(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                found.complete(null)
            }
        }
        // Without a filter Android stops the scan when the screen goes dark
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_BALANCED).build()
        try {
            scanner.startScan(listOf(filter), settings, callback)
            return withTimeoutOrNull(SCAN_MS) { found.await() }
        } finally {
            runCatching { scanner.stopScan(callback) } // throws when Bluetooth was turned off, which ends the scan too
        }
    }

    private suspend fun talk(device: BluetoothDevice, key: String, onMessage: (String) -> Unit): ConnectProblem? {
        val session = BluetoothSession(key)
        val link = GattLink()
        var working = false
        var keyTimedOut = false
        val gatt = device.connectGatt(context, false, link, BluetoothDevice.TRANSPORT_LE) ?: return ConnectProblem.NOT_FOUND
        try {
            var helloAt = 0L
            suspend fun nextMessage(): String {
                while (true) {
                    val message = session.read(link.frame()) ?: continue
                    if (!BluetoothSession.isLate(clock() - helloAt, message.sentAt)) return message.text
                }
            }
            withTimeoutOrNull(SETUP_MS) {
                val rx = link.prepare(gatt)
                helloAt = clock()
                link.write(gatt, rx, session.hello)
                val proof = withTimeoutOrNull(KEY_MS) {
                    var proof: ByteArray? = null
                    while (proof == null) proof = session.proofFor(link.frame())
                    proof
                }
                if (proof == null) {
                    keyTimedOut = true
                    throw BluetoothLinkLost()
                }
                link.write(gatt, rx, proof)
                val first = nextMessage()
                working = true
                onMessage(first)
            }
            while (working) onMessage(nextMessage())
        } catch (_: BluetoothLinkLost) {
            // told apart below
        } finally {
            runCatching {
                gatt.disconnect()
                gatt.close()
            }
        }
        if (working) return null
        // Every phone hears every answer, so another phone's answer alone does not mean that this key is wrong
        if (!keyTimedOut || !session.wrongKey) return ConnectProblem.NOT_FOUND
        skipped[device.address] = clock() + SKIP_MS
        return ConnectProblem.ACCESS_KEY
    }

    private enum class Operation { CONNECT, MTU, SERVICES, SUBSCRIBE, WRITE }

    private sealed interface Event {
        class Done(val operation: Operation, val ok: Boolean) : Event
        class Frame(val bytes: ByteArray) : Event
        data object Lost : Event
    }

    /** Turns Android's callbacks into steps that wait for each other, because GATT allows one operation at a time. */
    private class GattLink : BluetoothGattCallback() {
        private val events = Channel<Event>(Channel.UNLIMITED)

        /** Frames that came while waiting for an operation. */
        private val early = ArrayDeque<ByteArray>()

        /** Returns where to write. */
        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION") // the replacements need Android 13
        suspend fun prepare(gatt: BluetoothGatt): BluetoothGattCharacteristic {
            finish(Operation.CONNECT, true)
            finish(Operation.MTU, gatt.requestMtu(MTU))
            finish(Operation.SERVICES, gatt.discoverServices())
            val service = gatt.getService(SERVICE)
            val rx = service?.getCharacteristic(RX) ?: throw BluetoothLinkLost()
            val tx = service.getCharacteristic(TX) ?: throw BluetoothLinkLost()
            val switch = tx.getDescriptor(CLIENT_CONFIG) ?: throw BluetoothLinkLost()
            if (!gatt.setCharacteristicNotification(tx, true)) throw BluetoothLinkLost()
            switch.value = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            finish(Operation.SUBSCRIBE, gatt.writeDescriptor(switch))
            return rx
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        suspend fun write(gatt: BluetoothGatt, rx: BluetoothGattCharacteristic, bytes: ByteArray) {
            rx.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            rx.value = bytes
            finish(Operation.WRITE, gatt.writeCharacteristic(rx))
        }

        private suspend fun finish(operation: Operation, started: Boolean) {
            if (!started) throw BluetoothLinkLost()
            while (true) {
                when (val event = events.receive()) {
                    is Event.Frame -> early += event.bytes
                    is Event.Done -> if (event.operation == operation) return if (event.ok) Unit else throw BluetoothLinkLost()
                    Event.Lost -> throw BluetoothLinkLost()
                }
            }
        }

        suspend fun frame(): ByteArray {
            early.removeFirstOrNull()?.let { return it }
            while (true) {
                when (val event = events.receive()) {
                    is Event.Frame -> return event.bytes
                    is Event.Done -> Unit
                    Event.Lost -> throw BluetoothLinkLost()
                }
            }
        }

        private fun done(operation: Operation, status: Int) {
            events.trySend(Event.Done(operation, status == BluetoothGatt.GATT_SUCCESS))
        }

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) done(Operation.CONNECT, status) else events.trySend(Event.Lost)
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = done(Operation.MTU, status)

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = done(Operation.SERVICES, status)

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
            done(Operation.SUBSCRIBE, status)

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            done(Operation.WRITE, status)

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            events.trySend(Event.Frame(value))
        }

        @Deprecated("Android 12 calls this one")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            events.trySend(Event.Frame(characteristic.value ?: return))
        }
    }

    companion object {
        /** Android asks about both with one question. */
        val PERMISSIONS = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)

        fun isAllowed(context: Context): Boolean =
            PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        fun isOn(context: Context): Boolean = context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

        val SERVICE: UUID = UUID.fromString("336c0101-ac41-47c8-9d53-014728bdb31a")
        val RX: UUID = UUID.fromString("336c0102-ac41-47c8-9d53-014728bdb31a")
        val TX: UUID = UUID.fromString("336c0103-ac41-47c8-9d53-014728bdb31a")
        val CLIENT_CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MTU = 517
        const val SCAN_MS = 20_000L
        const val SCAN_GAP_MS = 6_000L
        const val SETUP_MS = 15_000L
        const val KEY_MS = 5_000L
        const val SKIP_MS = 60_000L
    }
}
