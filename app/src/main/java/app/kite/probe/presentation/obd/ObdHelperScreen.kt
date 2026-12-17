package app.kite.probe.presentation.obd

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.kite.probe.domain.usecase.AdapterWay
import app.kite.probe.domain.usecase.WizardStep
import app.kite.probe.ui.KiteIcons
import app.kite.probe.ui.ScreenshotHook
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
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.AppBrand
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.Page
import app.kite.probe.ui.PermissionGate
import app.kite.probe.ui.Perms
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.SectionTitle
import kotlinx.coroutines.delay

/**
 * The OBD connect wizard (plan 2.6): 8 steps with icons, opened from Settings, the status
 * bar OBD icon (when no adapter is set up) and the first start. For a parked car (rule 4).
 */
@Composable
fun ObdHelperScreen(onBack: () -> Unit, onDashboard: () -> Unit, moving: () -> Boolean) {
    val container = LocalAppContainer.current
    val vm: ObdHelperViewModel = viewModel { ObdHelperViewModel(container.bluetooth, container.obdLink, container.usbAdapters) }
    val s by vm.state.collectAsState()
    // Debug screenshots only: start on a chosen adapter type.
    LaunchedEffect(Unit) {
        when (ScreenshotHook.obdWay) {
            "usb" -> { vm.chooseWay(AdapterWay.USB); vm.plugged() }
            "bluetooth" -> vm.chooseWay(AdapterWay.BLUETOOTH)
        }
        ScreenshotHook.obdWay = null
    }
    // Bluetooth, permission, Location and USB plugs change outside the app: look again every 2 s on those steps.
    LaunchedEffect(s.step, s.way) {
        while (s.step == WizardStep.ALLOW || s.step == WizardStep.BLUETOOTH || (s.step == WizardStep.FIND && s.way == AdapterWay.USB)) {
            delay(2_000)
            if (s.way == AdapterWay.USB) vm.refreshUsb() else vm.refresh()
        }
    }
    ObdHelperContent(s, moving(), vm, onBack, onDashboard)
}

private fun WizardStep.icon(way: AdapterWay?): ImageVector = when (this) {
    WizardStep.TYPE -> Icons.Filled.Build
    WizardStep.ALLOW -> Icons.Filled.Lock
    WizardStep.BLUETOOTH -> KiteIcons.Bluetooth
    WizardStep.PLUG_IN -> if (way == AdapterWay.USB) KiteIcons.Usb else KiteIcons.Plug
    WizardStep.FIND -> Icons.Filled.Search
    WizardStep.PAIR -> KiteIcons.Link
    WizardStep.CONNECT -> Icons.Filled.PlayArrow
    WizardStep.TEST -> Icons.Filled.CheckCircle
}

/** The 8 steps in a row: done ones ticked, the current one filled, skipped ones faded. */
@Composable
private fun StepRail(current: WizardStep, way: AdapterWay?, skipped: Set<WizardStep>) {
    val c = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        val labels = maxWidth >= 560.dp
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            WizardStep.entries.forEach { step ->
                val done = step.ordinal < current.ordinal && step !in skipped
                val now = step == current
                val off = step in skipped
                val bg = when { now -> c.primary; done -> c.primaryContainer; else -> c.surfaceVariant }
                val fg = when { now -> c.onPrimary; done -> c.onPrimaryContainer; else -> c.onSurfaceVariant }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).alpha(if (off) 0.35f else 1f)
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Step ${step.ordinal + 1}, ${step.title}" +
                                when { off -> ", not needed"; done -> ", done"; now -> ", now"; else -> "" }
                        },
                ) {
                    Box(Modifier.size(36.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                        Icon(if (done) Icons.Filled.Check else step.icon(way), contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
                    }
                    Text(
                        if (labels) step.title else "${step.ordinal + 1}",
                        fontSize = 12.sp, maxLines = 1,
                        fontWeight = if (now) FontWeight.Bold else FontWeight.Normal,
                        color = if (now) c.primary else c.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

@android.annotation.SuppressLint("MissingPermission") // Bluetooth is turned on only after the permission step
@Composable
private fun ObdHelperContent(s: ObdHelperViewModel.State, moving: Boolean, vm: ObdHelperViewModel, onBack: () -> Unit, onDashboard: () -> Unit) {
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.refresh() }
    var showOthers by remember { mutableStateOf(false) }
    val step = s.step
    Page(title = "Connect an OBD adapter", onBack = onBack) {
        item {
            StepRail(step, s.way, s.skipped)
            Text("Step ${step.ordinal + 1} of 8: ${step.title}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            if (moving) PlainText("Park first. This helper is for a parked car.")
            s.advice?.let { Advice(it) }
            s.message?.let { PlainText(it) }
        }
        when (step) {
            WizardStep.TYPE -> item {
                PlainText("How does your adapter connect?")
                WayCard(KiteIcons.Bluetooth, "Bluetooth", "Most adapters (Vgate, ELM327 mini). No cable.", enabled = !moving) { vm.chooseWay(AdapterWay.BLUETOOTH) }
                WayCard(KiteIcons.Usb, "USB cable", "A cable from the OBD port to the tablet's USB port. A phone may need an OTG adapter.", enabled = !moving) { vm.chooseWay(AdapterWay.USB) }
                if (s.link.state == LinkState.RUNNING) {
                    PlainText(if (s.link.demo) "The demo car is running now: pretend data, not your car. Connecting an adapter replaces it." else "Connected now: ${s.link.text}", muted = true)
                }
            }
            WizardStep.ALLOW -> item {
                PermissionGate(Perms.BLUETOOTH_FIND, "${AppBrand.name} needs \"Nearby devices\" to find and pair the adapter. On Android 11 and older, Android calls this Location. ${AppBrand.name} does not use it to find where you are.", onGranted = vm::refresh) {
                    PlainText("Allowed.")
                }
            }
            WizardStep.BLUETOOTH -> item {
                when (s.bt) {
                    BtStatus.OFF -> BigButton("Turn on Bluetooth", enabled = !moving) {
                        runCatching { enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                            .onFailure { settings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    }
                    BtStatus.LOCATION_OFF -> BigButton("Open Location settings", enabled = !moving) { settings.launch(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                    else -> Unit
                }
                OutlinedButton(onClick = vm::refresh, modifier = Modifier.fillMaxWidth()) { Text("Check again") }
            }
            WizardStep.PLUG_IN -> item {
                if (s.way == AdapterWay.USB) {
                    PlainText("1. Plug the adapter into the car's OBD port (under the dashboard, driver's side).")
                    PlainText("2. Plug its USB cable into this tablet.")
                    PlainText("3. Switch the ignition on.")
                } else {
                    PlainText("1. Plug the adapter into the car's OBD port (under the dashboard, driver's side).")
                    PlainText("2. Switch the ignition on. The adapter's light should glow.")
                    PlainText("3. If a phone was connected to it before, turn that phone's Bluetooth off.")
                }
                BigButton("Done: it is plugged in", enabled = !moving) { vm.plugged() }
            }
            WizardStep.FIND -> if (s.way == AdapterWay.USB) {
                item {
                    if (s.usbList.isEmpty()) PlainText("Looking for a USB adapter…")
                    else PlainText("Tap your adapter:")
                }
                items(s.usbList, key = { it.deviceName }) { a ->
                    WayCard(KiteIcons.Usb, a.label, "${a.chip} · ${a.ids}", enabled = !moving) { vm.chooseUsb(a) }
                }
                item { OutlinedButton(onClick = vm::refreshUsb, modifier = Modifier.fillMaxWidth()) { Text("Look again") } }
            } else {
                item {
                    if (s.scanning) PlainText("Looking for adapters… (about 15 s)") else BigButton("Look for adapters", enabled = !moving) { vm.scan() }
                    if (!s.scanning && s.adapters.isEmpty()) PlainText("No adapter found yet. Some adapters only show up for a minute after the ignition goes on.", muted = true)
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
            WizardStep.PAIR -> item {
                val d = s.chosen
                SectionTitle("Pair with ${d?.name ?: d?.address}")
                PlainText("${AppBrand.name} pairs the adapter itself and tries the usual PINs (1234, 0000, 6789, 1111).")
                BigButton(if (s.pairing) "Pairing…" else "Pair", enabled = !s.pairing && !moving) { vm.pair() }
                s.pairLines.forEach { PlainText(it, muted = true) }
                PinHelp()
                OutlinedButton(onClick = { settings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }, modifier = Modifier.fillMaxWidth()) { Text("Pair in Android's Bluetooth settings instead") }
                OutlinedButton(onClick = vm::chooseAgain, modifier = Modifier.fillMaxWidth()) { Text("Choose another device") }
            }
            WizardStep.CONNECT -> item {
                val name = if (s.way == AdapterWay.USB) s.chosenUsb?.let { "${it.label} (USB)" } else s.chosen?.let { it.name ?: it.address }
                SectionTitle("Connect to $name")
                if (s.way == AdapterWay.USB) PlainText("Android asks once whether ${AppBrand.name} may use this USB device. Choose Allow.", muted = true)
                else if (s.chosen?.kind == BtKind.BLE) PlainText("Bluetooth Low Energy adapter: no pairing needed.", muted = true)
                val busy = s.connectAsked && (s.link.state == LinkState.CONNECTING || s.link.state == LinkState.STARTING)
                if (s.connectAsked && s.link.state != LinkState.OFF) PlainText(s.link.text)
                BigButton(if (busy) "Connecting…" else "Connect", enabled = !busy && !moving) { vm.connect() }
                PlainText("Read only: ${AppBrand.name} never clears fault codes or changes anything in the car.", muted = true)
                OutlinedButton(onClick = vm::chooseAgain, modifier = Modifier.fillMaxWidth()) { Text("Choose another device") }
            }
            WizardStep.TEST -> item {
                PlainText(if (s.link.text.startsWith("Connected")) s.link.text else "Connected. ${s.link.text}")
                // Adapter test (plan step 2.7): each line ticks when it is known.
                Tick("Adapter answers", s.link.elmVersion?.let { "ELM $it" })
                Tick("Voltage at the port", s.link.voltage?.let { "$it V" })
                Tick("Car protocol", s.link.protocol)
                Tick("Car answers", if (s.link.carAnswers == true) "yes" else null, missing = "not yet: is the ignition on?")
                if (s.link.carAnswers == true) PlainText("All set. ${AppBrand.name} connects by itself from now on.")
                BigButton("Open the car dashboard", onClick = onDashboard)
            }
        }
        item {
            if (step != WizardStep.TYPE) {
                OutlinedButton(onClick = vm::startAgain, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(if (step == WizardStep.TEST) "Set up another adapter" else "Start again")
                }
            }
            Troubleshooting()
        }
    }
}

/** The "what to do" line for a step that went wrong (plan 2.6). */
@Composable
private fun Advice(text: String) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, fontSize = 15.sp, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

@Composable
private fun WayCard(icon: ImageVector, title: String, detail: String, enabled: Boolean, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 64.dp).clickable(enabled = enabled, onClick = onClick)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(32.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(detail, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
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
        "USB cable adapter not listed" to "Use a data cable, push it in fully, and try another USB port. A phone needs an OTG adapter. Kite knows FTDI, CH340, CP210x, PL2303 and standard USB serial chips.",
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
