package io.github.matztam.multibmsmonitor

/** What a device tells about itself without a connection. [services] are lower-case 4-digit or full IDs. */
data class Advert(val name: String?, val services: Set<String>, val manufacturers: Set<Int>)

/**
 * Recognizes the make. Many use the same service IDs, so names and manufacturer numbers come first and
 * the bare service ID is only the last resort. A wrong guess can be corrected in the app.
 */
object Detection {
    private class Rule(val type: BmsType, names: List<String>, val service: String? = null, val manufacturers: List<Int> = emptyList()) {
        // ? = any character, * = any end, [..] = one of these
        private val names = names.map { Regex(Regex("[?*]|\\[[^]]*]|[^?*\\[]+").findAll(it).joinToString("") { m ->
            when (m.value[0]) { '?' -> "."; '*' -> ".*"; '[' -> m.value; else -> Regex.escape(m.value) }
        }, RegexOption.DOT_MATCHES_ALL) }

        fun matches(a: Advert) = (names.isEmpty() || a.name != null && names.any { it.matches(a.name) }) &&
            (service == null || service in a.services) &&
            (manufacturers.isEmpty() || manufacturers.any { it in a.manufacturers })
    }

    private val RULES = listOf(
        Rule(BmsType.DALY, listOf("DL-*", "JHB-*", "LC???S-*")),
        Rule(BmsType.ANT, listOf("ANT?BLE*")),
        Rule(BmsType.ECO_WORTHY, listOf("ECO-WORTHY 02_*")),
        Rule(BmsType.ECO_WORTHY, listOf("ECO-WORTHY*", "DCHOUSE*"), "fff0"),
        Rule(BmsType.SEPLOS, listOf("SP??B*", "SP1??B*", "XZHX*", "CSY*", "ST*"), "fff0"),
        Rule(BmsType.SEPLOS_V2, listOf("BP[0-2][0-9]*"), "ff00"),
        Rule(BmsType.RENOGY, listOf("BT-TH-*"), "ffd0"),
        Rule(BmsType.RENOGY, listOf("RNGRBP*", "RNGC*", "RNGPRO*")),
        Rule(BmsType.TDT, listOf("WTDH*", "WT???AZ*"), "fff0"),
        Rule(BmsType.TDT, listOf("HS*", "WT???BG*"), "ffe1"),
        Rule(BmsType.TDT, emptyList(), manufacturers = listOf(54976)),
        Rule(BmsType.EJ, listOf("L-12V???AH-*", "LT-12V-*", "V-12V???Ah-*", "G-[0-5][2-8]V*A[Hh]-*", "libatt*", "SV12V*")),
        Rule(BmsType.EJ, listOf("LT-12???BG-A0[0-6]*", "LT-24???B-A00[0-2]*"), manufacturers = listOf(33384, 22618)),
        Rule(BmsType.EJ, listOf("EJ*", "AG???L*"), manufacturers = listOf(21320)),
        // Redodo, LiTime, Power Queen and others have long lists of names but share the manufacturer number.
        Rule(BmsType.REDODO, emptyList(), "ffe0", listOf(0x585A)),
        Rule(BmsType.LIPOWER, emptyList(), "af30"),
        Rule(BmsType.JBD, listOf("AL??V???HF*"), "ffe0"),
        Rule(BmsType.JBD, emptyList(), "ff06"),
        Rule(BmsType.JK, emptyList(), "ffe0", listOf(0x0B65, 0x4B4A)),
        Rule(BmsType.TOPBAND, emptyList(), "ffe0", listOf(0, 0xFFFF)),
        Rule(BmsType.POWERXTREME, emptyList(), "fff0", listOf(76)),
        Rule(BmsType.JK, emptyList(), "ffe0"),
        Rule(BmsType.JBD, emptyList(), "ff00"),
        Rule(BmsType.DALY, emptyList(), "fff0"),
    )

    fun detect(a: Advert): BmsType? = RULES.firstOrNull { it.matches(a) }?.type
}
