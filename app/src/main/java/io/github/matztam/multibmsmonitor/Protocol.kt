package io.github.matztam.multibmsmonitor

/**
 * JK BMS protocol "JK02 32S" (firmware 11.x and later), checked against com.jktech.bms 6.4.10.
 * This app only ever sends the two read commands below and never writes settings.
 */
object Protocol {
    val READ_INFO = command(0x97)
    val READ_LIVE = command(0x96)

    const val TYPE_LIVE = 2
    const val TYPE_INFO = 3

    private fun command(code: Int): ByteArray {
        val b = ByteArray(20)
        byteArrayOf(0xAA.toByte(), 0x55, 0x90.toByte(), 0xEB.toByte(), code.toByte()).copyInto(b)
        b[19] = b.sum().toByte()
        return b
    }

    /** Set bits of the alarm field; their texts are in R.array.alarms. */
    fun alarms(bits: Long): List<Int> = (0 until 32).filter { bits shr it and 1L == 1L }

    fun parseInfo(f: ByteArray) = Info(
        model = f.text(6, 16),
        hardware = f.text(22, 8),
        firmware = f.text(30, 8),
        serial = f.text(46, 16),
    )

    fun parseLive(f: ByteArray): Live {
        val o = 6 // payload starts after header, type and counter
        val mask = f.u32(o + 64)
        val temps = buildList {
            // The bit fields from 282 on tell which sensors are present.
            if (f.bit(o + 282, 5)) add(f.s16(o + 156))
            if (f.bit(o + 282, 6)) add(f.s16(o + 158))
            if (f.bit(o + 288, 3)) add(f.s16(o + 248))
            if (f.bit(o + 288, 4)) add(f.s16(o + 250))
            if (f.bit(o + 288, 5)) add(f.s16(o + 252))
        }.filter { it != -2000 }.map { it / 10f }
        return Live(
            cellsMv = (0 until 32).filter { mask shr it and 1L == 1L }.map { f.u16(o + it * 2) },
            voltage = f.u32(o + 144) / 1000f,
            current = f.u32(o + 152).toInt() / 1000f,
            temps = temps,
            mosTemp = f.s16(o + 138) / 10f,
            alarms = alarms(f.u32(o + 160)),
            balanceCurrent = f.s16(o + 164) / 1000f,
            balancing = f.u8(o + 166) != 0,
            soc = f.u8(o + 167),
            remainingAh = f.u32(o + 168) / 1000f,
            capacityAh = f.u32(o + 172) / 1000f,
            cycles = f.u32(o + 176).toInt(),
            health = f.u8(o + 184),
            chargeOn = f.u8(o + 192) != 0,
            dischargeOn = f.u8(o + 193) != 0,
        )
    }

    private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xFF
    private fun ByteArray.u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    private fun ByteArray.s16(i: Int) = u16(i).toShort().toInt()
    private fun ByteArray.u32(i: Int) = u16(i).toLong() or (u16(i + 2).toLong() shl 16)
    private fun ByteArray.bit(i: Int, bit: Int) = u8(i) shr bit and 1 == 1
    private fun ByteArray.text(i: Int, len: Int) =
        String(this, i, len, Charsets.ISO_8859_1).substringBefore('\u0000').trim()
}

data class Info(val model: String, val hardware: String, val firmware: String, val serial: String) {
    /** Older firmware (below 11) uses a different layout and would show wrong values. */
    val supported get() = (firmware.substringBefore('.').toIntOrNull() ?: 0) >= 11
}

enum class Flow { Charging, Discharging, Idle }

data class Live(
    val cellsMv: List<Int>,
    val voltage: Float,
    /** Positive = charging, negative = discharging. */
    val current: Float,
    val temps: List<Float>,
    val mosTemp: Float,
    val alarms: List<Int>,
    val balanceCurrent: Float,
    val balancing: Boolean,
    val soc: Int,
    val remainingAh: Float,
    val capacityAh: Float,
    val cycles: Int,
    val health: Int,
    val chargeOn: Boolean,
    val dischargeOn: Boolean,
) {
    val flow get() = when {
        current >= IDLE_A -> Flow.Charging
        current <= -IDLE_A -> Flow.Discharging
        else -> Flow.Idle
    }
    val averageMv get() = if (cellsMv.isEmpty()) 0f else cellsMv.average().toFloat()
    val spreadMv get() = if (cellsMv.isEmpty()) 0 else cellsMv.max() - cellsMv.min()

    /** Hours until full (charging) or empty (discharging); null when idle. */
    val hoursLeft: Float?
        get() = when {
            current >= IDLE_A -> (capacityAh - remainingAh).coerceAtLeast(0f) / current
            current <= -IDLE_A -> remainingAh / -current
            else -> null
        }

    companion object {
        const val IDLE_A = 0.05f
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
