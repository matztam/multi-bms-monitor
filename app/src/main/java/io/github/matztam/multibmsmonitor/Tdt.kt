package io.github.matztam.multibmsmonitor

/** TDT, for example in Wattcycle batteries. Not tested with real hardware. Big endian. */
class TdtDriver : QueryDriver() {
    override val channels = listOf(Channel("fff0", "fff1", "fff2"))

    /** A fixed greeting that some modules wait for. */
    override val unlock = "fffa" to "HiLink".toByteArray()

    override val queries = listOf(LIVE, STATES)
    override val infoQuery = INFO
    override val infoFirst = true
    /** Batteries expect different start bytes. */
    override val variants = 2

    /** Firmware 1.x counts in whole amperes and ampere-hours instead of tenths. */
    private var unit = 10f

    override fun command(query: Int): ByteArray {
        val b = bytes(if (variant == 0) 0x7E else 0x1E, 0, 1, 3, 0, query, 0, 0)
        val c = crcModbus(b, 0, b.size)
        return b + bytes(c shr 8, c and 0xFF, 0x0D)
    }

    override fun frameLength(b: ByteArray) = when {
        b.u8(0) != 0x7E || b.size > 1 && b.u8(1) !in listOf(0, 1, 4) -> -1
        b.size < 8 -> 0
        else -> (b.u16be(6) + 11).let { if (it <= 512) it else -1 }
    }

    override fun valid(f: ByteArray): Boolean {
        if (f.last() != 0x0D.toByte()) return false
        val stored = f.u16be(f.size - 3)
        // Some firmware sends a wrong checksum of a single byte with the states.
        return crcModbus(f, 0, f.size - 3) == stored || f.u8(5) == STATES && stored <= 0xFF
    }

    override fun queryOf(f: ByteArray) = f.u8(5).takeIf { f.u8(4) == 0 }

    override fun info(f: ByteArray): Info? {
        if (f.size < 71) return null
        val version = f.text(8, 20)
        if (version.dropLast(1).endsWith("1.")) unit = 1f
        return Info(f.text(28, 20), version)
    }

    override fun parse(replies: Map<Int, ByteArray>): Live? {
        val f = replies.getValue(LIVE)
        val s = replies.getValue(STATES)
        val cells = f.u8(8)
        if (f.size < 13 + cells * 2) return null
        val sensors = f.u8(9 + cells * 2)
        val o = 10 + (cells + sensors) * 2
        val states = 8 + cells + sensors
        if (f.size < o + 17 || s.size < states + 12) return null
        // Ambient and switches first, then the cells.
        val temps = (0 until sensors).map { f.u16be(10 + cells * 2 + it * 2) }.map { if (it == 0) null else (it - 2730) / 10f }
        val raw = f.u16be(o)
        return Live(
            cellsMv = (0 until cells).map { f.u16be(9 + it * 2) }.filter { it > 0 },
            voltage = f.u16be(o + 2) / 100f,
            current = (raw and 0x3FFF) / if (raw and 0x8000 != 0) -unit else unit,
            soc = f.u16be(o + 12),
            remainingAh = f.u16be(o + 4) / unit,
            capacityAh = f.u16be(o + 10) / unit,
            temps = temps.drop(2).filterNotNull(),
            alarms = Alarm.unknownIf(s.u16be(states + 6) != 0),
            cycles = f.u16be(o + 8),
            chargeOn = s.bit(states + 8, 1),
            dischargeOn = s.bit(states + 8, 2),
            mosTemp = temps.getOrNull(1),
            health = if (f.size >= o + 19) f.u16be(o + 14) else null, // not sent by all
        )
    }

    private companion object {
        const val LIVE = 0x8C
        const val STATES = 0x8D
        const val INFO = 0x92
    }
}
