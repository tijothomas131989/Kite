package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.DashPalettes
import app.kite.probe.core.Palette

/** Settings → Dashboard theme: ten looks, each previewed in its own colours and dial style. */
@Composable
fun ThemesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    Page(title = "Dashboard theme", onBack = onBack) {
        item { PlainText("Tap a theme to use it. It changes the whole app and is saved on this device. Pick it while parked.") }
        DashPalettes.all.chunked(2).forEach { pair ->
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 5.dp)) {
                    pair.forEach { p ->
                        ThemePreview(p, selected = ThemeStore.current.id == p.id, Modifier.weight(1f)) { ThemeStore.choose(context, p) }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ThemePreview(p: Palette, selected: Boolean, modifier: Modifier, onPick: () -> Unit) {
    ProvidePalette(p) {
        Card(
            modifier = modifier.clickable(onClick = onPick),
            shape = RoundedCornerShape(p.corner.dp),
            colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
            border = BorderStroke(if (selected) 3.dp else 1.dp, if (selected) p.accent.c() else (p.border ?: p.track).c()),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(p.background.c(), p.card.c())))
                    .padding(10.dp),
            ) {
                DialGauge(
                    value = 72.0, min = 0.0, max = 180.0, step = 30.0, label = "speed",
                    valueText = "72", unit = "km/h", size = 140.dp, redFrom = 140.0,
                )
                Row(Modifier.fillMaxWidth()) {
                    Lamp("ENG", false, p.warn.c(), Modifier.weight(1f))
                    Lamp("FUEL", true, p.warn.c(), Modifier.weight(1f))
                }
                BarGauge("Coolant", "88 °C", 0.53f, p.ok.c())
                Text((if (selected) "● " else "") + p.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = p.text.c())
                Text(p.blurb, fontSize = 13.sp, color = p.muted.c())
            }
        }
    }
}
