package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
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

/** A card is never narrower than this (at normal text size), so words are not cut apart. */
private const val MIN_CARD_DP = 150f
private const val GAP_DP = 12f

/**
 * Cards per row, from the grid's width and the device's text size: five on a
 * landscape tablet, TV or the car unit (owner: five to a row), two on a phone.
 */
internal fun settingsPerRow(widthDp: Float, fontScale: Float = 1f): Int {
    val card = MIN_CARD_DP * fontScale.coerceAtLeast(1f)
    return ((widthDp + GAP_DP) / (card + GAP_DP)).toInt().coerceIn(2, 5)
}

/** Card height: about three rows to a screen, and always room for two title and two value lines. */
internal fun settingsCardHeight(screenHeightDp: Int, fontScale: Float = 1f): Dp {
    val fill = ((screenHeightDp - 170) / 3.6f).coerceIn(124f, 168f)
    val content = 28f + 6f + 4f + (2 * TITLE_LINE_SP + 2 * VALUE_LINE_SP) * fontScale + 20f + 4f
    return maxOf(fill, content).dp
}

private const val TITLE_SP = 16f
private const val TITLE_LINE_SP = 19f
private const val VALUE_LINE_SP = 16f

/**
 * A centred grid of [cards]. A short last row stays centred under the others.
 * TV remotes move between cards with the D-pad: every card is a focusable button.
 */
@Composable
internal fun SettingsCardGrid(cards: List<SettingCard>) {
    val fontScale = LocalDensity.current.fontScale
    val height = settingsCardHeight(LocalConfiguration.current.screenHeightDp, fontScale)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val gap = GAP_DP.dp
        val perRow = settingsPerRow(maxWidth.value, fontScale)
        val cardWidth = (maxWidth - gap * (perRow - 1)) / perRow
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            cards.chunked(perRow).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally)) {
                    row.forEach { SettingCardView(it, cardWidth - 20.dp, Modifier.width(cardWidth).height(height)) }
                }
            }
        }
    }
}

/** One card across the whole row: the only entry of its section. */
@Composable
internal fun SettingsWideCard(card: SettingCard) {
    val height = settingsCardHeight(LocalConfiguration.current.screenHeightDp, LocalDensity.current.fontScale)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        SettingCardView(card, maxWidth - 20.dp, Modifier.fillMaxWidth().height(height))
    }
}

/**
 * The text size, at most [TITLE_SP], at which the longest word of [title] fits
 * [width]: a word is then never broken in the middle ("Cross-che / ck").
 */
@Composable
private fun titleSize(title: String, width: Dp): Float {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = LocalTextStyle.current.merge(TextStyle(fontSize = TITLE_SP.sp, fontWeight = FontWeight.SemiBold))
    return remember(title, width, density, style) {
        val available = with(density) { width.toPx() }
        val longest = title.split(' ').maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width }
        if (longest <= available) TITLE_SP else TITLE_SP * (available / longest) * 0.97f
    }
}

/**
 * Icon, a title area of two lines and a value area of two lines, each the same
 * height on every card, so the cards of a row line up whatever their words.
 * The areas are least heights: a fixed one cut the second line off when the
 * text rounded a pixel taller.
 */
@Composable
private fun SettingCardView(c: SettingCard, textWidth: Dp, modifier: Modifier) {
    val p = LocalPalette.current
    val muted = p.muted.c()
    val density = LocalDensity.current
    val titleArea = with(density) { (2 * TITLE_LINE_SP).sp.toDp() }
    val valueArea = with(density) { (2 * VALUE_LINE_SP).sp.toDp() }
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
            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                c.icon?.let { Icon(it, contentDescription = null, tint = if (c.danger) DashColors.bad else p.accent.c(), modifier = Modifier.size(28.dp)) }
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().heightIn(min = titleArea), contentAlignment = Alignment.Center) {
                val size = titleSize(c.title, textWidth)
                Text(
                    c.title, fontSize = size.sp, lineHeight = TITLE_LINE_SP.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (c.danger) DashColors.bad else if (c.enabled) p.text.c() else muted,
                )
            }
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().heightIn(min = valueArea), contentAlignment = Alignment.TopCenter) {
                val value = if (!c.enabled) "park first" else c.value
                if (value != null) {
                    Text(
                        value, fontSize = 13.sp, lineHeight = VALUE_LINE_SP.sp, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = c.valueColor ?: muted,
                    )
                } else {
                    StatusChip(c.status, c.running)
                }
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
