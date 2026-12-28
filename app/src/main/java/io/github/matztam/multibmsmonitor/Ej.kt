package io.github.matztam.multibmsmonitor

/**
 * E&J Technology: Supervolt v1, some CHINS, Meritsun, Volthium, AG and others. Not tested with real hardware.
 * Frames are hex text between ":" and "~". Some batteries put everything into the first reply.
 */
class EjDriver(name: String) : QueryDriver() {
    override val channels = listOf(
        Channel("6e400001-$UART", "6e400003-$UART", "6e400002-$UART"),
        Channel("00008000-$PRO", "00008002-$PRO", "00008001-$PRO"),
    )
    override val queries = listOf(LIVE, CAPACITY)

    /** These modules send wrong checksums. */
    private val ignoreChecksum = name.startsWith("libattU")

    override fun command(query: Int) = (if (query == LIVE) ":000250000E03~" else ":001031000E05~").toByteArray()

    override fun frameLength(b: ByteArray): Int {
        if (b[0] != ':'.code.toByte()) return -1
        if (b.size < 11) return 0
        val length = String(b, 7, 4, Charsets.ISO_8859_1).toIntOrNull(16) ?: return -1
        return if (length in 14..400) length else -1
    }

    override fun valid(f: ByteArray): Boolean {
        if (f.last() != '~'.code.toByte() || f.size % 2 != 0) return false
        if ((1 until f.size - 1).any { Character.digit(f.u8(it), 16) < 0 }) return false
        return ignoreChecksum || (sum(f, 1, f.size - 3) and 0xFF) xor 0xFF == f.hexText(f.size - 3, f.size - 1).u8(0)
    }

    private fun decode(f: ByteArray) = f.hexText(1, f.size - 1)

    override fun queryOf(f: ByteArray): Int? = decode(f).let { d ->
        val query = d.u8(1) and 0x7F
        query.takeIf { d.size >= if (query == LIVE) 62 else 9 }
    }

    private fun complete(live: ByteArray) = decode(live).size == SINGLE

    override fun next(replies: Map<Int, ByteArray>) =
        if (replies[LIVE]?.let(::complete) == true) null else super.next(replies)

    override fun parse(replies: Map<Int, ByteArray>): Live {
        val d = decode(replies.getValue(LIVE))
        val single = d.size == SINGLE
        val cells = (0 until 16).map { d.u16be(12 + it * 2) }.filter { it > 0 }
        val soc = d.u8(61)
        val remaining = (if (single) d.u16be(62) else decode(replies.getValue(CAPACITY)).u16be(7)) / 10f
        return Live(
            cellsMv = cells,
            voltage = cells.sum() / 1000f,
            current = (d.u16be(44) - d.u16be(46)) / 100f, // charge and discharge current are separate
            soc = soc,
            remainingAh = remaining,
            capacityAh = if (d.size >= 68) d.u16be(66) / 10f else estimateCapacity(remaining, soc.toFloat()),
            temps = listOf(d.u8(48) - 40f),
            alarms = Alarm.fromBits((d.u16be(52) and 0x0FFC).toLong(), ALARMS),
            balancing = d.u16be(55) != 0,
            cycles = d.u16be(57),
            chargeOn = d.bit(52, 5),
            dischargeOn = d.bit(52, 4),
        )
    }

    private companion object {
        const val UART = "b5a3-f393-e0a9-e50e24dcca9e"
        const val PRO = "0000-1000-8000-57616c6b697a"
        const val LIVE = 0x02
        const val CAPACITY = 0x10
        const val SINGLE = 0x45
        val ALARMS = listOf(
            null, null, Alarm.PackHigh, Alarm.PackLow, Alarm.ChargeCurrent, Alarm.ShortCircuit, Alarm.DischargeCurrent,
            Alarm.DischargeCurrent2, Alarm.ChargeHot, Alarm.ChargeCold, Alarm.DischargeHot, Alarm.DischargeCold,
        )
    }
}
