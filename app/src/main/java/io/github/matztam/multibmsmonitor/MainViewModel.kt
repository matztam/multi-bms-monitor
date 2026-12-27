package io.github.matztam.multibmsmonitor

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import org.json.JSONArray
import org.json.JSONObject

class Battery(val address: String, val serial: String, name: String, val connection: BmsConnection) {
    var name by mutableStateOf(name)
}

data class Found(val address: String, val serial: String, val rssi: Int)

@SuppressLint("MissingPermission")
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("batteries", Context.MODE_PRIVATE)
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java).adapter

    val batteries = mutableStateListOf<Battery>()
    val found = mutableStateListOf<Found>()
    var bluetoothOn by mutableStateOf(adapter?.isEnabled == true)
        private set

    /** Up to Android 11 scans find nothing while location is switched off. */
    var locationMissing by mutableStateOf(false)
        private set

    private var visible = false
    private var scanWanted = false
    private var scanning = false

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val on = adapter?.isEnabled == true
            if (on == bluetoothOn) return
            bluetoothOn = on
            if (!visible) return
            batteries.forEach { it.connection.stop() }
            if (on) onVisible(true) else scanning = false
        }
    }

    init {
        val saved = JSONArray(prefs.getString("list", "[]"))
        for (i in 0 until saved.length()) saved.getJSONObject(i).let {
            batteries += create(it.getString("address"), it.getString("serial"), it.getString("name"))
        }
        app.registerReceiver(bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    private fun create(address: String, serial: String, name: String) =
        Battery(address, serial, name, BmsConnection(getApplication(), address))

    /** Connects and scans only while the app is visible. Otherwise the BMS stays free. */
    fun onVisible(isVisible: Boolean) {
        visible = isVisible
        locationMissing = Build.VERSION.SDK_INT < 31 &&
            !getApplication<Application>().getSystemService(LocationManager::class.java).isLocationEnabled
        bluetoothOn = adapter?.isEnabled == true
        if (isVisible) batteries.forEach { it.connection.start() }
        else batteries.forEach { it.connection.stop() }
        updateScan()
    }

    fun setScan(on: Boolean) {
        scanWanted = on
        if (on) found.clear()
        updateScan()
    }

    private fun updateScan() {
        val want = scanWanted && visible && bluetoothOn
        if (want == scanning) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        scanning = want
        if (want) scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(JK_SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            scanCallback,
        ) else scanner.stopScan(scanCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) {
            val a = r.device.address
            val item = Found(a, r.scanRecord?.deviceName ?: a, r.rssi)
            val i = found.indexOfFirst { it.address == a }
            if (i < 0) found += item else found[i] = item
        }
    }

    fun add(f: Found) {
        if (batteries.any { it.address == f.address }) return
        val name = generateSequence(1) { it + 1 }.map { getApplication<Application>().getString(R.string.default_name, it) }.first { n -> batteries.none { it.name == n } }
        val b = create(f.address, f.serial, name)
        batteries += b
        save()
        if (visible) b.connection.start()
    }

    fun remove(b: Battery) {
        b.connection.stop()
        batteries -= b
        found.removeAll { it.address == b.address }
        save()
    }

    fun rename(b: Battery, name: String) {
        b.name = name.trim().ifEmpty { return }
        save()
    }

    private fun save() {
        val list = JSONArray()
        batteries.forEach {
            list.put(JSONObject().put("address", it.address).put("serial", it.serial).put("name", it.name))
        }
        prefs.edit().putString("list", list.toString()).apply()
    }

    override fun onCleared() {
        onVisible(false)
        getApplication<Application>().unregisterReceiver(bluetoothReceiver)
    }

    private companion object {
        const val JK_SERVICE = "0000ffe0-0000-1000-8000-00805f9b34fb"
    }
}
