package app.kite.probe.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * Things that float over the full-screen map (owner, 18 Dec 2026): bare icons and text with a
 * soft shadow, no circles or boxes behind them, so the map shows through. Long notes are a short
 * line in a corner; a tap opens them in a pop-up with a close button.
 */

/** White text with a dark shadow reads on satellite pictures and on light map colours. */
internal val MapInk = Color.White
private val MapShadow = Shadow(Color.Black.copy(alpha = 0.9f), Offset(0f, 2f), blurRadius = 6f)

internal fun mapText(size: TextUnit, bold: Boolean = false, color: Color = MapInk) =
    TextStyle(color = color, fontSize = size, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, shadow = MapShadow)

/** An icon with a soft shadow under it, nothing else. */
@Composable
internal fun ShadowedIcon(icon: ImageVector, tint: Color, size: Dp = 26.dp) {
    Box {
        Icon(
            icon, contentDescription = null, tint = Color.Black.copy(alpha = 0.65f),
            modifier = Modifier.size(size).offset(0.dp, 1.dp).blur(3.dp, BlurredEdgeTreatment.Unbounded),
        )
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size))
    }
}

/**
 * A bare icon button over the map: a 44 dp touch area (big enough for a finger and the TV remote's
 * focus ring) with only the icon drawn. [on] draws a short bar under it; [dot] a status dot.
 */
@Composable
internal fun BareIcon(
    icon: ImageVector,
    description: String,
    tint: Color = MapInk,
    on: Boolean = false,
    dot: Color? = null,
    size: Dp = 26.dp,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .focusRing(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        ShadowedIcon(icon, tint, size)
        dot?.let { Box(Modifier.offset(size / 2 - 3.dp, size / 2 - 3.dp).size(8.dp).background(it, CircleShape)) }
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(18.dp, 3.dp).background(tint, RoundedCornerShape(2.dp)))
    }
}

/** A short note in a corner of the map: an icon and a few words. A tap opens the full text. */
@Composable
internal fun MapCornerNote(icon: ImageVector, tint: Color, text: String, description: String, modifier: Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = modifier
            .focusRing(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .semantics { contentDescription = description },
    ) {
        ShadowedIcon(icon, tint, 20.dp)
        Text(text, style = mapText(13.sp, bold = true), maxLines = 1)
    }
}

/** A pop-up over the map with a title and a close button. Only its text scrolls, never the page. */
@Composable
internal fun MapPopup(title: String, onClose: () -> Unit, content: @Composable () -> Unit) {
    val p = LocalPalette.current
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).clickable(onClickLabel = "Close", onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(minOf(440.dp, maxWidth - 32.dp))
                .heightIn(max = maxHeight - 48.dp)
                .background(p.card.c().copy(alpha = 0.96f), RoundedCornerShape(16.dp))
                // Taps inside the card do not close it.
                .clickable(enabled = true, onClickLabel = null, role = null, interactionSource = null, indication = null) {}
                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                BareIcon(Icons.Filled.Close, "Close", tint = p.text.c(), size = 24.dp, onClick = onClose)
            }
            Column(
                Modifier.padding(end = 12.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { content() }
        }
    }
}
