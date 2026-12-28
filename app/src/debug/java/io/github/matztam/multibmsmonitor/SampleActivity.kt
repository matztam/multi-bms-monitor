package io.github.matztam.multibmsmonitor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/** adb shell am start -S -n io.github.matztam.multibmsmonitor/.SampleActivity --es case alarm */
class SampleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val case = intent.getStringExtra("case")
        val a = live(-45.3f, 62, listOf(3281, 3284, 3279, 3283))
        val b = live(-125.4f, 58, listOf(3262, 3271, 3240, 3268))
        fun on(name: String, l: Live) = Item(name, BmsState(Link.Live, null, l))
        val items = when (case) {
            "alarm" -> listOf(
                on(name(1), a),
                on(name(2), live(-8.2f, 7, listOf(2901, 2874, 2610, 2893)).copy(alarms = listOf(Alarm.ChargeCold, Alarm.CellLow), chargeOn = false, temps = listOf(-3f, -2f))),
            )
            "mixed" -> listOf(
                on("Daly 1", a.copy(mosTemp = null, health = null)),
                on("Daly 2", b.copy(mosTemp = 31f, health = null, balancing = true, balanceCurrent = null)),
                on("JK", live(12.4f, 71, listOf(3331, 3334, 3334, 3332))),
            )
            "silent" -> listOf(on(name(1), a), Item(name(2), BmsState(Link.Silent)))
            "unreachable" -> listOf(Item(name(1), BmsState(Link.Unreachable, null, a)), on(name(2), b))
            "connecting" -> listOf(Item(name(1), BmsState(Link.Connecting)), Item(name(2), BmsState(Link.Connecting)))
            "one" -> listOf(on(name(1), a))
            "three" -> listOf(on("Bow thruster port side", a), on(name(2), b), on(name(3), live(0f, 100, listOf(3400, 3401, 3399, 3400))))
            "five" -> List(5) { on(name(it + 1), if (it % 2 == 0) a else live(31.7f, 81, List(16) { c -> 3330 + c % 5 })) }
            else -> listOf(on(name(1), a), on(name(2), b))
        }
        setContent {
            AppTheme {
                Dashboard(items, case != "off", {}, listOf("JK" to {}), header = {
                    if (case == "mixed") ProfileSwitch("Camper", listOf("Camper", "Boat")) {}
                })
            }
        }
    }

    private fun name(n: Int) = getString(R.string.default_name, n)

    private fun live(current: Float, soc: Int, cells: List<Int>) = Live(
        cellsMv = cells, voltage = cells.sum() / 1000f, current = current, soc = soc,
        remainingAh = 2.9f * soc, capacityAh = 290f, cycles = 112, chargeOn = true, dischargeOn = true,
        temps = listOf(18f, 19f), alarms = emptyList(), balancing = false, balanceCurrent = 0f, mosTemp = 27f, health = 98,
    )
}
