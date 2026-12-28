package io.github.matztam.multibmsmonitor

import java.util.Locale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** live_a and live_b are real frames captured from two JK BMS (firmware 11.55 and 19.07). */
class ProtocolTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun frame(n: String) = hex(javaClass.getResource("/live_$n.hex")!!.readText().trim())
    private fun ByteArray.sealed() = also { it[299] = it.copyOf(299).sum().toByte() }

    @Test fun `read commands match the original app`() {
        assertArrayEquals(hex("AA5590EB96000000000000000000000000000010"), JkDriver.READ_LIVE)
        assertArrayEquals(hex("AA5590EB97000000000000000000000000000011"), JkDriver.READ_INFO)
    }

    @Test fun `parses a real frame`() {
        val a = JkDriver.parseLive(frame("a"))
        assertEquals(listOf(3331, 3334, 3334, 3332), a.cellsMv)
        assertEquals(13.331f, a.voltage, 0.0005f)
        assertEquals(0.588f, a.current, 0.0005f)
        assertEquals(listOf(12.6f, 12.6f), a.temps)
        assertEquals(14.9f, a.mosTemp!!, 0.01f)
        assertEquals(100, a.soc)
        assertEquals(289.431f, a.remainingAh, 0.001f)
        assertEquals(290f, a.capacityAh, 0.001f)
        assertEquals(11, a.cycles)
        assertEquals(3, a.spreadMv)
        assertTrue(a.chargeOn!! && a.dischargeOn!! && a.alarms.isEmpty() && !a.balancing!!)
        val b = JkDriver.parseLive(frame("b"))
        assertEquals(99, b.soc)
        assertEquals(listOf(11.9f, 12.0f), b.temps)
    }

    @Test fun `discharging, frost and alarms`() {
        val f = frame("a")
        hex("60F0FFFF").copyInto(f, 6 + 152) // -4000 mA
        hex("CEFF").copyInto(f, 6 + 156) // -5.0 degrees
        hex("10080000").copyInto(f, 6 + 160) // bits 4 and 11
        val l = JkDriver.parseLive(f)
        assertEquals(-4f, l.current, 0.0001f)
        assertEquals(Flow.Discharging, l.flow)
        assertEquals(289.431f / 4, l.hoursLeft!!, 0.01f)
        assertEquals(-5f, l.temps[0], 0.01f)
        assertEquals(listOf(Alarm.CellHigh, Alarm.CellLow), l.alarms)
        assertNull(l.copy(current = 0.02f).hoursLeft)
    }

    @Test fun `frames from chunks of any size`() {
        val stream = hex("41540D0A") + frame("a") + JkDriver.READ_LIVE + frame("b")
        for (size in listOf(1, 3, 20, 128, 244, 1000)) {
            val asm = FrameAssembler()
            val out = stream.toList().chunked(size).flatMap { asm.add(it.toByteArray()) }
            assertEquals("chunk size $size", 2, out.size)
            assertArrayEquals(frame("b"), out[1])
        }
    }

    @Test fun `drops a corrupt frame and recovers`() {
        val broken = frame("a").also { it[50] = (it[50] + 1).toByte() }
        val out = FrameAssembler().run { add(broken) + add(frame("a").copyOf(120)) + add(frame("b")) }
        assertEquals(1, out.size)
        assertArrayEquals(frame("b"), out[0])
    }

    @Test fun `cell scale keeps small differences small`() {
        assertEquals(listOf(50f, 50f, 50f, 100f, 500f, 800f), listOf(0f, 3f, 50f, 51f, 210f, 800f).map(::deviationScale))
    }

    @Test fun `detects old firmware`() {
        fun info(fw: String) = JkDriver.parseInfo(ByteArray(300).also { fw.toByteArray().copyInto(it, 30) }.sealed())
        assertTrue(info("11.55").supported)
        assertTrue(info("19.07").supported)
        assertFalse(info("10.09").supported)
        assertFalse(info("").supported)
    }

    @Test fun `formats numbers per language`() {
        assertEquals("0,0", num(-0.04f, 1, Locale.GERMANY))
        assertEquals("\u22124,20", num(-4.2f, 2, Locale.GERMANY))
        assertEquals(listOf("2,16", "10,0", "45,3", "100", "187"), listOf(2.16f, 9.996f, 45.31f, 99.96f, 187.4f).map { amps(it, Locale.GERMANY) })
        assertEquals("45.3", amps(45.31f, Locale.US))
    }
}
