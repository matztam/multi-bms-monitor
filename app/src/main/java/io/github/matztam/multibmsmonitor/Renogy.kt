package io.github.matztam.multibmsmonitor

/** Renogy batteries. Not tested with real hardware. Modbus, big endian; writing and reading use two services. */
class RenogyDriver(name: String) : QueryDriver() {
    override val channels = listOf(Channel("fff0", "fff1", "ffd1", writeService = "ffd0"))
    override val queries = listOf(TOTALS, CELLS, STATES)
    override val infoQuery = INFO

    /** The Pro series counts the current in tenths instead of hundredths. */
    private val unit = if (name.startsWith("RNG")) 10f else 100f

    private fun count(query: Int) = when (query) { TOTALS -> 7; CELLS -> 0x22; STATES -> 8; else -> 0x1C }

    override fun command(query: Int) = modbusRead(DEVICE, 3, query, count(query))
    override fun frameLength(b: ByteArray) = modbusLength(b, { it == DEVICE }, { it == 3 })
    override fun valid(f: ByteArray) = modbusValid(f)
    override fun queryOf(f: ByteArray) = (queries + INFO).firstOrNull { count(it) * 2 == f.u8(2) }
    override fun info(f: ByteArray) = Info(f.text(39, 16), f.text(55, 4))

    override fun parse(replies: Map<Int, ByteArray>): Live {
        val t = replies.getValue(TOTALS)
        val c = replies.getValue(CELLS)
        val s = replies.getValue(STATES)
        val remaining = t.u32be(7) / 1000f
        val capacity = t.u32be(11) / 1000f
        return Live(
            cellsMv = (0 until c.u16be(3).coerceAtMost(16)).map { c.u16be(5 + it * 2) * 100 }.filter { it > 0 },
            voltage = t.u16be(5) / 10f,
            current = t.s16be(3) / unit,
            soc = if (capacity > 0) (remaining * 100 / capacity).toInt().coerceIn(0, 100) else 0,
            remainingAh = remaining,
            capacityAh = capacity,
            temps = (0 until c.u16be(37).coerceAtMost(16)).map { c.s16be(39 + it * 2) / 10f },
            alarms = (Alarm.fromBits(s.u32be(15), ALARMS) + Alarm.unknownIf((3 until 15).any { s.u8(it) != 0 })).distinct(),
            cycles = t.u16be(15),
            chargeOn = s.bit(16, 1),
            dischargeOn = s.bit(16, 2),
        )
    }

    private companion object {
        const val DEVICE = 0x30
        const val TOTALS = 0x13B2
        const val CELLS = 0x1388
        const val STATES = 0x13EC
        const val INFO = 0x13F0
        val ALARMS = listOf(
            Alarm.CellLow, Alarm.CellHigh, Alarm.PackLow, Alarm.PackHigh,
            Alarm.ChargeCold, Alarm.ChargeHot, Alarm.DischargeCold, Alarm.DischargeHot,
            // The states of switches and heater, no warnings.
            null, null, null, null, null, null, null, null,
            Alarm.ShortCircuit, null, null, null, Alarm.ChargeCurrent, Alarm.DischargeCurrent2, Alarm.PackHigh, Alarm.CellLow,
            Alarm.CellHigh, Alarm.ChargeCurrent, Alarm.DischargeCurrent, Alarm.DischargeCold,
            Alarm.DischargeHot, Alarm.ChargeCold, Alarm.ChargeHot, Alarm.PackLow,
        )
    }
}
