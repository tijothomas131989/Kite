package app.kite.probe.presentation.obd

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.core.Show
import app.kite.probe.domain.usecase.ObdLinkView
import app.kite.probe.domain.usecase.PidGrid
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.AppBrand
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.KeyValue
import app.kite.probe.ui.Page
import app.kite.probe.ui.PermissionGate
import app.kite.probe.ui.Perms
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.SectionTitle
import kotlinx.coroutines.delay
import java.util.Locale

/** Settings → OBD-II (plan 2.1): connect, adapter and car, live values and the OBD LAB. Read-only (rule 3). */
@Composable
fun ObdScreen(onBack: () -> Unit, onHelper: () -> Unit = {}, onDashboard: () -> Unit) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val vm: ObdViewModel = viewModel { ObdViewModel(container.obd, container.usbAdapters) }
    val live by vm.live.collectAsState()
    val extra by vm.extra.collectAsState()
    // D79: the screen shows "connected", the dashboard button and "Disconnect" only when the adapter really answered.
    val view = ObdLinkView.of(live.link.state, live.demo, live.link.carAnswers)
    val off = view.canConnect
    // Paired devices, Bluetooth and USB plugs change outside the app: look again every 3 s while not connected.
    LaunchedEffect(off) {
        while (off) {
            vm.refresh(Perms.granted(context, Perms.BLUETOOTH))
            delay(3_000)
        }
    }
    Page(title = "OBD-II", onBack = onBack) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinkChip(view)
                // The device name only while something is being tried or works; after a stop the text says it all.
                if (!view.canConnect) Text(live.source ?: "", fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
            }
            PlainText(live.link.text)
            PlainText("Read only. ${AppBrand.name} never clears fault codes or changes anything in the car.", muted = true)
            if (off) {
                SectionTitle("Connect")
                BigButton("Find and pair an adapter (helper)", onClick = onHelper)
                PermissionGate(Perms.BLUETOOTH, "${AppBrand.name} needs the \"Nearby devices\" permission to talk to the paired OBD adapter.", onGranted = { vm.refresh(true) }) {
                    extra.bluetoothProblem?.let { PlainText(it) } ?: run {
                        if (extra.paired.isEmpty()) PlainText("No paired devices. Use the helper above to find and pair the adapter.")
                        val (others, usable) = extra.paired.partition { it.notAdapter != null }
                        if (extra.paired.isNotEmpty() && usable.isEmpty()) {
                            PlainText("None of the paired devices is an OBD adapter. Use the helper above to find and pair it.")
                        }
                        usable.forEach { d ->
                            BigButton(
                                when {
                                    d.looksLikeObd -> "Connect to ${d.name}"
                                    else -> "Connect to ${d.name} (name does not look like an OBD adapter)"
                                } + if (d.bleOnly) " · BLE" else "",
                            ) { vm.connectPaired(d) }
                        }
                        // Earbuds, phones, car stereos: listed so the user sees why they are not offered (D79).
                        if (others.isNotEmpty()) {
                            PlainText(
                                "Not OBD adapters (Android says so): " + others.joinToString("; ") { "${it.name}: ${it.notAdapter}" },
                                muted = true,
                            )
                        }
                    }
                }
                // USB cable adapters (plan 2.10, D65). Android asks for access only on tap.
                Text("USB cable adapter", fontSize = 16.sp, modifier = Modifier.padding(top = 10.dp))
                if (extra.usbList.isEmpty()) {
                    PlainText("No USB serial adapter is plugged in. Plug the cable into the tablet (a phone may need an OTG adapter).", muted = true)
                }
                extra.usbList.forEach { a -> BigButton("Connect over USB: ${a.label} (${a.ids})") { vm.connectUsb(a) } }
                extra.usbNote?.let { PlainText(it) }
                OutlinedButton(onClick = vm::demo, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 4.dp)) {
                    Text("Use the demo car (simulated, no adapter needed)", fontSize = 16.sp)
                }
            } else {
                if (view.connected) BigButton("Open the car dashboard", onClick = onDashboard)
                view.stopLabel?.let { label ->
                    OutlinedButton(onClick = vm::disconnect, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(label, fontSize = 18.sp)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                Text("Ask for several values at once (CAN cars)", fontSize = 16.sp, modifier = Modifier.weight(1f))
                Switch(checked = live.multiPid, onCheckedChange = vm::setMultiPid)
            }
            live.multiPidWorks?.let { PlainText(if (it) "Several-at-once requests work on this car." else "This car refused several-at-once requests; using one at a time.", muted = true) }
        }
        val info = live.info
        if (info != null) {
            item {
                SectionTitle("Adapter and car")
                KeyValue("Adapter chip", Show.value(info.elmVersion))
                KeyValue("Adapter says", Show.value(info.description))
                KeyValue("Voltage at the port", info.voltage?.let { "$it V" } ?: Show.NOT_AVAILABLE)
                KeyValue("Protocol", "${Show.value(info.protocol)} (${Show.value(info.protocolNumber)})")
                KeyValue("Values the car offers", info.supported.size.toString())
                KeyValue("VIN", Show.value(info.vin))
                KeyValue("Stored fault codes", if (info.faultCodes.isEmpty()) "none" else info.faultCodes.joinToString(", "))
                info.notes.forEach { PlainText("• $it", muted = true) }
                SectionTitle("Live values")
            }
            items(live.values, key = { it.pid }) { r ->
                KeyValue(
                    "${r.label} (01${String.format(Locale.ROOT, "%02X", r.pid)})",
                    (if (r.value == null) "—" else String.format(Locale.ROOT, "%.1f %s", r.value, r.unit)) +
                        String.format(Locale.ROOT, "\n%.1f /s · %s ms", r.hz, r.rttMs?.toString() ?: "—") +
                        if (r.noData > 0) " · ${r.noData}× no data" else "",
                )
            }
        }
        if (info != null && info.supported.isNotEmpty()) {
            item {
                // OBD LAB (plan step 2.11): every Mode 01 value the car offers, read or not.
                SectionTitle("Values the car offers (${info.supported.size})")
                PidTable(info.supported, live.readable)
                val labels = live.values.associate { it.pid to it.label }
                Text(
                    info.supported.sorted().joinToString("\n") { pid ->
                        String.format(Locale.ROOT, "01%02X  ", pid) + (labels[pid] ?: if (pid in live.readable) "read by Kite" else "not read by Kite yet")
                    },
                    fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        item {
            SectionTitle("Adapter conversation (latest)")
            live.rawTail.takeLast(30).forEach {
                Text(it, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The link chip (D79): plain words, green only when the adapter and the car answer. */
@Composable
private fun LinkChip(v: ObdLinkView) {
    val color = when (v.tone) {
        ObdLinkView.Tone.OK -> Color(0xFF2E9E5B)
        ObdLinkView.Tone.BUSY -> Color(0xFF5B8DEF)
        ObdLinkView.Tone.WARN -> Color(0xFFB7791F)
        ObdLinkView.Tone.BAD -> Color(0xFFD9483B)
        ObdLinkView.Tone.OFF -> Color(0xFF6B7280)
    }
    Text(
        v.chip, fontSize = 14.sp, color = Color.White,
        modifier = Modifier.background(color, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/**
 * OBD LAB supported-PID table (plan 2.11): Mode 01 in blocks of 32 (0100, 0120, 0140, 0160).
 * Dark: the car offers it and Kite reads it. Light: offered, not read yet. Faded: not offered.
 */
@Composable
private fun PidTable(supported: Set<Int>, read: Set<Int>) {
    val c = MaterialTheme.colorScheme
    PidGrid.blocks(supported).forEach { b ->
        Text("Mode 01, PIDs ${b.range}: ${b.offered.size} of ${b.pids.size} offered", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
        b.pids.chunked(8).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { pid ->
                    val offered = pid in b.offered
                    val reads = offered && pid in read
                    Box(
                        Modifier.weight(1f).padding(1.dp).height(26.dp)
                            .background(if (reads) c.primary else if (offered) c.secondaryContainer else c.surfaceVariant.copy(alpha = 0.4f))
                            .semantics { contentDescription = "PID ${PidGrid.hex(pid)}: " + if (reads) "offered and read" else if (offered) "offered" else "not offered" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            PidGrid.hex(pid), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            color = if (reads) c.onPrimary else if (offered) c.onSecondaryContainer else c.onSurfaceVariant.copy(alpha = 0.6f),
                        )
                    }
                }
            }
        }
    }
    PlainText("Dark: offered and read by ${AppBrand.name}. Light: offered, not read yet. Faded: not offered.", muted = true)
}
