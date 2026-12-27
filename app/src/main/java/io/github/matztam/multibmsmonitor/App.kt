package io.github.matztam.multibmsmonitor

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun App(vm: MainViewModel, permitted: Boolean, onAskPermission: () -> Unit, onOpenOriginal: (() -> Unit)?) {
    var managing by rememberSaveable { mutableStateOf(vm.batteries.isEmpty()) }
    when {
        !permitted && (Build.VERSION.SDK_INT >= 31 || vm.batteries.isEmpty()) -> Page { AskPermission(onAskPermission) }
        managing || vm.batteries.isEmpty() -> Manage(vm, permitted, onAskPermission) { managing = false }
        else -> Dashboard(vm, { managing = true }, onOpenOriginal)
    }
}

@Composable
private fun AskPermission(onAsk: () -> Unit) {
    val viaLocation = Build.VERSION.SDK_INT < 31
    val title = stringResource(if (viaLocation) R.string.allow_location else R.string.allow_bluetooth)
    Text(title, style = Type.headline, color = LocalPalette.current.ink)
    Spacer(Modifier.height(8.dp))
    Text(
        stringResource(if (viaLocation) R.string.allow_location_text else R.string.allow_bluetooth_text),
        style = Type.body, color = LocalPalette.current.muted,
    )
    Spacer(Modifier.height(20.dp))
    Button(onAsk) { Text(title, style = Type.bodyStrong) }
}

@Composable
private fun Page(content: @Composable () -> Unit) = Column(
    Modifier.fillMaxSize().background(LocalPalette.current.ground).safeDrawingPadding()
        .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
) { content() }

@Composable
private fun Manage(vm: MainViewModel, permitted: Boolean, onAskPermission: () -> Unit, onDone: () -> Unit) {
    val p = LocalPalette.current
    var editing by remember { mutableStateOf<Battery?>(null) }
    BackHandler(vm.batteries.isNotEmpty(), onDone)
    DisposableEffect(permitted) {
        vm.setScan(permitted)
        onDispose { vm.setScan(false) }
    }
    Page {
        Text(stringResource(R.string.manage), style = Type.headline, color = p.ink)
        vm.batteries.forEach { b ->
            val info = b.connection.state.collectAsStateWithLifecycle().value.info
            Entry(b.name, b.serial + (info?.let { "\n" + stringResource(R.string.model_firmware, it.model, it.firmware) } ?: ""), stringResource(R.string.edit)) { editing = b }
        }
        if (vm.batteries.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Button(onDone) { Text(stringResource(R.string.show_values), style = Type.bodyStrong) }
        }

        Spacer(Modifier.height(32.dp))
        if (!permitted) return@Page AskPermission(onAskPermission)
        Text(stringResource(R.string.nearby), style = Type.section, color = p.ink)
        val new = vm.found.filter { f -> vm.batteries.none { it.address == f.address } }
        new.forEach { f -> Entry(f.serial, stringResource(R.string.signal, num(f.rssi.toFloat(), 0)), stringResource(R.string.add)) { vm.add(f) } }
        Spacer(Modifier.height(12.dp))
        Text(
            if (!vm.bluetoothOn) stringResource(R.string.scan_bluetooth_off)
            else if (vm.locationMissing) stringResource(R.string.scan_location_off)
            else stringResource(R.string.scan_running),
            style = Type.body, color = p.muted,
        )
    }
    editing?.let { b -> EditDialog(b, vm) { editing = null } }
}

@Composable
private fun Entry(title: String, detail: String, action: String, onAction: () -> Unit) {
    val p = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.value, color = p.ink)
            Text(detail, style = Type.body, color = p.muted)
        }
        TextButton(onAction) { Text(action, style = Type.bodyStrong) }
    }
    HorizontalDivider(Modifier.padding(top = 12.dp), color = p.line)
}

@Composable
private fun EditDialog(b: Battery, vm: MainViewModel, onClose: () -> Unit) {
    var name by remember { mutableStateOf(b.name) }
    AlertDialog(
        onDismissRequest = onClose,
        shape = RoundedCornerShape(12.dp),
        title = { Text(b.serial, style = Type.section) },
        text = {
            OutlinedTextField(
                name, { name = it }, singleLine = true, textStyle = Type.value,
                label = { Text(stringResource(R.string.name_label), style = Type.body) },
            )
        },
        confirmButton = {
            TextButton({ vm.rename(b, name); onClose() }) { Text(stringResource(R.string.save), style = Type.bodyStrong) }
        },
        dismissButton = {
            TextButton({ vm.remove(b); onClose() }) {
                Text(stringResource(R.string.remove), style = Type.bodyStrong, color = LocalPalette.current.alert)
            }
        },
    )
}
