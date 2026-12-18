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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import app.kite.probe.report.Status

/**
 * Page frame. Inside the app shell (a bottom-bar tab) it is a plain scrolling
 * list with a small heading. Opened on its own it gets a compact top bar with
 * a back arrow. Readable width on wide tablets either way.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    state: LazyListState? = null,
    /** Readable width; the tablet and TV Settings grid uses more (D80). */
    maxWidth: Dp = 900.dp,
    content: LazyListScope.() -> Unit,
) {
    val list = state ?: rememberLazyListState()
    if (LocalInShell.current) {
        PageList(header = title, state = list, maxWidth = maxWidth, content = content)
        return
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) { PageList(header = null, state = list, maxWidth = maxWidth, content = content) }
    }
}

@Composable
private fun PageList(header: String?, state: LazyListState, maxWidth: Dp, content: LazyListScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = state,
            modifier = Modifier
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (header != null) {
                item {
                    // The wide Settings grid (D80) centres its headings, the page title too.
                    val center = maxWidth > 900.dp
                    Text(
                        header, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = if (center) TextAlign.Center else null,
                        modifier = (if (center) Modifier.fillMaxWidth() else Modifier).padding(top = 4.dp, bottom = 4.dp),
                    )
                }
            }
            content()
            item { Box(Modifier.padding(bottom = 24.dp)) }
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
            .heightIn(min = 52.dp)
            .padding(vertical = 3.dp),
    ) {
        Text(text, fontSize = 17.sp)
    }
}

@Composable
fun SectionTitle(text: String, center: Boolean = false) {
    Text(
        text = text,
        fontSize = if (center) 19.sp else 17.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        textAlign = if (center) TextAlign.Center else null,
        modifier = (if (center) Modifier.fillMaxWidth() else Modifier).padding(top = 14.dp, bottom = 2.dp),
    )
}

@Composable
fun KeyValue(label: String, value: String) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                text = label,
                fontSize = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(0.4f),
            )
            Text(text = value, fontSize = 16.sp, modifier = Modifier.weight(0.6f))
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))
    }
}

@Composable
fun PlainText(text: String, muted: Boolean = false) {
    Text(
        text = text,
        fontSize = 15.sp,
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(vertical = 3.dp),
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
        fontSize = 14.sp,
        color = Color.White,
        modifier = Modifier
            .background(color, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

/** Notes from a section, one per line, under a heading. */
@Composable
fun Notes(notes: String) {
    if (notes.isBlank()) return
    SectionTitle("Notes")
    notes.lines().forEach { PlainText("• $it", muted = true) }
}
