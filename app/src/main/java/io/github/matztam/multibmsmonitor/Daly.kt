package io.github.matztam.multibmsmonitor

/**
 * Daly BMS, taken from com.inuker.bluetooth.daliy 4.0.52. Not tested with real hardware.
 * Modbus-like: a read request names a first register and a count, the reply only repeats the length.
 * Newer models answer to another address and use another register layout, so both are tried.
 */
class DalyDriver : Driver() {
    override val channels = listOf(Channel("fff0", "fff1", "fff2"))

    private enum class Query(val address: Int, val reply: Int, val first: Int, val count: Int) {
        Main(0xD2, 0xD2, 0x00, 62),
        SwitchTemp(0xD2, 0xD2, 0x3E, 9),
        Settings(0xD2, 0xD2, 0x80, 41),
        Version(0xD2, 0xD2, 0xA9, 32),
        NewMain(0x81, 0x51, 0x00, 64),
        NewMore(0x81, 0x51, 0x41, 62),
        NewVersion(0x81, 0x51, 0x178, 74),
    }

    private var buffer = ByteArray(0)
    private var asked = Query.Main
    private var answered = false
    /** Asked once after the first reading; dropped if the BMS does not answer. */
    private val once = mutableListOf(Query.Version, Query.Settings)
    private var switchTempWorks = true
    private var switchTemp: Float? = null
    private var ratedAh: Float? = null
    private var newMain: ByteArray? = null

    override fun request() = command(asked.address, asked.first, asked.count)

    override fun onSilence() {
        buffer = ByteArray(0)
        when (asked) {
            Query.Main -> if (!answered) asked = Query.NewMain
            Query.NewMain -> if (!answered) asked = Query.Main
            Query.NewMore -> asked = Query.NewMain
            Query.SwitchTemp -> { switchTempWorks = false; asked = Query.Main }
            Query.Version, Query.Settings -> { once -= asked; asked = Query.Main }
            Query.NewVersion -> { once.clear(); asked = Query.NewMain }
        }
    }

    override fun receive(chunk: ByteArray): List<Event> {
        buffer += chunk
        val events = mutableListOf<Event>()
        while (true) events += onReply(nextReply() ?: return events)
    }

    /** Data part of the next reply that fits the current question. */
    private fun nextReply(): ByteArray? {
        while (buffer.size >= 3) {
            val length = asked.count * 2
            if (buffer.u8(0) == asked.reply && buffer.u8(1) == READ && buffer.u8(2) == length) {
                val end = 3 + length
                if (buffer.size < end + 2) return null
                if (buffer.u16(end) == crcModbus(buffer, 0, end)) {
                    val data = buffer.copyOfRange(3, end)
                    buffer = buffer.copyOfRange(end + 2, buffer.size)
                    return data
                }
            }
            buffer = buffer.copyOfRange(1, buffer.size)
        }
        return null
    }

    private fun onReply(d: ByteArray): List<Event> = when (asked) {
        Query.Main -> {
            answered = true
            asked = once.firstOrNull() ?: if (switchTempWorks) Query.SwitchTemp else Query.Main
            listOf(Event.Reading(parse(d, ratedAh, switchTemp)), Event.Next(if (asked == Query.Main) POLL_MS else 0))
        }
        Query.SwitchTemp -> {
            val raw = d.u16be(8)
            if (raw == 0 || raw == 0xFFFF) switchTempWorks = false else switchTemp = raw - 40f
            asked = Query.Main
            listOf(Event.Next(POLL_MS))
        }
        Query.Settings -> {
            ratedAh = d.u16be(0).takeIf { it in 1..0xFFFE }?.let { it / 10f }
            once -= asked
            asked = Query.Main
            listOf(Event.Next(0))
        }
        Query.Version -> {
            once -= asked
            asked = Query.Main
            // The software version is stored back to front, like "T00K_321042_11".
            listOf(Event.Device(Info(d.text(16, 16), d.text(0, 16).reversed())), Event.Next(0))
        }
        Query.NewMain -> {
            answered = true
            newMain = d
            asked = Query.NewMore
            listOf(Event.Next(0))
        }
        Query.NewMore -> {
            asked = if (once.isEmpty()) Query.NewMain else Query.NewVersion
            listOf(Event.Reading(parseNew(newMain!!, d)), Event.Next(if (once.isEmpty()) POLL_MS else 0))
        }
        Query.NewVersion -> {
            once.clear()
            asked = Query.NewMain
            listOf(Event.Device(Info(d.text(28, 14), d.text(0, 28))), Event.Next(0))
        }
    }

    companion object {
        private const val READ = 3

        // Registers 58 to 61. Pairs are warning and protection level of the same cause.
        private val ALARMS = listOf(
            // 58
            *Alarm.VOLTAGE.toTypedArray(), *Alarm.TEMPERATURE.toTypedArray(),
            // 59; a high charge level is nothing to warn about
            Alarm.ChargeCurrent, Alarm.ChargeCurrent, Alarm.DischargeCurrent, Alarm.DischargeCurrent,
            null, null, Alarm.SocLow, Alarm.SocLow,
            Alarm.CellSpread, Alarm.CellSpread, Alarm.TempSpread, Alarm.TempSpread,
            Alarm.Unknown, Alarm.Unknown, Alarm.Unknown, Alarm.Unknown,
            // 60
            Alarm.ChargeSwitchHot, Alarm.DischargeSwitchHot, Alarm.TempSensor, Alarm.TempSensor,
            Alarm.ChargeSwitch, Alarm.DischargeSwitch, Alarm.ChargeSwitch, Alarm.DischargeSwitch,
            Alarm.MeasuringChip, Alarm.SenseWire, Alarm.TempSensor, Alarm.InternalFault,
            Alarm.InternalFault, Alarm.Precharge, Alarm.Communication, Alarm.Communication,
            // 61; charging cabinet offline, balancing not needed and battery full are no warnings
            Alarm.CurrentSensor, Alarm.InternalFault, Alarm.ShortCircuit, Alarm.ChargeBlockedLow,
            Alarm.SwitchedOff, null, Alarm.ThermalRunaway, Alarm.Heating,
            Alarm.Communication, null, Alarm.VoltageAbnormal, null,
            null, null, null, null,
        )

        /** Function 03 = read. Writing would be 06 or 10, which this app never sends. */
        fun command(address: Int, first: Int, count: Int) = modbusRead(address, READ, first, count)

        private fun ByteArray.reg(i: Int) = u16be(i * 2)

        /** Offset 40; unused sensors read 0, 255 or 65535. */
        private fun ByteArray.temps(first: Int, count: Int) =
            (0 until count.coerceAtMost(8)).map { reg(first + it) }.filter { it in 1..254 }.map { it - 40f }

        fun parse(d: ByteArray, ratedAh: Float?, switchTemp: Float?): Live {
            val soc = d.reg(42) / 10f
            val remaining = d.reg(48) / 10f
            return Live(
                cellsMv = (0 until d.reg(49).coerceAtMost(32)).map { d.reg(it) },
                voltage = d.reg(40) / 10f,
                current = (d.reg(41) - 30000) / 10f,
                soc = soc.toInt(),
                remainingAh = remaining,
                capacityAh = ratedAh ?: estimateCapacity(remaining, soc),
                cycles = d.reg(51),
                chargeOn = d.reg(53) != 0,
                dischargeOn = d.reg(54) != 0,
                temps = d.temps(32, d.reg(50)),
                alarms = Alarm.fromBits((0..3).fold(0L) { a, i -> a or (d.reg(58 + i).toLong() shl (16 * i)) }, ALARMS),
                balancing = d.reg(52) != 0,
                mosTemp = switchTemp,
            )
        }

        fun parseNew(d: ByteArray, more: ByteArray): Live {
            val soc = d.reg(58) / 10f
            val remaining = more.reg(10) / 10f
            return Live(
                cellsMv = (0 until d.reg(60).coerceAtMost(48)).map { d.reg(it) },
                voltage = d.reg(56) / 10f,
                current = (d.reg(57) - 30000) / 10f,
                soc = soc.toInt(),
                remainingAh = remaining,
                capacityAh = estimateCapacity(remaining, soc),
                cycles = more.reg(11),
                chargeOn = more.reg(17) != 0,
                dischargeOn = more.reg(18) != 0,
                temps = d.temps(48, d.reg(61)),
                // The meaning of the single bits is not known for this layout.
                alarms = if (more.reg(44) != 0 || more.reg(45) != 0) listOf(Alarm.Unknown) else emptyList(),
                balancing = more.reg(12) != 0,
            )
        }

    }
}
