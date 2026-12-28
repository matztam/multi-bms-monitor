package io.github.matztam.multibmsmonitor

/**
 * Seplos V3. Not tested with real hardware. Modbus; the main unit reports the totals and each pack, also
 * further ones connected to it, its cells.
 */
class SeplosDriver : QueryDriver() {
    override val channels = listOf(Channel("fff0", "fff1", "fff2"))
    override val queries = listOf(TOTALS, STATES)

    // A query is the pack number (0 = totals) and the first register.
    override fun command(query: Int) = when (query) {
        TOTALS -> modbusRead(0, 4, TOTALS, 0x1A)
        STATES -> modbusRead(0, 1, STATES, 0x50)
        else -> modbusRead(query shr 16, 4, CELLS, 0x1A)
    }

    override fun frameLength(b: ByteArray) = modbusLength(b, { it <= MAX_PACKS }, { it == 1 || it == 4 })
    override fun valid(f: ByteArray) = modbusValid(f)

    override fun queryOf(f: ByteArray) = when {
        f.u8(0) == 0 && f.u8(1) == 1 && f.u8(2) == 0x0A -> STATES
        f.u8(1) == 4 && f.u8(2) == 0x34 -> if (f.u8(0) == 0) TOTALS else pack(f.u8(0))
        else -> null
    }

    private fun pack(n: Int) = (n shl 16) or CELLS
    private fun packs(totals: ByteArray) = (1..totals.u16be(3 + 44).coerceIn(1, MAX_PACKS)).map(::pack)

    override fun next(replies: Map<Int, ByteArray>): Int? =
        super.next(replies) ?: packs(replies.getValue(TOTALS)).firstOrNull { it !in replies }

    override fun parse(replies: Map<Int, ByteArray>): Live {
        val f = replies.getValue(TOTALS)
        val s = replies.getValue(STATES)
        val packs = packs(f).map(replies::getValue)
        // 32-bit values come with their halves swapped.
        fun long(i: Int) = f.u16be(3 + i).toLong() or (f.u16be(5 + i).toLong() shl 16)
        fun temp(p: ByteArray, i: Int) = (p.u16be(3 + i) - 2731) / 10f
        return Live(
            cellsMv = packs.flatMap { p -> (0 until 16).map { p.u16be(3 + it * 2) }.filter { it > 0 } },
            voltage = long(0) / 100f,
            current = long(4).toInt() / 10f,
            soc = f.u16be(3 + 48) / 10,
            remainingAh = long(8) / 100f,
            capacityAh = long(20) / 100f,
            temps = packs.flatMap { p -> (0 until 4).map { temp(p, 32 + it * 2) } }.filter { it > -60 },
            alarms = (Alarm.fromBits(s.u8(4).toLong(), Alarm.VOLTAGE) + Alarm.fromBits(s.u8(5).toLong(), Alarm.TEMPERATURE) +
                Alarm.fromBits(s.u8(7).toLong(), CURRENT) + Alarm.fromBits(s.u8(9).toLong(), CHARGE_LEVEL) +
                Alarm.fromBits(s.u8(12).toLong(), FAULTS)).distinct(),
            cycles = f.u16be(3 + 46),
            chargeOn = s.bit(10, 1),
            dischargeOn = s.bit(10, 0),
            mosTemp = temp(packs[0], 50).takeIf { it > -60 },
            health = f.u16be(3 + 50) / 10,
        )
    }

    private companion object {
        const val MAX_PACKS = 16
        const val TOTALS = 0x2000
        const val STATES = 0x2200
        const val CELLS = 0x1100
        val CURRENT = listOf(
            Alarm.ChargeCurrent, Alarm.ChargeCurrent, Alarm.ChargeCurrent, Alarm.DischargeCurrent,
            Alarm.DischargeCurrent, Alarm.DischargeCurrent2, Alarm.ShortCircuit,
        )
        val CHARGE_LEVEL = listOf(null, null, Alarm.SocLow, Alarm.SocLow, Alarm.CellSpread)
        val FAULTS = listOf(
            Alarm.TempSensor, Alarm.MeasuringChip, Alarm.ChargeSwitch, Alarm.DischargeSwitch,
            Alarm.InternalFault, Alarm.SenseWire, Alarm.InternalFault, Alarm.InternalFault,
        )
    }
}

/** Seplos V2. Not tested with real hardware. Big endian; positions depend on the number of cells and sensors. */
class SeplosV2Driver : QueryDriver() {
    override val channels = listOf(Channel("ff00", "ff01", "ff02"))
    override val queries = listOf(LIVE)
    override val infoQuery = INFO

    override fun command(query: Int): ByteArray {
        val data = if (query == LIVE) bytes(0) else ByteArray(0)
        val body = bytes(0x10, 0, 0x46, query, 0, data.size) + data
        val c = crcXmodem(body)
        return bytes(0x7E) + body + bytes(c shr 8, c and 0xFF, 0x0D)
    }

    override fun frameLength(b: ByteArray) = when {
        b.u8(0) != 0x7E || b.size > 1 && b.u8(1) != 0x14 -> -1
        b.size < 7 -> 0
        else -> (b.u16be(5) + 10).let { if (it <= 512) it else -1 }
    }

    override fun valid(f: ByteArray) =
        f.last() == 0x0D.toByte() && crcXmodem(f.copyOfRange(1, f.size - 3)) == f.u16be(f.size - 3)

    override fun queryOf(f: ByteArray) = f.u8(3).takeIf { f.u8(4) == 0 }

    override fun info(f: ByteArray) =
        if (f.size > 41) Info(f.text(26, 10), "${f.u8(37)}.${f.u8(38)}") else null

    override fun parse(replies: Map<Int, ByteArray>): Live? {
        val f = replies.getValue(LIVE)
        val cells = f.u8(9)
        if (f.size < 13 + cells * 2) return null
        val sensors = f.u8(10 + cells * 2)
        val o = 11 + (cells + sensors) * 2
        val states = o + cells + sensors + 22
        val warnings = states + 1
        if (f.size < warnings + 4) return null
        // Cell sensors first, then ambient and switches.
        val temps = (0 until sensors).map { (f.u16be(11 + cells * 2 + it * 2) - 2731) / 10f }
        val count = f.u8(warnings).coerceAtMost(minOf(ALARMS.size, f.size - warnings - 4))
        val balance = warnings + 1 + f.u8(warnings)
        return Live(
            cellsMv = (0 until cells).map { f.u16be(10 + it * 2) },
            voltage = f.u16be(o + 2) / 100f,
            current = f.s16be(o) / 100f,
            soc = f.u16be(o + 9) / 10,
            remainingAh = f.u16be(o + 4) / 100f,
            capacityAh = f.u16be(o + 11) / 100f,
            temps = temps.dropLast(2).filter { it > -60 },
            alarms = (0 until count).flatMap { Alarm.fromBits(f.u8(warnings + 1 + it).toLong(), ALARMS[it]) }.distinct(),
            balancing = (0 until (cells + 7) / 8).any { balance + it < f.size - 3 && f.u8(balance + it) != 0 },
            cycles = f.u16be(o + 13),
            chargeOn = f.bit(states, 1),
            dischargeOn = f.bit(states, 0),
            mosTemp = temps.lastOrNull()?.takeIf { it > -60 },
            health = f.u16be(o + 15) / 10,
        )
    }

    private companion object {
        const val LIVE = 0x61
        const val INFO = 0x51

        /** Eight bytes with eight bits each; null = state, not a warning. */
        val ALARMS = listOf(
            listOf(
                Alarm.MeasuringChip, Alarm.TempSensor, Alarm.CurrentSensor, Alarm.InternalFault, Alarm.CellSpread,
                Alarm.ChargeSwitch, Alarm.DischargeSwitch, Alarm.InternalFault,
            ),
            Alarm.VOLTAGE,
            Alarm.TEMPERATURE,
            listOf(
                Alarm.BmsHot, Alarm.BmsHot, Alarm.Unknown, Alarm.Unknown, Alarm.DischargeSwitchHot,
                Alarm.DischargeSwitchHot, null, Alarm.InternalFault,
            ),
            listOf(
                Alarm.ChargeCurrent, Alarm.ChargeCurrent, Alarm.DischargeCurrent, Alarm.DischargeCurrent,
                Alarm.DischargeCurrent2, Alarm.ShortCircuit, Alarm.DischargeCurrent2, Alarm.ShortCircuit,
            ),
            listOf(
                Alarm.PackHigh, null, Alarm.SocLow, Alarm.SocLow, Alarm.ChargeBlockedLow,
                Alarm.InternalFault, Alarm.InternalFault, null,
            ),
            List(8) { null },
            listOf(Alarm.InternalFault, Alarm.InternalFault, null, null, null, null, null, null),
        )

        fun crcXmodem(b: ByteArray): Int {
            var c = 0
            for (i in b.indices) {
                c = c xor (b.u8(i) shl 8)
                repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1 }
                c = c and 0xFFFF
            }
            return c
        }
    }
}
