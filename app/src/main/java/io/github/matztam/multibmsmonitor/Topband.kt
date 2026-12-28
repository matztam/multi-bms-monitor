package io.github.matztam.multibmsmonitor

/**
 * Topband (Ective, Wattstunde and others) and PowerXtreme. Not tested with real hardware. The battery sends
 * on its own: one start byte and 112 hex digits. PowerXtreme has to be told to start and to go on.
 */
class TopbandDriver(private val powerXtreme: Boolean) : FrameDriver() {
    override val channels =
        listOf(if (powerXtreme) Channel("fff0", "fff1", "fff2") else Channel("ffe0", "ffe4", null))
    override val retryMs = 5000L

    private var step = 0
    override val repeatMs get() = if (!powerXtreme) null else if (step < 2) 200L else 3000L

    override fun request(): ByteArray? =
        if (!powerXtreme) null
        else when (step++) { 0 -> "<B:ST>"; 1 -> "<H:ST>"; else -> "<I:WA>" }.toByteArray()

    override fun onSilence() {
        super.onSilence()
        step = 0
    }

    private fun isHex(b: Byte) = b in '0'.code..'9'.code || b in 'A'.code..'F'.code

    override fun frameLength(b: ByteArray) = when {
        isHex(b[0]) || (1 until b.size.coerceAtMost(LENGTH)).any { !isHex(b[it]) } -> -1
        b.size < LENGTH -> 0
        else -> LENGTH
    }

    private fun decode(f: ByteArray) = f.hexText(1, LENGTH)

    override fun valid(f: ByteArray) = decode(f).let { d -> sum(d, 0, d.size - 2) and 0xFFFF == d.u16be(d.size - 2) }

    override fun onFrame(f: ByteArray): List<Event> {
        val d = decode(f)
        val soc = d.u16(14)
        val remaining = d.u32(8) / 1000f
        return listOf(Event.Reading(Live(
            cellsMv = (0 until 16).map { d.u16(22 + it * 2) }.filter { it > 0 },
            voltage = d.u32(0) / 1000f,
            current = d.u32(4).toInt() / if (powerXtreme) 10f else 1000f,
            soc = soc,
            remainingAh = remaining,
            capacityAh = estimateCapacity(remaining, soc.toFloat()),
            temps = listOf((d.u16(16) - 2731.5f) / 10),
            alarms = Alarm.fromBits(d.u8(18).toLong(), ALARMS),
            cycles = d.u16(12),
        )))
    }

    private companion object {
        const val LENGTH = 113
        val ALARMS = listOf(
            Alarm.ChargeHot, Alarm.DischargeHot, Alarm.ChargeCold, Alarm.DischargeCold,
            Alarm.DischargeCurrent, Alarm.ChargeCurrent, Alarm.PackLow, Alarm.PackHigh,
        )
    }
}

/** Decodes hex digits, two per byte. Only call it for text that was checked. */
internal fun ByteArray.hexText(from: Int, to: Int) = ByteArray((to - from) / 2) {
    (Character.digit(u8(from + it * 2), 16) * 16 + Character.digit(u8(from + it * 2 + 1), 16)).toByte()
}
