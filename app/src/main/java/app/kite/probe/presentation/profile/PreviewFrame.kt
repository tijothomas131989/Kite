package app.kite.probe.presentation.profile

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.PreviewSize
import kotlin.math.min
import kotlin.math.roundToInt

private const val BAR_DP = 44

/**
 * Plan step 1.9 (test builds): draws the whole app as if the screen were
 * [preview] dp, scaled down to fit this device, so the owner can check the
 * car-unit and TV layouts on a phone. Touch works inside the frame.
 * With [preview] null it just shows [content].
 */
@Composable
fun PreviewFrame(preview: PreviewSize?, onExit: () -> Unit, content: @Composable () -> Unit) {
    if (preview == null) {
        content()
        return
    }
    val base = LocalConfiguration.current
    val config = remember(base, preview) {
        Configuration(base).apply {
            screenWidthDp = preview.widthDp
            screenHeightDp = preview.heightDp
            smallestScreenWidthDp = min(preview.widthDp, preview.heightDp)
            orientation = if (preview.widthDp >= preview.heightDp) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding()) {
        val scale = min(maxWidth.value / preview.widthDp, (maxHeight.value - BAR_DP) / preview.heightDp).coerceIn(0.1f, 1f)
        Column {
            Row(Modifier.fillMaxWidth().height(BAR_DP.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Preview ${preview.widthDp}×${preview.heightDp} dp at ${(scale * 100).roundToInt()}%",
                    color = Color.White, fontSize = 14.sp, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onExit) { Text("Exit preview", fontSize = 15.sp) }
            }
            // The space the scaled screen takes on this device.
            Box(Modifier.size((preview.widthDp * scale).dp, (preview.heightDp * scale).dp).clipToBounds()) {
                Box(
                    Modifier
                        .wrapContentSize(Alignment.TopStart, unbounded = true)
                        .requiredSize(preview.widthDp.dp, preview.heightDp.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(0f, 0f)
                        }
                        // This device's status and navigation bars do not belong to the previewed screen.
                        .consumeWindowInsets(WindowInsets.safeDrawing),
                ) {
                    CompositionLocalProvider(LocalConfiguration provides config) { content() }
                }
            }
        }
    }
}
