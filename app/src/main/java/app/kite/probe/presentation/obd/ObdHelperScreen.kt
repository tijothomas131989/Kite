package app.kite.probe.presentation.obd

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.domain.model.BtKind
import app.kite.probe.domain.model.BtStatus
import app.kite.probe.domain.model.FoundDevice
import app.kite.probe.domain.model.LinkState
import app.kite.probe.presentation.obd.ObdHelperViewModel.Step
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.AppBrand
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.Page
import app.kite.probe.ui.PermissionGate
import app.kite.probe.ui.Perms
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.SectionTitle
import kotlinx.coroutines.delay

/** Settings → OBD-II → "Find and pair an adapter" (plan steps 2.2–2.4, 2.6). For a parked car (rule 4). */
@Composable
fun ObdHelperScreen(onBack: () -> Unit, onDashboard: () -> Unit, moving: () -> Boolean) {
    val container = LocalAppContainer.current
    val vm: ObdHelperViewModel = viewModel { ObdHelperViewModel(container.bluetooth, container.obdLink) }
    val s by vm.state.collectAsState()
    // Bluetooth, permission and Location can change outside the app: look again every 2 s on that step.
    LaunchedEffect(s.step) {
        while (s.step == Step.BLUETOOTH) {
            delay(2_000)
            vm.refresh()
        }
    }
    ObdHelperContent(s, moving(), vm, onBack, onDashboard)
}

private val STEPS = listOf("Bluetooth", "Find", "Pair", "Connect")

@android.annotation.SuppressLint("MissingPermission") // Bluetooth is turned on only after the permission step
@Composable
private fun ObdHelperContent(s: ObdHelperViewModel.State, moving: Boolean, vm: ObdHelperViewModel, onBack: () -> Unit, onDashboard: () -> Unit) {
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    var showOthers by remember { mutableStateOf(false) }
    Page(title = "Connect an OBD adapter", onBack = onBack) {
        item {
            val n = s.step.ordinal
            Text(
                STEPS.mapIndexed { i, t -> if (i < n) "✓ $t" else if (i == n) "● $t" else "○ $t" }.joinToString("   "),
                fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(vertical = 8.dp),
            )
            if (moving) PlainText("Park first. This helper is for a parked car.")
            s.message?.let { PlainText(it) }
        }
        when (s.step) {
            Step.BLUETOOTH -> item {
                SectionTitle("1. Bluetooth")
                when (s.bt) {
                    BtStatus.NO_BLUETOOTH -> PlainText("This device has no Bluetooth. A USB adapter will work in a later version.")
                    BtStatus.NO_PERMISSION -> PermissionGate(Perms.BLUETOOTH_FIND, "${AppBrand.name} needs \"Nearby devices\" to find and pair the adapter. On Android 11 and older, Android calls this Location. ${AppBrand.name} does not use it to find where you are.", onGranted = vm::refresh) {
                        PlainText("Allowed.")
                    }
                    BtStatus.OFF -> {
                        PlainText("Bluetooth is off.")
                        BigButton("Turn on Bluetooth", enabled = !moving) {
                            runCatching { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                                .onFailure { settings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                        }
                    }
                    BtStatus.LOCATION_OFF -> {
                        PlainText("Turn on Location. On Android ${android.os.Build.VERSION.RELEASE}, Bluetooth devices can only be found while Location is on. ${AppBrand.name} does not use it for this.")
                        BigButton("Open Location settings", enabled = !moving) { settings.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                    }
                    BtStatus.READY -> PlainText("Ready.")
                }
                OutlinedButton(onClick = vm::refresh, modifier = Modifier.fillMaxWidth()) { Text("Check again") }
            }
            Step.FIND -> {
                item {
                    SectionTitle("2. Find the adapter")
                    PlainText("Plug the adapter into the car's OBD port (under the dashboard, driver's side) and switch the ignition on. Its light should glow.")
                    if (s.scanning) PlainText("Looking for adapters… (about 15 s)") else BigButton("Look for adapters", enabled = !moving) { vm.scan() }
                    if (!s.scanning && s.adapters.isEmpty()) PlainText("No adapter found yet. Check the adapter's light, move closer, and look again. Some adapters only show up for a minute after the ignition goes on.", muted = true)
                }
                items(s.adapters, key = { it.address }) { d -> DeviceCard(d, true, enabled = !moving) { vm.choose(d) } }
                item {
                    if (s.others.isNotEmpty()) {
                        OutlinedButton(onClick = { showOthers = !showOthers }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            Text(if (showOthers) "Hide other devices" else "Other devices (${s.others.size}): phones, speakers, unnamed")
                        }
                    }
                }
                if (showOthers) items(s.others, key = { "o" + it.address }) { d -> DeviceCard(d, false, enabled = !moving) { vm.choose(d) } }
            }
            Step.PAIR -> item {
                val d = s.chosen
                SectionTitle("3. Pair with ${d?.name ?: d?.address}")
                PlainText("${AppBrand.name} pairs the adapter itself and tries the usual PINs (1234, 0000, 6789, 1111).")
                BigButton(if (s.pairing) "Pairing…" else "Pair", enabled = !s.pairing && !moving) { vm.pair() }
                s.pairLines.forEach { PlainText(it, muted = true) }
                PinHelp()
                OutlinedButton(onClick = { settings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, modifier = Modifier.fillMaxWidth()) { Text("Pair in Android's Bluetooth settings instead") }
                OutlinedButton(onClick = vm::chooseAgain, modifier = Modifier.fillMaxWidth()) { Text("Choose another device") }
            }
            Step.CONNECT -> item {
                val d = s.chosen
                SectionTitle("4. Connect to ${d?.name ?: d?.address}")
                if (d?.kind == BtKind.BLE) PlainText("Bluetooth Low Energy adapter: no pairing needed.", muted = true)
                val busy = s.link.state == LinkState.CONNECTING || s.link.state == LinkState.STARTING
                when (s.link.state) {
                    LinkState.RUNNING -> {
                        PlainText("Connected. ${s.link.text}")
                        // Adapter test (plan step 2.7): each line ticks when it is known.
                        Tick("Adapter answers", s.link.elmVersion?.let { "ELM $it" })
                        Tick("Voltage at the port", s.link.voltage?.let { "$it V" })
                        Tick("Car protocol", s.link.protocol)
                        Tick("Car answers", if (s.link.carAnswers == true) "yes" else null, missing = "not yet: is the ignition on?")
                        BigButton("Open the car dashboard", onClick = onDashboard)
                    }
                    else -> {
                        if (s.link.state != LinkState.OFF) PlainText(s.link.text)
                        BigButton(if (busy) "Connecting…" else "Connect", enabled = !busy && !moving) { vm.connect() }
                    }
                }
                PlainText("Read only: ${AppBrand.name} never clears fault codes or changes anything in the car.", muted = true)
                OutlinedButton(onClick = vm::chooseAgain, modifier = Modifier.fillMaxWidth()) { Text("Choose another device") }
            }
        }
        item { Troubleshooting() }
    }
}

/** Plan step 2.9: the usual problems, in plain words. */
@Composable
private fun Troubleshooting() {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Text(if (open) "Hide help" else "Not working? Help")
    }
    if (!open) return
    listOf(
        "No light on the adapter" to "Push it fully into the OBD port. Some cars power the port only with the ignition on.",
        "Adapter not found" to "Switch the ignition off and on, wait 10 s, then look again. Disconnect it from any phone first: most adapters talk to one device at a time.",
        "Two names (for example Android-Vlink and IOS-Vlink)" to "Both are the same adapter. Pick the Android or Classic one first; if pairing fails, try the other (Low Energy, no pairing).",
        "Pairing fails" to "Try again with the ignition on. If Android shows a PIN box, type 1234, else 0000. You can also pair in Android's Bluetooth settings.",
        "Connected, but no car values" to "Turn the ignition on (engine running is best). The adapter answers by itself, but the car answers only with the ignition on.",
        "Still stuck" to "Build the report (More → Report and logs) and send it: every scan and pairing step is in the log.",
    ).forEach { (q, a) ->
        Text(q, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        PlainText(a, muted = true)
    }
}

@Composable
private fun Tick(label: String, value: String?, missing: String = "—") {
    Text((if (value != null) "✓ " else "○ ") + "$label: ${value ?: missing}", fontSize = 16.sp, modifier = Modifier.padding(vertical = 2.dp))
}

@Composable
private fun PinHelp() {
    val clipboard = LocalClipboardManager.current
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
        Text("If Android shows a box asking for a PIN, type 1234 (or 0000).", fontSize = 15.sp, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = { clipboard.setText(AnnotatedString("1234")) }) { Text("Copy 1234") }
    }
}

@Composable
private fun DeviceCard(d: FoundDevice, adapter: Boolean, enabled: Boolean, onChoose: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 56.dp).clickable(enabled = enabled, onClick = onChoose)) {
        Column(Modifier.padding(12.dp)) {
            Text(d.name ?: "Unnamed device", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                listOfNotNull(
                    if (adapter) "OBD adapter" else null,
                    when (d.kind) { BtKind.CLASSIC -> "Bluetooth Classic"; BtKind.BLE -> "Bluetooth LE"; BtKind.DUAL -> "Classic + LE"; BtKind.UNKNOWN -> null },
                    d.rssi?.let { signal(it) },
                    if (d.bonded) "paired" else null,
                    d.address,
                ).joinToString(" · "),
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun signal(rssi: Int) = when {
    rssi >= -60 -> "strong signal"
    rssi >= -75 -> "good signal"
    rssi >= -88 -> "weak signal"
    else -> "very weak signal"
}
