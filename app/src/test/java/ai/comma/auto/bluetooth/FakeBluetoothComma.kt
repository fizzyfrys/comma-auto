package ai.comma.auto.bluetooth

import ai.comma.auto.webrtc.RequestSigner
import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor
import org.junit.Assert.assertArrayEquals
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothGatt

internal const val KEY = "ABCDEFGHJKMNPQRS"

internal fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/** The comma's side of the handshake and of the frames. */
internal class CommaFrames(private val key: String = KEY, private val nonce: ByteArray = ByteArray(16) { (it + 16).toByte() }) {
    private lateinit var phoneNonce: ByteArray
    private var counter = 0

    private fun digest(label: String) = RequestSigner.digest(key, label.toByteArray(), phoneNonce, nonce)
    private fun keyFor(label: String) = RequestSigner.sign(key, label.toByteArray(), phoneNonce, nonce)

    fun challenge(hello: ByteArray): ByteArray {
        phoneNonce = hello.copyOfRange(2, 18)
        return byteArrayOf(2, 1) + nonce + digest("bt1 comma")
    }

    fun proof() = byteArrayOf(3) + digest("bt1 phone")

    fun data(text: ByteArray, sentAt: Int = 0, flags: Int = 0): ByteArray {
        val count = ByteBuffer.allocate(4).putInt(counter++).array()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(keyFor("bt1 encrypt").toByteArray(), "HmacSHA256")) }
        val plain = byteArrayOf(flags.toByte()) + ByteBuffer.allocate(4).putInt(sentAt).array() + text
        val secret = ByteArray(plain.size) { plain[it] xor mac.doFinal(count + ByteBuffer.allocate(4).putInt(it / 32).array())[it % 32] }
        val header = byteArrayOf(0x10) + count
        return header + secret + RequestSigner.digest(keyFor("bt1 authenticate"), header, secret).copyOf(16)
    }

    fun data(text: String, sentAt: Int = 0) = data(text.toByteArray(), sentAt)
}

/** Android's Bluetooth with one comma behind it. Tests set [comma] first. */
@Implements(BluetoothGatt::class)
internal class FakeGatt : ShadowBluetoothGatt() {
    private val real get() = comma.gatt!!

    @Implementation
    protected fun requestMtu(mtu: Int): Boolean {
        comma.steps += "mtu $mtu"
        gattCallback.onMtuChanged(real, mtu, BluetoothGatt.GATT_SUCCESS)
        return true
    }

    @Implementation
    override fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean) = enable

    @Implementation
    protected fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean {
        @Suppress("DEPRECATION")
        assertArrayEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE, descriptor.value)
        comma.steps += "subscribe"
        gattCallback.onDescriptorWrite(real, descriptor, BluetoothGatt.GATT_SUCCESS)
        return true
    }

    @Implementation
    protected fun writeCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean {
        @Suppress("DEPRECATION")
        val bytes = characteristic.value
        comma.steps += "write ${bytes[0]}"
        if (bytes[0] == 1.toByte()) {
            // The answer may overtake Android's report that the write is done
            comma.send(comma.frames.challenge(bytes))
        } else {
            assertArrayEquals(comma.frames.proof(), bytes)
            comma.first?.let { comma.send(comma.frames.data(it)) }
        }
        gattCallback.onCharacteristicWrite(real, characteristic, BluetoothGatt.GATT_SUCCESS)
        return true
    }

    companion object {
        lateinit var comma: FakeBluetoothComma
    }
}

internal class FakeBluetoothComma(key: String = KEY, val first: String? = """{"type":"carState","data":{"vEgo":12.5}}""") {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val adapter = app.getSystemService(BluetoothManager::class.java).adapter
    val adapterShadow = shadowOf(adapter)!!
    val device: BluetoothDevice = adapter.getRemoteDevice("AA:BB:CC:DD:EE:01")
    private val makeFrames = { CommaFrames(key) }
    var frames = makeFrames()
    val steps = java.util.concurrent.CopyOnWriteArrayList<String>()
    val gatts: List<BluetoothGatt> get() = shadowOf(device).bluetoothGatts
    val gatt: BluetoothGatt? get() = gatts.lastOrNull()
    val shadow: ShadowBluetoothGatt get() = Shadow.extract(gatt)
    val scans get() = shadowOf(adapter.bluetoothLeScanner).activeScans

    init {
        FakeGatt.comma = this
        adapterShadow.setEnabled(true)
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    }

    /** The running scan sees the comma. */
    fun appear() {
        val callback: ScanCallback = shadowOf(adapter.bluetoothLeScanner).scanCallbacks.single()
        callback.onScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, ScanResult(device, 0, 0, 0, 0, 0, -50, 0, null, 0L))
    }

    fun connect() {
        frames = makeFrames()
        val service = BluetoothGattService(BluetoothStatsClient.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(BluetoothStatsClient.RX, BluetoothGattCharacteristic.PROPERTY_WRITE, 0))
        val tx = BluetoothGattCharacteristic(BluetoothStatsClient.TX, BluetoothGattCharacteristic.PROPERTY_INDICATE, 0)
        tx.addDescriptor(BluetoothGattDescriptor(BluetoothStatsClient.CLIENT_CONFIG, 0))
        service.addCharacteristic(tx)
        shadow.addDiscoverableService(service)
        change(BluetoothProfile.STATE_CONNECTED)
    }

    fun change(state: Int) = shadow.gattCallback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, state)

    fun send(frame: ByteArray) {
        val tx = BluetoothGattCharacteristic(BluetoothStatsClient.TX, 0, 0)
        shadow.gattCallback.onCharacteristicChanged(gatt!!, tx, frame)
    }
}
