package io.github.matztam.multibmsmonitor

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Link { Off, Connecting, Live, Unreachable, Unsupported }

data class BmsState(val link: Link = Link.Off, val info: Info? = null, val live: Live? = null)

/**
 * Connection to one BMS. It is kept up, and re-established if lost, between [start] and [stop];
 * [stop] frees the BMS right away. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission")
class BmsConnection(private val context: Context, private val address: String) {
    private val _state = MutableStateFlow(BmsState())
    val state: StateFlow<BmsState> = _state.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var session: Session? = null
    private var failures = 0

    fun start() {
        if (active) return
        active = true
        failures = 0
        connect()
    }

    fun stop() {
        active = false
        handler.removeCallbacksAndMessages(null)
        session?.release()
        session = null
        update { it.copy(link = Link.Off) }
    }

    private fun update(change: (BmsState) -> BmsState) { _state.value = change(_state.value) }

    private fun connect() {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter
        if (!active || adapter == null || !adapter.isEnabled) return
        update { it.copy(link = if (failures >= 1) Link.Unreachable else Link.Connecting) }
        session = Session().also { it.open(adapter.getRemoteDevice(address)) }
    }

    private fun retry(from: Session, reason: String) {
        if (session !== from) return
        Log.i(TAG, "$address: $reason")
        from.release()
        session = null
        failures++
        if (active) {
            update { it.copy(link = if (failures >= 1) Link.Unreachable else Link.Connecting) }
            handler.postDelayed(::connect, (failures * 1000L).coerceAtMost(4000))
        }
    }

    /** A single connection attempt with its own callback, so late callbacks cannot interfere. */
    private inner class Session : BluetoothGattCallback() {
        private var gatt: BluetoothGatt? = null
        private var data: BluetoothGattCharacteristic? = null
        private var released = false
        private var info: Info? = null
        private var lastFrame = SystemClock.elapsedRealtime()
        private var lastPublished = 0L
        private val assembler = FrameAssembler()

        fun open(device: BluetoothDevice) {
            gatt = device.connectGatt(
                context, false, this, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler,
            )
            if (gatt == null) handler.post { retry(this, "connectGatt failed") }
            else handler.postDelayed(::watchdog, WATCHDOG_MS)
        }

        fun release() {
            if (released) return
            released = true
            val g = gatt ?: return
            // Disconnect cleanly first; close() follows on confirmation, after 500 ms at the latest.
            g.disconnect()
            closer.postDelayed({ close() }, 500)
        }

        private fun close() {
            gatt?.close()
            gatt = null
        }

        private fun watchdog() {
            if (released) return
            val silence = SystemClock.elapsedRealtime() - lastFrame
            if (silence > TIMEOUT_MS) return retry(this, "no data for $silence ms")
            if (silence > WATCHDOG_MS) request()
            handler.postDelayed(::watchdog, WATCHDOG_MS)
        }

        private fun request() {
            val c = data ?: return
            val g = gatt ?: return
            val command = if (info == null) Protocol.READ_INFO else Protocol.READ_LIVE
            val type = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, command, type)
            else @Suppress("DEPRECATION") {
                c.writeType = type
                c.value = command
                g.writeCharacteristic(c)
            }
        }

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when {
                newState == BluetoothProfile.STATE_DISCONNECTED && released -> close()
                released -> return
                newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS ->
                    if (!g.requestMtu(247)) g.discoverServices()
                newState == BluetoothProfile.STATE_DISCONNECTED -> retry(this, "disconnected, status $status")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (!released && data == null) g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (released) return
            val c = g.getService(SERVICE)?.getCharacteristic(DATA)
            val cccd = c?.getDescriptor(CCCD) ?: return retry(this, "JK service not found")
            data = c
            g.setCharacteristicNotification(c, true)
            val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, enable)
            else @Suppress("DEPRECATION") {
                cccd.value = enable
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (!released) request()
        }

        // Android 13+ passes the value as a parameter, Android 12 uses the old field.
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) =
            receive(value)

        @Deprecated("Android 12")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) receive(c.value ?: return)
        }

        private fun receive(value: ByteArray) {
            if (released) return
            assembler.add(value).forEach(::onFrame)
        }

        private fun onFrame(f: ByteArray) {
            val now = SystemClock.elapsedRealtime()
            when (f[4].toInt()) {
                Protocol.TYPE_INFO -> {
                    lastFrame = now
                    if (info != null) return
                    val i = Protocol.parseInfo(f)
                    info = i
                    update { it.copy(info = i) }
                    if (i.supported) request() else {
                        Log.i(TAG, "$address: firmware ${i.firmware} not supported")
                        release()
                        update { it.copy(link = Link.Unsupported, live = null) }
                    }
                }
                Protocol.TYPE_LIVE -> {
                    lastFrame = now
                    // Some BMS send five times a second, faster than anyone can read.
                    if (info == null || now - lastPublished < PUBLISH_MS) return
                    lastPublished = now
                    failures = 0
                    update { it.copy(link = Link.Live, live = Protocol.parseLive(f)) }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MultiBmsMonitor"
        const val WATCHDOG_MS = 3000L
        const val TIMEOUT_MS = 12000L
        const val PUBLISH_MS = 700L
        val SERVICE: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val DATA: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** Separate handler: stop() clears the connection's own, but closing must still happen. */
        val closer = Handler(Looper.getMainLooper())
    }
}
