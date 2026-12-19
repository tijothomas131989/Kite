package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.report.Status

/**
 * One medium card on the tablet and TV Settings page (D80): icon, name and the
 * current setting or status, all centred. [value] null shows the status chip.
 */
internal class SettingCard(
    val title: String,
    val value: String?,
    val icon: ImageVector?,
    val status: Status? = null,
    val running: Boolean = false,
    val enabled: Boolean = true,
    /** Red title, for "Delete all my data". */
    val danger: Boolean = false,
    /** A colour for the value when it needs attention (demo car, no backup). */
    val valueColor: Color? = null,
    val onClick: () -> Unit,
)

/** Cards per row: 5 on a landscape tablet or TV, fewer on narrower windows. */
internal fun settingsPerRow(widthDp: Float): Int = when {
    // The car unit is 853 dp wide: five cards there too (owner: five to a row).
    widthDp >= 780f -> 5
    widthDp >= 640f -> 4
    else -> 3
}

/** Card height so about three rows fit on one screen with the headings. */
internal fun settingsCardHeight(screenHeightDp: Int): Dp = ((screenHeightDp - 170) / 3.6f).coerceIn(124f, 168f).dp

/**
 * A centred grid of [cards]. A short last row stays centred under the others.
 * TV remotes move between cards with the D-pad: every card is a focusable button.
 */
@Composable
internal fun SettingsCardGrid(cards: List<SettingCard>) {
    val height = settingsCardHeight(LocalConfiguration.current.screenHeightDp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val gap = 12.dp
        val perRow = settingsPerRow(maxWidth.value)
        val cardWidth = (maxWidth - gap * (perRow - 1)) / perRow
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            cards.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally)) {
                    row.forEach { SettingCardView(it, Modifier.width(cardWidth).height(height)) }
                }
            }
        }
    }
}

@Composable
private fun SettingCardView(c: SettingCard, modifier: Modifier) {
    val p = LocalPalette.current
    val muted = p.muted.c()
    Card(
        onClick = c.onClick,
        enabled = c.enabled,
        modifier = modifier.semantics { contentDescription = "${c.title}: ${c.value ?: statusWord(c.status, c.running)}" },
        shape = RoundedCornerShape(minOf(p.corner, 16).dp),
        colors = CardDefaults.cardColors(
            containerColor = p.card.c(), contentColor = p.text.c(),
            disabledContainerColor = p.card.c().copy(alpha = 0.6f), disabledContentColor = muted,
        ),
        border = BorderStroke(1.dp, c.valueColor ?: p.lampOff.c()),
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            c.icon?.let { Icon(it, contentDescription = null, tint = if (c.danger) DashColors.bad else p.accent.c(), modifier = Modifier.size(28.dp)) }
            Spacer(Modifier.height(6.dp))
            Text(
                c.title, fontSize = 16.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (c.danger) DashColors.bad else if (c.enabled) p.text.c() else muted,
            )
            Spacer(Modifier.height(4.dp))
            val value = if (!c.enabled) "park first" else c.value
            if (value != null) {
                Text(
                    value, fontSize = 13.sp, lineHeight = 16.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = c.valueColor ?: muted,
                )
            } else {
                StatusChip(c.status, c.running)
            }
        }
    }
}

/** Centred plain text for the Settings grid page. */
@Composable
internal fun CenterNote(text: String, muted: Boolean = true) {
    Text(
        text, fontSize = 14.sp, textAlign = TextAlign.Center,
        color = if (muted) LocalPalette.current.muted.c() else LocalPalette.current.text.c(),
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
    )
}
