package io.github.matztam.multibmsmonitor

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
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

enum class Link {
    Off, Connecting, Live, Unreachable,
    /** Connected, but no usable answer: password, unknown variant or not a BMS at all. */
    Silent,
    /** Recognized, but the data format is not supported. */
    Unsupported,
}

data class BmsState(val link: Link = Link.Off, val info: Info? = null, val live: Live? = null)

/**
 * Connection to one BMS. It is kept up, and re-established if lost, between [start] and [stop];
 * [stop] frees the BMS right away. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission")
class BmsConnection(
    private val context: Context, private val address: String, private val name: String, private val type: BmsType,
) {
    private val _state = MutableStateFlow(BmsState())
    val state: StateFlow<BmsState> = _state.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var session: Session? = null
    private var failures = 0
    private var problem: Link? = null

    /** Raw traffic of the makes that could not be tested, so that problems can be reported. */
    private val trace = ArrayDeque<String>()
    val log: String get() = trace.joinToString("\n")

    private fun trace(line: String) {
        if (type.tested) return
        if (trace.size >= TRACE_LINES) trace.removeFirst()
        trace += "${SystemClock.elapsedRealtime() % 1_000_000} $line"
    }

    fun start() {
        if (active) return
        active = true
        failures = 0
        problem = null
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
        update { it.copy(link = problem ?: Link.Connecting) }
        session = Session().also { it.open(adapter.getRemoteDevice(address)) }
    }

    /** [failure] is shown right away if given; a single lost connection is not worth a message. */
    private fun retry(from: Session, reason: String, failure: Link? = null) {
        if (session !== from) return
        Log.i(TAG, "$address: $reason")
        trace(reason)
        from.release()
        session = null
        failures++
        if (failure != null) problem = failure else if (failures >= 2 && problem == null) problem = Link.Unreachable
        if (active) {
            update { it.copy(link = problem ?: Link.Connecting) }
            handler.postDelayed(::connect, (failures * 1000L).coerceAtMost(4000))
        }
    }

    /** A single connection attempt with its own callback, so late callbacks cannot interfere. */
    private inner class Session : BluetoothGattCallback() {
        private val driver = type.driver(name)
        private var gatt: BluetoothGatt? = null
        private var notify: BluetoothGattCharacteristic? = null
        private var write: BluetoothGattCharacteristic? = null
        private var ready = false
        private var released = false
        private var lastData = SystemClock.elapsedRealtime()
        private var lastRequest = 0L
        private var lastPublished = 0L
        private var published = false

        /** Writes must wait for each other; a command that comes too early is sent afterwards. */
        private var writing = false
        private var waiting = false
        private var unanswered = 0

        fun open(device: BluetoothDevice) {
            gatt = device.connectGatt(
                context, false, this, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, handler,
            )
            if (gatt == null) handler.post { retry(this, "connectGatt failed") }
            else handler.postDelayed(::watchdog, driver.retryMs)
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
            val now = SystemClock.elapsedRealtime()
            if (now - lastData > TIMEOUT_MS)
                return retry(this, "no data for ${now - lastData} ms", if (ready && !published) Link.Silent else Link.Unreachable)
            if (ready && now - maxOf(lastData, lastRequest) >= driver.retryMs) {
                unanswered++
                writing = false
                driver.onSilence()
                request()
            }
            handler.postDelayed(::watchdog, driver.retryMs / 3)
        }

        private fun request() {
            if (released || !ready) return
            if (writing) { waiting = true; return }
            lastRequest = SystemClock.elapsedRealtime()
            val c = write ?: return
            val g = gatt ?: return
            val command = driver.request() ?: return
            // If the module offers both ways of writing, alternate until it answers.
            val both = c.properties and WRITE_BOTH == WRITE_BOTH
            val acknowledged =
                if (both) driver.acknowledged != (!type.tested && unanswered % 2 == 1)
                else c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0
            val type = if (acknowledged) BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            writing = true
            trace("> ${command.hex()}")
            val sent = send(g, c, command, type)
            if (!sent) writing = false
            driver.repeatMs?.let { schedule(it) }
        }

        private fun send(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, type: Int): Boolean =
            if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
            else @Suppress("DEPRECATION") {
                c.writeType = type
                c.value = value
                g.writeCharacteristic(c)
            }

        private val next = Runnable { request() }

        private fun schedule(delayMs: Long) {
            handler.removeCallbacks(next)
            handler.postDelayed(next, delayMs)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            if (!ready) return subscribe(g) // that was the greeting
            writing = false
            if (waiting) {
                waiting = false
                request()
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
            if (!released && notify == null) g.discoverServices()
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (released) return
            trace("services " + g.services.joinToString { s ->
                "${s.uuid.short()}(${s.characteristics.joinToString(" ") { "${it.uuid.short()}:${it.properties}" }})"
            })
            // A service can exist more than once, so look for one with a fitting characteristic.
            fun find(service: String, id: String, properties: Int) = g.services.filter { it.uuid == uuid(service) }
                .flatMap { it.characteristics }.firstOrNull { it.uuid == uuid(id) && it.properties and properties != 0 }
            for (c in driver.channels) {
                val n = find(c.service, c.notify, BluetoothGattCharacteristic.PROPERTY_NOTIFY) ?: continue
                val w = c.write?.let { find(c.writeService, it, WRITE_BOTH) ?: continue }
                notify = n
                write = w
                break
            }
            if (notify == null) return retry(this, "service not found among " + g.services.joinToString { it.uuid.short() }, Link.Silent)
            val greeting = driver.unlock
            val lock = greeting?.let { (id, _) -> g.services.flatMap { it.characteristics }.firstOrNull { it.uuid == uuid(id) } }
            if (lock == null || !send(g, lock, greeting.second, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)) subscribe(g)
        }

        private fun subscribe(g: BluetoothGatt) {
            val n = notify ?: return
            val cccd = n.getDescriptor(CCCD) ?: return retry(this, "no notifications", Link.Silent)
            g.setCharacteristicNotification(n, true)
            val enable = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(cccd, enable)
            else @Suppress("DEPRECATION") {
                cccd.value = enable
                g.writeDescriptor(cccd)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (released) return
            ready = true
            lastData = SystemClock.elapsedRealtime() // connecting may have taken a while
            request()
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
            trace("< ${value.hex()}")
            driver.receive(value).forEach(::onEvent)
        }

        private fun onEvent(e: Event) {
            if (released) return
            val now = SystemClock.elapsedRealtime()
            lastData = now
            unanswered = 0
            when (e) {
                is Event.Next -> if (e.delayMs == 0L) request() else schedule(e.delayMs)
                is Event.Device -> {
                    update { it.copy(info = e.info) }
                    if (!e.info.supported) {
                        Log.i(TAG, "$address: firmware ${e.info.firmware} not supported")
                        release()
                        update { it.copy(link = Link.Unsupported, live = null) }
                    }
                }
                is Event.Reading -> {
                    published = true
                    failures = 0
                    problem = null
                    // Some BMS send five times a second, faster than anyone can read.
                    if (now - lastPublished < PUBLISH_MS) return
                    lastPublished = now
                    update { it.copy(link = Link.Live, live = e.live) }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MultiBmsMonitor"
        const val TIMEOUT_MS = 12000L
        const val PUBLISH_MS = 700L
        const val TRACE_LINES = 80
        const val WRITE_BOTH =
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE
        val CCCD = uuid("2902")

        /** Separate handler: stop() clears the connection's own, but closing must still happen. */
        val closer = Handler(Looper.getMainLooper())
    }
}

private const val BASE = "-0000-1000-8000-00805f9b34fb"

/** From 4 hex digits or a full ID. */
fun uuid(id: String): UUID = UUID.fromString(if (id.length == 4) "0000$id$BASE" else id)

/** 4 hex digits for standard IDs, otherwise the full ID. */
fun UUID.short() = toString().let { if (it.startsWith("0000") && it.endsWith(BASE)) it.substring(4, 8) else it }
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
