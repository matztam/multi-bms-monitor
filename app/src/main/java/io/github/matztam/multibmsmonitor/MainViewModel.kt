package io.github.matztam.multibmsmonitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel

data class Found(val address: String, val serial: String, val type: BmsType, val rssi: Int)

@SuppressLint("MissingPermission")
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("batteries", Context.MODE_PRIVATE)
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java).adapter
    private val handler = Handler(Looper.getMainLooper())

    val profiles = mutableStateListOf<Profile>()
    var current by mutableStateOf(Profile(""))
        private set

    /** Batteries found nearby that are not stored in any profile yet. */
    val found = mutableStateListOf<Found>()
    var bluetoothOn by mutableStateOf(adapter?.isEnabled == true)
        private set

    /** Up to Android 11 scans need the location permission and location switched on. */
    var locationMissing by mutableStateOf(false)
        private set
    val canDetect get() = !locationMissing && scanAllowed()

    private var visible = false
    private var addingBatteries = false
    private var scanning = false

    // Choosing the profile: known batteries that were seen, and since when none of the current ones is live.
    private val seen = mutableMapOf<String, Long>()
    private var lostSince = 0L
    private var searchingSince = 0L
    private var chosenByHand = false

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val on = adapter?.isEnabled == true
            if (on == bluetoothOn) return
            bluetoothOn = on
            if (!visible) return
            current.batteries.forEach { it.connection.stop() }
            if (on) onVisible(true) else scanning = false
        }
    }

    init {
        Storage.read(prefs.getString("profiles", null), prefs.getString("list", null), defaultProfileName(1))
            .forEach { saved ->
                val p = Profile(saved.name)
                saved.batteries.forEach { p.batteries += create(it) }
                profiles += p
            }
        if (profiles.isEmpty()) profiles += Profile(defaultProfileName(1))
        val last = profiles.getOrNull(prefs.getInt("current", 0)) ?: profiles[0]
        // An empty profile shows nothing, so prefer one with batteries.
        current = last.takeIf { it.batteries.isNotEmpty() } ?: profiles.firstOrNull { it.batteries.isNotEmpty() } ?: last
        app.registerReceiver(bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
    }

    private fun create(s: SavedBattery) =
        Battery(s.address, s.serial, s.type, s.name, BmsConnection(getApplication(), s.address, s.serial, s.type))

    private fun defaultProfileName(n: Int) = getApplication<Application>().getString(R.string.default_profile, n)

    /** Connects and scans only while the app is visible. Otherwise the BMS stays free. */
    fun onVisible(isVisible: Boolean) {
        visible = isVisible
        locationMissing = Build.VERSION.SDK_INT < 31 &&
            !getApplication<Application>().getSystemService(LocationManager::class.java).isLocationEnabled
        bluetoothOn = adapter?.isEnabled == true
        handler.removeCallbacksAndMessages(null)
        if (isVisible) {
            seen.clear()
            lostSince = 0
            current.batteries.forEach { it.connection.start() }
            tick()
        } else {
            chosenByHand = false
            current.batteries.forEach { it.connection.stop() }
            updateScan(false)
        }
    }

    fun setAdding(on: Boolean) {
        addingBatteries = on
        if (on) found.clear()
        if (visible) tick()
    }

    /** Once a second: scan while it is of use, and change to the profile whose batteries are here. */
    private fun tick() {
        handler.removeCallbacksAndMessages(null)
        val now = SystemClock.elapsedRealtime()
        val live = current.batteries.any { it.connection.state.value.link == Link.Live }
        if (live) lostSince = now
        val mayChange = !chosenByHand && !addingBatteries && profiles.count { it.batteries.isNotEmpty() } > 1
        updateScan(addingBatteries || mayChange && now - lostSince > LOST_MS)

        if (mayChange && scanning && now - searchingSince > DECIDE_MS) {
            val inReach = profiles.map { p -> p.batteries.count { now - (seen[it.address] ?: -SEEN_MS) < SEEN_MS } }
            val i = profiles.indexOf(current)
            val best = chooseProfile(i, inReach)
            if (best != i) show(profiles[best])
        }
        handler.postDelayed(::tick, 1000)
    }

    fun select(p: Profile) {
        chosenByHand = true
        show(p)
    }

    private fun show(p: Profile) {
        if (p === current) return
        current.batteries.forEach { it.connection.stop() }
        current = p
        lostSince = 0
        searchingSince = SystemClock.elapsedRealtime()
        prefs.edit().putInt("current", profiles.indexOf(p)).apply()
        if (visible) p.batteries.forEach { it.connection.start() }
    }

    private fun scanAllowed() = getApplication<Application>().checkSelfPermission(
        if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_SCAN else Manifest.permission.ACCESS_FINE_LOCATION,
    ) == PackageManager.PERMISSION_GRANTED

    private fun updateScan(wanted: Boolean) {
        val want = wanted && visible && bluetoothOn && scanAllowed()
        if (want == scanning) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        scanning = want
        searchingSince = SystemClock.elapsedRealtime()
        // No filter: Daly modules can only be told by their name.
        if (want) scanner.startScan(
            null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback,
        ) else scanner.stopScan(scanCallback)
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, r: ScanResult) {
            val a = r.device.address
            if (profiles.any { p -> p.batteries.any { it.address == a } }) {
                seen[a] = SystemClock.elapsedRealtime()
                return
            }
            if (!addingBatteries) return
            val name = r.scanRecord?.deviceName
            val services = r.scanRecord?.serviceUuids.orEmpty().map { it.uuid.short() }.toSet()
            val makers = r.scanRecord?.manufacturerSpecificData?.let { m -> (0 until m.size()).map(m::keyAt).toSet() }
            val type = Detection.detect(Advert(name, services, makers.orEmpty())) ?: return
            val item = Found(a, name ?: a, type, r.rssi)
            val i = found.indexOfFirst { it.address == a }
            if (i < 0) found += item else found[i] = item
        }
    }

    fun add(f: Found) {
        if (profiles.any { p -> p.batteries.any { it.address == f.address } }) return
        val names = current.batteries.map { it.name }
        val name = generateSequence(1) { it + 1 }
            .map { getApplication<Application>().getString(R.string.default_name, it) }.first { it !in names }
        val b = create(SavedBattery(f.address, f.serial, f.type, name))
        current.batteries += b
        found.removeAll { it.address == f.address }
        save()
        if (visible) b.connection.start()
    }

    fun remove(b: Battery) {
        b.connection.stop()
        current.batteries -= b
        save()
    }

    /** For batteries whose make was recognized wrongly. */
    fun changeType(b: Battery, type: BmsType) {
        val i = current.batteries.indexOf(b)
        if (i < 0 || type == b.type) return
        b.connection.stop()
        val changed = create(SavedBattery(b.address, b.serial, type, b.name))
        current.batteries[i] = changed
        save()
        if (visible) changed.connection.start()
    }

    fun rename(b: Battery, name: String) {
        b.name = name.trim().ifEmpty { return }
        save()
    }

    fun addProfile(name: String) {
        val p = Profile(name.trim().ifEmpty { newProfileName() })
        profiles += p
        save()
        select(p)
    }

    fun newProfileName(): String = generateSequence(1) { it + 1 }.map(::defaultProfileName)
        .first { n -> profiles.none { it.name == n } }

    fun renameProfile(p: Profile, name: String) {
        p.name = name.trim().ifEmpty { return }
        save()
    }

    /** The last profile stays, there is always a current one. */
    fun removeProfile(p: Profile) {
        if (profiles.size == 1) return
        if (p === current) show(profiles.first { it !== p })
        profiles -= p
        save()
    }

    private fun save() {
        val data = profiles.map { p ->
            SavedProfile(p.name, p.batteries.map { SavedBattery(it.address, it.serial, it.type, it.name) })
        }
        prefs.edit().putString("profiles", Storage.write(data)).putInt("current", profiles.indexOf(current)).apply()
    }

    override fun onCleared() {
        onVisible(false)
        getApplication<Application>().unregisterReceiver(bluetoothReceiver)
    }

    private companion object {
        /** How long the current profile may be without data before other ones are looked for. */
        const val LOST_MS = 3000L
        /** How long to look before changing, as a BMS that was just freed needs about four seconds to show up. */
        const val DECIDE_MS = 5000L
        const val SEEN_MS = 10_000L
    }
}
