package app.kite.probe.presentation.diagnostics

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.ui.BigButton
import app.kite.probe.ui.Page
import app.kite.probe.ui.PlainText

/** Settings → Diagnostics: what went wrong, newest first. */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit, onCarCheck: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: DiagnosticsViewModel = viewModel { DiagnosticsViewModel(container.diagnostics) }
    val state by vm.state.collectAsState()
    var open by remember { mutableStateOf<Long?>(null) }
    var asking by remember { mutableStateOf(false) }

    Page(title = "Diagnostics", onBack = onBack) {
        item {
            PlainText("Kite keeps a record of what it does, on this device only. It goes into the report you build in Car check, and nowhere else.")
            if (state.ready) {
                val n = state.problems.size
                PlainText("${if (n == 0) "No problems recorded" else "$n problem${if (n == 1) "" else "s"}"} · ${state.storedMb}")
            }
        }
        items(state.problems, key = { it.id }) { p ->
            Column(
                Modifier.fillMaxWidth().clickable { open = if (open == p.id) null else p.id }.heightIn(min = 56.dp).padding(vertical = 8.dp),
            ) {
                Text("${p.title}  ${if (open == p.id) "⌄" else "›"}", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(p.whenText, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (open == p.id) Text(p.details, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 6.dp))
            }
            HorizontalDivider()
        }
        item {
            BigButton("Car check: run all tests", onClick = onCarCheck)
            OutlinedButton(onClick = { asking = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Delete records") }
        }
    }
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Delete the records?") },
            text = { Text("The problem records and the journal are removed. Build a report first if you want to keep them.") },
            confirmButton = {
                TextButton(onClick = {
                    asking = false
                    open = null
                    vm.deleteAll()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } },
        )
    }
}
