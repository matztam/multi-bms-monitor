package io.github.matztam.multibmsmonitor

/**
 * JK BMS, checked against com.jktech.bms 6.4.10 and real devices with firmware 11 and later (data format
 * "JK02 32S"). Older ones from hardware 6 on ("JK02 24S") have room for fewer cells and thereby other
 * positions. Once asked, the BMS keeps sending live data on its own.
 */
class JkDriver : Driver() {
    override val channels = listOf(Channel("ffe0", "ffe1", "ffe1"))
    override val retryMs = 3000L
    override val acknowledged = false

    private val assembler = FrameAssembler()
    private var info: Info? = null

    override fun request() = if (info == null) READ_INFO else READ_LIVE

    override fun receive(chunk: ByteArray): List<Event> = assembler.add(chunk).flatMap { f ->
        when (f[4].toInt()) {
            TYPE_INFO -> if (info != null) emptyList() else {
                val i = parseInfo(f)
                info = i
                listOf(Event.Device(i), Event.Next(0))
            }
            TYPE_LIVE -> if (info == null) emptyList() else listOf(Event.Reading(parseLive(f, major(info!!.firmware) < 11)))
            else -> emptyList()
        }
    }

    companion object {
        val READ_INFO = command(0x97)
        val READ_LIVE = command(0x96)
        private const val TYPE_LIVE = 2
        private const val TYPE_INFO = 3
        private val ALARMS = Alarm.entries.take(29)

        private fun command(code: Int): ByteArray {
            val b = bytes(0xAA, 0x55, 0x90, 0xEB, code).copyOf(20)
            b[19] = b.sum().toByte()
            return b
        }

        private fun major(version: String) = version.takeWhile(Char::isDigit).toIntOrNull() ?: 0

        fun parseInfo(f: ByteArray): Info {
            val firmware = f.text(30, 8)
            // Still older ones use a completely different format.
            val supported = major(firmware) >= 11 || major(f.text(22, 8)) >= 6
            return Info(f.text(6, 16), firmware, supported)
        }

        fun parseLive(f: ByteArray, old: Boolean = false): Live {
            val mask = f.u32(if (old) 54 else 70)
            // Payload starts after header, type and counter; the old format lacks 32 bytes in front of the totals.
            val o = if (old) 6 - 32 else 6
            val temps = if (old) listOf(f.s16(130), f.s16(132)).filter { it != -2000 }.map { it / 10f }
            else buildList {
                // The bit fields from 282 on tell which sensors are present.
                if (f.bit(o + 282, 5)) add(f.s16(o + 156))
                if (f.bit(o + 282, 6)) add(f.s16(o + 158))
                if (f.bit(o + 288, 3)) add(f.s16(o + 248))
                if (f.bit(o + 288, 4)) add(f.s16(o + 250))
                if (f.bit(o + 288, 5)) add(f.s16(o + 252))
            }.filter { it != -2000 }.map { it / 10f }
            return Live(
                cellsMv = (0 until 32).filter { mask shr it and 1L == 1L }.map { f.u16(6 + it * 2) },
                voltage = f.u32(o + 144) / 1000f,
                current = f.u32(o + 152).toInt() / 1000f,
                soc = f.u8(o + 167),
                remainingAh = f.u32(o + 168) / 1000f,
                capacityAh = f.u32(o + 172) / 1000f,
                cycles = f.u32(o + 176).toInt(),
                chargeOn = f.u8(o + 192) != 0,
                dischargeOn = f.u8(o + 193) != 0,
                temps = temps,
                alarms = Alarm.fromBits(if (old) f.u16(136).toLong() else f.u32(166), ALARMS),
                balancing = f.u8(o + 166) != 0,
                balanceCurrent = f.s16(o + 164) / 1000f,
                mosTemp = f.s16(if (old) 134 else 144) / 10f,
                health = f.u8(o + 184),
            )
        }
    }
}

/** Rebuilds the 300-byte frames from Bluetooth chunks and verifies their checksum. */
class FrameAssembler {
    private var buf = ByteArray(0)

    fun reset() { buf = ByteArray(0) }

    fun add(chunk: ByteArray): List<ByteArray> {
        buf += chunk
        val frames = mutableListOf<ByteArray>()
        while (true) {
            val start = indexOfHeader()
            if (start < 0) {
                // The last 3 bytes may be the start of a split header.
                buf = buf.copyOfRange((buf.size - 3).coerceAtLeast(0), buf.size)
                return frames
            }
            if (buf.size - start < SIZE) {
                buf = buf.copyOfRange(start, buf.size)
                return frames
            }
            val f = buf.copyOfRange(start, start + SIZE)
            val ok = f.copyOf(SIZE - 1).sumOf { it.toInt() and 0xFF } and 0xFF == f[SIZE - 1].toInt() and 0xFF
            if (ok) frames += f
            buf = buf.copyOfRange(start + if (ok) SIZE else HEADER.size, buf.size)
        }
    }

    private fun indexOfHeader(): Int =
        (0..buf.size - HEADER.size).firstOrNull { i -> HEADER.indices.all { buf[i + it] == HEADER[it] } } ?: -1

    private companion object {
        const val SIZE = 300
        val HEADER = byteArrayOf(0x55, 0xAA.toByte(), 0xEB.toByte(), 0x90.toByte())
    }
}
