package app.kite.probe.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.CodeInfo
import app.kite.probe.core.FaultCodes
import app.kite.probe.core.HealthVerdict
import app.kite.probe.core.Severity
import app.kite.probe.core.Verdict
import app.kite.probe.log.AppLog
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.ObdState
import app.kite.probe.trip.Drive
import app.kite.probe.trip.Level
import app.kite.probe.trip.Warnings
import java.util.Locale

fun verdictColor(v: Verdict): Color = when (v) {
    Verdict.STOP -> DashColors.bad
    Verdict.FIX_SOON -> DashColors.warn
    Verdict.WATCH -> DashColors.cold
    Verdict.OK -> DashColors.ok
    Verdict.UNKNOWN -> DashColors.off
}

internal fun severityColor(s: Severity): Color = when (s) {
    Severity.STOP -> DashColors.bad
    Severity.SOON -> DashColors.warn
    Severity.WATCH -> DashColors.cold
    Severity.INFO -> DashColors.off
}

/** What Kite knows about the car's health right now, from read-only OBD (D38). */
object Health {
    data class Now(val verdict: Verdict, val codes: List<CodeInfo>, val monitors: List<app.kite.probe.core.Monitor>, val readings: List<Pair<String, String>>)

    fun now(): Now {
        val connected = ObdManager.state == ObdState.RUNNING
        val d = Drive.dash
        val codes = ObdManager.startInfo?.faultCodes.orEmpty().mapNotNull { FaultCodes.explain(it) }
        val monitors = ObdManager.poller?.readiness().orEmpty()
        val hot = Warnings.coolant(d?.coolantC) == Level.HIGH
        val battery = d?.let { Warnings.voltage(it.voltage, it.engineRunning) == Level.LOW } ?: false
        val verdict = HealthVerdict.compute(connected, d?.checkEngineOn, codes, hot, battery)
        val readings = listOfNotNull(
            d?.coolantC?.let { "Coolant" to String.format(Locale.ROOT, "%.0f °C", it) },
            d?.voltage?.let { "Battery" to String.format(Locale.ROOT, "%.1f V", it) },
            d?.odometerKm?.let { "Odometer" to String.format(Locale.ROOT, "%.0f km", it) },
        )
        return Now(verdict, codes, monitors, readings)
    }
}

@Composable
fun HealthScreen(onBack: () -> Unit, onObd: () -> Unit) {
    val context = LocalContext.current
    val h = Health.now()
    Page(title = "Car health", onBack = onBack) {
        healthItems(h, context, onObd, verdictCard = true)
    }
}

/**
 * Fault codes, self-tests, readings and the share button, as list items.
 * Used by the phone's Health tab and the tablet Car health page (plan 3.6).
 */
internal fun LazyListScope.healthItems(h: Health.Now, context: Context, onObd: () -> Unit, verdictCard: Boolean) {
    item {
        if (verdictCard) {
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(14.dp)) {
                    Text(
                        h.verdict.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = contentOn(verdictColor(h.verdict)),
                        modifier = Modifier.background(verdictColor(h.verdict), RoundedCornerShape(14.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    Text(h.verdict.detail, fontSize = 17.sp, modifier = Modifier.weight(1f).padding(start = 14.dp))
                }
            }
        } else {
            PlainText(h.verdict.detail)
        }
        if (ObdManager.isDemo) PlainText("Demo car: these are simulated codes, not your car.")
        if (h.verdict == Verdict.UNKNOWN) BigButton("Connect the OBD adapter") { onObd() }
        PlainText("${AppBrand.name} only reads the car. It never clears codes or changes anything. Guidance only, not a mechanic's diagnosis.", muted = true)
        SectionTitle("Fault codes")
        if (ObdManager.startInfo == null) PlainText("Not read yet: codes are read when the adapter connects.", muted = true)
        else if (h.codes.isEmpty()) PlainText("None stored.")
    }
    h.codes.forEach { c -> item { CodeCard(c) } }
    item {
        SectionTitle("Self-tests (readiness)")
        if (h.monitors.isEmpty()) {
            PlainText("Not reported yet.", muted = true)
        } else {
            PlainText("${h.monitors.count { it.complete }} of ${h.monitors.size} complete. A few incomplete after a short drive is normal. Many incomplete on a used car can mean the codes were cleared recently.", muted = true)
            h.monitors.forEach { m -> KeyValue(m.name, if (m.complete) "complete" else "not yet") }
        }
        if (h.readings.isNotEmpty()) {
            SectionTitle("Now")
            h.readings.forEach { (k, v) -> KeyValue(k, v) }
        }
        SectionTitle("Share")
        PlainText("Send this summary to your mechanic, on WhatsApp, or to your own AI app for a second opinion. You choose where it goes; it has no VIN and no location.", muted = true)
        BigButton("Share the summary…") {
            val text = HealthVerdict.shareText(Drive.profile.name, h.verdict, h.codes, h.monitors, h.readings)
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(send, "Share car health").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            AppLog.i("health", "Summary shared (${h.codes.size} codes)")
        }
        PlainText("${AppBrand.name} explains ${FaultCodes.knownCount} common codes in words; others show their system.", muted = true)
    }
}

@Composable
internal fun CodeCard(c: CodeInfo) {
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(c.code, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Chip(c.severity.label, severityColor(c.severity))
            }
            Text(c.meaning ?: "Not in the app's list. System: ${c.system}.", fontSize = 17.sp, modifier = Modifier.padding(vertical = 4.dp))
            Text("${c.area} · ${if (c.generic) "same meaning on every car" else "the maker's own code"}", fontSize = 13.sp)
            Text("Check first:", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
            c.checks.forEachIndexed { i, t -> Text("${i + 1}. $t", fontSize = 15.sp) }
        }
    }
}
