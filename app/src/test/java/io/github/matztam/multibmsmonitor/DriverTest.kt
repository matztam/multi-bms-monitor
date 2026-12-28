package io.github.matztam.multibmsmonitor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the drivers against simulated BMS that answer with recorded frames (see frames.txt). */
class DriverTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { "%02X".format(it) }
    private fun frames(name: String) = javaClass.getResource("/frames.txt")!!.readText().lines()
        .map { it.split(" ") }.filter { it[0] == name }.associate { it[1] to hex(it[2]) }.also { check(it.isNotEmpty()) }

    private class Result(val live: List<Live>, val info: Info?, val asked: List<String>)

    /** Plays [steps] requests; a request missing in [answers] counts as silence. */
    private fun play(d: Driver, answers: Map<String, ByteArray>, steps: Int, chunk: Int = 20): Result {
        val live = mutableListOf<Live>()
        val asked = mutableListOf<String>()
        var info: Info? = null
        repeat(steps) {
            val command = d.request()!!.hex()
            asked += command
            val events = answers[command]?.toList()?.chunked(chunk)?.flatMap { d.receive(it.toByteArray()) }.orEmpty()
            events.forEach {
                if (it is Event.Reading) live += it.live
                if (it is Event.Device) info = it.info
            }
            if (events.none { it is Event.Next }) d.onSilence()
        }
        return Result(live, info, asked)
    }

    @Test fun `JBD end to end`() {
        for (chunk in listOf(1, 20, 200)) {
            val r = play(JbdDriver(), frames("jbd"), 9, chunk)
            assertEquals(4, r.live.size)
            val l = r.live.last()
            assertEquals(listOf(3430, 3425, 3432, 3417), l.cellsMv)
            assertEquals(15.6f, l.voltage, 0.001f)
            assertEquals(-2.87f, l.current, 0.001f)
            assertEquals(Flow.Discharging, l.flow)
            assertEquals(100, l.soc)
            assertEquals(4.98f, l.remainingAh, 0.001f)
            assertEquals(5f, l.capacityAh, 0.001f)
            assertEquals(42, l.cycles)
            assertEquals(listOf(22.4f, 22.3f, 21.7f), l.temps)
            assertTrue(l.chargeOn!! && l.dischargeOn!! && l.alarms.isEmpty() && !l.balancing!!)
            assertNull(l.health)
            assertEquals(Info("0123456789", "8.0"), r.info)
        }
    }

    @Test fun `JBD for very large currents counts in tenths`() {
        val l = play(JbdDriver(), frames("jbd-large"), 3).live.single()
        assertEquals(-5.8f, l.current, 0.001f)
        assertEquals(471.9f, l.remainingAh, 0.01f)
        assertEquals(628f, l.capacityAh, 0.01f)
        assertEquals(72, l.soc)
        assertEquals(listOf(19.9f, 18.1f, 18.2f), l.temps)
    }

    @Test fun `JBD without a name still delivers values`() {
        val silent = frames("jbd") - "DDA50500FFFB77"
        assertTrue(play(JbdDriver(), silent, 10).live.size >= 4)
        val refusing = silent + ("DDA50500FFFB77" to hex("DD058000FF8077"))
        assertTrue(play(JbdDriver(), refusing, 10).live.size >= 4)
    }

    @Test fun `JBD survives noise, cut and corrupt frames`() {
        val good = frames("jbd")
        val d = JbdDriver()
        assertTrue(d.receive(hex("DD0300")).isEmpty())
        d.onSilence()
        val corrupt = good["DDA50300FFFD77"]!!.clone().also { it[6] = 9 }
        assertTrue(d.receive(corrupt).isEmpty())
        d.onSilence()
        // Something else in front, including a wrong start byte.
        assertEquals(1, d.receive(hex("0D0ADD77") + good["DDA50300FFFD77"]!!).size)
    }

    @Test fun `JBD warnings`() {
        val o = frames("jbd")["DDA50300FFFD77"]!!.copyOfRange(4, 33)
        o[16] = 0x04 // bit 10
        o[17] = 0x21 // bits 0 and 5
        assertEquals(listOf(Alarm.CellHigh, Alarm.ChargeCold, Alarm.ShortCircuit), JbdDriver.parse(o, ByteArray(8)).alarms)
    }

    @Test fun `Daly end to end`() {
        for (chunk in listOf(1, 20, 200)) {
            val r = play(DalyDriver(), frames("daly"), 8, chunk)
            val l = r.live.last()
            assertEquals(listOf(4127, 4137, 4147, 4157), l.cellsMv)
            assertEquals(14f, l.voltage, 0.001f)
            assertEquals(3f, l.current, 0.001f)
            assertEquals(Flow.Charging, l.flow)
            assertEquals(90, l.soc)
            assertEquals(345.6f, l.remainingAh, 0.01f)
            assertEquals(384f, l.capacityAh, 0.01f) // estimated, the settings were not recorded
            assertEquals(57, l.cycles)
            assertEquals(listOf(20f, 21f, 22f, 23f), l.temps)
            assertEquals(38f, l.mosTemp!!, 0.01f)
            assertFalse(l.chargeOn!!)
            assertTrue(l.dischargeOn!! && l.balancing!! && l.alarms.isEmpty())
            assertEquals(Info("H2.0_103R_309F9F", "11_240123_K00T"), r.info)
        }
    }

    @Test fun `Daly uses the rated capacity from the settings`() {
        val data = bytes(0xD2, 3, 82, 0x0B, 0x54) + ByteArray(80) // 290.0 Ah
        val crc = crcModbus(data, 0, data.size)
        val request = DalyDriver.command(0xD2, 0x80, 41).hex()
        val r = play(DalyDriver(), frames("daly") + (request to data + bytes(crc and 0xFF, crc shr 8)), 8)
        assertEquals(290f, r.live.last().capacityAh, 0.01f)
    }

    @Test fun `newer Daly is found after the first question stays unanswered`() {
        val r = play(DalyDriver(), frames("daly-new"), 8)
        val l = r.live.last()
        assertEquals(listOf(3281, 3216, 3235, 3284), l.cellsMv)
        assertEquals(13f, l.voltage, 0.001f)
        assertEquals(-0.8f, l.current, 0.001f)
        assertEquals(11, l.soc)
        assertEquals(20.1f, l.remainingAh, 0.01f)
        assertTrue(l.temps.isEmpty()) // both sensors report "not connected"
        assertTrue(l.chargeOn!! && l.dischargeOn!! && l.alarms.isEmpty())
        assertEquals("DL_HKMS_3.2.E", r.info!!.model)
    }

    @Test fun `Daly warnings`() {
        val d = frames("daly")["D2030000003ED7B9"]!!.copyOfRange(3, 127)
        fun set(register: Int, v: Int) { d[register * 2] = (v shr 8).toByte(); d[register * 2 + 1] = v.toByte() }
        set(58, 0b11) // cell voltage high, both levels
        set(59, 0x10) // charge level high: not a warning
        set(60, 1 shl 9)
        set(61, (1 shl 11) or 4) // battery full: not a warning; short circuit
        assertEquals(listOf(Alarm.CellHigh, Alarm.SenseWire, Alarm.ShortCircuit), DalyDriver.parse(d, null, null).alarms)
    }

    @Test fun `every warning has a text in both languages`() {
        for (dir in listOf("values", "values-de")) {
            val xml = File("src/main/res/$dir/strings.xml").readText()
            val alarms = xml.substringAfter("name=\"alarms\"").substringBefore("</string-array>")
            assertEquals(dir, Alarm.entries.size, Regex("<item>").findAll(alarms).count())
        }
    }
}
