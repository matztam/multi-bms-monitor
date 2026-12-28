package io.github.matztam.multibmsmonitor

/**
 * ECO-WORTHY and DCHOUSE with the BW02 module. Not tested with real hardware. The module sends two kinds of
 * messages on its own, A1 = totals and A2 = cells; it only needs a nudge if it stays silent. Newer modules
 * put their Bluetooth address in front and count the current in tenths instead of hundredths.
 */
class EcoWorthyDriver : Driver() {
    override val channels = listOf(Channel("fff0", "fff1", "fff2"))

    private var buffer = ByteArray(0)
    private var totals: ByteArray? = null
    private var newer = false
    private var silences = 0

    override fun request() = if (silences == 0) null else NUDGES[silences % 2]

    override fun onSilence() {
        buffer = ByteArray(0)
        silences++
    }

    override fun receive(chunk: ByteArray): List<Event> {
        // Messages do not tell their length, so a piece either completes the message or starts a new one.
        val message = listOf(buffer + chunk, chunk).firstOrNull(::valid)
        if (message == null) {
            buffer = if (buffer.size > 300) chunk else buffer + chunk
            return emptyList()
        }
        buffer = ByteArray(0)
        val old = message.u8(0) == TOTALS || message.u8(0) == CELLS
        // Same positions for both: the older ones are two bytes ahead.
        val m = if (old) message else ByteArray(2) + message
        if ((if (old) m.u8(0) else m.u8(8)) == TOTALS) {
            totals = m
            newer = !old
            return emptyList()
        }
        val live = parse(totals ?: return emptyList(), m) ?: return emptyList()
        return listOf(Event.Reading(live))
    }

    private fun valid(m: ByteArray): Boolean {
        if (m.size < 60 || crcModbus(m, 0, m.size - 2) != m.u16(m.size - 2)) return false
        return m.u8(0) == TOTALS || m.u8(0) == CELLS || m.u8(6) == TOTALS || m.u8(6) == CELLS
    }

    private fun parse(t: ByteArray, c: ByteArray): Live? {
        if (t.size < 55 || c.size < 84) return null
        val soc = t.u16be(16)
        val capacity = t.u16be(26) / 100f
        return Live(
            cellsMv = (0 until c.u16be(14).coerceAtMost(32)).map { c.u16be(16 + it * 2) }.filter { it > 0 },
            voltage = t.u16be(20) / 100f,
            current = t.s16be(22) / if (newer) 10f else 100f,
            soc = soc,
            remainingAh = capacity * soc / 100,
            capacityAh = capacity,
            temps = (0 until c.u16be(80).coerceAtMost((c.size - 84) / 2)).map { c.s16be(82 + it * 2) / 10f },
            alarms = Alarm.unknownIf(t.u16be(51) != 0),
            health = t.u16be(18),
        )
    }

    private companion object {
        const val TOTALS = 0xA1
        const val CELLS = 0xA2
        val NUDGES = listOf(
            bytes(0xFF, 8, 2, 0, 0x0B, 1, 0, 0x14, 1, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x65, 0xEF),
            bytes(0xFF, 8, 2, 0, 0x0B, 1, 0, 0x64, 1, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x00, 0x2D),
        )
    }
}
