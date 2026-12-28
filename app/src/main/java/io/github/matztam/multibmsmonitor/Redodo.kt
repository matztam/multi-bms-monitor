package io.github.matztam.multibmsmonitor

/** Redodo, LiTime, Power Queen. Not tested with real hardware. One question returns everything; little endian. */
class RedodoDriver : QueryDriver() {
    override val channels = listOf(Channel("ffe0", "ffe1", "ffe2"))
    override val queries = listOf(0x13)

    override fun command(query: Int) = bytes(0, 0, 4, 1, 0x13, 0x55, 0xAA, 0x17)
    override fun queryOf(f: ByteArray) = 0x13.takeIf { f.size >= 100 }

    override fun frameLength(b: ByteArray) = when {
        b[0] != 0.toByte() || b.size > 1 && b[1] != 0.toByte() -> -1
        b.size < 3 -> 0
        else -> b.u8(2) + 4
    }

    override fun valid(f: ByteArray) = sum(f, 0, f.size - 1) and 0xFF == f.u8(f.size - 1)

    override fun parse(replies: Map<Int, ByteArray>): Live {
        val f = replies.getValue(0x13)
        // Sensors that are not there read 0, so only the first one may really mean zero degrees.
        val temps = (0 until 5).map { f.s16(52 + it * 2).toFloat() }
        return Live(
            cellsMv = (0 until 16).map { f.u16(16 + it * 2) }.filter { it > 0 },
            voltage = f.u16(12) / 1000f,
            current = f.u32(48).toInt() / 1000f,
            soc = f.u16(90),
            remainingAh = f.u16(62) / 100f,
            capacityAh = f.u32(64) / 100f,
            temps = temps.take(1 + temps.indexOfLast { it != 0f }.coerceAtLeast(0)),
            alarms = Alarm.unknownIf(f.u32(76) != 0L || f.u32(80) != 0L),
            balancing = f.u32(84) != 0L,
            cycles = f.u32(96).toInt(),
            health = f.u32(92).toInt(),
        )
    }
}
