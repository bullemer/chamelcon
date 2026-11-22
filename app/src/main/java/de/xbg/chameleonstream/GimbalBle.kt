package de.xbg.chameleonstream

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.ArrayDeque
import java.util.UUID

/**
 * Minimal BLE client for the XbotGo Chameleon. All permission checks happen in MainActivity
 * before any method here is called.
 */
@SuppressLint("MissingPermission")
class GimbalBle(private val ctx: Context, private val listener: Listener) {

    interface Listener {
        fun onState(state: State, detail: String = "")
        fun onPacket(p: Protocol.Packet)
    }

    enum class State { IDLE, SCANNING, CONNECTING, READY, DISCONNECTED }

    companion object {
        val SERVICE: UUID = UUID.fromString("0000ae30-0000-1000-8000-00805f9b34fb")
        val WRITE: UUID = UUID.fromString("0000ae01-0000-1000-8000-00805f9b34fb")
        val NOTIFY: UUID = UUID.fromString("0000ae02-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val NAME_PREFIX = "XbotGo"
        const val SCAN_TIMEOUT_MS = 15_000L
    }

    private val main = Handler(Looper.getMainLooper())
    private val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val queue = ArrayDeque<ByteArray>()
    private var writing = false
    private val parser = Protocol.Parser()
    private var scanning = false
    var deviceName: String = ""
        private set

    val isReady get() = writeChar != null

    fun connect() {
        if (adapter == null || !adapter.isEnabled) {
            listener.onState(State.DISCONNECTED, "Bluetooth is off")
            return
        }
        disconnect()
        listener.onState(State.SCANNING, "searching $NAME_PREFIX…")
        scanning = true
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        adapter.bluetoothLeScanner?.startScan(null, settings, scanCb)
        main.postDelayed({
            if (scanning) {
                stopScan()
                listener.onState(State.DISCONNECTED, "gimbal not found (is the XbotGo app closed?)")
            }
        }, SCAN_TIMEOUT_MS)
    }

    private fun stopScan() {
        if (scanning) {
            scanning = false
            adapter?.bluetoothLeScanner?.stopScan(scanCb)
        }
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val name = result.scanRecord?.deviceName ?: result.device.name ?: return
            if (!name.startsWith(NAME_PREFIX) || !scanning) return
            stopScan()
            deviceName = name
            main.post { connectTo(result.device) }
        }

        override fun onScanFailed(errorCode: Int) {
            scanning = false
            listener.onState(State.DISCONNECTED, "scan failed ($errorCode)")
        }
    }

    private fun connectTo(device: BluetoothDevice) {
        listener.onState(State.CONNECTING, deviceName)
        gatt = device.connectGatt(ctx, false, gattCb, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        stopScan()
        main.removeCallbacksAndMessages(null)
        queue.clear()
        writing = false
        writeChar = null
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
    }

    fun send(frame: ByteArray) {
        main.post {
            if (writeChar == null) return@post
            queue.add(frame)
            pump()
        }
    }

    private fun pump() {
        if (writing) return
        val g = gatt ?: return
        val c = writeChar ?: return
        val next = queue.poll() ?: return
        writing = true
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, next, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            @Suppress("DEPRECATION")
            c.value = next
            @Suppress("DEPRECATION")
            g.writeCharacteristic(c)
        }
        if (!ok) {
            writing = false
            main.postDelayed({ pump() }, 30)
        }
    }

    private val gattCb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    g.requestMtu(247)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    writeChar = null
                    g.close()
                    if (gatt == g) gatt = null
                    listener.onState(State.DISCONNECTED, "disconnected (status $status)")
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post { g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                val svc = g.getService(SERVICE)
                val w = svc?.getCharacteristic(WRITE)
                val n = svc?.getCharacteristic(NOTIFY)
                if (w == null || n == null) {
                    listener.onState(State.DISCONNECTED, "AE30 service not found — not a Chameleon?")
                    disconnect()
                    return@post
                }
                pendingWrite = w
                g.setCharacteristicNotification(n, true)
                val d = n.getDescriptor(CCCD)
                if (d != null) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(d)
                    }
                } else {
                    becomeReady(w)
                }
            }
        }

        private var pendingWrite: BluetoothGattCharacteristic? = null

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post { pendingWrite?.let { becomeReady(it) } }
        }

        private fun becomeReady(w: BluetoothGattCharacteristic) {
            writeChar = w
            listener.onState(State.READY, deviceName)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post { writing = false; pump() }
        }

        @Deprecated("pre-33 callback")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            handle(c.value ?: return)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            handle(value)
        }

        private fun handle(value: ByteArray) {
            val copy = value.copyOf()
            main.post { parser.feed(copy).forEach { listener.onPacket(it) } }
        }
    }
}
