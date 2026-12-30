package app.kite.probe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.kite.probe.core.Palette

/** The places around an icon where its outline is drawn. */
private val AROUND = listOf(Offset(-1f, 0f), Offset(1f, 0f), Offset(0f, -1f), Offset(0f, 1f))

/**
 * An icon drawn straight on the screen (no panel behind it): a thin outline in
 * the theme's background colour keeps it readable over a camera or the map.
 */
@Composable
fun HaloIcon(icon: ImageVector, tint: Color, size: Dp, modifier: Modifier = Modifier, says: String? = null, turn: Float = 0f) {
    val halo = ColorFilter.tint(LocalPalette.current.background.c().copy(alpha = 0.65f))
    val colour = ColorFilter.tint(tint)
    val painter = rememberVectorPainter(icon)
    val described = if (says == null) modifier else modifier.semantics { contentDescription = says }
    Canvas(described.size(size)) {
        val d = this.size.width * 0.05f
        rotate(turn) {
            for (o in AROUND) translate(o.x * d, o.y * d) { with(painter) { draw(this@Canvas.size, colorFilter = halo) } }
            with(painter) { draw(this@Canvas.size, colorFilter = colour) }
        }
    }
}

/**
 * Text written straight on the screen gets an outline in the theme's background colour. Kept tight:
 * a wide blur fades to almost nothing round thin letters, and they vanish over a bright sky.
 */
@Composable
fun HaloText(content: @Composable () -> Unit) {
    val halo = LocalPalette.current.background.c()
    val blur = with(LocalDensity.current) { 2.5.dp.toPx() }
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.merge(TextStyle(shadow = Shadow(halo, Offset.Zero, blur))),
        content = content,
    )
}

/**
 * Draws [content] in the theme made fit for a picture behind it: a light theme's
 * dark letters turn light there (see [Palette.onScene]).
 */
@Composable
fun OnScene(scene: Boolean, content: @Composable () -> Unit) {
    val p: Palette = LocalPalette.current
    ProvidePalette(if (scene) p.onScene else p) { HaloText(content) }
}
