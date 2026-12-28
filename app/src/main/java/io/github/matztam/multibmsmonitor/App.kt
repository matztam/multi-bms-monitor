package io.github.matztam.multibmsmonitor

import android.content.Intent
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun App(vm: MainViewModel, permitted: Boolean, onAskPermission: () -> Unit, openOriginal: (BmsType) -> (() -> Unit)?) {
    var managing by rememberSaveable { mutableStateOf(vm.current.batteries.isEmpty()) }
    when {
        !permitted && (Build.VERSION.SDK_INT >= 31 || vm.profiles.all { it.batteries.isEmpty() }) -> Page { AskPermission(onAskPermission) }
        managing || vm.current.batteries.isEmpty() -> Manage(vm, permitted, onAskPermission) { managing = false }
        else -> Dashboard(vm, { managing = true }, openOriginal)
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
    val batteries = vm.current.batteries
    var editing by remember { mutableStateOf<Battery?>(null) }
    var editingProfile by remember { mutableStateOf<Profile?>(null) }
    var removingProfile by remember { mutableStateOf<Profile?>(null) }
    var addingProfile by remember { mutableStateOf(false) }
    BackHandler(batteries.isNotEmpty(), onDone)
    DisposableEffect(permitted) {
        vm.setAdding(permitted)
        onDispose { vm.setAdding(false) }
    }
    Page {
        Text(stringResource(R.string.manage), style = Type.headline, color = p.ink)
        Row(
            Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.SpaceBetween, Alignment.CenterVertically,
        ) {
            Text(vm.current.name, Modifier.weight(1f), p.ink, style = Type.section)
            TextButton({ editingProfile = vm.current }) { Text(stringResource(R.string.edit_profile), style = Type.bodyStrong) }
        }
        batteries.forEach { b ->
            val info = b.connection.state.collectAsStateWithLifecycle().value.info
            val model = listOfNotNull(b.type.label.takeUnless { b.type == BmsType.JK && info != null }, info?.model).joinToString(" ")
            val detail = if (info == null) model else stringResource(R.string.model_firmware, model, info.firmware)
            Entry(b.name, "${b.serial}\n$detail", stringResource(R.string.edit)) { editing = b }
        }
        if (batteries.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Button(onDone) { Text(stringResource(R.string.show_values), style = Type.bodyStrong) }
        }

        Spacer(Modifier.height(32.dp))
        if (!permitted) AskPermission(onAskPermission) else {
            Text(stringResource(R.string.nearby), style = Type.section, color = p.ink)
            vm.found.forEach { f ->
                val make = if (f.type.tested) f.type.label else stringResource(R.string.experimental, f.type.label)
                Entry(f.serial, stringResource(R.string.signal, make, num(f.rssi.toFloat(), 0)), stringResource(R.string.add)) { vm.add(f) }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                if (!vm.bluetoothOn) stringResource(R.string.scan_bluetooth_off)
                else if (vm.locationMissing) stringResource(R.string.scan_location_off)
                else stringResource(R.string.scan_running),
                style = Type.body, color = p.muted,
            )
        }

        Spacer(Modifier.height(32.dp))
        Text(stringResource(R.string.more_profiles), style = Type.section, color = p.ink)
        Text(stringResource(R.string.profiles_text), style = Type.body, color = p.muted)
        if (!vm.canDetect && Build.VERSION.SDK_INT < 31)
            Text(stringResource(R.string.profiles_need_location), style = Type.body, color = p.muted)
        vm.profiles.filter { it !== vm.current }.forEach { other ->
            Entry(
                other.name, pluralStringResource(R.plurals.batteries, other.batteries.size, other.batteries.size),
                stringResource(R.string.open),
            ) { vm.select(other) }
        }
        Spacer(Modifier.height(8.dp))
        TextButton({ addingProfile = true }) { Text(stringResource(R.string.new_profile), style = Type.bodyStrong) }
    }
    editing?.let { b -> EditBattery(b, vm) { editing = null } }
    editingProfile?.let { e ->
        NameDialog(
            stringResource(R.string.edit_profile), e.name, R.string.profile_name, R.string.save, { editingProfile = null },
            onRemove = if (vm.profiles.size > 1) ({ if (e.batteries.isEmpty()) vm.removeProfile(e) else removingProfile = e }) else null,
        ) { vm.renameProfile(e, it) }
    }
    removingProfile?.let { r ->
        AlertDialog(
            onDismissRequest = { removingProfile = null },
            shape = RoundedCornerShape(12.dp),
            title = { Text(stringResource(R.string.remove_profile, r.name), style = Type.section) },
            text = {
                Text(pluralStringResource(R.plurals.remove_profile_text, r.batteries.size, r.batteries.size), style = Type.body)
            },
            confirmButton = {
                TextButton({ vm.removeProfile(r); removingProfile = null }) {
                    Text(stringResource(R.string.remove), style = Type.bodyStrong, color = p.alert)
                }
            },
            dismissButton = {
                TextButton({ removingProfile = null }) { Text(stringResource(R.string.cancel), style = Type.bodyStrong) }
            },
        )
    }
    if (addingProfile) NameDialog(
        stringResource(R.string.new_profile), remember { vm.newProfileName() }, R.string.profile_name, R.string.create,
        { addingProfile = false },
    ) { vm.addProfile(it) }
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
private fun EditBattery(b: Battery, vm: MainViewModel, onClose: () -> Unit) {
    val context = LocalContext.current
    var type by remember { mutableStateOf(b.type) }
    NameDialog(b.serial, b.name, R.string.name_label, R.string.save, onClose, onRemove = { vm.remove(b) }, extra = {
        MakePicker(type) { type = it }
        if (!b.type.tested) {
            Text(
                stringResource(R.string.experimental_text, b.type.label),
                Modifier.padding(top = 14.dp), LocalPalette.current.muted, style = Type.body,
            )
            TextButton({
                val text = "Multi BMS Monitor ${BuildConfig.VERSION_NAME}, ${b.type}, Android ${Build.VERSION.RELEASE}\n${b.connection.log}"
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, null))
            }) { Text(stringResource(R.string.share_log), style = Type.bodyStrong) }
        }
    }) {
        vm.rename(b, it)
        vm.changeType(b, type)
    }
}

@Composable
private fun MakePicker(type: BmsType, onSelect: (BmsType) -> Unit) {
    val p = LocalPalette.current
    var open by remember { mutableStateOf(false) }
    Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.make), Modifier.weight(1f), p.muted, style = Type.body)
        TextButton({ open = true }) { Text(type.label, style = Type.bodyStrong) }
        DropdownMenu(open, { open = false }, containerColor = p.panel) {
            BmsType.entries.forEach { t ->
                DropdownMenuItem({
                    Column {
                        Text(t.label, style = if (t == type) Type.bodyStrong else Type.body, color = p.ink)
                        if (t.examples.isNotEmpty()) Text(t.examples, style = Type.body, color = p.muted)
                    }
                }, { open = false; onSelect(t) })
            }
        }
    }
}

@Composable
private fun NameDialog(
    title: String, initial: String, label: Int, confirm: Int, onClose: () -> Unit,
    onRemove: (() -> Unit)? = null, extra: @Composable () -> Unit = {}, onConfirm: (String) -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onClose,
        shape = RoundedCornerShape(12.dp),
        title = { Text(title, style = Type.section) },
        text = {
            Column {
                OutlinedTextField(
                    name, { name = it }, singleLine = true, textStyle = Type.value,
                    label = { Text(stringResource(label), style = Type.body) },
                )
                extra()
            }
        },
        confirmButton = {
            TextButton({ onConfirm(name); onClose() }) { Text(stringResource(confirm), style = Type.bodyStrong) }
        },
        dismissButton = {
            if (onRemove != null) TextButton({ onRemove(); onClose() }) {
                Text(stringResource(R.string.remove), style = Type.bodyStrong, color = LocalPalette.current.alert)
            } else TextButton(onClose) { Text(stringResource(R.string.cancel), style = Type.bodyStrong) }
        },
    )
}
