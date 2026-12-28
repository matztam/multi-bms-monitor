package io.github.matztam.multibmsmonitor

/**
 * JBD (Jiabaida) BMS, also sold as Xiaoxiang, Overkill Solar, LLT and inside many ready-made batteries.
 * Checked against com.nearix.smart_bms_utility 3.6.4, not tested with real hardware. The BMS only answers when asked: 03 = overview, 04 = cells, 05 = name.
 * Values are big endian.
 */
class JbdDriver : Driver() {
    override val channels = listOf(
        Channel("ff00", "ff01", "ff02"),
        Channel("ff00", "ff03", "ff04"),
        Channel("ff06", "ff07", "ff08"),
        Channel("ffe0", "ffe1", "ffe1"),
    )

    private var buffer = ByteArray(0)
    private var asked = OVERVIEW
    private var overview: ByteArray? = null
    private var nameDone = false

    override fun request() = command(asked)

    override fun onSilence() {
        buffer = ByteArray(0)
        // The name is optional, carry on without it.
        if (asked == NAME) skipName()
    }

    private fun skipName() {
        nameDone = true
        asked = OVERVIEW
    }

    override fun receive(chunk: ByteArray): List<Event> {
        buffer += chunk
        val events = mutableListOf<Event>()
        while (true) events += onReply(nextReply() ?: return events)
    }

    private class Reply(val command: Int, val ok: Boolean, val data: ByteArray)

    private fun nextReply(): Reply? {
        while (true) {
            val start = buffer.indexOf(START)
            if (start < 0) {
                buffer = ByteArray(0)
                return null
            }
            buffer = buffer.copyOfRange(start, buffer.size)
            if (buffer.size < 4) return null
            val plausible = buffer.u8(1) in OVERVIEW..NAME && (buffer.u8(2) == 0 || buffer.u8(2) == 0x80)
            val end = 4 + buffer.u8(3)
            if (plausible && buffer.size < end + 3) return null
            if (plausible && buffer[end + 2] == STOP && buffer.u16be(end) == checksum(buffer, 2, end)) {
                val reply = Reply(buffer.u8(1), buffer.u8(2) == 0, buffer.copyOfRange(4, end))
                buffer = buffer.copyOfRange(end + 3, buffer.size)
                return reply
            }
            buffer = buffer.copyOfRange(1, buffer.size)
        }
    }

    private fun onReply(r: Reply): List<Event> {
        if (r.command != asked) return emptyList()
        if (!r.ok) {
            if (asked != NAME) return emptyList()
            skipName()
            return listOf(Event.Next(0))
        }
        when (asked) {
            OVERVIEW -> {
                if (r.data.size < MIN_OVERVIEW) return emptyList()
                overview = r.data
                asked = CELLS
                return listOf(Event.Next(0))
            }
            CELLS -> {
                val o = overview ?: return emptyList()
                asked = if (nameDone) OVERVIEW else NAME
                return listOf(Event.Reading(parse(o, r.data)), Event.Next(if (nameDone) POLL_MS else 0))
            }
            else -> {
                val version = overview!!.u8(18)
                skipName()
                return listOf(
                    Event.Device(Info(r.data.text(0, r.data.size), "${version shr 4}.${version and 0xF}")),
                    Event.Next(POLL_MS),
                )
            }
        }
    }

    companion object {
        private const val START: Byte = 0xDD.toByte()
        private const val STOP: Byte = 0x77
        const val OVERVIEW = 3
        const val CELLS = 4
        const val NAME = 5
        private const val MIN_OVERVIEW = 23

        private val ALARMS = listOf(
            Alarm.CellHigh, Alarm.CellLow, Alarm.PackHigh, Alarm.PackLow, Alarm.ChargeHot, Alarm.ChargeCold,
            Alarm.DischargeHot, Alarm.DischargeCold, Alarm.ChargeCurrent, Alarm.DischargeCurrent, Alarm.ShortCircuit,
            Alarm.MeasuringChip, Alarm.SwitchedOff, Alarm.ChargeTimeout,
        )

        private fun checksum(b: ByteArray, from: Int, to: Int) = (0x10000 - (from until to).sumOf { b.u8(it) }) and 0xFFFF

        /** DD A5 = read; writing would be DD 5A, which this app never sends. */
        fun command(code: Int): ByteArray {
            val b = bytes(0xDD, 0xA5, code, 0, 0, 0, 0x77)
            val sum = checksum(b, 2, 4)
            b[4] = (sum shr 8).toByte()
            b[5] = sum.toByte()
            return b
        }

        fun parse(o: ByteArray, cells: ByteArray): Live {
            val sensors = o.u8(22).coerceAtMost((o.size - 23) / 2)
            // Packs for very large currents set a flag behind the temperatures and count in tenths instead of hundredths.
            val flags = 23 + 2 * sensors
            val unit = if (flags < o.size && o.bit(flags, 7)) 10f else 100f
            return Live(
                cellsMv = (0 until o.u8(21).coerceAtMost(cells.size / 2)).map { cells.u16be(it * 2) },
                voltage = o.u16be(0) / 100f,
                current = o.u16be(2).toShort() / unit,
                soc = o.u8(19),
                remainingAh = o.u16be(4) / unit,
                capacityAh = o.u16be(6) / unit,
                cycles = o.u16be(8),
                chargeOn = o.bit(20, 0),
                dischargeOn = o.bit(20, 1),
                // Tenths of a kelvin; an unused sensor reads close to absolute zero.
                temps = (0 until sensors).map { (o.u16be(23 + it * 2) - 2731) / 10f }.filter { it > -60 },
                alarms = Alarm.fromBits(o.u16be(16).toLong(), ALARMS),
                balancing = o.u32(12) != 0L,
            )
        }
    }
}
