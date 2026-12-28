package io.github.matztam.multibmsmonitor

/** ANT BMS, current generation. Not tested with real hardware. Little endian. */
class AntDriver : QueryDriver() {
    override val channels = listOf(Channel("ffe0", "ffe1", "ffe1"))
    override val queries = listOf(1)

    override fun command(query: Int) = bytes(0x7E, 0xA1, 1, 0, 0, 0xBE, 0x18, 0x55, 0xAA, 0x55)
    override fun queryOf(f: ByteArray) = 1.takeIf { f.u8(2) == 0x11 && f.size >= 130 }

    override fun frameLength(b: ByteArray) = when {
        b.u8(0) != 0x7E || b.size > 1 && b.u8(1) != 0xA1 -> -1
        b.size < 6 -> 0
        else -> b.u8(5) + 10
    }

    override fun valid(f: ByteArray) =
        f.u8(f.size - 2) == 0xAA && f.u8(f.size - 1) == 0x55 && crcModbus(f, 1, f.size - 4) == f.u16(f.size - 4)

    override fun parse(replies: Map<Int, ByteArray>): Live? {
        val f = replies.getValue(1)
        val sensors = f.u8(8).coerceAtMost(6)
        val cells = f.u8(9).coerceAtMost(32)
        // Everything behind the cells and temperatures moves with their number.
        val o = (sensors + cells) * 2
        if (f.size < 66 + o) return null
        val temps = 34 + cells * 2
        val amps = f.s16(40 + o) / 10f
        val capacity = f.u32(50 + o) / 1e6f
        return Live(
            cellsMv = (0 until cells).map { f.u16(34 + it * 2) }.filter { it > 0 },
            voltage = f.u16(38 + o) / 100f,
            // The state tells the direction for certain, the sign of the value may not.
            current = when (f.u8(7)) { 2 -> kotlin.math.abs(amps); 3 -> -kotlin.math.abs(amps); else -> amps },
            soc = f.u16(42 + o),
            remainingAh = f.u32(54 + o) / 1e6f,
            capacityAh = capacity,
            temps = (0 until sensors).map { f.s16(temps + it * 2).toFloat() },
            alarms = listOfNotNull(state(DISCHARGE, f.u8(46 + o)), state(CHARGE, f.u8(47 + o))).distinct(),
            balancing = f.bit(48 + o, 2),
            cycles = if (capacity > 0) (f.u32(58 + o) / 1000f / capacity).toInt() else null,
            chargeOn = f.u8(47 + o) == 1,
            dischargeOn = f.u8(46 + o) == 1,
            mosTemp = f.s16(temps + sensors * 2).toFloat(),
            health = f.u16(44 + o),
        )
    }

    companion object {
        /** The switches do not report bits but one state each; 0 and 1 are off and on. */
        fun state(table: List<Alarm?>, state: Int) = if (state < table.size) table[state] else Alarm.Unknown

        val DISCHARGE = listOf(
            null, null, Alarm.CellLow, Alarm.DischargeCurrent, Alarm.DischargeCurrent2, Alarm.PackLow, Alarm.DischargeHot,
            Alarm.DischargeSwitchHot, Alarm.DischargeCurrent, Alarm.SenseWire, Alarm.BmsHot, null, Alarm.ShortCircuit,
            Alarm.DischargeSwitch, Alarm.DischargeSwitch, null /* by hand */, Alarm.PackLow, Alarm.DischargeCold,
            Alarm.CellSpread, Alarm.InternalFault,
        )
        val CHARGE = listOf(
            null, null, Alarm.CellHigh, Alarm.ChargeCurrent, null /* full */, Alarm.PackHigh, Alarm.ChargeHot,
            Alarm.ChargeSwitchHot, Alarm.ChargeCurrent, Alarm.SenseWire, Alarm.BmsHot, Alarm.ChargeSwitch,
            Alarm.DischargeSwitch, null, null /* by hand */, Alarm.CellHigh, Alarm.ChargeCold, Alarm.CellSpread,
            Alarm.InternalFault,
        )
    }
}

/** ANT BMS of the older generation. Not tested with real hardware. Big endian. */
class AntOldDriver : QueryDriver() {
    override val channels = listOf(Channel("ffe0", "ffe1", "ffe1"))
    override val queries = listOf(0)

    override fun command(query: Int) = bytes(0xDB, 0xDB, 0, 0, 0, 0)
    override fun queryOf(f: ByteArray) = 0

    override fun frameLength(b: ByteArray) =
        if (HEAD.indices.any { it < b.size && b[it] != HEAD[it] }) -1 else if (b.size < LENGTH) 0 else LENGTH

    override fun valid(f: ByteArray) = sum(f, 4, LENGTH - 2) and 0xFFFF == f.u16be(LENGTH - 2)

    override fun parse(replies: Map<Int, ByteArray>): Live {
        val f = replies.getValue(0)
        val soc = f.u8(74)
        val remaining = f.u32be(79) / 1e6f
        // Some report no capacity.
        val capacity = (f.u32be(75) / 1e6f).takeIf { it > 0 } ?: estimateCapacity(remaining, soc.toFloat())
        return Live(
            cellsMv = (0 until f.u8(123).coerceAtMost(32)).map { f.u16be(6 + it * 2) }.filter { it > 0 },
            voltage = f.u16be(4) / 10f,
            current = f.u32be(70).toInt() / -10f,
            soc = soc,
            remainingAh = remaining,
            capacityAh = capacity,
            temps = (0 until 4).map { f.s16be(91 + it * 2).toFloat() },
            alarms = listOfNotNull(
                f.u8(104).let { if (it == 4) null else AntDriver.state(AntDriver.DISCHARGE, it) },
                f.u8(103).let { if (it == 13) Alarm.DischargeSwitch else if (it == 15) null else AntDriver.state(AntDriver.CHARGE, it) },
            ).distinct(),
            balancing = f.bit(105, 2),
            cycles = if (capacity > 0) (f.u32be(83) / 1000f / capacity).toInt() else null,
            chargeOn = f.u8(103) == 1,
            dischargeOn = f.u8(104) == 1,
        )
    }

    companion object {
        val NAME = Regex("ANT.BLE([01]|22|20|21).*")
        private val HEAD = bytes(0xAA, 0x55, 0xAA, 0xFF)
        private const val LENGTH = 140
    }
}
