package io.github.matztam.multibmsmonitor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs

class Item(val name: String, val state: BmsState) {
    val live get() = state.live
    /** Values of a disconnected battery stay visible but faded until new ones arrive. */
    val fresh get() = state.link == Link.Live
}

private val GAP = 14.dp
private const val STALE = 0.4f

@Composable
fun Dashboard(vm: MainViewModel, onManage: () -> Unit, openOriginal: (BmsType) -> (() -> Unit)?) = Dashboard(
    vm.current.batteries.map { Item(it.name, it.connection.state.collectAsStateWithLifecycle().value) },
    vm.bluetoothOn, onManage,
    originals = vm.current.batteries.map { it.type }.distinct().mapNotNull { t -> openOriginal(t)?.let { t.label to it } },
    header = { if (vm.profiles.size > 1) ProfileSwitch(vm.current.name, vm.profiles.map { it.name }) { vm.select(vm.profiles[it]) } },
)

/** Each battery's current on top, as large as possible. Below, a table with one column per battery. */
@Composable
fun Dashboard(
    items: List<Item>, bluetoothOn: Boolean, onManage: () -> Unit,
    originals: List<Pair<String, () -> Unit>>, header: @Composable () -> Unit = {},
) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(LocalPalette.current.ground).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val width = minOf(maxWidth, 960.dp) - 41.dp // 1 dp slack for rounding
        val label = with(LocalDensity.current) { 14.sp.toDp() * 5.5f } // grows with the label font
        val col = maxOf((width - label - GAP * items.size) / items.size, 84.dp)
        val grid = Grid(label, col, rememberScrollState(), items)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).width(width + 1.dp)) {
            header()
            Spacer(Modifier.height(20.dp))
            Notice(items, bluetoothOn)
            items.forEach { AlarmPanel(it) }
            Heroes(items, width)
            Spacer(Modifier.height(24.dp))
            if (items.size > 1) grid.Names()
            grid.Values(stringResource(R.string.voltage)) { num(it.voltage, 2) + " V" }
            grid.Values(stringResource(R.string.charge)) {
                stringResource(R.string.charge_value, num(it.remainingAh, 0), num(it.capacityAh, 0))
            }
            grid.Values(stringResource(R.string.temperature)) { l -> if (l.temps.isEmpty()) "–" else l.temps.joinToString(" / ") { num(it, 0) } + " °C" }
            grid.Values(stringResource(R.string.electronics)) { l -> l.mosTemp?.let { num(it, 0) + " °C" } ?: "–" }

            Section(stringResource(R.string.cells), stringResource(R.string.cells_note))
            grid.Cells()
            grid.Values(stringResource(R.string.difference)) { if (it.cellsMv.isEmpty()) "–" else "${it.spreadMv} mV" }
            grid.Values(stringResource(R.string.balancer)) {
                when {
                    it.balancing == null -> "–"
                    !it.balancing -> stringResource(R.string.balancer_idle)
                    it.balanceCurrent == null -> stringResource(R.string.balancer_active)
                    else -> num(abs(it.balanceCurrent), 2) + " A"
                }
            }

            Section(stringResource(R.string.condition), null)
            grid.Values(stringResource(R.string.charge_switch), { it.chargeOn == false }) { switchText(it.chargeOn) }
            grid.Values(stringResource(R.string.discharge_switch), { it.dischargeOn == false }) { switchText(it.dischargeOn) }
            grid.Values(stringResource(R.string.cycles)) { "${it.cycles ?: "–"}" }
            grid.Values(stringResource(R.string.health)) { l -> l.health?.let { "$it %" } ?: "–" }

            Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), Arrangement.SpaceBetween) {
                TextButton(onManage) { Text(stringResource(R.string.manage), style = Type.bodyStrong) }
                Column(horizontalAlignment = Alignment.End) {
                    originals.forEach { (label, open) ->
                        TextButton(open) { Text(stringResource(R.string.open_app, label), style = Type.bodyStrong) }
                    }
                }
            }
        }
    }
}

/** Up to three batteries side by side, beyond that rows of two (four on wide screens). */
@Composable
private fun Heroes(items: List<Item>, width: Dp) {
    val perRow = if (items.size <= 3) items.size else if (width > 600.dp) 4 else 2
    val gap = 18.dp
    val col = (width - gap * (perRow - 1)) / perRow
    Column(verticalArrangement = Arrangement.spacedBy(28.dp)) {
        items.chunked(perRow).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) { row.forEach { Hero(it, col) } }
        }
    }
}

@Composable
private fun Hero(item: Item, col: Dp) {
    val p = LocalPalette.current
    val live = item.live
    val dim = Modifier.alpha(if (item.fresh) 1f else STALE)
    // Derived from the column width so all batteries match and nothing is cut off.
    val size = with(LocalDensity.current) { minOf(col / 3.3f, 120.dp).toSp() }
    Column(Modifier.width(col)) {
        Text(item.name, style = Type.section, color = p.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            buildAnnotatedString {
                append(live?.let { amps(abs(it.current)) } ?: "–")
                withStyle(SpanStyle(fontSize = size * 0.45f)) { append(" A") }
            },
            dim, p.ink, style = Type.current.copy(fontSize = size, lineHeight = size * 1.12f), maxLines = 1, softWrap = false,
        )
        val (text, color) = when (item.state.link) {
            Link.Live -> when (live?.flow) {
                Flow.Charging -> "↑ " + stringResource(R.string.charging) to p.cell
                Flow.Discharging -> "↓ " + stringResource(R.string.discharging) to p.copper
                else -> stringResource(R.string.idle) to p.muted
            }
            Link.Unreachable -> stringResource(R.string.unreachable) to p.alert
            Link.Silent -> stringResource(R.string.silent) to p.alert
            Link.Unsupported -> stringResource(R.string.firmware_too_old, item.state.info?.firmware.orEmpty()) to p.alert
            else -> stringResource(R.string.connecting) to p.muted
        }
        // Three batteries leave little room, long words would break in the middle.
        Text(text, color = color, style = if (col < 140.dp) Type.bodyStrong else Type.section)
        Spacer(Modifier.height(14.dp))
        ChargeBar(live, dim)
        Text(live?.let { "${it.soc} %" } ?: "– %", dim.padding(top = 4.dp), p.ink, style = Type.soc)
        Text(live?.let { outlook(it) } ?: "", dim, p.muted, style = Type.body)
    }
}

@Composable
private fun switchText(on: Boolean?) =
    if (on == null) "–" else stringResource(if (on) R.string.allowed else R.string.blocked)

@Composable
private fun outlook(l: Live): String {
    val h = l.hoursLeft ?: return stringResource(R.string.no_current)
    return when {
        l.current < 0 -> stringResource(R.string.empty_in, duration(h))
        h < 1f / 60 -> stringResource(R.string.full)
        else -> stringResource(R.string.full_in, duration(h))
    }
}

/** Only when something needs doing; normally the screen starts with the current. */
@Composable
private fun Notice(items: List<Item>, bluetoothOn: Boolean) {
    val p = LocalPalette.current
    val lost = items.filter { it.state.link == Link.Unreachable }
    val silent = items.firstOrNull { it.state.link == Link.Silent }
    val (head, sub) = when {
        !bluetoothOn -> stringResource(R.string.bluetooth_off) to stringResource(R.string.bluetooth_off_text)
        silent != null -> stringResource(R.string.no_data_from, silent.name) to stringResource(R.string.no_data_text)
        lost.isEmpty() -> return
        else -> when (lost.size) {
            1 -> stringResource(R.string.one_silent, lost[0].name)
            items.size -> stringResource(R.string.all_silent)
            else -> stringResource(R.string.some_silent, lost.size)
        } to stringResource(R.string.silent_text)
    }
    Column(Modifier.padding(bottom = 22.dp)) {
        Text(head, style = Type.section, color = p.ink)
        Text(sub, style = Type.body, color = p.muted, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Name of the current profile; tapping it offers the others. */
@Composable
fun ProfileSwitch(current: String, names: List<String>, onSelect: (Int) -> Unit) {
    val p = LocalPalette.current
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(top = 8.dp)) {
        Row(
            Modifier.heightIn(min = 48.dp).clickable(onClickLabel = stringResource(R.string.change_profile)) { open = true },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(current, Modifier.weight(1f, fill = false), p.ink, style = Type.headline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Canvas(Modifier.padding(start = 10.dp, top = 4.dp).size(12.dp, 7.dp)) {
                drawPath(Path().apply { lineTo(size.width, 0f); lineTo(size.width / 2, size.height); close() }, p.cell)
            }
        }
        DropdownMenu(open, { open = false }, containerColor = p.panel) {
            names.forEachIndexed { i, name ->
                DropdownMenuItem(
                    { Text(name, style = if (name == current) Type.bodyStrong else Type.body, color = p.ink) },
                    { open = false; onSelect(i) },
                )
            }
        }
    }
}

@Composable
private fun AlarmPanel(item: Item) {
    val alarms = item.live?.alarms.orEmpty()
    if (alarms.isEmpty()) return
    val p = LocalPalette.current
    Column(
        Modifier.padding(bottom = 18.dp).fillMaxWidth()
            .background(p.alert, RoundedCornerShape(6.dp)).padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.warning_from, item.name), style = Type.bodyStrong, color = p.onAlert)
        val texts = stringArrayResource(R.array.alarms)
        alarms.forEach { Text(texts[it.ordinal], style = Type.body, color = p.onAlert) }
    }
}

@Composable
private fun Section(title: String, note: String?) {
    val p = LocalPalette.current
    Column(Modifier.padding(top = 30.dp, bottom = 8.dp)) {
        Text(title, style = Type.section, color = p.ink)
        if (note != null) Text(note, style = Type.body, color = p.muted)
    }
}

private class Grid(val labelWidth: Dp, val col: Dp, val scroll: ScrollState, val items: List<Item>) {

    @Composable
    fun Line(label: String, align: Alignment.Vertical, cell: @Composable (Item) -> Unit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = align) {
            Text(label, Modifier.padding(vertical = 5.dp).width(labelWidth), LocalPalette.current.muted, style = Type.body.copy(fontSize = 14.sp), maxLines = 1)
            Row(Modifier.horizontalScroll(scroll), verticalAlignment = align) {
                items.forEach { Box(Modifier.padding(start = GAP).width(col)) { cell(it) } }
            }
        }
    }

    @Composable
    fun Names() = Line("", Alignment.Top) {
        Text(
            it.name, Modifier.padding(bottom = 2.dp), LocalPalette.current.muted,
            style = Type.body.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }

    @Composable
    fun Values(label: String, alert: (Live) -> Boolean = { false }, text: @Composable (Live) -> String) {
        val p = LocalPalette.current
        Line(label, Alignment.Top) { item ->
            Text(
                item.live?.let { text(it) } ?: "–", style = Type.value,
                color = if (item.live?.let(alert) == true) p.alert else p.ink,
                modifier = Modifier.padding(vertical = 5.dp).alpha(if (item.fresh) 1f else STALE),
            )
        }
    }

    /** All batteries share one scale, so equal bars mean equal millivolts. */
    @Composable
    fun Cells() {
        val p = LocalPalette.current
        val scale = deviationScale(
            items.mapNotNull { it.live }.maxOfOrNull { l -> l.cellsMv.maxOfOrNull { abs(it - l.averageMv) } ?: 0f } ?: 0f,
        )
        val count = items.maxOf { it.live?.cellsMv?.size ?: 0 }
        repeat(count) { i ->
            Line(stringResource(R.string.cell, i + 1), Alignment.CenterVertically) { item ->
                val l = item.live
                val mv = l?.cellsMv?.getOrNull(i) ?: return@Line
                Column(Modifier.padding(vertical = 5.dp).alpha(if (item.fresh) 1f else STALE)) {
                    Text(num(mv / 1000f, 3) + " V", style = Type.value, color = p.ink)
                    val share by animateFloatAsState((mv - l.averageMv) / scale, tween(400), label = "cell")
                    Canvas(Modifier.padding(top = 3.dp).fillMaxWidth().height(8.dp)) {
                        val mid = size.width / 2
                        drawRect(p.line, Offset(0f, size.height / 2 - 0.5.dp.toPx()), Size(size.width, 1.dp.toPx()))
                        val w = abs(share.coerceIn(-1f, 1f)) * mid
                        drawRect(
                            if (share >= 0) p.cell else p.copper,
                            Offset(if (share >= 0) mid else mid - w, 0f), Size(w, size.height),
                        )
                        drawRect(p.muted, Offset(mid - 0.75.dp.toPx(), -2.dp.toPx()), Size(1.5.dp.toPx(), size.height + 4.dp.toPx()))
                    }
                }
            }
        }
        if (count > 0) Line("", Alignment.Top) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text("\u2212${num(scale, 0)}", style = Type.body.copy(fontSize = 13.sp), color = p.muted)
                Text("+${num(scale, 0)} mV", style = Type.body.copy(fontSize = 13.sp), color = p.muted)
            }
        }
    }
}

/** A battery lying on its side, filled to the charge level of the whole pack. */
@Composable
private fun ChargeBar(live: Live?, modifier: Modifier) {
    val p = LocalPalette.current
    // Animate only after the first reading, or a full battery would look empty at first.
    val level = if (live == null) 0f
    else animateFloatAsState(live.soc / 100f, tween(700), label = "level").value
    val fill = if (live != null && live.soc <= 10) p.alert else p.cell
    Canvas(modifier.fillMaxWidth().height(22.dp)) {
        val pole = Size(4.dp.toPx(), 10.dp.toPx())
        val body = Size(size.width - pole.width - 1.dp.toPx(), size.height)
        val r = CornerRadius(4.dp.toPx())
        drawRect(p.muted, Offset(size.width - pole.width, (size.height - pole.height) / 2), pole)
        drawRoundRect(p.cellEmpty, size = body, cornerRadius = r)
        clipRect(right = body.width * level) { drawRoundRect(fill, size = body, cornerRadius = r) }
    }
}
