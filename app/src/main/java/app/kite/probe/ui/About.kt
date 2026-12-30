package app.kite.probe.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.BuildConfig
import app.kite.probe.R

/** About Kite (Settings): the logo, the version and what the app promises. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutCard() {
    val p = LocalPalette.current
    val muted = p.muted.c()
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Card(
            shape = RoundedCornerShape(minOf(p.corner, 16).dp),
            colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
            border = BorderStroke(1.dp, p.lampOff.c()),
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painterResource(R.drawable.app_logo), contentDescription = null,
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(14.dp)),
                )
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.app_name), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Version ${BuildConfig.VERSION_NAME}", fontSize = 14.sp, color = p.accent.c(), textAlign = TextAlign.Center)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Your car's dashboard, papers and drives, kept on your own device.",
                    fontSize = 14.sp, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (fact in listOf("Works offline", "No account", "No ads or tracking")) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = p.accent.c(), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(fact, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    if (BuildConfig.FIELD_TEST) "Nothing leaves this device unless you export it or link your car screen."
                    else "Nothing leaves this device unless you export it or link your car screen. The internet is used only to download maps.",
                    fontSize = 12.sp, textAlign = TextAlign.Center, color = muted,
                )
            }
        }
    }
}
