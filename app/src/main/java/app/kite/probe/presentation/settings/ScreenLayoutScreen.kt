package app.kite.probe.presentation.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kite.probe.domain.model.PreviewSizes
import app.kite.probe.domain.model.ProfileDecision
import app.kite.probe.domain.model.ScreenLayoutChoice
import app.kite.probe.domain.model.UiProfile
import app.kite.probe.presentation.profile.LocalAppContainer
import app.kite.probe.presentation.profile.LocalUiProfile
import app.kite.probe.ui.Page
import app.kite.probe.ui.PlainText
import app.kite.probe.ui.SectionTitle

/** Settings → Screen layout: Auto, phone, tablet or TV (D47). */
@Composable
fun ScreenLayoutScreen(onBack: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: ScreenLayoutViewModel = viewModel { ScreenLayoutViewModel(container.settings) }
    val choice by vm.choice.collectAsState()
    val preview by vm.preview.collectAsState()
    val previewAllowed = app.kite.probe.BuildConfig.FIELD_TEST || app.kite.probe.BuildConfig.DEBUG
    ScreenLayoutContent(choice, LocalUiProfile.current, onBack, vm::choose, if (previewAllowed) preview else null, if (previewAllowed) vm::choosePreview else null)
}

/** Stateless content: takes the state and reports taps. */
@Composable
fun ScreenLayoutContent(
    choice: ScreenLayoutChoice,
    decision: ProfileDecision,
    onBack: () -> Unit,
    onChoose: (ScreenLayoutChoice) -> Unit,
    preview: String? = null,
    /** Null hides the preview section (Play release build). */
    onPreview: ((String?) -> Unit)? = null,
) {
    Page(title = "Screen layout", onBack = onBack) {
        item {
            PlainText("Kite picks the layout from the screen size. Change it here if the guess is wrong.", muted = true)
            PlainText("Now: ${profileName(decision.profile)}. Why: ${decision.reason}.", muted = true)
        }
        ScreenLayoutChoice.entries.forEach { option ->
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .selectable(selected = option == choice, role = Role.RadioButton) { onChoose(option) }
                        .padding(vertical = 4.dp),
                ) {
                    RadioButton(selected = option == choice, onClick = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(choiceName(option), fontSize = 17.sp)
                        Text(choiceNote(option), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            PlainText("The new tablet and TV layouts arrive step by step (plan Phase 3). Until then all layouts look alike.", muted = true)
        }
        if (onPreview != null) {
            item {
                SectionTitle("Preview a screen size (test builds)")
                PlainText("Shows the whole app as it would look on another screen, scaled to fit this one. Turn the phone sideways for a bigger view. \"Exit preview\" is above the frame.", muted = true)
            }
            val options = listOf<Pair<String?, String>>(null to "Off: use this screen") + PreviewSizes.ALL.map { it.id to it.label }
            options.forEach { (id, label) ->
                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .selectable(selected = id == preview, role = Role.RadioButton) { onPreview(id) }
                            .padding(vertical = 2.dp),
                    ) {
                        RadioButton(selected = id == preview, onClick = null)
                        Text(label, fontSize = 16.sp, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}

fun profileName(p: UiProfile): String = when (p) {
    UiProfile.PHONE -> "Phone"
    UiProfile.TABLET -> "Tablet"
    UiProfile.TV -> "TV"
}

fun choiceName(c: ScreenLayoutChoice): String = when (c) {
    ScreenLayoutChoice.AUTO -> "Auto (recommended)"
    ScreenLayoutChoice.PHONE -> "Phone"
    ScreenLayoutChoice.TABLET -> "Tablet or car screen"
    ScreenLayoutChoice.TV -> "TV"
}

private fun choiceNote(c: ScreenLayoutChoice): String = when (c) {
    ScreenLayoutChoice.AUTO -> "Decide from the screen size"
    ScreenLayoutChoice.PHONE -> "Tall screen, scrolling pages"
    ScreenLayoutChoice.TABLET -> "Wide screen, everything on one page"
    ScreenLayoutChoice.TV -> "Big text, remote control"
}
