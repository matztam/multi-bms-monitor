package io.github.matztam.multibmsmonitor

/** LiPower, in some Ective batteries. Not tested with real hardware. Reports neither cells nor temperatures. */
class LiPowerDriver : QueryDriver() {
    override val channels = listOf(Channel("ffe0", "ffe1", "ffe1"))
    override val queries = listOf(0x400)

    /** Batteries listen to different addresses. */
    private val addresses = listOf(0x22, 0x0B, 0x08, 0x38, 0xBA)
    override val variants = addresses.size

    override fun command(query: Int) = modbusRead(addresses[variant], 3, 0x400, 8)
    override fun queryOf(f: ByteArray) = 0x400.takeIf { f.size >= 19 }
    override fun frameLength(b: ByteArray) = modbusLength(b, { it == addresses[variant] }, { it == 3 })
    override fun valid(f: ByteArray) = modbusValid(f)

    override fun parse(replies: Map<Int, ByteArray>): Live {
        val f = replies.getValue(0x400)
        val soc = f.u16be(5)
        val remaining = f.u16be(3).toFloat()
        return Live(
            cellsMv = emptyList(),
            voltage = f.u16be(15) / 10f,
            // The byte in front of the current tells its direction.
            current = f.u16be(13) / if (f.u8(12) != 0) -100f else 100f,
            soc = soc,
            remainingAh = remaining,
            capacityAh = estimateCapacity(remaining, soc.toFloat()),
            temps = emptyList(),
            alarms = emptyList(),
        )
    }
}
