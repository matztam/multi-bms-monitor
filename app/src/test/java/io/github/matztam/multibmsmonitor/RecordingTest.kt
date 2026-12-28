package io.github.matztam.multibmsmonitor

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Compares all drivers with aiobmsble (Apache-2.0, https://github.com/patman15/aiobmsble): recordings.json holds
 * the data its tests receive and what it reads from them, adverts.json what real devices broadcast.
 */
class RecordingTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun ByteArray.hex() = joinToString("") { "%02X".format(it) }
    private fun list(name: String) = JSONArray(javaClass.getResource("/$name")!!.readText()).let { a -> (0 until a.length()).map(a::getJSONObject) }
    private fun JSONObject.number(key: String) = if (isNull(key)) null else getDouble(key).toFloat()
    private fun JSONArray.numbers() = (0 until length()).map { getDouble(it).toFloat() }
    private fun JSONArray.strings() = (0 until length()).map(::getString)

    /** Answers every request with everything that was recorded; drivers pick what fits. */
    private fun play(d: Driver, frames: List<ByteArray>, asked: MutableSet<String> = mutableSetOf()): Live? {
        var live: Live? = null
        repeat(16) {
            d.request()?.let { asked += it.hex() }
            val events = frames.flatMap { f -> d.receive(f).also { e -> if (e.any { it is Event.Next }) d.request()?.let { asked += it.hex() } } }
            events.forEach { if (it is Event.Reading) live = it.live }
            if (events.isEmpty()) d.onSilence()
        }
        return live
    }

    @Test fun `reads the same as the reference`() {
        val problems = mutableListOf<String>()
        val seen = mutableSetOf<BmsType>()
        for (r in list("recordings.json")) {
            val type = BmsType.valueOf(r.getString("make").replace("ECOWORTHY", "ECO_WORTHY"))
            val id = "$type ${r.getString("source")} ${r.getString("test")}"
            val e = r.getJSONObject("expected")
            val whole = r.getJSONArray("frames").strings().map(::hex)
            // Once as recorded, once in small pieces as over a slow connection. ECO-WORTHY needs its message borders.
            val pieces = whole.flatMap { it.toList().chunked(if (type == BmsType.ECO_WORTHY) 50 else 7).map(List<Byte>::toByteArray) }
            for (frames in listOf(whole, pieces)) {
                val l = play(type.driver(r.getString("name")), frames)
                if (l == null) { problems += "$id: no reading"; continue }
                seen += type
                fun same(what: String, want: Float?, got: Float?, tolerance: Float) {
                    if (want != null && got != null && kotlin.math.abs(want - got) > tolerance) problems += "$id: $what $got instead of $want"
                }
                same("voltage", e.number("voltage"), l.voltage, 0.0051f)
                same("current", e.number("current"), l.current, 0.0051f)
                same("soc", e.number("battery_level"), l.soc.toFloat(), 1f)
                same("remaining", e.number("cycle_charge"), l.remainingAh, 0.011f)
                same("capacity", e.number("design_capacity"), l.capacityAh, 1f)
                same("cycles", e.number("cycles"), l.cycles?.toFloat(), 1f)
                same("health", e.number("battery_health"), l.health?.toFloat(), 1f)
                if (e.getJSONArray("cells").numbers().map { it.toInt() } != l.cellsMv) problems += "$id: cells ${l.cellsMv} instead of ${e.getJSONArray("cells")}"
                val temps = e.getJSONArray("temps").numbers()
                (l.temps + listOfNotNull(l.mosTemp)).forEach { t ->
                    if (temps.none { kotlin.math.abs(it - t) < 0.11f }) problems += "$id: temperature $t not in $temps"
                }
                for ((key, got) in listOf("charge_mosfet" to l.chargeOn, "discharge_mosfet" to l.dischargeOn))
                    if (!e.isNull(key) && got != null && e.getBoolean(key) != got) problems += "$id: $key $got"
                if (!e.optBoolean("problem") && l.alarms.isNotEmpty()) problems += "$id: warning ${l.alarms} for ${e.opt("problem_code")}"
                if (e.optBoolean("problem") && l.alarms.isEmpty()) problems += "$id: no warning for ${"%X".format(e.getLong("problem_code"))}"
            }
        }
        assertTrue(problems.distinct().joinToString("\n", "\n"), problems.isEmpty())
        assertEquals(BmsType.entries.toSet() - BmsType.DALY, seen) // Daly is covered by DriverTest
    }

    @Test fun `recognizes recorded devices`() {
        val types = mapOf(
            "jikong" to BmsType.JK, "jbd" to BmsType.JBD, "aces" to BmsType.JBD, "eleksol" to BmsType.JBD, "daly" to BmsType.DALY,
            "redodo" to BmsType.REDODO, "topband" to BmsType.TOPBAND, "pwrxtreme" to BmsType.POWERXTREME,
            "lipower" to BmsType.LIPOWER, "ej" to BmsType.EJ, "ejpro" to BmsType.EJ, "ag" to BmsType.EJ, "ant" to BmsType.ANT,
            "ant_leg" to BmsType.ANT, "seplos" to BmsType.SEPLOS, "seplos_v2" to BmsType.SEPLOS_V2,
            "ecoworthy" to BmsType.ECO_WORTHY, "tdt" to BmsType.TDT, "renogy" to BmsType.RENOGY, "renogy_pro" to BmsType.RENOGY,
        )
        val wrong = list("adverts.json").mapNotNull { a ->
            val want = types[a.optString("type").removeSuffix("_bms")] ?: return@mapNotNull null
            val services = a.getJSONArray("services").strings().map { uuid(it).short() }.toSet()
            val name = if (a.isNull("name")) null else a.getString("name")
            val got = Detection.detect(Advert(name, services, a.getJSONArray("makers").numbers().map { it.toInt() }.toSet()))
            if (got == want) null else "$name $services ${a.getJSONArray("makers")}: $got instead of $want"
        }
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
    }

    /** Every command a driver can send is listed here, so that none that changes something can slip in. */
    @Test fun `only sends known read commands`() {
        val allowed = Regex(
            "AA5590EB9[67]0{28}1[01]|DDA50[345]00FFF[BCD]77|(D2|81)03.{12}|000004011355AA17|3C(423A53|483A53|493A57)(54|41)3E|" +
                "(22|0B|08|38|BA)030400.{8}|3A3030303235303030304530337E|3A3030313033313030304530357E|7EA1010000BE1855AA55|" +
                "DBDB00000000|..0[14](2000|2200|1100).{8}|7E1000465100003A7F0D|7E10004661000100F7C10D|" +
                "FF0802000B0100(64|14)01F{14}(002D|65EF)|(7E|1E)000103008C.{8}0D|(7E|1E)000103008D.{8}0D|(7E|1E)0001030092.{8}0D|" +
                "300313(B2|88|EC|F0).{8}",
        )
        val recordings = list("recordings.json")
        for (type in BmsType.entries) {
            val asked = mutableSetOf<String>()
            play(type.driver(""), emptyList(), asked)
            recordings.filter { it.getString("make").replace("ECOWORTHY", "ECO_WORTHY") == type.name }.forEach { r ->
                play(type.driver(r.getString("name")), r.getJSONArray("frames").strings().map(::hex), asked)
            }
            asked.forEach { assertTrue("$type sends $it", allowed.matches(it)) }
        }
    }

    @Test fun `asks exactly like the reference`() {
        fun asked(type: BmsType, name: String = "") = mutableSetOf<String>().also { a ->
            play(type.driver(name), emptyList(), a)
            list("recordings.json").filter { it.getString("make") == type.name }.forEach { r ->
                play(type.driver(r.getString("name")), r.getJSONArray("frames").strings().map(::hex), a)
            }
        }
        fun check(type: BmsType, vararg commands: String) = assertTrue("$type: ${asked(type)}", asked(type).containsAll(commands.toList()))
        check(BmsType.LIPOWER, "220304000008426F", "0B03040000084596", "08030400000845A5", "3803040000084055", "BA03040000085E77")
        check(BmsType.SEPLOS, "00042000001A7BD0", "000122000050379F", "01041100001A74FD")
        check(BmsType.SEPLOS_V2, "7E1000465100003A7F0D", "7E10004661000100F7C10D")
        check(BmsType.TDT, "7E000103009200009F220D", "7E000103008C000099420D", "7E000103008D000059130D", "1E000103008C0000B1440D")
        check(BmsType.RENOGY, "300313B20007A48A", "300313880022455C", "300313EC0008855C")
        check(BmsType.ANT, "7EA1010000BE1855AA55", "DBDB00000000")
    }

    @Test fun `answers nobody asked for do not cause more requests`() {
        for (r in list("recordings.json").filter { it.getString("make") in listOf("TDT", "RENOGY", "SEPLOS", "REDODO") }) {
            val d = BmsType.valueOf(r.getString("make")).driver(r.getString("name"))
            val frames = r.getJSONArray("frames").strings().map(::hex)
            play(d, frames)
            repeat(3) { frames.forEach(d::receive) } // completes the reading that was under way
            assertTrue(frames.none { f -> d.receive(f).any { it is Event.Next } })
        }
    }

    @Test fun `ANT takes the direction from its state`() {
        val r = list("recordings.json").first { it.getString("source") == "ant_bms" && it.getString("test").startsWith("test_update") }
        val f = hex(r.getJSONArray("frames").strings().joinToString(""))
        fun current(state: Int): Float {
            val g = f.clone().also { it[7] = state.toByte() }
            val c = crcModbus(g, 1, g.size - 4)
            g[g.size - 4] = c.toByte(); g[g.size - 3] = (c shr 8).toByte()
            return play(AntDriver(), listOf(g))!!.current
        }
        assertEquals(2.1f, current(2), 0.01f)
        assertEquals(-2.1f, current(3), 0.01f)
    }
}
