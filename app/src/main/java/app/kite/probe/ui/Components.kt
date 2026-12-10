package app.kite.probe.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.report.Status

/** Page frame: back button and title on top, scrolling content, readable width on wide tablets. */
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    content: LazyListScope.() -> Unit,
) {
    Scaffold { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                modifier = Modifier
                    .widthIn(max = 900.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 12.dp),
                    ) {
                        if (onBack != null) {
                            OutlinedButton(onClick = onBack, modifier = Modifier.heightIn(min = 56.dp)) {
                                Text("‹ Back", fontSize = 18.sp)
                            }
                        }
                        Text(
                            text = title,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = if (onBack != null) 16.dp else 0.dp),
                        )
                    }
                }
                content()
                item { Box(Modifier.padding(bottom = 32.dp)) }
            }
        }
    }
}

@Composable
fun BigButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(vertical = 4.dp),
    ) {
        Text(text, fontSize = 20.sp)
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
    )
}

@Composable
fun KeyValue(label: String, value: String) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                text = label,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.4f),
            )
            Text(text = value, fontSize = 18.sp, modifier = Modifier.weight(0.6f))
        }
        HorizontalDivider(Modifier.padding(top = 6.dp))
    }
}

@Composable
fun PlainText(text: String, muted: Boolean = false) {
    Text(
        text = text,
        fontSize = 16.sp,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

fun statusWord(status: Status?, running: Boolean): String = when {
    running -> "running…"
    status == null -> "not run"
    status == Status.OK -> "ok"
    status == Status.PARTIAL -> "partial"
    status == Status.FAILED -> "failed"
    else -> "not run"
}

@Composable
fun StatusChip(status: Status?, running: Boolean = false) {
    val color = when {
        running -> Color(0xFF5B8DEF)
        status == Status.OK -> Color(0xFF2E9E5B)
        status == Status.PARTIAL -> Color(0xFFE0A526)
        status == Status.FAILED -> Color(0xFFD9483B)
        else -> Color(0xFF6B7280)
    }
    Text(
        text = statusWord(status, running),
        fontSize = 16.sp,
        color = Color.White,
        modifier = Modifier
            .background(color, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** Notes from a section, one per line, under a heading. */
@Composable
fun Notes(notes: String) {
    if (notes.isBlank()) return
    SectionTitle("Notes")
    notes.lines().forEach { PlainText("• $it", muted = true) }
}
