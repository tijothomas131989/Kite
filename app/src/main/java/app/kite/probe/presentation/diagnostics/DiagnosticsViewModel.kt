package app.kite.probe.presentation.diagnostics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.repository.DiagnosticsRepository
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One problem as the page shows it. */
data class ProblemRow(val id: Long, val kind: ProblemKind, val whenText: String, val title: String, val details: String)

data class DiagnosticsUiState(
    val ready: Boolean = false,
    val problems: List<ProblemRow> = emptyList(),
    val storedMb: String = "",
)

class DiagnosticsViewModel(private val recorder: DiagnosticsRepository) : ViewModel() {
    private val _state = MutableStateFlow(DiagnosticsUiState())
    val state: StateFlow<DiagnosticsUiState> = _state

    init {
        load()
    }

    private fun load() {
        viewModelScope.launch {
            _state.value = withContext(Dispatchers.IO) {
                DiagnosticsUiState(
                    ready = true,
                    problems = recorder.problems().map { row(it) },
                    storedMb = String.format(Locale.ROOT, "%.1f MB", recorder.storedBytes() / 1e6),
                )
            }
        }
    }

    fun deleteAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { recorder.deleteAll() }
            load()
        }
    }

    private fun row(p: Problem) = ProblemRow(
        p.id, p.kind, DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.getDefault()).format(Instant.ofEpochMilli(p.atMs).atZone(ZoneId.systemDefault())),
        p.title, p.details,
    )
}
