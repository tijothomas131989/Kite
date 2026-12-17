package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One key number on top of a swipe page (plan 1.4). [color] marks a warning; null is calm. */
internal data class Kpi(val label: String, val value: String, val color: Color? = null, val note: String? = null)

/** Key numbers: one row of six on wide screens, rows of three on narrow ones. */
@Composable
internal fun KpiGrid(kpis: List<Kpi>) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val perRow = if (maxWidth >= 700.dp) 6 else 3
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            kpis.chunked(perRow).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { KpiCard(it, Modifier.weight(1f)) }
                    repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun KpiCard(k: Kpi, modifier: Modifier) {
    val p = LocalPalette.current
    Card(
        modifier.height(84.dp),
        shape = RoundedCornerShape(minOf(p.corner, 14).dp),
        colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
        border = BorderStroke(if (k.color != null) 2.dp else 1.dp, k.color ?: p.lampOff.c()),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(k.label, fontSize = 13.sp, color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                k.value, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = k.color ?: p.text.c(),
            )
            k.note?.let { Text(it, fontSize = 12.sp, color = p.muted.c(), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
