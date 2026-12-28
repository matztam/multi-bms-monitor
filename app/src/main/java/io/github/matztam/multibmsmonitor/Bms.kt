package io.github.matztam.multibmsmonitor

/**
 * Supported BMS makes. Only JK was tested with real hardware, the others follow their protocol and
 * recorded data. [examples] helps people who only know the brand printed on their battery.
 */
enum class BmsType(val label: String, val examples: String = "", val originalApp: String? = null) {
    JK("JK", originalApp = "com.jktech.bms"),
    JBD("JBD", "Xiaoxiang, Liontron, Bulltron, Ultimatron"),
    DALY("Daly", originalApp = "com.inuker.bluetooth.daliy"),
    REDODO("Redodo", "LiTime, Power Queen"),
    TOPBAND("Topband", "Ective, Wattstunde"),
    LIPOWER("LiPower", "Ective"),
    POWERXTREME("PowerXtreme"),
    EJ("E&J", "Supervolt, CHINS, Volthium"),
    ANT("ANT"),
    SEPLOS("Seplos V3"),
    SEPLOS_V2("Seplos V2"),
    ECO_WORTHY("ECO-WORTHY", "DCHOUSE"),
    TDT("TDT", "Wattcycle"),
    RENOGY("Renogy");

    val tested get() = this == JK

    /** [name] is the advertised name; some makes use it to tell their protocol variants apart. */
    fun driver(name: String): Driver = when (this) {
        JK -> JkDriver()
        JBD -> JbdDriver()
        DALY -> DalyDriver()
        REDODO -> RedodoDriver()
        TOPBAND -> TopbandDriver(powerXtreme = false)
        POWERXTREME -> TopbandDriver(powerXtreme = true)
        LIPOWER -> LiPowerDriver()
        EJ -> EjDriver(name)
        ANT -> if (AntOldDriver.NAME.matches(name)) AntOldDriver() else AntDriver()
        SEPLOS -> SeplosDriver()
        SEPLOS_V2 -> SeplosV2Driver()
        ECO_WORTHY -> EcoWorthyDriver()
        TDT -> TdtDriver()
        RENOGY -> RenogyDriver(name)
    }
}

/** What a driver wants to happen after it received data. */
sealed interface Event {
    data class Device(val info: Info) : Event
    data class Reading(val live: Live) : Event
    /** Send [Driver.request] after [delayMs]. */
    data class Next(val delayMs: Long) : Event
}

/** Where a module sends and receives. IDs are 4 hex digits or a full UUID; no [write] means it only sends. */
data class Channel(val service: String, val notify: String, val write: String?, val writeService: String = service)

/**
 * The protocol of one connection, free of Android code. The connection sends [request] once it is
 * set up, passes everything it receives to [receive], and after [retryMs] of silence calls
 * [onSilence] and sends [request] again. Drivers must only ever contain commands that read.
 */
abstract class Driver {
    /** Tried in this order; modules of one make can differ. */
    abstract val channels: List<Channel>
    open val retryMs = 1500L

    /** Whether commands are written with acknowledgement first. If unanswered, the other way is tried. */
    open val acknowledged = true

    /** Characteristic and value that must be written before the module talks, if it has the characteristic. */
    open val unlock: Pair<String, ByteArray>? = null

    /** The command that is due, or null to just listen. */
    abstract fun request(): ByteArray?

    /** Time until the next [request] if that does not depend on an answer. */
    open val repeatMs: Long? = null

    abstract fun receive(chunk: ByteArray): List<Event>
    open fun onSilence() {}

    protected companion object {
        /** Time between two polls of a BMS that does not send on its own. */
        const val POLL_MS = 1000L
    }
}

data class Info(val model: String, val firmware: String, val supported: Boolean = true)

enum class Flow { Charging, Discharging, Idle }

data class Live(
    val cellsMv: List<Int>,
    val voltage: Float,
    /** Positive = charging, negative = discharging. */
    val current: Float,
    val soc: Int,
    val remainingAh: Float,
    val capacityAh: Float,
    val temps: List<Float>,
    val alarms: List<Alarm>,
    // Not every make reports the following.
    val balancing: Boolean? = null,
    val cycles: Int? = null,
    val chargeOn: Boolean? = null,
    val dischargeOn: Boolean? = null,
    val balanceCurrent: Float? = null,
    val mosTemp: Float? = null,
    val health: Int? = null,
) {
    val flow get() = when {
        current >= IDLE_A -> Flow.Charging
        current <= -IDLE_A -> Flow.Discharging
        else -> Flow.Idle
    }
    val averageMv get() = if (cellsMv.isEmpty()) 0f else cellsMv.average().toFloat()
    val spreadMv get() = if (cellsMv.isEmpty()) 0 else cellsMv.max() - cellsMv.min()

    /** Hours until full (charging) or empty (discharging); null when idle. */
    val hoursLeft: Float?
        get() = when {
            current >= IDLE_A -> (capacityAh - remainingAh).coerceAtLeast(0f) / current
            current <= -IDLE_A -> remainingAh / -current
            else -> null
        }

    companion object {
        const val IDLE_A = 0.05f
    }
}

/** Warnings of all makes. The order matches R.array.alarms; the first 29 are the bits of the JK alarm field. */
enum class Alarm {
    BalanceWire, BmsHot, CellCount, CurrentSensor, CellHigh, PackHigh, ChargeCurrent, ChargeShort, ChargeHot,
    ChargeCold, Communication, CellLow, PackLow, DischargeCurrent, DischargeShort, DischargeHot, ChargeSwitch,
    DischargeSwitch, GpsLost, ChangePassword, DischargeNotOn, PackHot, TempSensor, ParallelLimiter, ShortRelease,
    DischargeCurrent2, DischargeCurrent3, DischargeCold, GpsLock,
    ChargeBlockedLow, SocLow, CellSpread, TempSpread, ChargeSwitchHot, DischargeSwitchHot, ShortCircuit, MeasuringChip,
    SwitchedOff, ChargeTimeout, SenseWire, InternalFault, Precharge, ThermalRunaway, Heating, VoltageAbnormal,
    Unknown;

    companion object {
        /** Maps the set bits of [bits] through [table]; null entries are no warnings, bits beyond it are unknown. */
        fun fromBits(bits: Long, table: List<Alarm?>): List<Alarm> =
            (0 until 64).filter { bits ushr it and 1L == 1L }
                .mapNotNull { if (it < table.size) table[it] else Unknown }.distinct()

        /** For makes whose warnings are not documented bit by bit. */
        fun unknownIf(problem: Boolean) = if (problem) listOf(Unknown) else emptyList()

        // Two bits each, warning and protection level; the same in both Seplos generations and at Daly.
        val VOLTAGE = listOf(CellHigh, CellHigh, CellLow, CellLow, PackHigh, PackHigh, PackLow, PackLow)
        val TEMPERATURE = listOf(
            ChargeHot, ChargeHot, ChargeCold, ChargeCold, DischargeHot, DischargeHot, DischargeCold, DischargeCold,
        )
    }
}

/** For makes that do not report the capacity. */
internal fun estimateCapacity(remainingAh: Float, soc: Float) = if (soc >= 1) remainingAh * 100 / soc else remainingAh

/** CRC-16 of Modbus, used by several makes. */
internal fun crcModbus(b: ByteArray, from: Int, to: Int): Int {
    var c = 0xFFFF
    for (i in from until to) {
        c = c xor b.u8(i)
        repeat(8) { c = if (c and 1 != 0) (c shr 1) xor 0xA001 else c shr 1 }
    }
    return c
}

internal fun sum(b: ByteArray, from: Int, to: Int) = (from until to).sumOf { b.u8(it) }

// Helpers for reading binary data; "be" = big endian, otherwise little endian.
internal fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
internal fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
internal fun ByteArray.s16(i: Int) = u16(i).toShort().toInt()
internal fun ByteArray.u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
internal fun ByteArray.u16be(i: Int) = (u8(i) shl 8) or u8(i + 1)
internal fun ByteArray.s16be(i: Int) = u16be(i).toShort().toInt()
internal fun ByteArray.u32be(i: Int) = (u16be(i).toLong() shl 16) or u16be(i + 2).toLong()
internal fun ByteArray.bit(i: Int, bit: Int) = u8(i) shr bit and 1 == 1
internal fun ByteArray.text(i: Int, len: Int) =
    String(this, i, len, Charsets.ISO_8859_1).substringBefore('\u0000').trim()
internal fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
